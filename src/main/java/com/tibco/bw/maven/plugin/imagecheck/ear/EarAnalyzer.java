package com.tibco.bw.maven.plugin.imagecheck.ear;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.tibco.bw.maven.plugin.imagecheck.ear.EarModel.JavaKind;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarModel.Origin;
import com.tibco.bw.maven.plugin.imagecheck.util.Xml;

/**
 * Extracts the runtime requirements of a BW5 EAR built by {@code buildear} or the Maven plugin:
 * <ul>
 *   <li>{@code TIBCO.xml}: global variables (to resolve {@code %%...%%} settings) and file aliases;</li>
 *   <li>{@code lib.zip}: jars of alias libraries marked "include in deployment";</li>
 *   <li>PAR/SAR: processes (activity classes and palette types), shared resources, compiled Java
 *       code, Java class names, JDBC drivers, JNDI factories, alias libraries;</li>
 *   <li>AAR: adapter software ({@code componentSoftwareName}).</li>
 * </ul>
 */
public final class EarAnalyzer {

    private static final Pattern GV = Pattern.compile("%%([^%]+)%%");
    private static final String JAVA_PLUGIN = "com.tibco.plugin.java.";

    public EarModel analyze(String earName, InputStream ear) throws IOException {
        EarModel model = new EarModel();
        model.name = earName;
        Map<String, byte[]> archives = new LinkedHashMap<>();
        byte[] tibcoXml = null;
        try (ZipInputStream zin = new ZipInputStream(ear)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) {
                    continue;
                }
                String n = e.getName();
                String lower = n.toLowerCase(Locale.ROOT);
                if ("tibco.xml".equals(lower)) {
                    tibcoXml = zin.readAllBytes();
                } else if (lower.endsWith(".par") || lower.endsWith(".sar") || lower.endsWith(".aar")) {
                    archives.put(n, zin.readAllBytes());
                } else if ("lib.zip".equals(lower)) {
                    readLibZip(zin.readAllBytes(), model);
                }
            }
        }
        if (tibcoXml == null) {
            throw new IOException(earName + " is not a BW5 EAR: TIBCO.xml not found at its root");
        }
        readEarDescriptor(tibcoXml, model);
        for (Map.Entry<String, byte[]> a : archives.entrySet()) {
            model.archives.add(a.getKey());
            if (a.getKey().toLowerCase(Locale.ROOT).endsWith(".aar")) {
                readAdapterArchive(a.getKey(), a.getValue(), model);
            } else {
                readProcessOrSharedArchive(a.getKey(), a.getValue(), model);
            }
        }
        return model;
    }

    // ---------------------------------------------------------------- EAR TIBCO.xml

    private void readEarDescriptor(byte[] xml, EarModel model) throws IOException {
        Document doc = Xml.parse(xml);
        for (Element nvp : Xml.descendants(doc.getDocumentElement(), "NameValuePairs")) {
            String block = Xml.childText(nvp, "name");
            boolean gvs = "Global Variables".equals(block);
            boolean aliases = "FileAliases".equals(block);
            if (!gvs && !aliases) {
                continue;
            }
            for (Element pair : Xml.children(nvp, null)) {
                if (!Xml.localName(pair).startsWith("NameValuePair")) {
                    continue;
                }
                String name = Xml.childText(pair, "name");
                String value = Xml.childText(pair, "value");
                if (name == null) {
                    continue;
                }
                if (gvs) {
                    model.globalVariables.put(name, value == null ? "" : value);
                } else {
                    model.fileAliases.put(name, value == null ? "" : value);
                }
            }
        }
    }

    private static void readLibZip(byte[] zip, EarModel model) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName();
                if (!e.isDirectory() && n.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    model.bundledJars.put("lib.zip!/" + n, zin.readAllBytes());
                }
            }
        }
    }

    // ---------------------------------------------------------------- AAR

    private void readAdapterArchive(String name, byte[] aar, EarModel model) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(aar))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if ("TIBCO.xml".equals(e.getName())) {
                    Document doc = Xml.parse(zin.readAllBytes());
                    for (Element ref : Xml.descendants(doc.getDocumentElement(), "ComponentSoftwareReference")) {
                        String component = Xml.childText(ref, "componentSoftwareName");
                        if (component != null && !component.isEmpty()) {
                            model.adapters.add(new EarModel.AdapterUse(name, component,
                                    Xml.childText(ref, "minimumComponentSoftwareVersion")));
                        }
                    }
                    return;
                }
            }
        }
        model.warnings.add("Adapter archive " + name + " has no TIBCO.xml; its adapter type is unknown");
    }

    // ---------------------------------------------------------------- PAR / SAR

    private void readProcessOrSharedArchive(String archive, byte[] bytes, EarModel model) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) {
                    continue;
                }
                String path = e.getName();
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".jar") || lower.endsWith(".zip")) {
                    model.bundledJars.put(archive + "!/" + path, zin.readAllBytes());
                    continue;
                }
                if ("tibco.xml".equals(lower) || !looksLikeXmlResource(lower)) {
                    continue;
                }
                byte[] content = zin.readAllBytes();
                if (!startsWithXml(content)) {
                    continue;
                }
                Document doc;
                try {
                    doc = Xml.parse(content);
                } catch (IOException ex) {
                    if (lower.endsWith(".process")) {
                        model.warnings.add("Cannot parse " + archive + ":" + path + ": " + ex.getMessage());
                    }
                    continue;
                }
                Element root = doc.getDocumentElement();
                String rootName = Xml.localName(root);
                if ("ProcessDefinition".equals(rootName)) {
                    readProcess(archive, path, root, model);
                } else if ("java-xpath".equals(rootName)) {
                    readCustomFunction(archive, path, root, model);
                } else if (lower.endsWith(".aliaslib")) {
                    readAliasLibrary(path, root, model);
                } else {
                    String rt = Xml.childText(root, "resourceType");
                    if (rt != null && !rt.isEmpty()) {
                        Origin o = new Origin(archive, path, Xml.childText(root, "name"));
                        model.resources.add(new EarModel.ResourceUse(rt, o));
                        readSharedResourceConfig(rt, Xml.child(root, "config"), o, model);
                    }
                }
            }
        }
    }

    /** Extensions that never hold BW resource definitions (schemas, WSDL, copybooks...). */
    private static boolean looksLikeXmlResource(String lower) {
        return !(lower.endsWith(".xsd") || lower.endsWith(".wsdl") || lower.endsWith(".cpy") || lower.endsWith(".dtd")
                || lower.endsWith(".xslt") || lower.endsWith(".xsl") || lower.endsWith(".txt")
                || lower.endsWith(".properties") || lower.endsWith(".class") || lower.endsWith(".scc"));
    }

    private static boolean startsWithXml(byte[] c) {
        for (byte b : c) {
            if (b == '<') {
                return true;
            }
            if (!Character.isWhitespace(b) && (b & 0xff) != 0xEF && (b & 0xff) != 0xBB && (b & 0xff) != 0xBF) {
                return false;
            }
        }
        return false;
    }

    private void readProcess(String archive, String path, Element root, EarModel model) {
        for (String kind : new String[] {"starter", "activity", "group"}) {
            for (Element a : Xml.descendants(root, kind)) {
                String type = Xml.childText(a, "type");
                if (type == null || type.isEmpty()) {
                    continue;
                }
                Origin o = new Origin(archive, path, kind + " '" + a.getAttribute("name") + "'");
                model.activities.add(new EarModel.ActivityUse(type, Xml.childText(a, "resourceType"), o));
                if (type.startsWith(JAVA_PLUGIN)) {
                    readJavaActivityConfig(Xml.child(a, "config"), o, model);
                }
            }
        }
    }

    /**
     * Java palette activities: compiled byte code (Java Code, Java Event Source) and class names
     * (Java Method, Java To XML, XML To Java). Element names are matched wherever they appear in
     * the configuration, as each activity nests them differently.
     */
    private void readJavaActivityConfig(Element config, Origin o, EarModel model) {
        if (config == null) {
            return;
        }
        Element codes = Xml.child(config, "byteCode");
        if (codes != null) {
            for (Element cls : Xml.children(codes, "class")) {
                readByteCode(Xml.childText(cls, "byteCode"), o, model);
            }
        }
        for (String tag : new String[] {"className", "SchemaClassName"}) {
            for (Element c : Xml.descendants(config, tag)) {
                String v = c.getTextContent().trim();
                if (!v.isEmpty()) {
                    addClassSetting(v, JavaKind.ACTIVITY_CLASS, o, model);
                }
            }
        }
    }

    private void readCustomFunction(String archive, String path, Element root, EarModel model) {
        Origin o = new Origin(archive, path, "Java custom function");
        String b64 = Xml.childText(root, "bytecode");
        if (b64 == null || b64.isEmpty()) {
            model.warnings.add(o + " has no byte code");
            return;
        }
        readByteCode(b64, o, model);
    }

    private void readByteCode(String b64, Origin o, EarModel model) {
        if (b64 == null || b64.isEmpty()) {
            return;
        }
        try {
            byte[] bytes = Base64.getMimeDecoder().decode(b64);
            ClassFileRefs refs = ClassFileRefs.parse(bytes);
            model.definedClasses.put(refs.className(), o);
            for (String r : refs.references()) {
                model.javaRequirements.add(new EarModel.JavaRequirement(r, JavaKind.COMPILED_CODE_REFERENCE,
                        new Origin(o.archive, o.path, o.detail + ", class " + refs.className()), null));
            }
        } catch (IllegalArgumentException | IOException e) {
            model.warnings.add("Cannot read compiled Java code of " + o + ": " + e.getMessage());
        }
    }

    private void readSharedResourceConfig(String resourceType, Element config, Origin o, EarModel model) {
        if (config == null) {
            return;
        }
        switch (resourceType) {
            case "ae.shared.JDBCSharedResource": {
                boolean jndi = "true".equalsIgnoreCase(Xml.childText(config, "UseSharedJndiConfig"))
                        || "JNDI".equalsIgnoreCase(Xml.childText(config, "connectionType"));
                String driver = Xml.childText(config, "driver");
                if (!jndi && driver != null && !driver.isEmpty()) {
                    addClassSetting(driver, JavaKind.JDBC_DRIVER, o, model);
                }
                break;
            }
            case "ae.shared.JMSConnectionKey": {
                Element naming = Xml.child(config, "NamingEnvironment");
                if (naming != null && "true".equalsIgnoreCase(Xml.childText(naming, "UseJNDI"))) {
                    String factory = Xml.childText(naming, "NamingInitialContextFactory");
                    if (factory != null && !factory.isEmpty()) {
                        addClassSetting(factory, JavaKind.JNDI_CONTEXT_FACTORY, o, model);
                    }
                }
                break;
            }
            case "ae.shared.JavaGlobalServiceAgent": {
                for (Element c : Xml.descendants(config, "className")) {
                    String v = c.getTextContent().trim();
                    if (!v.isEmpty()) {
                        addClassSetting(v, JavaKind.JAVA_GLOBAL_CLASS, o, model);
                    }
                }
                break;
            }
            default:
                break;
        }
    }

    /**
     * Records a configured class name, resolving {@code %%GV%%} references with the default value
     * the EAR carries. A value that still contains a reference, or resolves to nothing, cannot be
     * verified and is reported separately.
     */
    private void addClassSetting(String raw, JavaKind kind, Origin o, EarModel model) {
        String value = raw;
        boolean viaGv = false;
        for (int depth = 0; depth < 5; depth++) {
            Matcher m = GV.matcher(value);
            if (!m.find()) {
                break;
            }
            viaGv = true;
            StringBuffer sb = new StringBuffer();
            m.reset();
            while (m.find()) {
                String gv = model.globalVariables.get(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(gv == null ? m.group(0) : gv));
            }
            m.appendTail(sb);
            if (sb.toString().equals(value)) {
                break;
            }
            value = sb.toString();
        }
        value = value.trim();
        if (kind == JavaKind.JDBC_DRIVER) {
            // Designer stores the label of its driver list, e.g. "oracle.jdbc.driver.OracleDriver (thin)".
            value = value.replaceFirst("\\s*\\([^)]*\\)$", "");
        }
        if (value.isEmpty() || value.contains("%%") || !isClassName(value)) {
            model.unresolved.add(new EarModel.UnresolvedSetting(kind, raw, o));
            return;
        }
        model.javaRequirements.add(new EarModel.JavaRequirement(value, kind, o, viaGv ? raw : null));
    }

    private static boolean isClassName(String v) {
        return v.matches("[\\p{L}_$][\\p{L}\\p{N}_$]*(\\.[\\p{L}_$][\\p{L}\\p{N}_$]*)*");
    }

    // ---------------------------------------------------------------- alias libraries

    private static final Pattern ALIAS_OBJECT = Pattern.compile("<object class=\"java.util.HashMap\">(.*?)</object>",
            Pattern.DOTALL);
    private static final Pattern ALIAS_PUT = Pattern.compile(
            "<void method=\"put\">\\s*<string>([^<]*)</string>\\s*<(string|boolean)>([^<]*)</\\2>", Pattern.DOTALL);

    /**
     * An {@code .aliaslib} stores its entries as a {@code java.beans.XMLDecoder} document inside
     * {@code FILE_ALIASES_LIST}: one map per file with {@code name} (the file alias),
     * {@code includeInDeployment} and {@code isClasspathFile}. The alias is resolved to a file name
     * through the {@code FileAliases} block of the EAR descriptor.
     */
    private void readAliasLibrary(String path, Element root, EarModel model) {
        String library = path.substring(path.lastIndexOf('/') + 1);
        for (Element list : Xml.descendants(root, "FILE_ALIASES_LIST")) {
            Matcher obj = ALIAS_OBJECT.matcher(list.getTextContent());
            while (obj.find()) {
                Map<String, String> props = new LinkedHashMap<>();
                Matcher put = ALIAS_PUT.matcher(obj.group(1));
                while (put.find()) {
                    props.put(put.group(1), put.group(3).trim());
                }
                String alias = props.get("name");
                if (alias == null || "false".equals(props.get("isClasspathFile"))) {
                    continue;
                }
                String file = model.fileAliases.getOrDefault("tibco.alias." + alias, alias);
                String fileName = file.replace('\\', '/');
                fileName = fileName.substring(fileName.lastIndexOf('/') + 1);
                boolean include = "true".equals(props.get("includeInDeployment"));
                boolean bundled = false;
                for (String jar : model.bundledJars.keySet()) {
                    if (jar.endsWith("/" + fileName) || jar.endsWith("!" + fileName)) {
                        bundled = true;
                        break;
                    }
                }
                model.aliasLibraries.add(new EarModel.AliasLibraryEntry(library, alias, fileName, include, bundled));
            }
        }
    }

    /** Convenience for tests and callers holding the bytes. */
    public EarModel analyze(String earName, byte[] ear) throws IOException {
        return analyze(earName, new ByteArrayInputStream(ear));
    }

    static String utf8(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
