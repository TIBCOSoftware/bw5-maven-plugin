package com.tibco.bw.maven.plugin.descriptor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@code bw5:ear-config} reads the deployment model from a built EAR's descriptors, the way
 * AppManage does when it exports a configuration from an EAR.
 */
public class EarModelReaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String DD = "http://www.tibco.com/xmlns/dd";

    private static String pair(String tag, String name, String value, boolean requiresConfiguration) {
        return "<" + tag + "><name>" + name + "</name><value>" + value + "</value>"
                + "<requiresConfiguration>" + requiresConfiguration + "</requiresConfiguration></" + tag + ">";
    }

    private static String earDescriptor() {
        return "<DeploymentDescriptors xmlns=\"" + DD + "\"><name>MyApp</name><version>3</version>"
                + "<NameValuePairs><name>FileAliases</name>"
                + pair("NameValuePair", "tibco.alias.MyLib", "MyLib.projlib", false) + "</NameValuePairs>"
                + "<NameValuePairs><name>Global Variables</name>"
                + pair("NameValuePair", "Conn/Host", "localhost", true)
                + pair("NameValuePairInteger", "Conn/Port", "7222", true)
                + pair("NameValuePairBoolean", "Trace", "false", true)
                + pair("NameValuePairPassword", "Conn/Password", "#!abc", true)
                + pair("NameValuePair", "Fixed", "x", false)
                + "</NameValuePairs>"
                + "<Modules><name>Modules</name><pathName>MyApp-Adapter.aar</pathName>"
                + "<pathName>MyApp.par</pathName></Modules></DeploymentDescriptors>";
    }

    private static String parDescriptor() {
        return "<DeploymentDescriptors xmlns=\"" + DD + "\"><name>MyApp.par</name>"
                + "<NameValuePairs><name>Runtime Variables</name>"
                + pair("NameValuePair", "Zeta", "z", true)
                + pair("NameValuePair", "Cache/DiskStorePath", "/data/", false)
                + "</NameValuePairs>"
                + "<pd:BwBPConfigurations xmlns:pd=\"http://www.tibco.com/xmlns/pdconfiguration\">"
                + "<name>TIBCO BusinessWorks Process Configurations</name>"
                + "<pd:BwBPConfiguration><pd:processDefinitionName>Processes/Poll.process</pd:processDefinitionName>"
                + "<pd:processDefinitionStarterName>File Poller</pd:processDefinitionStarterName></pd:BwBPConfiguration>"
                + "<pd:BwBPConfiguration><pd:processDefinitionName>Processes/Http.process</pd:processDefinitionName>"
                + "<pd:processDefinitionStarterName>HTTP Receiver</pd:processDefinitionStarterName></pd:BwBPConfiguration>"
                + "</pd:BwBPConfigurations></DeploymentDescriptors>";
    }

    private static String aarDescriptor() {
        return "<DeploymentDescriptors xmlns=\"" + DD + "\"><name>MyApp-Adapter.aar</name>"
                + "<StartAsOneOf><name>StartAsOneOf</name><ComponentSoftwareReference>"
                + "<componentSoftwareName>adb</componentSoftwareName></ComponentSoftwareReference></StartAsOneOf>"
                + "<NameValuePairs><name>Runtime Variables</name>"
                + pair("NameValuePair", "Conn/Host", "localhost", true) + "</NameValuePairs>"
                + "<NameValuePairs><name>Adapter SDK Properties</name>"
                + pair("NameValuePair", "adb.url", "", false)
                + pair("NameValuePairPassword", "adb.password", "#!xyz", false)
                + "</NameValuePairs></DeploymentDescriptors>";
    }

    private static String pollerProcess() {
        return "<pd:ProcessDefinition xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\">"
                + "<pd:name>Processes/Poll.process</pd:name>"
                + "<pd:starter name=\"File Poller\"><pd:type>com.tibco.plugin.file.FileEventSource</pd:type></pd:starter>"
                + "</pd:ProcessDefinition>";
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** An EAR as buildear lays it out: the PAR stored before the AAR, Modules listing the AAR first. */
    private File ear() throws IOException {
        Map<String, String> par = new LinkedHashMap<>();
        par.put("TIBCO.xml", parDescriptor());
        par.put("Processes/Poll.process", pollerProcess());
        Map<String, String> aar = new LinkedHashMap<>();
        aar.put("TIBCO.xml", aarDescriptor());
        File f = tmp.newFile("MyApp-1.2.0.ear");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(f))) {
            out.putNextEntry(new ZipEntry("TIBCO.xml"));
            out.write(earDescriptor().getBytes(StandardCharsets.UTF_8));
            out.putNextEntry(new ZipEntry("MyApp.par"));
            out.write(zip(par));
            out.putNextEntry(new ZipEntry("MyApp-Adapter.aar"));
            out.write(zip(aar));
            out.putNextEntry(new ZipEntry("Shared Archive.sar"));
            out.write(zip(new LinkedHashMap<>()));
        }
        return f;
    }

    private static SubstVarParser.GlobalVariable gv(EarModelReader.EarModel m, String name) {
        for (SubstVarParser.GlobalVariable v : m.globalVars) {
            if (v.name.equals(name)) return v;
        }
        return null;
    }

    @Test
    public void globalVariablesComeFromTheEarDescriptorWithTheirTypes() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        assertEquals("MyApp", m.appName);
        assertEquals(5, m.globalVars.size());
        assertEquals("String", gv(m, "Conn/Host").type);
        assertEquals("Integer", gv(m, "Conn/Port").type);
        assertEquals("Boolean", gv(m, "Trace").type);
        assertEquals("Password", gv(m, "Conn/Password").type);
        assertEquals("#!abc", gv(m, "Conn/Password").value);
        assertFalse(gv(m, "Fixed").requiresConfiguration);
        assertTrue(gv(m, "Conn/Host").serviceSettable);
        assertFalse(gv(m, "Conn/Port").serviceSettable);
        assertNull("file aliases are not variables", gv(m, "tibco.alias.MyLib"));
    }

    @Test
    public void processArchivesGiveTheStartersAndTheirOwnRuntimeVariablesInOrder() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        assertEquals(1, m.services.size());
        DeploymentConfigGenerator.ServiceModel par = m.services.get(0);
        assertEquals("MyApp.par", par.parFileName);
        assertEquals(2, par.processes.size());
        assertEquals("Processes/Poll.process", par.processes.get(0).name);
        assertEquals("File Poller", par.processes.get(0).starterName);
        // PAR order kept, including a variable that is not deployment-settable.
        assertEquals(Arrays.asList("Zeta", "Cache/DiskStorePath"), names(par.runtimeVariables));
        assertEquals("/data/", par.runtimeVariables.get(1)[1]);
    }

    @Test
    public void adapterArchivesGiveTheirTypeSdkPropertiesAndRuntimeVariables() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        assertEquals(1, m.adapters.size());
        DeploymentConfigGenerator.AdapterServiceModel aar = m.adapters.get(0);
        assertEquals("MyApp-Adapter.aar", aar.aarFileName);
        assertEquals("adb", aar.productType);
        assertEquals(2, aar.sdkProperties.size());
        assertEquals("adb.url", aar.sdkProperties.get(0).option);
        assertFalse(aar.sdkProperties.get(0).isPassword);
        assertTrue(aar.sdkProperties.get(1).isPassword);
        assertEquals(Arrays.asList("Conn/Host"), names(aar.runtimeVariables));
    }

    @Test
    public void modulesKeepTheEarOrderAndProcessesFeedTheStateHints() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        assertEquals(Arrays.asList("MyApp-Adapter.aar", "MyApp.par"), m.moduleOrder);
        List<PodStateHints.Hint> hints = PodStateHints.find(m.processes);
        assertEquals(1, hints.size());
        assertEquals(PodStateHints.FILE_POLLER_KIND, hints.get(0).kind);
        assertEquals(Arrays.asList("/Processes/Poll.process"), hints.get(0).processes);
    }

    @Test
    public void theDeployXmlListsTheServicesInModuleOrderWithThePARsVariablesUnsorted() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        File out = new File(tmp.getRoot(), "MyApp-deploy.xml");
        DeploymentConfigGenerator gen = new DeploymentConfigGenerator();
        gen.generateDeployXml(out, m.appName, "1.2.0", "", "", m.globalVars, m.services, m.adapters,
                gen.servicePropertyMap(m.globalVars, m.services, m.adapters), m.moduleOrder);
        String xml = new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8);
        assertTrue(xml.indexOf("<adapter name=\"MyApp-Adapter.aar\">") < xml.indexOf("<bw name=\"MyApp.par\">"));
        int bw = xml.indexOf("<bw name=\"MyApp.par\">");
        assertTrue(xml.indexOf("<name>Zeta</name>", bw) < xml.indexOf("<name>Cache/DiskStorePath</name>", bw));
        // Only the deployment-settable variables at the top level.
        assertFalse(xml.substring(0, xml.indexOf("<services>")).contains("<name>Fixed</name>"));
    }

    @Test
    public void theServicesPropertiesCarryThePARsOwnRuntimeVariables() throws Exception {
        EarModelReader.EarModel m = new EarModelReader().read(ear());
        Map<String, String> flat = new DeploymentConfigGenerator()
                .servicePropertyMap(m.globalVars, m.services, m.adapters);
        assertEquals("/data/",
                flat.get("bw[MyApp.par]/variables[Runtime Variables]/variable[Cache/DiskStorePath]"));
        assertEquals("localhost",
                flat.get("adapter[MyApp-Adapter.aar]/variables[Runtime Variables]/variable[Conn/Host]"));
    }

    @Test
    public void aFileThatIsNotAnEarIsRejected() throws Exception {
        File f = tmp.newFile("not-an-ear.ear");
        Files.write(f.toPath(), zip(new LinkedHashMap<>()));
        try {
            new EarModelReader().read(f);
            fail("expected an IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("TIBCO.xml"));
        }
    }

    @Test
    public void servicesTheModuleOrderDoesNotNameKeepTheirOrderAfterTheOthers() {
        List<Integer> idx = DeploymentConfigGenerator.moduleOrderIndexes(
                Arrays.asList("A.par", "B.par", "C.aar"), Arrays.asList("C.aar", "A.par"));
        assertEquals(Arrays.asList(2, 0, 1), idx);
        assertEquals(Arrays.asList(0, 1), DeploymentConfigGenerator.moduleOrderIndexes(
                Arrays.asList("A.par", "B.aar"), null));
    }

    private static List<String> names(List<String[]> pairs) {
        List<String> names = new ArrayList<>();
        for (String[] kv : pairs) names.add(kv[0]);
        return names;
    }
}
