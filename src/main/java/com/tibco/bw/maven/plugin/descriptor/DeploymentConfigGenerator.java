package com.tibco.bw.maven.plugin.descriptor;

import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Generates deployment configuration files from the global variables collected
 * during EAR assembly.
 *
 * <p>Three formats are supported:</p>
 * <ul>
 *   <li><b>XML</b> ({@code *-deploy.xml}) — AppManage deployment configuration
 *       compatible with TIBCO Administrator ({@code appmanage -setDeployConfig}).</li>
 *   <li><b>Properties</b> ({@code *-deploy.properties}) — flat {@code key=value}
 *       file suitable for BW5 container deployments.</li>
 *   <li><b>values.yaml</b> — Helm values file for BW5 Platform (Kubernetes)
 *       deployments.</li>
 * </ul>
 *
 * <p>In all three formats the global variables are written in <b>alphabetical order</b>
 * by variable name to make file-to-file comparison straightforward.</p>
 */
public class DeploymentConfigGenerator {

    private static final String DATE_FORMAT = "yyyy-MM-dd HH:mm:ss";

    /**
     * Deployment model of one PAR (BW service) — its filename and the entry-point processes
     * (those with a starter) that AppManage lists under {@code <bwprocesses>}. The bindings,
     * runtime variables, engine (Adapter SDK) properties, monitor and fault-tolerance settings
     * are the standard AppManage single-binding export template and are emitted from fixed
     * defaults, so they are not part of this model.
     */
    public static class ServiceModel {
        /** PAR filename inside the EAR, e.g. {@code "MyApp-LB.par"}. */
        public final String parFileName;
        /** Entry-point processes (starters only). */
        public final List<ProcessEntry> processes;

        /**
         * The service's runtime variables (name, design-time value) in the order its PAR lists
         * them, when read from a built EAR. Null to derive them from the service-settable global
         * variables (sorted, as {@code bw5:bwear} writes them into its PARs).
         */
        public List<String[]> runtimeVariables;

        public ServiceModel(String parFileName, List<ProcessEntry> processes) {
            this.parFileName = parFileName;
            this.processes = processes != null ? processes : new ArrayList<>();
        }

        /**
         * Processes sorted by BW path for deterministic output, de-duplicated by name.
         *
         * <p>A PAR cannot contain the same process/serviceagent path twice (the archive is a zip,
         * which collapses duplicate entries on write). The in-memory discovery list, however, may
         * carry a serviceagent twice when it is both reachable by BFS and promoted from the
         * {@code .archive} descriptor's {@code processProperty} — which would otherwise emit a
         * duplicate {@code <bwprocess>} in the {@code <services>} block. De-duplicating here keeps
         * the first occurrence per name so the rendered XML matches the PAR contents.</p>
         */
        public List<ProcessEntry> sortedProcesses() {
            List<ProcessEntry> copy = new ArrayList<>(processes);
            copy.sort(Comparator.comparing(p -> p.name != null ? p.name : ""));
            List<ProcessEntry> deduped = new ArrayList<>(copy.size());
            Set<String> seenNames = new LinkedHashSet<>();
            for (ProcessEntry p : copy) {
                if (seenNames.add(p.name != null ? p.name : "")) {
                    deduped.add(p);
                }
            }
            return deduped;
        }

        /** One entry-point process: its BW path (no leading slash) and starter name. */
        public static class ProcessEntry {
            public final String name;
            public final String starterName;

            public ProcessEntry(String name, String starterName) {
                this.name = name;
                this.starterName = starterName;
            }
        }
    }

    /**
     * Deployment model of one AAR (adapter service): its filename, the adapter product type
     * AppManage writes to {@code <product><type>} (the component software name, e.g. {@code adb},
     * {@code adr3}) and the adapter's SDK properties — the same list, defaults and password flags
     * the AAR's own {@code TIBCO.xml} carries.
     */
    public static class AdapterServiceModel {
        /** AAR filename inside the EAR, e.g. {@code "MyApp-LB.aar"}. */
        public final String aarFileName;
        /** Adapter product type, e.g. {@code "adb"}. */
        public final String productType;
        /** Adapter SDK properties in AppManage order. */
        public final List<TibcoXmlGenerator.SdkProperty> sdkProperties;

        /**
         * The adapter's runtime variables (name, design-time value) in the order its AAR lists
         * them, when read from a built EAR. Null to derive them from the service-settable global
         * variables.
         */
        public List<String[]> runtimeVariables;

        public AdapterServiceModel(String aarFileName, String productType,
                List<TibcoXmlGenerator.SdkProperty> sdkProperties) {
            this.aarFileName = aarFileName;
            this.productType = productType != null ? productType : "";
            this.sdkProperties = sdkProperties != null ? sdkProperties : new ArrayList<>();
        }
    }

    /**
     * Predefined global variables BW assigns at deployment time from the deployment and domain
     * names. Designer marks them deployment-settable, but AppManage never writes them to a
     * deployment config, so they are filtered out of the {@code Global Variables} block.
     */
    private static final Set<String> RUNTIME_ASSIGNED_GLOBALS =
        new LinkedHashSet<>(Arrays.asList("Deployment", "Domain"));

    /**
     * Standard BW engine (Adapter SDK) properties AppManage emits in the {@code <services>}
     * {@code Adapter SDK Properties} block of a fresh export. Deliberately the deployment-level
     * subset (not the full {@code bwengine.xml} SDK list emitted into the PAR TIBCO.xml).
     */
    private static final List<String[]> ADAPTER_SDK_PROPERTIES = Arrays.asList(
        new String[]{"Trace.Task.*", "false"},
        new String[]{"EnableMemorySavingMode", "false"},
        new String[]{"bw.engine.enableJobRecovery", "false"},
        new String[]{"bw.engine.autoCheckpointRestart", "true"},
        new String[]{"bw.engine.jobstats.enable", "false"},
        new String[]{"log.file.encoding", ""},
        new String[]{"bw.engine.emaEnabled", "false"},
        new String[]{"bw.container.service", ""},
        new String[]{"bw.container.service.rmi.port", "9995"},
        new String[]{"bw.platform.services.retreiveresources.Enabled", "false"},
        new String[]{"bw.platform.services.retreiveresources.Hostname", "localhost"},
        new String[]{"bw.platform.services.retreiveresources.Httpport", "8010"},
        new String[]{"bw.platform.services.retreiveresources.defaultEncoding", "ISO8859_1"},
        new String[]{"bw.platform.services.retreiveresources.enableLookups", "false"},
        new String[]{"bw.platform.services.retreiveresources.isSecure", "false"},
        new String[]{"bw.platform.services.retreiveresources.identity", "/Identity_HTTPConnection.id"},
        new String[]{"bw.log4j.configuration", ""}
    );

    /** Fixed {@code <repoInstances>} block (AppManage default, local repo selected). */
    private static final String REPO_INSTANCES_BLOCK =
        "    <repoInstances selected=\"local\">\n"
        + "        <httpRepoInstance>\n"
        + "            <timeout>600</timeout>\n"
        + "            <url></url>\n"
        + "        </httpRepoInstance>\n"
        + "        <rvRepoInstance>\n"
        + "            <timeout>600</timeout>\n"
        + "            <discoveryTimout>10</discoveryTimout>\n"
        + "            <daemon>tcp:7500</daemon>\n"
        + "            <service>7500</service>\n"
        + "            <network></network>\n"
        + "            <regionalSubject></regionalSubject>\n"
        + "            <operationRetry>0</operationRetry>\n"
        + "        </rvRepoInstance>\n"
        + "        <localRepoInstance>\n"
        + "            <encoding>UTF-8</encoding>\n"
        + "        </localRepoInstance>\n"
        + "    </repoInstances>\n";

    /** Fixed {@code <monitor>} block (AppManage default: all events present, actions disabled). */
    private static final String MONITOR_BLOCK = buildMonitorBlock();

    // -----------------------------------------------------------------------
    //  XML — AppManage deployment config
    // -----------------------------------------------------------------------

    /**
     * Generates an AppManage-compatible XML deployment configuration file.
     *
     * <p>The format matches what {@code appmanage -exportConfig} produces and what
     * {@code appmanage -setDeployConfig} consumes: root {@code <application>} (namespace
     * {@code ApplicationManagement}), {@code <description>}/{@code <contact>} as child elements,
     * type-specific Global-Variable tags ({@code NameValuePair} / {@code NameValuePairInteger} /
     * {@code NameValuePairBoolean} / {@code NameValuePairPassword}) with only {@code <name>} and
     * {@code <value>} children, plus the {@code <repoInstances>} and {@code <services>} sections.</p>
     *
     * <p>The {@code <services>} block is generated as a fresh single-binding export template (one
     * {@code <bw>} per PAR): the machine, credentials and heap settings are placeholders/defaults
     * an administrator edits or overrides before deployment.</p>
     *
     * @param outputFile  target file (e.g. {@code target/myapp-1.0.0-deploy.xml})
     * @param appName     application name
     * @param appVersion  application version
     * @param description value for the application {@code <description>} element (may be null/empty)
     * @param contact     value for the application {@code <contact>} element (may be null/empty)
     * @param globalVars  global variables parsed from {@code .substvar} files
     * @param services    per-PAR service models (bindings/processes); may be empty
     * @param serviceProps flat {@code bw[<par>]/...} map (from {@link #servicePropertyMap}, with any
     *                    overrides already merged) that supplies the values for the {@code <services>}
     *                    block — so overrides show up in the XML exactly as in the
     *                    {@code -services.properties}. When {@code null} the generated defaults are used.
     */
    public void generateDeployXml(
            File outputFile,
            String appName,
            String appVersion,
            String description,
            String contact,
            List<SubstVarParser.GlobalVariable> globalVars,
            List<ServiceModel> services,
            Map<String, String> serviceProps) throws IOException {
        generateDeployXml(outputFile, appName, appVersion, description, contact, globalVars,
            services, Collections.emptyList(), serviceProps);
    }

    /**
     * As above, including one {@code <adapter>} service per AAR. AppManage lists the services in
     * the order of the EAR's modules, and bwear writes the PARs before the AARs — so the
     * {@code <bw>} services come first, matching what AppManage exports from the built EAR.
     *
     * @param adapters per-AAR service models; may be empty
     */
    public void generateDeployXml(
            File outputFile,
            String appName,
            String appVersion,
            String description,
            String contact,
            List<SubstVarParser.GlobalVariable> globalVars,
            List<ServiceModel> services,
            List<AdapterServiceModel> adapters,
            Map<String, String> serviceProps) throws IOException {
        generateDeployXml(outputFile, appName, appVersion, description, contact, globalVars,
            services, adapters, serviceProps, null);
    }

    /**
     * As above, listing the services in {@code moduleOrder} — the {@code Modules} of an EAR's
     * {@code TIBCO.xml}, which is the order AppManage exports them in. Services it does not name
     * keep the default order (PARs, then AARs) after the ones it does.
     *
     * @param moduleOrder PAR/AAR file names in EAR order; null or empty for the default order
     */
    public void generateDeployXml(
            File outputFile,
            String appName,
            String appVersion,
            String description,
            String contact,
            List<SubstVarParser.GlobalVariable> globalVars,
            List<ServiceModel> services,
            List<AdapterServiceModel> adapters,
            Map<String, String> serviceProps,
            List<String> moduleOrder) throws IOException {

        // AppManage exports only the deployment-settable GVs at the top level and only the
        // service-settable ones per service; both flags are read from the .substvar files.
        List<SubstVarParser.GlobalVariable> sorted = deploymentSettable(globalVars);
        List<SubstVarParser.GlobalVariable> runtimeVars = serviceSettable(globalVars);
        // The <services> block renders from the same (possibly overridden) flat map as the
        // services.properties file. Fall back to freshly generated defaults when none is supplied.
        Map<String, String> flat = serviceProps != null
                ? serviceProps : servicePropertyMap(globalVars, services, adapters);
        String date = timestamp();

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<!--\n");
        sb.append("    BW5 AppManage Deployment Configuration\n");
        sb.append("    Application : ").append(appName).append("\n");
        sb.append("    Version     : ").append(appVersion).append("\n");
        sb.append("    Generated   : ").append(date).append("\n");
        sb.append("    Tool        : bw5-maven-plugin\n");
        sb.append("-->\n");
        sb.append("<application xmlns=\"http://www.tibco.com/xmlns/ApplicationManagement\" name=\"")
          .append(xmlAttr(appName)).append("\">\n");
        sb.append("    <description>").append(xmlEscape(description)).append("</description>\n");
        sb.append("    <contact>").append(xmlEscape(contact)).append("</contact>\n");

        if (!sorted.isEmpty()) {
            sb.append("    <NVPairs name=\"Global Variables\">\n");
            for (SubstVarParser.GlobalVariable var : sorted) {
                String tag = globalVarTag(var.type);
                sb.append("        <").append(tag).append(">\n");
                sb.append("            <name>").append(xmlEscape(var.name)).append("</name>\n");
                sb.append("            <value>").append(xmlEscape(normalizedValue(var))).append("</value>\n");
                sb.append("        </").append(tag).append(">\n");
            }
            sb.append("    </NVPairs>\n");
        }

        sb.append(REPO_INSTANCES_BLOCK);

        boolean hasBw = services != null && !services.isEmpty();
        boolean hasAdapters = adapters != null && !adapters.isEmpty();
        if (hasBw || hasAdapters) {
            sb.append("    <services>\n");
            // Each service rendered on its own, then laid out in module order.
            List<String> names = new ArrayList<>();
            List<String> blocks = new ArrayList<>();
            if (hasBw) {
                for (ServiceModel svc : services) {
                    StringBuilder block = new StringBuilder();
                    appendServiceBw(block, svc,
                            svc.runtimeVariables != null ? asVariables(svc.runtimeVariables) : runtimeVars,
                            svc.runtimeVariables != null, flat);
                    names.add(svc.parFileName);
                    blocks.add(block.toString());
                }
            }
            if (hasAdapters) {
                List<SubstVarParser.GlobalVariable> adapterRuntimeVars =
                    serviceSettableInDeclarationOrder(globalVars);
                for (AdapterServiceModel adapter : adapters) {
                    StringBuilder block = new StringBuilder();
                    appendServiceAdapter(block, adapter, adapter.runtimeVariables != null
                            ? asVariables(adapter.runtimeVariables) : adapterRuntimeVars, flat);
                    names.add(adapter.aarFileName);
                    blocks.add(block.toString());
                }
            }
            for (int i : moduleOrderIndexes(names, moduleOrder)) {
                sb.append(blocks.get(i));
            }
            sb.append("    </services>\n");
        }

        sb.append("</application>\n");

        write(outputFile, sb.toString());
    }

    /**
     * Appends one {@code <bw name="...par">} service block. Every scalar value is read from the
     * flat {@code bw[<par>]/...} map ({@code flat}) so overrides merged into the
     * {@code -services.properties} appear identically here — the {@code <monitor>} block is the only
     * fixed part. Structure (process list, runtime-variable names) comes from the model.
     */
    private void appendServiceBw(StringBuilder sb, ServiceModel svc,
            List<SubstVarParser.GlobalVariable> runtimeVars, boolean keepOrder, Map<String, String> flat) {
        String par = svc.parFileName;
        String p = "bw[" + par + "]";
        // The binding name is data-driven: after resolveServiceBindings() the flat map carries the
        // deployment binding name supplied by the service overrides (e.g. "MyApp-LB-esb06"); when no
        // override named it, this is the empty AppManage template name.
        String bindingName = resolveBindingNameForPar(flat, p);
        String b = p + "/bindings/binding[" + bindingName + "]";
        sb.append("        <bw name=\"").append(xmlAttr(par)).append("\">\n");
        sb.append("            <enabled>").append(esc(flat, p + "/enabled", "true")).append("</enabled>\n");
        sb.append("            <bindings>\n");
        sb.append("                <binding name=\"").append(xmlAttr(bindingName)).append("\">\n");
        sb.append("                    <machine>").append(esc(flat, b + "/machine", "%%" + par + "-machine%%")).append("</machine>\n");
        sb.append("                    <product>\n");
        sb.append("                        <type>").append(esc(flat, b + "/product/type", "bwengine")).append("</type>\n");
        sb.append("                        <version>").append(esc(flat, b + "/product/version", "")).append("</version>\n");
        sb.append("                        <location>").append(esc(flat, b + "/product/location", "")).append("</location>\n");
        sb.append("                    </product>\n");
        sb.append("                    <description>").append(esc(flat, b + "/description", "")).append("</description>\n");
        sb.append("                    <contact>").append(esc(flat, b + "/contact", "")).append("</contact>\n");
        sb.append("                    <setting>\n");
        sb.append("                        <startOnBoot>").append(esc(flat, b + "/setting/startOnBoot", "false")).append("</startOnBoot>\n");
        sb.append("                        <enableVerbose>").append(esc(flat, b + "/setting/enableVerbose", "false")).append("</enableVerbose>\n");
        sb.append("                        <maxLogFileSize>").append(esc(flat, b + "/setting/maxLogFileSize", "20000")).append("</maxLogFileSize>\n");
        sb.append("                        <maxLogFileCount>").append(esc(flat, b + "/setting/maxLogFileCount", "5")).append("</maxLogFileCount>\n");
        sb.append("                        <threadCount>").append(esc(flat, b + "/setting/threadCount", "8")).append("</threadCount>\n");
        sb.append("                        <NTService>\n");
        sb.append("                            <runAsNT>").append(esc(flat, b + "/setting/NTService/runAsNT", "false")).append("</runAsNT>\n");
        sb.append("                            <startupType>").append(esc(flat, b + "/setting/NTService/startupType", "automatic")).append("</startupType>\n");
        sb.append("                            <loginAs>").append(esc(flat, b + "/setting/NTService/loginAs", "%%" + par + "loginAs%%")).append("</loginAs>\n");
        sb.append("                            <password>").append(esc(flat, b + "/setting/NTService/password", "%%" + par + "password%%")).append("</password>\n");
        sb.append("                        </NTService>\n");
        sb.append("                        <java>\n");
        sb.append("                            <prepandClassPath>").append(esc(flat, b + "/setting/java/prepandClassPath", "")).append("</prepandClassPath>\n");
        sb.append("                            <appendClassPath>").append(esc(flat, b + "/setting/java/appendClassPath", "")).append("</appendClassPath>\n");
        sb.append("                            <initHeapSize>").append(esc(flat, b + "/setting/java/initHeapSize", "32")).append("</initHeapSize>\n");
        sb.append("                            <maxHeapSize>").append(esc(flat, b + "/setting/java/maxHeapSize", "256")).append("</maxHeapSize>\n");
        sb.append("                            <threadStackSize>").append(esc(flat, b + "/setting/java/threadStackSize", "256")).append("</threadStackSize>\n");
        sb.append("                        </java>\n");
        sb.append("                    </setting>\n");
        sb.append("                    <ftWeight>").append(esc(flat, b + "/ftWeight", "1000")).append("</ftWeight>\n");
        sb.append("                    <shutdown>\n");
        sb.append("                        <checkpoint>").append(esc(flat, b + "/shutdown/checkpoint", "false")).append("</checkpoint>\n");
        sb.append("                        <timeout>").append(esc(flat, b + "/shutdown/timeout", "0")).append("</timeout>\n");
        sb.append("                    </shutdown>\n");
        appendServiceVars(sb, "                    ", "Runtime Variables", runtimeVars, keepOrder,
                flat, b + "/variables/variable[");
        sb.append("                </binding>\n");
        sb.append("            </bindings>\n");
        appendServiceVars(sb, "            ", "Runtime Variables", runtimeVars, keepOrder,
                flat, p + "/variables[Runtime Variables]/variable[");
        appendSdkVars(sb, "            ", flat, p + "/variables[Adapter SDK Properties]/variable[");
        sb.append("            <failureCount>").append(esc(flat, p + "/failureCount", "0")).append("</failureCount>\n");
        sb.append("            <failureInterval>").append(esc(flat, p + "/failureInterval", "0")).append("</failureInterval>\n");
        sb.append(MONITOR_BLOCK);
        sb.append("            <bwprocesses>\n");
        for (ServiceModel.ProcessEntry proc : svc.sortedProcesses()) {
            String bp = p + "/bwprocesses/bwprocess[" + proc.name + "]";
            sb.append("                <bwprocess name=\"").append(xmlAttr(proc.name)).append("\">\n");
            sb.append("                    <starter>").append(esc(flat, bp + "/starter", proc.starterName)).append("</starter>\n");
            sb.append("                    <enabled>").append(esc(flat, bp + "/enabled", "true")).append("</enabled>\n");
            sb.append("                    <maxJob>").append(esc(flat, bp + "/maxJob", "0")).append("</maxJob>\n");
            sb.append("                    <activation>").append(esc(flat, bp + "/activation", "true")).append("</activation>\n");
            sb.append("                    <flowLimit>").append(esc(flat, bp + "/flowLimit", "0")).append("</flowLimit>\n");
            sb.append("                </bwprocess>\n");
        }
        sb.append("            </bwprocesses>\n");
        sb.append("            <isFt>").append(esc(flat, p + "/isFt", "false")).append("</isFt>\n");
        sb.append("            <faultTolerant>\n");
        sb.append("                <hbInterval>").append(esc(flat, p + "/faultTolerant/hbInterval", "10000")).append("</hbInterval>\n");
        sb.append("                <activationInterval>").append(esc(flat, p + "/faultTolerant/activationInterval", "35000")).append("</activationInterval>\n");
        sb.append("                <preparationDelay>").append(esc(flat, p + "/faultTolerant/preparationDelay", "0")).append("</preparationDelay>\n");
        sb.append("            </faultTolerant>\n");
        sb.append("        </bw>\n");
    }

    /**
     * Appends one {@code <adapter name="...aar">} service block, in the deployed-application form
     * the {@code <bw>} services use: a single binding (no {@code threadCount}; {@code <shutdown>}
     * included, as in a deployed-application export, although {@code AppManage -export} of an EAR
     * leaves it out of adapter bindings), the runtime variables, the adapter's SDK properties,
     * failure settings and the monitor — no processes or fault-tolerance block, which only BW
     * services have. Every scalar is read from the flat {@code adapter[<aar>]/...} map, like
     * {@link #appendServiceBw}, so overrides show up here exactly as in the
     * {@code -services.properties}.
     */
    private void appendServiceAdapter(StringBuilder sb, AdapterServiceModel adapter,
            List<SubstVarParser.GlobalVariable> runtimeVars, Map<String, String> flat) {
        String aar = adapter.aarFileName;
        String p = "adapter[" + aar + "]";
        String bindingName = resolveBindingNameForPar(flat, p);
        String b = p + "/bindings/binding[" + bindingName + "]";
        sb.append("        <adapter name=\"").append(xmlAttr(aar)).append("\">\n");
        sb.append("            <enabled>").append(esc(flat, p + "/enabled", "true")).append("</enabled>\n");
        sb.append("            <bindings>\n");
        sb.append("                <binding name=\"").append(xmlAttr(bindingName)).append("\">\n");
        sb.append("                    <machine>").append(esc(flat, b + "/machine", "%%" + aar + "-machine%%")).append("</machine>\n");
        sb.append("                    <product>\n");
        sb.append("                        <type>").append(esc(flat, b + "/product/type", adapter.productType)).append("</type>\n");
        sb.append("                        <version>").append(esc(flat, b + "/product/version", "")).append("</version>\n");
        sb.append("                        <location>").append(esc(flat, b + "/product/location", "")).append("</location>\n");
        sb.append("                    </product>\n");
        sb.append("                    <description>").append(esc(flat, b + "/description", "")).append("</description>\n");
        sb.append("                    <contact>").append(esc(flat, b + "/contact", "")).append("</contact>\n");
        sb.append("                    <setting>\n");
        sb.append("                        <startOnBoot>").append(esc(flat, b + "/setting/startOnBoot", "false")).append("</startOnBoot>\n");
        sb.append("                        <enableVerbose>").append(esc(flat, b + "/setting/enableVerbose", "false")).append("</enableVerbose>\n");
        sb.append("                        <maxLogFileSize>").append(esc(flat, b + "/setting/maxLogFileSize", "20000")).append("</maxLogFileSize>\n");
        sb.append("                        <maxLogFileCount>").append(esc(flat, b + "/setting/maxLogFileCount", "5")).append("</maxLogFileCount>\n");
        sb.append("                        <NTService>\n");
        sb.append("                            <runAsNT>").append(esc(flat, b + "/setting/NTService/runAsNT", "false")).append("</runAsNT>\n");
        sb.append("                            <startupType>").append(esc(flat, b + "/setting/NTService/startupType", "automatic")).append("</startupType>\n");
        sb.append("                            <loginAs>").append(esc(flat, b + "/setting/NTService/loginAs", "%%" + aar + "loginAs%%")).append("</loginAs>\n");
        sb.append("                            <password>").append(esc(flat, b + "/setting/NTService/password", "%%" + aar + "password%%")).append("</password>\n");
        sb.append("                        </NTService>\n");
        sb.append("                        <java>\n");
        sb.append("                            <prepandClassPath>").append(esc(flat, b + "/setting/java/prepandClassPath", "")).append("</prepandClassPath>\n");
        sb.append("                            <appendClassPath>").append(esc(flat, b + "/setting/java/appendClassPath", "")).append("</appendClassPath>\n");
        sb.append("                            <initHeapSize>").append(esc(flat, b + "/setting/java/initHeapSize", "32")).append("</initHeapSize>\n");
        sb.append("                            <maxHeapSize>").append(esc(flat, b + "/setting/java/maxHeapSize", "256")).append("</maxHeapSize>\n");
        sb.append("                            <threadStackSize>").append(esc(flat, b + "/setting/java/threadStackSize", "256")).append("</threadStackSize>\n");
        sb.append("                        </java>\n");
        sb.append("                    </setting>\n");
        sb.append("                    <ftWeight>").append(esc(flat, b + "/ftWeight", "500")).append("</ftWeight>\n");
        sb.append("                    <shutdown>\n");
        sb.append("                        <checkpoint>").append(esc(flat, b + "/shutdown/checkpoint", "false")).append("</checkpoint>\n");
        sb.append("                        <timeout>").append(esc(flat, b + "/shutdown/timeout", "0")).append("</timeout>\n");
        sb.append("                    </shutdown>\n");
        appendAdapterRuntimeVars(sb, "                    ", "Runtime Variables", runtimeVars,
                flat, b + "/variables/variable[");
        sb.append("                </binding>\n");
        sb.append("            </bindings>\n");
        appendAdapterRuntimeVars(sb, "            ", "Runtime Variables", runtimeVars,
                flat, p + "/variables[Runtime Variables]/variable[");
        appendAdapterSdkVars(sb, "            ", adapter.sdkProperties, flat,
                p + "/variables[Adapter SDK Properties]/variable[");
        sb.append("            <failureCount>").append(esc(flat, p + "/failureCount", "0")).append("</failureCount>\n");
        sb.append("            <failureInterval>").append(esc(flat, p + "/failureInterval", "0")).append("</failureInterval>\n");
        sb.append(MONITOR_BLOCK);
        sb.append("        </adapter>\n");
    }

    /**
     * Runtime-variable block of an adapter service. The service-settable global variables appear
     * twice: inside the binding and on the service, both named {@code Runtime Variables} as in the
     * deployed-application form the BW services use. ({@code AppManage -export} of an EAR names the
     * binding block {@code INSTANCE_RUNTIME_VARIABLES}, a label that is not matched on import — see
     * the BW binding.) Both keep the order of the AAR's
     * {@code Runtime Variables} (not sorted) and always use plain {@code NameValuePair}; any
     * override-only variable under {@code keyPrefix} is appended. Omitted when there is none, as
     * AppManage does.
     */
    private void appendAdapterRuntimeVars(StringBuilder sb, String indent, String blockName,
            List<SubstVarParser.GlobalVariable> runtimeVars, Map<String, String> flat, String keyPrefix) {
        Map<String, String> vars = new LinkedHashMap<>();
        for (SubstVarParser.GlobalVariable v : runtimeVars) {
            vars.put(v.name, normalizedDefault(v));
        }
        if (flat != null) {
            for (Map.Entry<String, String> fe : flat.entrySet()) {
                String key = fe.getKey();
                if (key.startsWith(keyPrefix) && key.endsWith("]")) {
                    vars.putIfAbsent(key.substring(keyPrefix.length(), key.length() - 1), fe.getValue());
                }
            }
        }
        if (vars.isEmpty()) return;
        sb.append(indent).append("<NVPairs name=\"").append(xmlAttr(blockName)).append("\">\n");
        for (Map.Entry<String, String> e : vars.entrySet()) {
            sb.append(indent).append("    <NameValuePair>\n");
            sb.append(indent).append("        <name>").append(xmlEscape(e.getKey())).append("</name>\n");
            sb.append(indent).append("        <value>").append(esc(flat, keyPrefix + e.getKey() + "]", e.getValue())).append("</value>\n");
            sb.append(indent).append("    </NameValuePair>\n");
        }
        sb.append(indent).append("</NVPairs>\n");
    }

    /**
     * Adapter SDK Properties block of an {@code <adapter>} service: the adapter's own properties
     * in their AppManage order ({@code NameValuePairPassword} for obfuscated ones), followed by
     * any extra property supplied through the overrides under {@code keyPrefix} (e.g.
     * {@code java.extended.properties}). Omitted when there is nothing to list.
     */
    private void appendAdapterSdkVars(StringBuilder sb, String indent,
            List<TibcoXmlGenerator.SdkProperty> props, Map<String, String> flat, String keyPrefix) {
        Map<String, String> vars = new LinkedHashMap<>();
        Set<String> passwords = new LinkedHashSet<>();
        for (TibcoXmlGenerator.SdkProperty prop : props) {
            vars.put(prop.option, prop.defaultValue);
            if (prop.isPassword) passwords.add(prop.option);
        }
        if (flat != null) {
            for (Map.Entry<String, String> fe : flat.entrySet()) {
                String key = fe.getKey();
                if (key.startsWith(keyPrefix) && key.endsWith("]")) {
                    vars.putIfAbsent(key.substring(keyPrefix.length(), key.length() - 1), fe.getValue());
                }
            }
        }
        if (vars.isEmpty()) return;
        sb.append(indent).append("<NVPairs name=\"Adapter SDK Properties\">\n");
        for (Map.Entry<String, String> e : vars.entrySet()) {
            String tag = passwords.contains(e.getKey()) ? "NameValuePairPassword" : "NameValuePair";
            sb.append(indent).append("    <").append(tag).append(">\n");
            sb.append(indent).append("        <name>").append(xmlEscape(e.getKey())).append("</name>\n");
            sb.append(indent).append("        <value>").append(esc(flat, keyPrefix + e.getKey() + "]", e.getValue())).append("</value>\n");
            sb.append(indent).append("    </").append(tag).append(">\n");
        }
        sb.append(indent).append("</NVPairs>\n");
    }

    /**
     * Runtime variables block. Emits one {@code <NameValuePair>} per service-settable GV, plus any
     * override-only runtime variable present in {@code flat} under {@code keyPrefix} that has no
     * matching GV (e.g. an endpoint-specific {@code scope} supplied purely through the service
     * overrides). Entries are alphabetised so the output is stable and diff-friendly. Values always
     * come from {@code flat} when present, falling back to the GV's normalised default.
     */
    private void appendServiceVars(StringBuilder sb, String indent, String blockName,
            List<SubstVarParser.GlobalVariable> runtimeVars, boolean keepOrder,
            Map<String, String> flat, String keyPrefix) {
        Map<String, String> vars = keepOrder ? new LinkedHashMap<>() : new TreeMap<>();
        for (SubstVarParser.GlobalVariable v : runtimeVars) {
            vars.put(v.name, normalizedDefault(v));
        }
        if (flat != null) {
            for (Map.Entry<String, String> fe : flat.entrySet()) {
                String key = fe.getKey();
                if (key.startsWith(keyPrefix) && key.endsWith("]")) {
                    String name = key.substring(keyPrefix.length(), key.length() - 1);
                    vars.putIfAbsent(name, fe.getValue());
                }
            }
        }
        // AppManage omits the block when there is nothing to list.
        if (vars.isEmpty()) return;
        sb.append(indent).append("<NVPairs name=\"").append(xmlAttr(blockName)).append("\">\n");
        for (Map.Entry<String, String> e : vars.entrySet()) {
            sb.append(indent).append("    <NameValuePair>\n");
            sb.append(indent).append("        <name>").append(xmlEscape(e.getKey())).append("</name>\n");
            sb.append(indent).append("        <value>").append(esc(flat, keyPrefix + e.getKey() + "]", e.getValue())).append("</value>\n");
            sb.append(indent).append("    </NameValuePair>\n");
        }
        sb.append(indent).append("</NVPairs>\n");
    }

    /**
     * Adapter SDK Properties block: the fixed AppManage key set first (in its canonical order,
     * values read from {@code flat}), followed by any extra property the user supplied through the
     * service-property channel under {@code keyPrefix} — e.g. {@code java.extended.properties},
     * which AppManage itself appends after {@code bw.log4j.configuration}. Extras keep the
     * insertion order of {@code flat}, i.e. the order of the override file.
     */
    private void appendSdkVars(StringBuilder sb, String indent, Map<String, String> flat, String keyPrefix) {
        Map<String, String> vars = new LinkedHashMap<>();
        for (String[] kv : ADAPTER_SDK_PROPERTIES) {
            vars.put(kv[0], kv[1]);
        }
        if (flat != null) {
            for (Map.Entry<String, String> fe : flat.entrySet()) {
                String key = fe.getKey();
                if (key.startsWith(keyPrefix) && key.endsWith("]")) {
                    String name = key.substring(keyPrefix.length(), key.length() - 1);
                    vars.putIfAbsent(name, fe.getValue());
                }
            }
        }
        sb.append(indent).append("<NVPairs name=\"Adapter SDK Properties\">\n");
        for (Map.Entry<String, String> e : vars.entrySet()) {
            sb.append(indent).append("    <NameValuePair>\n");
            sb.append(indent).append("        <name>").append(xmlEscape(e.getKey())).append("</name>\n");
            sb.append(indent).append("        <value>").append(esc(flat, keyPrefix + e.getKey() + "]", e.getValue())).append("</value>\n");
            sb.append(indent).append("    </NameValuePair>\n");
        }
        sb.append(indent).append("</NVPairs>\n");
    }

    /** XML-escaped value from the flat map for {@code key}, or {@code def} when absent. */
    private static String esc(Map<String, String> flat, String key, String def) {
        String v = flat != null ? flat.get(key) : null;
        return xmlEscape(v != null ? v : def);
    }

    // -----------------------------------------------------------------------
    //  .properties — flat key=value
    // -----------------------------------------------------------------------

    /**
     * Generates a flat {@code .properties} file with all global variables.
     *
     * <p>Variable names are used as-is (including {@code /} path separators).
     * The file is intended for BW5 container deployments where global variables
     * are injected via a properties file or environment variables.</p>
     *
     * @param outputFile  target file (e.g. {@code target/myapp-1.0.0-deploy.properties})
     * @param appName     application name
     * @param appVersion  application version
     * @param globalVars  global variables parsed from {@code .substvar} files
     */
    public void generateProperties(
            File outputFile,
            String appName,
            String appVersion,
            List<SubstVarParser.GlobalVariable> globalVars) throws IOException {

        List<SubstVarParser.GlobalVariable> sorted = sorted(globalVars);
        String date = timestamp();

        StringBuilder sb = new StringBuilder();
        sb.append("# BW5 Deployment Properties\n");
        sb.append("# Application : ").append(appName).append("\n");
        sb.append("# Version     : ").append(appVersion).append("\n");
        sb.append("# Generated   : ").append(date).append("\n");
        sb.append("# Tool        : bw5-maven-plugin\n");
        sb.append("#\n");
        sb.append("# Global variables are listed alphabetically.\n");
        sb.append("# Edit the values on the right-hand side before deployment.\n");
        sb.append("\n");

        for (SubstVarParser.GlobalVariable var : sorted) {
            if (var.description != null && !var.description.isEmpty()) {
                sb.append("# ").append(var.description).append("\n");
            }
            sb.append(propertiesEscape(var.name))
              .append("=")
              .append(propertiesEscape(var.value != null ? var.value : ""))
              .append("\n");
        }

        write(outputFile, sb.toString());
    }

    // -----------------------------------------------------------------------
    //  services.properties — bindings / processes (AppManage service config)
    // -----------------------------------------------------------------------

    /**
     * Generates the flat {@code services.properties} file: the {@code <services>} deployment
     * template flattened to {@code bw[<par>]/...=value} keys (bindings, runtime variables,
     * Adapter SDK properties, bwprocesses, fault tolerance). This is the same content as the
     * {@code <services>} block of the {@code -deploy.xml}, in the {@code key=value} form
     * {@code AppManage} reads/writes. Keys are emitted in sorted order for stable output.
     *
     * @param outputFile  target file (e.g. {@code target/myapp-1.0.0-services.properties})
     * @param appName     application name
     * @param appVersion  application version
     * @param flat        flat {@code bw[<par>]/...=value} map (from {@link #servicePropertyMap},
     *                    with any overrides already merged in)
     */
    public void generateServicesProperties(
            File outputFile,
            String appName,
            String appVersion,
            Map<String, String> flat) throws IOException {

        List<String> keys = new ArrayList<>(flat.keySet());
        keys.sort(Comparator.naturalOrder());

        StringBuilder sb = new StringBuilder();
        sb.append("# BW5 Service Deployment Properties (bindings, processes)\n");
        sb.append("# Application : ").append(appName).append("\n");
        sb.append("# Version     : ").append(appVersion).append("\n");
        sb.append("# Generated   : ").append(timestamp()).append("\n");
        sb.append("# Tool        : bw5-maven-plugin\n");
        sb.append("\n");
        for (String key : keys) {
            sb.append(propertiesEscapeKey(key)).append("=")
              .append(propertiesEscape(flat.get(key))).append("\n");
        }
        write(outputFile, sb.toString());
    }

    /**
     * Builds the flat {@code bw[<par>]/...=value} map for the {@code services.properties} file.
     * Exposed (package-private) so overrides can be merged before the file and the
     * {@code -deploy.xml} {@code <services>} block are written.
     */
    public Map<String, String> servicePropertyMap(
            List<SubstVarParser.GlobalVariable> globalVars,
            List<ServiceModel> services) {
        return servicePropertyMap(globalVars, services, Collections.emptyList());
    }

    /**
     * As above, plus the {@code adapter[<aar>]/...} keys of every adapter service: one binding
     * (no {@code threadCount}, with {@code shutdown} like the BW binding), {@code enabled}, the
     * failure settings, the runtime variables and the adapter's SDK properties.
     */
    public Map<String, String> servicePropertyMap(
            List<SubstVarParser.GlobalVariable> globalVars,
            List<ServiceModel> services,
            List<AdapterServiceModel> adapters) {

        Map<String, String> flat = new LinkedHashMap<>();
        List<String[]> runtimeVars = runtimeVarPairs(serviceSettable(globalVars));
        if (adapters != null) {
            for (AdapterServiceModel adapter : adapters) {
                putAdapterServiceDefaults(flat, adapter, adapter.runtimeVariables != null
                        ? adapter.runtimeVariables : runtimeVars);
            }
        }
        if (services == null) return flat;

        for (ServiceModel svc : services) {
            String p = "bw[" + svc.parFileName + "]";
            flat.put(p + "/enabled", "true");
            flat.put(p + "/failureCount", "0");
            flat.put(p + "/failureInterval", "0");
            flat.put(p + "/isFt", "false");
            flat.put(p + "/faultTolerant/hbInterval", "10000");
            flat.put(p + "/faultTolerant/activationInterval", "35000");
            flat.put(p + "/faultTolerant/preparationDelay", "0");

            // Single default binding
            String b = p + "/bindings/binding[]";
            flat.put(b + "/machine", "%%" + svc.parFileName + "-machine%%");
            flat.put(b + "/description", "");
            flat.put(b + "/contact", "");
            flat.put(b + "/product/type", "bwengine");
            flat.put(b + "/product/version", "");
            flat.put(b + "/product/location", "");
            flat.put(b + "/ftWeight", "1000");
            flat.put(b + "/setting/startOnBoot", "false");
            flat.put(b + "/setting/enableVerbose", "false");
            flat.put(b + "/setting/maxLogFileSize", "20000");
            flat.put(b + "/setting/maxLogFileCount", "5");
            flat.put(b + "/setting/threadCount", "8");
            flat.put(b + "/setting/NTService/runAsNT", "false");
            flat.put(b + "/setting/NTService/startupType", "automatic");
            flat.put(b + "/setting/NTService/loginAs", "%%" + svc.parFileName + "loginAs%%");
            flat.put(b + "/setting/NTService/password", "%%" + svc.parFileName + "password%%");
            flat.put(b + "/setting/java/prepandClassPath", "");
            flat.put(b + "/setting/java/appendClassPath", "");
            flat.put(b + "/setting/java/initHeapSize", "32");
            flat.put(b + "/setting/java/maxHeapSize", "256");
            flat.put(b + "/setting/java/threadStackSize", "256");
            flat.put(b + "/shutdown/checkpoint", "false");
            flat.put(b + "/shutdown/timeout", "0");
            List<String[]> svcVars = svc.runtimeVariables != null ? svc.runtimeVariables : runtimeVars;
            for (String[] kv : svcVars) {
                flat.put(b + "/variables/variable[" + kv[0] + "]", kv[1]);
            }

            for (String[] kv : svcVars) {
                flat.put(p + "/variables[Runtime Variables]/variable[" + kv[0] + "]", kv[1]);
            }
            for (String[] kv : ADAPTER_SDK_PROPERTIES) {
                flat.put(p + "/variables[Adapter SDK Properties]/variable[" + kv[0] + "]", kv[1]);
            }
            for (ServiceModel.ProcessEntry proc : svc.sortedProcesses()) {
                String bp = p + "/bwprocesses/bwprocess[" + proc.name + "]";
                flat.put(bp + "/starter", proc.starterName);
                flat.put(bp + "/enabled", "true");
                flat.put(bp + "/maxJob", "0");
                flat.put(bp + "/activation", "true");
                flat.put(bp + "/flowLimit", "0");
            }
        }
        return flat;
    }

    private static void putAdapterServiceDefaults(Map<String, String> flat, AdapterServiceModel adapter,
            List<String[]> runtimeVars) {
        String aar = adapter.aarFileName;
        String p = "adapter[" + aar + "]";
        flat.put(p + "/enabled", "true");
        flat.put(p + "/failureCount", "0");
        flat.put(p + "/failureInterval", "0");

        // Single default binding
        String b = p + "/bindings/binding[]";
        flat.put(b + "/machine", "%%" + aar + "-machine%%");
        flat.put(b + "/description", "");
        flat.put(b + "/contact", "");
        flat.put(b + "/product/type", adapter.productType);
        flat.put(b + "/product/version", "");
        flat.put(b + "/product/location", "");
        flat.put(b + "/ftWeight", "500");
        flat.put(b + "/setting/startOnBoot", "false");
        flat.put(b + "/setting/enableVerbose", "false");
        flat.put(b + "/setting/maxLogFileSize", "20000");
        flat.put(b + "/setting/maxLogFileCount", "5");
        flat.put(b + "/setting/NTService/runAsNT", "false");
        flat.put(b + "/setting/NTService/startupType", "automatic");
        flat.put(b + "/setting/NTService/loginAs", "%%" + aar + "loginAs%%");
        flat.put(b + "/setting/NTService/password", "%%" + aar + "password%%");
        flat.put(b + "/setting/java/prepandClassPath", "");
        flat.put(b + "/setting/java/appendClassPath", "");
        flat.put(b + "/setting/java/initHeapSize", "32");
        flat.put(b + "/setting/java/maxHeapSize", "256");
        flat.put(b + "/setting/java/threadStackSize", "256");
        flat.put(b + "/shutdown/checkpoint", "false");
        flat.put(b + "/shutdown/timeout", "0");
        // Binding-level runtime variables, keyed without the block name like the BW
        // binding's runtime variables.
        for (String[] kv : runtimeVars) {
            flat.put(b + "/variables/variable[" + kv[0] + "]", kv[1]);
        }
        for (String[] kv : runtimeVars) {
            flat.put(p + "/variables[Runtime Variables]/variable[" + kv[0] + "]", kv[1]);
        }

        for (TibcoXmlGenerator.SdkProperty prop : adapter.sdkProperties) {
            flat.put(p + "/variables[Adapter SDK Properties]/variable[" + prop.option + "]",
                prop.defaultValue);
        }
    }

    // -----------------------------------------------------------------------
    //  Service-property resolution (named bindings + wildcard expansion)
    // -----------------------------------------------------------------------

    /**
     * Resolves a merged service-property map into the concrete, AppManage-ready form used by both
     * the {@code -services.properties} file and the {@code <services>} block of the
     * {@code -deploy.xml}. Two transformations are applied:
     *
     * <ol>
     *   <li><b>Named-binding reconciliation.</b> The generated template uses an empty-named binding
     *       ({@code bw[<par>]/bindings/binding[]/...}). When an override supplies a named binding
     *       ({@code binding[<par>-<node>]/...}), the template binding is renamed to that name and
     *       all template defaults are carried over, so a single fully-populated
     *       {@code binding[<name>]} results — matching what {@code AppManage} exports. Without the
     *       reconciliation the named override keys and the empty template binding stay disjoint, and
     *       the XML renders only {@code <binding name="">} with default values.</li>
     *   <li><b>Wildcard / glob expansion.</b> {@code AppManage}-style wildcard keys — {@code bw[*]},
     *       {@code binding[*]}, {@code binding[*esbNN]} (suffix match), {@code bwprocess[*]},
     *       {@code variable[*]}, {@code adapter[*]} and a bare wildcard path segment — are
     *       expanded onto every concrete key they match and then dropped. A wildcard never
     *       overwrites a key the user set explicitly (present in {@code explicitOverrideKeys});
     *       explicit values always win over a glob. Wildcards that match nothing concrete are
     *       silently discarded (e.g. {@code adapter[*]} entries when the app has no adapters).</li>
     * </ol>
     *
     * <p>The returned map contains only concrete keys — no {@code *}, no empty-named binding.
     * Passing a map with no named bindings and no wildcards returns it unchanged, so the method is
     * safe (and idempotent) to call even when no overrides are configured.</p>
     *
     * @param merged               flat map after {@link PropertyMerger#mergeServiceProperties}
     *                             (template defaults + explicit overrides + wildcard entries)
     * @param explicitOverrideKeys concrete (non-wildcard) keys the user set explicitly via a service
     *                             override file or a {@code bw5.service.*} property; protected from
     *                             wildcard expansion. May be {@code null}.
     * @return the resolved concrete map (a new {@link LinkedHashMap})
     */
    public Map<String, String> resolveServiceBindings(
            Map<String, String> merged, Set<String> explicitOverrideKeys) {

        Set<String> explicit = explicitOverrideKeys != null ? explicitOverrideKeys : Collections.emptySet();

        // 1. Partition into concrete keys and wildcard patterns.
        Map<String, String> concrete = new LinkedHashMap<>();
        Map<String, String> wildcards = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : merged.entrySet()) {
            if (isWildcardKey(e.getKey())) {
                wildcards.put(e.getKey(), e.getValue());
            } else {
                concrete.put(e.getKey(), e.getValue());
            }
        }

        // 2. Reconcile the empty-named template binding with the override-supplied binding name.
        reconcileBindingNames(concrete);

        // 3. Expand wildcards. Apply least-specific (most stars) first so a more specific glob wins;
        //    never overwrite an explicitly-set key.
        List<String> patterns = new ArrayList<>(wildcards.keySet());
        patterns.sort(Comparator.comparingInt(DeploymentConfigGenerator::wildcardCount).reversed()
                .thenComparing(Comparator.naturalOrder()));
        List<String> concreteKeys = new ArrayList<>(concrete.keySet());
        for (String pattern : patterns) {
            String value = wildcards.get(pattern);
            List<String> patternComps = splitTopLevel(pattern);
            for (String key : concreteKeys) {
                if (explicit.contains(key)) continue;
                if (componentsMatch(patternComps, key)) {
                    concrete.put(key, value);
                }
            }
        }
        return concrete;
    }

    /**
     * Per PAR, renames the empty-named template binding ({@code binding[]}) to the non-empty binding
     * name found among the override keys, carrying over every template default that the override did
     * not already set. Mutates {@code concrete} in place. No-op for a PAR whose bindings are all
     * empty-named (no override named the binding).
     */
    private void reconcileBindingNames(Map<String, String> concrete) {
        // First pass: choose, per PAR token, the binding name to adopt.
        Map<String, String> parToName = new LinkedHashMap<>();
        for (String key : concrete.keySet()) {
            List<String> c = splitTopLevel(key);
            if (isBindingKey(c)) {
                String name = bracketInner(c.get(2));
                if (!name.isEmpty()) {
                    parToName.putIfAbsent(c.get(0), name);
                }
            }
        }
        if (parToName.isEmpty()) return;

        // Second pass: rename binding[] -> binding[<name>], filling only the keys the override omitted.
        Map<String, String> renamed = new LinkedHashMap<>();
        List<String> toRemove = new ArrayList<>();
        for (Map.Entry<String, String> e : concrete.entrySet()) {
            List<String> c = splitTopLevel(e.getKey());
            if (isBindingKey(c) && bracketInner(c.get(2)).isEmpty()) {
                String name = parToName.get(c.get(0));
                if (name != null) {
                    c.set(2, "binding[" + name + "]");
                    String nk = String.join("/", c);
                    if (!concrete.containsKey(nk)) {
                        renamed.put(nk, e.getValue());
                    }
                    toRemove.add(e.getKey());
                }
            }
        }
        concrete.keySet().removeAll(toRemove);
        concrete.putAll(renamed);
    }

    /** Binding name (possibly empty) carried in {@code flat} for {@code par} = {@code "bw[<par>]"}. */
    private static String resolveBindingNameForPar(Map<String, String> flat, String par) {
        if (flat == null) return "";
        String best = "";
        for (String key : flat.keySet()) {
            List<String> c = splitTopLevel(key);
            if (isBindingKey(c) && par.equals(c.get(0))) {
                String name = bracketInner(c.get(2));
                if (!name.isEmpty() && (best.isEmpty() || name.compareTo(best) < 0)) {
                    best = name;
                }
            }
        }
        return best;
    }

    /**
     * True when {@code c} is a {@code bw[..]/bindings/binding[..]/...} or
     * {@code adapter[..]/bindings/binding[..]/...} key (component form).
     */
    private static boolean isBindingKey(List<String> c) {
        return c.size() >= 4
                && (c.get(0).startsWith("bw[") || c.get(0).startsWith("adapter["))
                && c.get(0).endsWith("]")
                && "bindings".equals(c.get(1))
                && c.get(2).startsWith("binding[") && c.get(2).endsWith("]");
    }

    /** Substring between the first {@code [} and the last {@code ]}, or {@code ""} if absent. */
    private static String bracketInner(String token) {
        int lo = token.indexOf('[');
        int hi = token.lastIndexOf(']');
        return (lo >= 0 && hi > lo) ? token.substring(lo + 1, hi) : "";
    }

    /**
     * A key is a wildcard pattern when one of its <em>structural</em> components is a glob
     * (see {@link #isGlobComponent(String)}). A {@code *} inside a {@code variable[...]} name is
     * <em>not</em> a wildcard: real BW engine properties legitimately contain one (e.g.
     * {@code variable[Trace.Task.*]}), so such keys stay concrete and are never expanded/dropped.
     */
    private static boolean isWildcardKey(String key) {
        for (String comp : splitTopLevel(key)) {
            if (isGlobComponent(comp)) return true;
        }
        return false;
    }

    /**
     * True when a single key component is a glob: it contains a {@code *} and is not a
     * {@code variable[...]} leaf (whose {@code *} belongs to the property name, not the pattern).
     * The plural {@code variables[...]} block name carries no {@code *} in practice, so a
     * hypothetical {@code variables[*]} still counts as a glob.
     */
    private static boolean isGlobComponent(String comp) {
        return comp.indexOf('*') >= 0 && !comp.startsWith("variable[");
    }

    private static int wildcardCount(String key) {
        int n = 0;
        for (String comp : splitTopLevel(key)) {
            if (isGlobComponent(comp)) {
                for (int i = 0; i < comp.length(); i++) {
                    if (comp.charAt(i) == '*') n++;
                }
            }
        }
        return n;
    }

    /**
     * Splits a flat key on {@code /} at bracket depth 0 only, so slashes <em>inside</em> a bracketed
     * token (process paths like {@code bwprocess[A/B/C.process]}, variable names) stay in one
     * component.
     */
    private static List<String> splitTopLevel(String key) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch == '[') {
                depth++;
            } else if (ch == ']') {
                if (depth > 0) depth--;
            }
            if (ch == '/' && depth == 0) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    /** True when a wildcard pattern (already split into components) matches a concrete key. */
    private static boolean componentsMatch(List<String> patternComps, String key) {
        List<String> keyComps = splitTopLevel(key);
        if (patternComps.size() != keyComps.size()) return false;
        for (int i = 0; i < patternComps.size(); i++) {
            String p = patternComps.get(i);
            String k = keyComps.get(i);
            if (isGlobComponent(p)) {
                if (!globComponentMatches(p, k)) return false;
            } else if (!p.equals(k)) {
                return false;
            }
        }
        return true;
    }

    /** Glob match of a single component, where {@code *} matches any run of characters. */
    private static boolean globComponentMatches(String pattern, String value) {
        StringBuilder rx = new StringBuilder();
        int last = 0;
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) == '*') {
                rx.append(Pattern.quote(pattern.substring(last, i)));
                rx.append(".*");
                last = i + 1;
            }
        }
        rx.append(Pattern.quote(pattern.substring(last)));
        return value.matches(rx.toString());
    }

    // -----------------------------------------------------------------------
    //  values.yaml — Helm / BW5 Platform
    // -----------------------------------------------------------------------

    /**
     * Generates a Helm values override file for the {@code dp-bw5ce-app} chart.
     *
     * <p>Only the {@code appProps} and {@code appSecrets} sections are emitted —
     * this file is intended to be passed as {@code -f values.yaml} on top of the
     * chart's own defaults. Non-password variables go into {@code appProps};
     * password-type variables go into {@code appSecrets}. Within each section
     * variables are grouped by their source {@code .substvar} file name and
     * sorted alphabetically.</p>
     *
     * @param outputFile  target file (e.g. {@code target/values.yaml})
     * @param appName     application name
     * @param appVersion  application version
     * @param globalVars  global variables parsed from {@code .substvar} files
     */
    public void generateValuesYaml(
            File outputFile,
            String appName,
            String appVersion,
            List<SubstVarParser.GlobalVariable> globalVars) throws IOException {

        String date = timestamp();

        // Separate into appProps (non-password) and appSecrets (password)
        // and group each by substvar file name, sorted alphabetically within each group.
        Map<String, List<SubstVarParser.GlobalVariable>> props   = groupByFile(globalVars, false);
        Map<String, List<SubstVarParser.GlobalVariable>> secrets = groupByFile(globalVars, true);

        StringBuilder sb = new StringBuilder();
        sb.append("# BW5 Platform Deployment Values — dp-bw5ce-app override\n");
        sb.append("# Application : ").append(appName).append("\n");
        sb.append("# Version     : ").append(appVersion).append("\n");
        sb.append("# Generated   : ").append(date).append("\n");
        sb.append("# Tool        : bw5-maven-plugin\n");
        sb.append("#\n");
        sb.append("# Pass this file to the dp-bw5ce-app Helm chart:\n");
        sb.append("#   helm install ").append(appName.toLowerCase(Locale.ROOT)).append(" dp/dp-bw5ce-app -f ").append(appName).append("-values.yaml\n");
        sb.append("#\n");
        sb.append("# Variables are listed alphabetically within each substvar profile.\n");
        sb.append("# appProps  : non-password global variables\n");
        sb.append("# appSecrets: password global variables (set values before deployment)\n");
        sb.append("\n");

        appendYamlSection(sb, "appProps", props);
        sb.append("\n");
        appendYamlSection(sb, "appSecrets", secrets);

        write(outputFile, sb.toString());
    }

    /**
     * What the {@code -values-standalone.yaml} takes besides the global variables. Every field
     * may be left unset.
     */
    public static final class StandaloneSettings {
        /**
         * Whether the EAR ships an adapter archive ({@code appConfig.adapterApp}); {@code null}
         * when not known, which leaves it to the chart default.
         */
        public Boolean adapterApp;
        /** Application image repository ({@code image.repository}); unset for the placeholder. */
        public String imageRepository;
        /** Application image tag ({@code image.tag}); unset for the application version. */
        public String imageTag;
        /**
         * {@code deployment} or {@code statefulset} (see {@link #normalizeWorkload}); unset
         * leaves {@code workload} to the chart default.
         */
        public String workload;
        /** Processes keeping state on the pod's disk, from {@link PodStateHints#find}. */
        public List<PodStateHints.Hint> stateHints = new ArrayList<>();
    }

    /** Workload kinds of the {@code bw5-app} chart. */
    public static final List<String> WORKLOADS =
        Collections.unmodifiableList(Arrays.asList("deployment", "statefulset"));

    /**
     * The workload as the chart spells it ({@code deployment} / {@code statefulset}, any case
     * accepted), or {@code null} when unset.
     *
     * @throws IllegalArgumentException for any other value
     */
    public static String normalizeWorkload(String workload) {
        String w = workload == null ? "" : workload.trim().toLowerCase(Locale.ROOT);
        if (w.isEmpty()) return null;
        if (!WORKLOADS.contains(w)) {
            throw new IllegalArgumentException("Unknown workload '" + workload.trim()
                + "': the bw5-app chart takes " + String.join(" or ", WORKLOADS));
        }
        return w;
    }

    /**
     * Generates a values file for the {@code bw5-app} Helm chart of BW5 Containers, the
     * standalone (non-Platform) deployment.
     *
     * <p>That chart takes {@code appProps} and {@code appSecrets} as flat maps of scalars, each
     * key becoming an environment variable through a ConfigMap or Secret, and its schema rejects
     * any top-level key it does not define. So unlike {@link #generateValuesYaml} the variables
     * are not nested under their {@code .substvar} file (the file only shows as a comment),
     * and only {@code image}, {@code workload}/{@code statefulset} (when set), {@code appConfig},
     * {@code appProps} and {@code appSecrets} are written; everything else stays with the chart
     * defaults or the deployer's own values file.</p>
     *
     * <p>The image is always written, so the file installs as it is and shows what to change:
     * without a repository a placeholder ({@value #PLACEHOLDER_REGISTRY}{@code <appName>}) is
     * written and flagged for change; without a tag, the application version.</p>
     *
     * <p>With {@code workload} {@code statefulset} the {@code statefulset} block is written with
     * the chart defaults and an empty {@code volumeClaimTemplates} flagged for change. State
     * hints are written as comments next to it, whatever the workload.</p>
     *
     * <p>{@code Deployment} and {@code Domain} are left out: the container sets them itself
     * ({@code tibco.deployment} from {@code appConfig.appName}, {@code tibco.domain}
     * {@code BW5Container}), just as AppManage never exports them.</p>
     *
     * <p>Keys use the same encoding as {@link #generateValuesYaml}. A key that is still not a
     * valid ConfigMap key after encoding (a space, for instance) would make the release fail to
     * install, so it is written commented out and returned, for the caller to report.</p>
     *
     * @param outputFile  target file (e.g. {@code target/<finalName>-values-standalone.yaml})
     * @param appName     application name ({@code appConfig.appName})
     * @param appVersion  application version ({@code appConfig.appVersion})
     * @param settings    image, workload, adapter flag and state hints
     * @param globalVars  global variables parsed from {@code .substvar} files
     * @return the names of the variables left commented out, in file order
     * @throws IllegalArgumentException when {@code settings.workload} is not a chart workload
     */
    public List<String> generateStandaloneValuesYaml(
            File outputFile,
            String appName,
            String appVersion,
            StandaloneSettings settings,
            List<SubstVarParser.GlobalVariable> globalVars) throws IOException {

        String givenRepository = settings.imageRepository == null ? "" : settings.imageRepository.trim();
        String givenTag = settings.imageTag == null ? "" : settings.imageTag.trim();
        boolean placeholder = givenRepository.isEmpty();
        String repository = placeholder
                ? PLACEHOLDER_REGISTRY + appName.toLowerCase(Locale.ROOT) : givenRepository;
        String tag = givenTag.isEmpty() ? appVersion : givenTag;
        String workload = normalizeWorkload(settings.workload);

        List<SubstVarParser.GlobalVariable> appVars = new ArrayList<>();
        for (SubstVarParser.GlobalVariable v : globalVars) {
            if (!RUNTIME_ASSIGNED_GLOBALS.contains(v.name)) appVars.add(v);
        }
        Map<String, List<SubstVarParser.GlobalVariable>> props   = groupByFile(appVars, false);
        Map<String, List<SubstVarParser.GlobalVariable>> secrets = groupByFile(appVars, true);
        String file = outputFile.getName();

        StringBuilder sb = new StringBuilder();
        sb.append("# BW5 Containers Deployment Values — bw5-app chart (standalone)\n");
        sb.append("# Application : ").append(appName).append("\n");
        sb.append("# Version     : ").append(appVersion).append("\n");
        sb.append("# Generated   : ").append(timestamp()).append("\n");
        sb.append("# Tool        : bw5-maven-plugin\n");
        sb.append("#\n");
        sb.append("# Pass this file to the bw5-app Helm chart of BW5 Containers:\n");
        sb.append("#   helm install ").append(appName.toLowerCase(Locale.ROOT))
          .append(" <bw5-containers>/charts/bw5-app -f ").append(file).append("\n");
        sb.append("#\n");
        sb.append("# appProps  : non-password global variables (ConfigMap, as env vars)\n");
        sb.append("# appSecrets: password global variables (Secret; set values before deployment)\n");
        sb.append("\n");

        sb.append("# Application image, built FROM the bw5-base image of BW5 Containers.\n");
        sb.append("# Set at build time with -Dbw5.image.repository / -Dbw5.image.tag, or at\n");
        sb.append("# install time with --set image.repository=... --set image.tag=...\n");
        sb.append("image:\n");
        if (placeholder) {
            sb.append("  # CHANGE ME: placeholder, replace with the registry/repository of your image\n");
        }
        sb.append("  repository: \"").append(yamlEscape(repository)).append("\"\n");
        sb.append("  tag: \"").append(yamlEscape(tag)).append("\"\n");
        sb.append("\n");

        appendWorkload(sb, workload, settings.stateHints);

        sb.append("appConfig:\n");
        sb.append("  appName: \"").append(yamlEscape(appName)).append("\"\n");
        sb.append("  appVersion: \"").append(yamlEscape(appVersion)).append("\"\n");
        if (settings.adapterApp != null) {
            sb.append("  # true when the EAR ships an adapter archive (.aar)\n");
            sb.append("  adapterApp: ").append(settings.adapterApp).append("\n");
        } else {
            sb.append("  # set to true when the EAR ships an adapter archive (.aar)\n");
            sb.append("  # adapterApp: false\n");
        }
        sb.append("\n");

        List<String> skipped = new ArrayList<>();
        appendFlatYamlSection(sb, "appProps", props, skipped);
        sb.append("\n");
        appendFlatYamlSection(sb, "appSecrets", secrets, skipped);

        write(outputFile, sb.toString());
        return skipped;
    }

    /**
     * The state hints as comments, then {@code workload} when set, and for a StatefulSet its
     * block with the chart defaults.
     */
    private static void appendWorkload(StringBuilder sb, String workload,
            List<PodStateHints.Hint> hints) {
        boolean stateful = "statefulset".equals(workload);
        if (hints != null && !hints.isEmpty()) {
            sb.append("# These processes keep state on the pod's disk (found at build time; the\n");
            sb.append("# deployment settings may already keep it elsewhere):\n");
            for (PodStateHints.Hint h : hints) {
                sb.append("#   ").append(h.kind).append(":\n");
                for (String process : h.processes) {
                    sb.append("#     ").append(process).append("\n");
                }
            }
            if (stateful) {
                sb.append("# Mount a volumeClaimTemplate (bwapp.volumeMounts) where that state is written.\n");
            } else {
                sb.append("# With a Deployment it is lost when a pod is replaced: consider\n");
                sb.append("# -Dbw5.workload=statefulset, with a volumeClaimTemplate mounted where it\n");
                sb.append("# is written, or a shared volume / database repository.\n");
            }
            sb.append("\n");
        }
        if (workload == null) return;

        sb.append("# Kind of workload that runs the app (set with -Dbw5.workload).\n");
        sb.append("workload: ").append(workload).append("\n");
        sb.append("\n");
        if (!stateful) return;

        sb.append("# StatefulSet settings, chart defaults. podManagementPolicy and\n");
        sb.append("# volumeClaimTemplates cannot be changed once the StatefulSet exists.\n");
        sb.append("statefulset:\n");
        sb.append("  podManagementPolicy: Parallel\n");
        sb.append("  updateStrategy:\n");
        sb.append("    type: RollingUpdate\n");
        sb.append("  # empty: the chart creates the headless Service <fullname>-headless\n");
        sb.append("  serviceName: \"\"\n");
        sb.append("  minReadySeconds: 0\n");
        sb.append("  # Kubernetes keeps the claims (Retain) unless set, e.g. whenScaled: Delete\n");
        sb.append("  persistentVolumeClaimRetentionPolicy: {}\n");
        sb.append("  # CHANGE ME: one PersistentVolumeClaim per pod and template, named\n");
        sb.append("  # <name>-<pod>; mount it with bwapp.volumeMounts by name. For example:\n");
        sb.append("  #  - name: \"data\"\n");
        sb.append("  #    accessModes:\n");
        sb.append("  #    - ReadWriteOnce\n");
        sb.append("  #    size: \"1Gi\"\n");
        sb.append("  #    storageClass: \"standard\"   # omitted: the cluster's default StorageClass\n");
        sb.append("  volumeClaimTemplates: []\n");
        sb.append("\n");
    }

    /** Registry/path of the placeholder image repository; the application name is appended. */
    public static final String PLACEHOLDER_REGISTRY = "registry.example.com/apps/";

    /** Valid ConfigMap / Secret data key, as Kubernetes checks it. */
    private static final Pattern CONFIG_MAP_KEY = Pattern.compile("[-._a-zA-Z0-9]+");

    private void appendFlatYamlSection(StringBuilder sb, String sectionName,
            Map<String, List<SubstVarParser.GlobalVariable>> grouped, List<String> skipped) {

        sb.append(sectionName).append(":");
        if (grouped.isEmpty()) {
            sb.append(" {}\n");
            return;
        }
        StringBuilder body = new StringBuilder();
        boolean anyKey = false;
        for (Map.Entry<String, List<SubstVarParser.GlobalVariable>> entry : grouped.entrySet()) {
            body.append("  # ").append(entry.getKey()).append("\n");
            for (SubstVarParser.GlobalVariable var : entry.getValue()) {
                if (var.description != null && !var.description.isEmpty()) {
                    body.append("  # ").append(var.description.replace("\r", " ").replace("\n", " "))
                        .append("\n");
                }
                String key = bwAppPropsKey(var.name);
                String line = yamlQuoteKey(key) + ": \""
                        + yamlEscape(var.value != null ? var.value : "") + "\"";
                if (CONFIG_MAP_KEY.matcher(key).matches()) {
                    body.append("  ").append(line).append("\n");
                    anyKey = true;
                } else {
                    body.append("  # not a valid ConfigMap key, set it another way:\n");
                    body.append("  # ").append(line).append("\n");
                    skipped.add(var.name);
                }
            }
        }
        // Every variable commented out: an empty mapping, so the chart still gets a map.
        sb.append(anyKey ? "\n" : " {}\n").append(body);
    }

    /**
     * Groups variables by their substvar file name, keeping only password or
     * non-password variables depending on the {@code passwordOnly} flag.
     * Files and variables within each file are sorted alphabetically.
     */
    private Map<String, List<SubstVarParser.GlobalVariable>> groupByFile(
            List<SubstVarParser.GlobalVariable> globalVars, boolean passwordOnly) {

        // Preserve insertion order (files sorted alphabetically)
        Map<String, List<SubstVarParser.GlobalVariable>> grouped = new LinkedHashMap<>();

        List<SubstVarParser.GlobalVariable> filtered = new ArrayList<>();
        for (SubstVarParser.GlobalVariable v : globalVars) {
            if (v.isPassword() == passwordOnly) {
                filtered.add(v);
            }
        }
        // Sort by file name first, then by variable name
        filtered.sort(Comparator
            .comparing((SubstVarParser.GlobalVariable v) -> v.substVarFile != null ? v.substVarFile : "")
            .thenComparing(v -> v.name != null ? v.name : ""));

        for (SubstVarParser.GlobalVariable v : filtered) {
            String file = v.substVarFile != null ? v.substVarFile : "default.substvar";
            grouped.computeIfAbsent(file, k -> new ArrayList<>()).add(v);
        }
        return grouped;
    }

    private void appendYamlSection(StringBuilder sb, String sectionName,
            Map<String, List<SubstVarParser.GlobalVariable>> grouped) {

        sb.append(sectionName).append(":");
        if (grouped.isEmpty()) {
            sb.append(" {}\n");
            return;
        }
        sb.append("\n");
        for (Map.Entry<String, List<SubstVarParser.GlobalVariable>> entry : grouped.entrySet()) {
            sb.append("  ").append(yamlQuoteKey(entry.getKey())).append(":\n");
            for (SubstVarParser.GlobalVariable var : entry.getValue()) {
                if (var.description != null && !var.description.isEmpty()) {
                    sb.append("    # ").append(var.description).append("\n");
                }
                sb.append("    ").append(yamlQuoteKey(bwAppPropsKey(var.name)))
                  .append(": \"").append(yamlEscape(var.value != null ? var.value : "")).append("\"\n");
            }
        }
    }

    // -----------------------------------------------------------------------
    //  Shared helpers
    // -----------------------------------------------------------------------

    /** Runtime variables read from an EAR, as plain string variables carrying their value. */
    private static List<SubstVarParser.GlobalVariable> asVariables(List<String[]> pairs) {
        List<SubstVarParser.GlobalVariable> vars = new ArrayList<>();
        for (String[] kv : pairs) {
            SubstVarParser.GlobalVariable v = new SubstVarParser.GlobalVariable();
            v.name = kv[0];
            v.value = kv[1];
            v.defaultValue = kv[1];
            v.type = "String";
            vars.add(v);
        }
        return vars;
    }

    /**
     * Indexes of {@code names} in {@code moduleOrder} order; names it does not list follow, in
     * their own order.
     */
    static List<Integer> moduleOrderIndexes(List<String> names, List<String> moduleOrder) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) idx.add(i);
        if (moduleOrder == null || moduleOrder.isEmpty()) return idx;
        idx.sort(Comparator.comparingInt(i -> {
            int pos = moduleOrder.indexOf(names.get(i));
            return pos < 0 ? Integer.MAX_VALUE : pos;
        }));
        return idx;
    }

    /**
     * The deployment-settable global variables, i.e. the ones AppManage lists in the top-level
     * {@code Global Variables} block of an {@code -exportConfig} document.
     *
     * <p>A GV with {@code <deploymentSettable>false</deploymentSettable>} is a design-time constant
     * (log codes, cache tuning, content types…): the administrator cannot change it at deployment
     * time, so AppManage leaves it out of the deployment config even though it lives in the EAR.
     * The flag is independent of {@code serviceSettable} — {@code DefaultDiskStorePath} is
     * deployment-fixed yet service-settable, so it is absent here but present in the per-service
     * {@code Runtime Variables} block (see {@link #serviceSettable(List)}).</p>
     *
     * <p>The predefined {@code Deployment} and {@code Domain} variables are excluded as well: BW
     * fills them in at deployment time from the deployment/domain names, and AppManage never
     * exports them, even though Designer marks them deployment-settable.</p>
     */
    private List<SubstVarParser.GlobalVariable> deploymentSettable(
            List<SubstVarParser.GlobalVariable> vars) {
        List<SubstVarParser.GlobalVariable> result = new ArrayList<>();
        if (vars != null) {
            for (SubstVarParser.GlobalVariable v : vars) {
                if (v.requiresConfiguration && !RUNTIME_ASSIGNED_GLOBALS.contains(v.name)) {
                    result.add(v);
                }
            }
        }
        result.sort(Comparator.comparing(v -> v.name != null ? v.name : ""));
        return result;
    }

    /** Returns a copy of the list sorted alphabetically by variable name. */
    private List<SubstVarParser.GlobalVariable> sorted(List<SubstVarParser.GlobalVariable> vars) {
        List<SubstVarParser.GlobalVariable> copy = new ArrayList<>(vars);
        copy.sort(Comparator.comparing(v -> v.name != null ? v.name : ""));
        return copy;
    }

    private String timestamp() {
        return new SimpleDateFormat(DATE_FORMAT, Locale.ROOT).format(new Date());
    }

    /** The service-settable global variables (those AppManage lists as Runtime Variables). */
    private List<SubstVarParser.GlobalVariable> serviceSettable(
            List<SubstVarParser.GlobalVariable> vars) {
        List<SubstVarParser.GlobalVariable> result = serviceSettableInDeclarationOrder(vars);
        result.sort(Comparator.comparing(v -> v.name != null ? v.name : ""));
        return result;
    }

    /**
     * Service-settable variables in declaration order — the order of the {@code Runtime Variables}
     * block of the AAR's {@code TIBCO.xml}, which AppManage keeps for adapter services (unlike BW
     * services, whose runtime variables it sorts).
     */
    private static List<SubstVarParser.GlobalVariable> serviceSettableInDeclarationOrder(
            List<SubstVarParser.GlobalVariable> vars) {
        List<SubstVarParser.GlobalVariable> result = new ArrayList<>();
        if (vars != null) {
            for (SubstVarParser.GlobalVariable v : vars) {
                if (v.serviceSettable) result.add(v);
            }
        }
        return result;
    }

    /**
     * Runtime-variable name/value pairs for the per-service blocks. Values are the design-time
     * defaults ({@link #normalizedDefault}), not the deployment override: AppManage renders the
     * override only in the top-level Global Variables block, leaving the per-service Runtime
     * Variables at the EAR default (overridable solely through the service-property channel).
     */
    private List<String[]> runtimeVarPairs(List<SubstVarParser.GlobalVariable> serviceVars) {
        List<String[]> pairs = new ArrayList<>();
        for (SubstVarParser.GlobalVariable v : serviceVars) {
            pairs.add(new String[]{v.name, normalizedDefault(v)});
        }
        return pairs;
    }

    /**
     * The type-specific Global-Variable element tag used by AppManage:
     * {@code NameValuePairInteger} / {@code NameValuePairBoolean} / {@code NameValuePairPassword},
     * or plain {@code NameValuePair} for strings/unknown types.
     */
    private static String globalVarTag(String type) {
        if (type == null) return "NameValuePair";
        switch (type.toLowerCase(Locale.ROOT)) {
            case "password": return "NameValuePairPassword";
            case "boolean":  return "NameValuePairBoolean";
            case "integer":  return "NameValuePairInteger";
            default:         return "NameValuePair";
        }
    }

    /** Value with boolean {@code 1}/{@code true} normalised to {@code true}/{@code false}. */
    private static String normalizedValue(SubstVarParser.GlobalVariable var) {
        return normalize(var.type, var.value);
    }

    /**
     * The variable's design-time default, normalised. Used for the per-service {@code Runtime
     * Variables} blocks, which — like AppManage — show the EAR default and ignore the deployment
     * (gv.properties) override that only the top-level {@code Global Variables} block carries.
     * Falls back to the current value when no default was captured (programmatically-built GVs).
     */
    private static String normalizedDefault(SubstVarParser.GlobalVariable var) {
        return normalize(var.type, var.defaultValue != null ? var.defaultValue : var.value);
    }

    private static String normalize(String type, String value) {
        String v = value != null ? value : "";
        if ("boolean".equalsIgnoreCase(type)) {
            return ("1".equals(v) || "true".equalsIgnoreCase(v)) ? "true" : "false";
        }
        return v;
    }

    // XML escaping
    private static String xmlEscape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    // XML attribute value escaping (same as xmlEscape but used for attributes)
    private static String xmlAttr(String s) {
        return xmlEscape(s);
    }

    /**
     * Escapes a key or value for use in a Java .properties file.
     * Encodes characters that have special meaning in the format.
     */
    private static String propertiesEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                case '=':  sb.append("\\=");  break;
                case ':':  sb.append("\\:");  break;
                case '#':  sb.append("\\#");  break;
                case '!':  sb.append("\\!");  break;
                default:   sb.append(c);      break;
            }
        }
        return sb.toString();
    }

    /**
     * Escapes a {@code .properties} <em>key</em>. Same as {@link #propertiesEscape} plus spaces
     * (which delimit key from value and so must be escaped inside a key), matching the
     * {@code variables[Adapter\ SDK\ Properties]} form AppManage writes.
     */
    private static String propertiesEscapeKey(String s) {
        return propertiesEscape(s).replace(" ", "\\ ");
    }

    /**
     * Encodes special characters in a BW5 global variable name using the
     * BW Platform {@code appProps} convention, so the key is safe as a YAML
     * map key consumed by the {@code dp-bw5ce-app} Helm chart.
     *
     * <table>
     *   <tr><th>Character</th><th>Encoded as</th></tr>
     *   <tr><td>{@code :}</td><td>{@code __CoLoN__}</td></tr>
     *   <tr><td>{@code /}</td><td>{@code __SlAsH__}</td></tr>
     *   <tr><td>{@code -}</td><td>{@code __DaSh__}</td></tr>
     *   <tr><td>{@code (}</td><td>{@code __LPaReN__}</td></tr>
     *   <tr><td>{@code )}</td><td>{@code __RPaReN__}</td></tr>
     * </table>
     */
    private static String bwAppPropsKey(String name) {
        if (name == null) return "";
        return name
            .replace(":", "__CoLoN__")
            .replace("/", "__SlAsH__")
            .replace("-", "__DaSh__")
            .replace("(", "__LPaReN__")
            .replace(")", "__RPaReN__");
    }

    /**
     * Returns the key as a plain YAML identifier if it contains only safe
     * characters, or wraps it in double quotes otherwise.
     * BW5 variable names like {@code Connections/JMS/Host} are quoted.
     */
    private static String yamlQuoteKey(String name) {
        if (name == null) return "\"\"";
        // Plain key: starts with letter/underscore, contains only [A-Za-z0-9_-.]
        if (name.matches("[A-Za-z_][A-Za-z0-9_.\\-]*")) {
            return name;
        }
        return "\"" + yamlEscape(name) + "\"";
    }

    /** Escapes double-quoted YAML string content. */
    private static String yamlEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    private static void write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }
        try (Writer w = new OutputStreamWriter(Files.newOutputStream(file.toPath()), StandardCharsets.UTF_8)) {
            w.write(content);
        }
    }

    /**
     * Builds the fixed {@code <monitor>} block (12-space base indent) emitted inside each
     * {@code <bw>} service — the AppManage default: a single empty rulebase, the four failure
     * events (ANY/FIRST/SECOND/Subsequent), a log event and a suspend-process event, every
     * action present but disabled.
     */
    private static String buildMonitorBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("            <monitor>\n");
        sb.append("                <rulebases>\n");
        sb.append("                    <rulebase>\n");
        sb.append("                        <uri></uri>\n");
        sb.append("                        <data></data>\n");
        sb.append("                    </rulebase>\n");
        sb.append("                </rulebases>\n");
        sb.append("                <events>\n");
        for (String failure : new String[]{"ANY", "FIRST", "SECOND", "Subsequent"}) {
            sb.append("                    <failureEvent>\n");
            sb.append("                        <restart>false</restart>\n");
            sb.append("                        <description></description>\n");
            appendMonitorActions(sb);
            sb.append("                        <failure>").append(failure).append("</failure>\n");
            sb.append("                    </failureEvent>\n");
        }
        sb.append("                    <logEvent>\n");
        sb.append("                        <restart>false</restart>\n");
        sb.append("                        <description></description>\n");
        appendMonitorActions(sb);
        sb.append("                        <match></match>\n");
        sb.append("                    </logEvent>\n");
        sb.append("                    <suspendProcessEvent>\n");
        sb.append("                        <restart>false</restart>\n");
        sb.append("                        <description></description>\n");
        appendMonitorActions(sb);
        sb.append("                    </suspendProcessEvent>\n");
        sb.append("                </events>\n");
        sb.append("            </monitor>\n");
        return sb.toString();
    }

    /** Appends the shared {@code <actions>} block (alert/email/custom, all disabled). */
    private static void appendMonitorActions(StringBuilder sb) {
        sb.append("                        <actions>\n");
        sb.append("                            <alertAction>\n");
        sb.append("                                <performPolicy>Once</performPolicy>\n");
        sb.append("                                <enabled>false</enabled>\n");
        sb.append("                                <level>High</level>\n");
        sb.append("                                <message></message>\n");
        sb.append("                            </alertAction>\n");
        sb.append("                            <emailAction>\n");
        sb.append("                                <performPolicy>Once</performPolicy>\n");
        sb.append("                                <enabled>false</enabled>\n");
        sb.append("                                <message></message>\n");
        sb.append("                                <to></to>\n");
        sb.append("                                <cc></cc>\n");
        sb.append("                                <subject></subject>\n");
        sb.append("                                <sMTPServer></sMTPServer>\n");
        sb.append("                            </emailAction>\n");
        sb.append("                            <customAction>\n");
        sb.append("                                <performPolicy>Once</performPolicy>\n");
        sb.append("                                <enabled>false</enabled>\n");
        sb.append("                                <command></command>\n");
        sb.append("                                <arguments></arguments>\n");
        sb.append("                            </customAction>\n");
        sb.append("                        </actions>\n");
    }
}
