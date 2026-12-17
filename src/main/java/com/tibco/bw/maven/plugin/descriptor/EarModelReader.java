package com.tibco.bw.maven.plugin.descriptor;

import org.jdom2.Document;
import org.jdom2.Element;
import org.jdom2.JDOMException;
import org.jdom2.Namespace;
import org.jdom2.input.SAXBuilder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Reads the deployment model of an application from a built EAR — by {@code buildear}, TIBCO
 * Designer or {@code bw5:bwear} — so its deployment files can be generated without the project
 * sources. It reads what AppManage reads when it exports a deployment configuration from an EAR:
 *
 * <ul>
 *   <li>the EAR's {@code TIBCO.xml}: the application name and the {@code Global Variables};</li>
 *   <li>each PAR's {@code TIBCO.xml}: the processes with a starter ({@code BwBPConfiguration})
 *       and its {@code Runtime Variables} (the service-settable variables);</li>
 *   <li>each AAR's {@code TIBCO.xml}: the adapter type ({@code StartAsOneOf}), its
 *       {@code Adapter SDK Properties} and {@code Runtime Variables};</li>
 *   <li>the {@code .process} files in the PARs, for the local-state hints.</li>
 * </ul>
 */
public class EarModelReader {

    private static final Namespace DD_NS = Namespace.getNamespace("http://www.tibco.com/xmlns/dd");
    private static final Namespace PD_NS =
            Namespace.getNamespace("http://www.tibco.com/xmlns/pdconfiguration");
    private static final String DESCRIPTOR = "TIBCO.xml";
    /** substvar file name used to group the EAR's variables in the values files. */
    private static final String SUBSTVAR_FILE = "defaultVars.substvar";

    /** What the EAR holds, in the generator's terms. */
    public static class EarModel {
        /** Application name from the EAR's {@code TIBCO.xml} (AppManage's application name). */
        public String appName;
        public final List<SubstVarParser.GlobalVariable> globalVars = new ArrayList<>();
        public final List<DeploymentConfigGenerator.ServiceModel> services = new ArrayList<>();
        public final List<DeploymentConfigGenerator.AdapterServiceModel> adapters = new ArrayList<>();
        public final List<ProcessParser.ProcessMetadata> processes = new ArrayList<>();
        /** PAR/AAR names in the order of the EAR's {@code Modules}, the order AppManage lists them in. */
        public final List<String> moduleOrder = new ArrayList<>();
        /** Problems that did not stop the read (an unreadable process, say). */
        public final List<String> warnings = new ArrayList<>();
    }

    /**
     * Reads {@code earFile}.
     *
     * @throws IOException when the file is not a readable EAR or has no {@code TIBCO.xml}
     */
    public EarModel read(File earFile) throws IOException {
        EarModel model = new EarModel();
        Set<String> serviceSettable = new LinkedHashSet<>();
        try (ZipFile ear = new ZipFile(earFile)) {
            ZipEntry descriptor = ear.getEntry(DESCRIPTOR);
            if (descriptor == null) {
                throw new IOException(earFile.getName() + " has no " + DESCRIPTOR
                        + ": not a BusinessWorks EAR");
            }
            Element root;
            try (InputStream in = ear.getInputStream(descriptor)) {
                root = parse(in, earFile.getName() + "!/" + DESCRIPTOR);
            }
            model.appName = childText(root, "name");
            Element modules = root.getChild("Modules", DD_NS);
            if (modules != null) {
                for (Element path : modules.getChildren("pathName", DD_NS)) {
                    model.moduleOrder.add(path.getTextTrim());
                }
            }
            Element gvs = nameValuePairs(root, "Global Variables");
            if (gvs != null) {
                for (Element pair : gvs.getChildren()) {
                    SubstVarParser.GlobalVariable gv = toGlobalVariable(pair);
                    if (gv != null) model.globalVars.add(gv);
                }
            }

            // Modules in the order the EAR stores them, which is the order AppManage lists them.
            for (ZipEntry entry : java.util.Collections.list(ear.entries())) {
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (entry.isDirectory() || name.contains("/")) continue;
                if (lower.endsWith(".par")) {
                    try (InputStream in = ear.getInputStream(entry)) {
                        readPar(name, in, model, serviceSettable);
                    }
                } else if (lower.endsWith(".aar")) {
                    try (InputStream in = ear.getInputStream(entry)) {
                        readAar(name, in, model, serviceSettable);
                    }
                }
            }
        }
        for (SubstVarParser.GlobalVariable gv : model.globalVars) {
            gv.serviceSettable = serviceSettable.contains(gv.name);
        }
        return model;
    }

    private void readPar(String parName, InputStream parStream, EarModel model,
            Set<String> serviceSettable) throws IOException {
        List<DeploymentConfigGenerator.ServiceModel.ProcessEntry> entries = new ArrayList<>();
        List<String[]> runtimeVars = new ArrayList<>();
        ProcessParser processParser = new ProcessParser();
        boolean hasDescriptor = false;
        ZipInputStream par = new ZipInputStream(parStream);
        for (ZipEntry e = par.getNextEntry(); e != null; e = par.getNextEntry()) {
            String name = e.getName();
            if (DESCRIPTOR.equals(name)) {
                hasDescriptor = true;
                Element root = parse(new ByteArrayInputStream(readAll(par)), parName + "!/" + DESCRIPTOR);
                runtimeVars = runtimeVariables(root, serviceSettable);
                Element configs = root.getChild("BwBPConfigurations", PD_NS);
                if (configs != null) {
                    for (Element c : configs.getChildren("BwBPConfiguration", PD_NS)) {
                        entries.add(new DeploymentConfigGenerator.ServiceModel.ProcessEntry(
                                c.getChildTextTrim("processDefinitionName", PD_NS),
                                c.getChildTextTrim("processDefinitionStarterName", PD_NS)));
                    }
                }
            } else if (name.endsWith(".process")) {
                try {
                    ProcessParser.ProcessMetadata meta =
                            processParser.parse(new ByteArrayInputStream(readAll(par)));
                    if (meta.name == null || meta.name.isEmpty()) meta.name = name;
                    model.processes.add(meta);
                } catch (Exception ex) {
                    model.warnings.add("Could not read " + parName + "!/" + name + ": " + ex.getMessage());
                }
            }
        }
        if (!hasDescriptor) {
            model.warnings.add(parName + " has no " + DESCRIPTOR + "; left out of the services");
            return;
        }
        DeploymentConfigGenerator.ServiceModel service =
                new DeploymentConfigGenerator.ServiceModel(parName, entries);
        service.runtimeVariables = runtimeVars;
        model.services.add(service);
    }

    private void readAar(String aarName, InputStream aarStream, EarModel model,
            Set<String> serviceSettable) throws IOException {
        Element root = null;
        ZipInputStream aar = new ZipInputStream(aarStream);
        for (ZipEntry e = aar.getNextEntry(); e != null && root == null; e = aar.getNextEntry()) {
            if (DESCRIPTOR.equals(e.getName())) {
                root = parse(new ByteArrayInputStream(readAll(aar)), aarName + "!/" + DESCRIPTOR);
            }
        }
        if (root == null) {
            model.warnings.add(aarName + " has no " + DESCRIPTOR + "; left out of the services");
            return;
        }
        List<String[]> runtimeVars = runtimeVariables(root, serviceSettable);
        String productType = "";
        Element startAs = root.getChild("StartAsOneOf", DD_NS);
        Element software = startAs != null ? startAs.getChild("ComponentSoftwareReference", DD_NS) : null;
        if (software != null) productType = childText(software, "componentSoftwareName");
        List<TibcoXmlGenerator.SdkProperty> sdk = new ArrayList<>();
        Element props = nameValuePairs(root, "Adapter SDK Properties");
        if (props != null) {
            for (Element pair : props.getChildren()) {
                if (!pair.getName().startsWith("NameValuePair")) continue;
                sdk.add(new TibcoXmlGenerator.SdkProperty(childText(pair, "name"),
                        childText(pair, "value"), "", childText(pair, "description"),
                        "NameValuePairPassword".equals(pair.getName())));
            }
        }
        DeploymentConfigGenerator.AdapterServiceModel adapter =
                new DeploymentConfigGenerator.AdapterServiceModel(aarName, productType, sdk);
        adapter.runtimeVariables = runtimeVars;
        model.adapters.add(adapter);
    }

    /**
     * The archive's {@code Runtime Variables} (name, value) in its order, which is the order
     * AppManage lists them in; their names are added to {@code serviceSettable}.
     */
    private static List<String[]> runtimeVariables(Element root, Set<String> serviceSettable) {
        List<String[]> result = new ArrayList<>();
        Element vars = nameValuePairs(root, "Runtime Variables");
        if (vars == null) return result;
        for (Element pair : vars.getChildren()) {
            if (!pair.getName().startsWith("NameValuePair")) continue;
            String name = childText(pair, "name");
            if (name.isEmpty()) continue;
            serviceSettable.add(name);
            result.add(new String[]{name, childText(pair, "value")});
        }
        return result;
    }

    /** A {@code NameValuePair*} of the {@code Global Variables} block, or null when it is not one. */
    static SubstVarParser.GlobalVariable toGlobalVariable(Element pair) {
        String tag = pair.getName();
        if (!tag.startsWith("NameValuePair") || "NameValuePairs".equals(tag)) return null;
        String name = childText(pair, "name");
        if (name.isEmpty()) return null;
        SubstVarParser.GlobalVariable gv = new SubstVarParser.GlobalVariable();
        gv.name = name;
        gv.value = childText(pair, "value");
        gv.defaultValue = gv.value;
        gv.description = childText(pair, "description");
        gv.type = typeOf(tag);
        gv.requiresConfiguration = "true".equalsIgnoreCase(childText(pair, "requiresConfiguration"));
        gv.substVarFile = SUBSTVAR_FILE;
        return gv;
    }

    private static String typeOf(String tag) {
        switch (tag) {
            case "NameValuePairPassword": return "Password";
            case "NameValuePairBoolean":  return "Boolean";
            case "NameValuePairInteger":  return "Integer";
            default:                      return "String";
        }
    }

    private static Element nameValuePairs(Element root, String name) {
        for (Element nvp : root.getChildren("NameValuePairs", DD_NS)) {
            if (name.equals(childText(nvp, "name"))) return nvp;
        }
        return null;
    }

    private static String childText(Element parent, String name) {
        Element child = parent.getChild(name, parent.getNamespace());
        return child != null ? child.getTextTrim() : "";
    }

    private static Element parse(InputStream in, String what) throws IOException {
        try {
            SAXBuilder builder = new SAXBuilder();
            builder.setExpandEntities(false);
            Document doc = builder.build(in);
            return doc.getRootElement();
        } catch (JDOMException e) {
            throw new IOException("Could not read " + what + ": " + e.getMessage(), e);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
