package com.tibco.bw.maven.plugin.packaging;

import com.tibco.bw.maven.plugin.descriptor.DeploymentConfigGenerator;
import com.tibco.bw.maven.plugin.descriptor.PodStateHints;
import com.tibco.bw.maven.plugin.descriptor.ProcessParser;
import com.tibco.bw.maven.plugin.descriptor.PropertyMerger;
import com.tibco.bw.maven.plugin.descriptor.SubstVarParser;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Parameters and generation of the deployment files shared by the goals that have the whole
 * application at hand: {@code bw5:bwear}, which assembles the EAR, and {@code bw5:ear-config},
 * which reads an EAR built elsewhere. Both take the same {@code bw5.*} properties.
 */
public abstract class AbstractDeployConfigMojo extends AbstractBw5Mojo {

    /**
     * Generate an AppManage-compatible XML deployment configuration file
     * ({@code <finalName>-deploy.xml}) alongside the EAR.
     * Set to {@code false} to skip this file.
     */
    @Parameter(defaultValue = "true", property = "bw5.generateDeployXml")
    protected boolean generateDeployXml;

    /**
     * Generate a flat {@code .properties} deployment configuration file
     * ({@code <finalName>-deploy.properties}) alongside the EAR.
     * Set to {@code false} to skip this file.
     */
    @Parameter(defaultValue = "true", property = "bw5.generateProperties")
    protected boolean generateProperties;

    /**
     * Generate a Helm {@code values.yaml} deployment configuration file
     * alongside the EAR, for BW5 Platform (Kubernetes) deployments.
     * Set to {@code false} to skip this file.
     */
    @Parameter(defaultValue = "true", property = "bw5.generateValuesYaml")
    protected boolean generateValuesYaml;

    /**
     * Generate a values file for the {@code bw5-app} Helm chart of BW5 Containers
     * ({@code <finalName>-values-standalone.yaml}), for standalone Kubernetes deployments:
     * {@code appConfig} plus the global variables as flat {@code appProps} / {@code appSecrets}.
     * Set to {@code false} to skip this file.
     */
    @Parameter(defaultValue = "true", property = "bw5.generateStandaloneValuesYaml")
    protected boolean generateStandaloneValuesYaml;

    /**
     * Application image repository written to {@code image.repository} of the
     * {@code -values-standalone.yaml}, e.g. {@code registry.example.com/apps/my-app}. When not
     * set, a placeholder flagged for change is written.
     */
    @Parameter(property = "bw5.image.repository")
    protected String imageRepository;

    /**
     * Application image tag written to {@code image.tag} of the {@code -values-standalone.yaml}.
     * Defaults to the project version.
     */
    @Parameter(property = "bw5.image.tag")
    protected String imageTag;

    /**
     * Workload of the {@code bw5-app} chart written to the {@code -values-standalone.yaml}:
     * {@code deployment} or {@code statefulset}. With {@code statefulset} the file also gets the
     * chart's {@code statefulset} block, with an empty {@code volumeClaimTemplates} to fill in.
     * Unset leaves it to the chart default (a Deployment).
     */
    @Parameter(property = "bw5.workload")
    protected String workload;

    /**
     * Generate a flat {@code -services.properties} deployment configuration file alongside the EAR.
     * This is the {@code <services>} section (bindings, processes, runtime/engine properties) of the
     * {@code -deploy.xml} in AppManage {@code key=value} form. Set to {@code false} to skip it.
     */
    @Parameter(defaultValue = "true", property = "bw5.generateServicesProperties")
    protected boolean generateServicesProperties;

    /**
     * Path to a Java {@code .properties} file with <em>global</em> variable
     * overrides applied before generating deployment config files.
     * See {@code bw5:deploy-config} for the full two-level merge model.
     */
    @Parameter(property = "bw5.deployConfig.globalPropertiesFile")
    protected File globalPropertiesFile;

    /**
     * Path to a Java {@code .properties} file with <em>per-project</em>
     * variable overrides applied before generating deployment config files.
     * Takes precedence over {@code globalPropertiesFile}.
     */
    @Parameter(property = "bw5.deployConfig.projectPropertiesFile")
    protected File projectPropertiesFile;

    /**
     * Path to a Java {@code .properties} file with <em>per-project service</em> overrides
     * ({@code bw[<par>]/...} keys) merged into the generated {@code -services.properties}
     * before it is written. Also honours {@code bw5.service.*} Maven properties. Lets an
     * environment tune bindings/heap/thread settings without editing generated output.
     *
     * <p>Takes precedence over {@code globalServicePropertiesFile} unless
     * {@code projectPropertiesPrecedence=false}.</p>
     */
    @Parameter(property = "bw5.deployConfig.servicePropertiesFile")
    protected File servicePropertiesFile;

    /**
     * Path to a Java {@code .properties} file with <em>common/global service</em> overrides
     * ({@code bw[<par>]/...} keys) shared across projects, merged into the generated
     * {@code -services.properties} at a lower priority than {@code servicePropertiesFile}
     * (unless {@code projectPropertiesPrecedence=false}). Mirrors the two-level model already
     * available for global variables via {@code globalPropertiesFile}/{@code projectPropertiesFile}.
     */
    @Parameter(property = "bw5.deployConfig.globalServicePropertiesFile")
    protected File globalServicePropertiesFile;

    /**
     * Controls which override level wins when both a global/common file and a per-project file
     * define the same key, for both global variables and service properties.
     *
     * <p>{@code true} (default): the project-level file wins over the global/common file.
     * {@code false}: the global/common file wins. In both cases inline Maven properties
     * ({@code bw5.project.*}, {@code bw5.global.*}, {@code bw5.service.*}) keep their usual
     * precedence.</p>
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.projectPropertiesPrecedence")
    protected boolean projectPropertiesPrecedence;

    /**
     * Value for the application {@code <description>} element of the generated {@code -deploy.xml}
     * (empty by default). For compatibility with the fastconnect plugin the legacy
     * {@code -Ddeploy.description} property is also honoured when this is not set.
     */
    @Parameter(property = "bw5.deploy.description")
    protected String deployDescription;

    /**
     * Value for the application {@code <contact>} element of the generated {@code -deploy.xml}
     * (empty by default). For compatibility with the fastconnect plugin the legacy
     * {@code -Ddeploy.contact} property is also honoured when this is not set.
     */
    @Parameter(property = "bw5.deploy.contact")
    protected String deployContact;

    protected List<SubstVarParser.GlobalVariable> applyPropertyOverrides(
            List<SubstVarParser.GlobalVariable> vars) throws MojoExecutionException {
        try {
            PropertyMerger merger = new PropertyMerger();
            Map<String, String> mavenProps = getAllMavenProperties();
            List<SubstVarParser.GlobalVariable> merged =
                merger.merge(vars, globalPropertiesFile, projectPropertiesFile, mavenProps,
                        projectPropertiesPrecedence);
            long changed = 0;
            for (int i = 0; i < vars.size(); i++) {
                if (!Objects.equals(vars.get(i).value, merged.get(i).value)) changed++;
            }
            if (changed > 0) getLog().info("Property overrides applied: " + changed + " variable(s) changed");
            return merged;
        } catch (IOException e) {
            throw new MojoExecutionException(e.getMessage(), e);
        } catch (Exception e) {
            getLog().warn("Could not apply property overrides: " + e.getMessage() + " — using .substvar defaults");
            return vars;
        }
    }

    /**
     * Writes the deployment files ({@code -deploy.xml}, {@code -deploy.properties},
     * {@code -services.properties}, {@code -values.yaml}, {@code -values-standalone.yaml}) that
     * are switched on, to {@link #packageDirectory()}.
     *
     * @param globalVars        global variables, overrides already applied
     * @param serviceModels     one per PAR
     * @param adapterModels     one per AAR
     * @param packagedProcesses processes of the application, for the local-state hints
     * @param moduleOrder       PAR/AAR names in the order the services are listed in the
     *                          {@code -deploy.xml}; null for PARs then AARs
     */
    protected void generateDeploymentConfigs(String finalName, String appName, String appVersion,
            List<SubstVarParser.GlobalVariable> globalVars,
            List<DeploymentConfigGenerator.ServiceModel> serviceModels,
            List<DeploymentConfigGenerator.AdapterServiceModel> adapterModels,
            List<ProcessParser.ProcessMetadata> packagedProcesses,
            List<String> moduleOrder)
            throws MojoExecutionException {

        if (!generateDeployXml && !generateProperties
                && !generateValuesYaml && !generateStandaloneValuesYaml
                && !generateServicesProperties) {
            return;
        }

        File targetDir   = packageDirectory();
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new MojoExecutionException("Failed to create directory: " + targetDir.getAbsolutePath());
        }

        DeploymentConfigGenerator gen = new DeploymentConfigGenerator();

        // Build the service-property map once (with overrides merged) so both the <services> block
        // of the -deploy.xml and the -services.properties file reflect the same values.
        Map<String, String> serviceFlat = null;
        if (generateDeployXml || generateServicesProperties) {
            serviceFlat = applyServicePropertyOverrides(
                    gen.servicePropertyMap(globalVars, serviceModels, adapterModels));
        }

        try {
            if (generateDeployXml) {
                File out = deployXmlFile(targetDir, finalName);
                ensureParentDir(out);
                gen.generateDeployXml(out, appName, appVersion,
                        resolveWithFallback(deployDescription, "deploy.description"),
                        resolveWithFallback(deployContact, "deploy.contact"),
                        globalVars, serviceModels, adapterModels, serviceFlat, moduleOrder);
                getLog().info("Generated deploy XML : " + out.getPath());
            }
            if (generateProperties) {
                File out = new File(targetDir, finalName + "-deploy.properties");
                gen.generateProperties(out, appName, appVersion, globalVars);
                getLog().info("Generated properties : " + out.getName());
            }
            if (generateServicesProperties) {
                File out = new File(targetDir, finalName + "-services.properties");
                gen.generateServicesProperties(out, appName, appVersion, serviceFlat);
                getLog().info("Generated services   : " + out.getName());
            }
            if (generateValuesYaml) {
                File out = new File(targetDir, finalName + "-values.yaml");
                gen.generateValuesYaml(out, appName, appVersion, globalVars);
                getLog().info("Generated values.yaml: " + out.getName());
            }
            if (generateStandaloneValuesYaml) {
                File out = new File(targetDir, finalName + "-values-standalone.yaml");
                DeploymentConfigGenerator.StandaloneSettings settings =
                        new DeploymentConfigGenerator.StandaloneSettings();
                settings.adapterApp = adapterModels != null && !adapterModels.isEmpty();
                settings.imageRepository = imageRepository;
                settings.imageTag = imageTag;
                settings.workload = workload;
                settings.stateHints = PodStateHints.find(packagedProcesses);
                List<String> skipped = gen.generateStandaloneValuesYaml(out, appName, appVersion,
                        settings, globalVars);
                getLog().info("Generated standalone : " + out.getName());
                warnSkippedStandaloneKeys(skipped, out);
                warnPodState(settings.stateHints, workload, out);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to generate deployment config files: " + e.getMessage(), e);
        }
    }

    protected void validateWorkload() throws MojoExecutionException {
        try {
            DeploymentConfigGenerator.normalizeWorkload(workload);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException("bw5.workload: " + e.getMessage(), e);
        }
    }

    private void warnPodState(List<PodStateHints.Hint> hints, String workloadValue, File out) {
        warnPodState(getLog(), hints, workloadValue, out);
    }

    /**
     * Reports the local-state hints, as a warning unless the app already runs as a StatefulSet.
     * Shared with {@code bw5:deploy-config}.
     */
    static void warnPodState(org.apache.maven.plugin.logging.Log log,
            List<PodStateHints.Hint> hints, String workloadValue, File out) {
        if (hints.isEmpty()) return;
        boolean stateful = "statefulset".equals(DeploymentConfigGenerator.normalizeWorkload(workloadValue));
        for (PodStateHints.Hint h : hints) {
            String line = "Keeps state on the pod's disk - " + h;
            if (stateful) log.info(line); else log.warn(line);
        }
        if (!stateful) {
            log.warn("With a Deployment that state is lost when a pod is replaced: consider"
                    + " -Dbw5.workload=statefulset (see " + out.getName() + ")");
        }
    }

    private void warnSkippedStandaloneKeys(List<String> skipped, File out) {
        for (String name : skipped) {
            getLog().warn("Global variable '" + name + "' is not a valid ConfigMap key once"
                    + " encoded; left commented out in " + out.getName());
        }
    }

    /**
     * Applies {@code servicePropertiesFile} / {@code globalServicePropertiesFile} (and
     * {@code bw5.service.*} Maven properties) overrides on top of the generated service-property
     * map, then resolves the merged map into its AppManage-ready form — named-binding reconciliation
     * and wildcard expansion (see
     * {@link DeploymentConfigGenerator#resolveServiceBindings(Map, java.util.Set)}) — so both the
     * {@code -services.properties} artifact and the {@code <services>} block of the
     * {@code -deploy.xml} carry a single fully-populated {@code binding[<name>]} per PAR. Returns the
     * resolved map (unchanged defaults when no override source is configured).
     */
    protected Map<String, String> applyServicePropertyOverrides(Map<String, String> base)
            throws MojoExecutionException {
        try {
            PropertyMerger merger = new PropertyMerger();
            Map<String, String> mavenProps = getAllMavenProperties();
            Map<String, String> merged = merger.mergeServiceProperties(
                    base, globalServicePropertiesFile, servicePropertiesFile,
                    mavenProps, projectPropertiesPrecedence);
            java.util.Set<String> explicit = merger.collectServiceOverrideKeys(
                    globalServicePropertiesFile, servicePropertiesFile, mavenProps);
            return new DeploymentConfigGenerator().resolveServiceBindings(merged, explicit);
        } catch (IOException e) {
            throw new MojoExecutionException(e.getMessage(), e);
        } catch (Exception e) {
            getLog().warn("Could not apply service-property overrides: " + e.getMessage()
                    + " — using generated defaults");
            return base;
        }
    }
}
