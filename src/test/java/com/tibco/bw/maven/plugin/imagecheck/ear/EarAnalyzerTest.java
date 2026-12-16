package com.tibco.bw.maven.plugin.imagecheck.ear;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertThrows;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.Test;

import com.tibco.bw.maven.plugin.imagecheck.TestFiles;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarModel.JavaKind;
import com.tibco.bw.maven.plugin.imagecheck.fixture.SampleJavaCode;

public class EarAnalyzerTest {

    static final String EAR_TIBCO_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<application xmlns=\"http://www.tibco.com/xmlns/ApplicationManagement\">\n"
            + "  <NameValuePairs><name>Global Variables</name>\n"
            + "    <NameValuePair><name>DB/Driver</name><value>oracle.jdbc.OracleDriver (thin)</value></NameValuePair>\n"
            + "    <NameValuePairInteger><name>DB/Max</name><value>5</value></NameValuePairInteger>\n"
            + "    <NameValuePair><name>JMS/Factory</name><value></value></NameValuePair>\n"
            + "  </NameValuePairs>\n"
            + "  <NameValuePairs><name>FileAliases</name>\n"
            + "    <NameValuePair><name>tibco.alias.util.jar</name><value>util-1.0.jar</value></NameValuePair>\n"
            + "    <NameValuePair><name>tibco.alias.other</name><value>C:\\libs\\other-2.jar</value></NameValuePair>\n"
            + "  </NameValuePairs>\n"
            + "</application>\n";

    static String process(String javaCodeB64) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<pd:ProcessDefinition xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\">\n"
                + "  <pd:name>Processes/Main.process</pd:name>\n"
                + "  <pd:starter name=\"Listen\">\n"
                + "    <pd:type>com.tibco.plugin.bwmq.QueueListenerActivity</pd:type>\n"
                + "    <pd:resourceType>plugin.bwmq.QueueListenerResource</pd:resourceType>\n"
                + "    <config/>\n"
                + "  </pd:starter>\n"
                + "  <pd:activity name=\"Java Code\">\n"
                + "    <pd:type>com.tibco.plugin.java.JavaActivity</pd:type>\n"
                + "    <pd:resourceType>ae.javapalette.javaActivity</pd:resourceType>\n"
                + "    <config><byteCode><class><name>SampleJavaCode</name><byteCode>" + javaCodeB64
                + "</byteCode></class></byteCode></config>\n"
                + "  </pd:activity>\n"
                + "  <pd:activity name=\"Java Method\">\n"
                + "    <pd:type>com.tibco.plugin.java.JavaMethodActivity</pd:type>\n"
                + "    <pd:resourceType>ae.activities.JavaMethodActivity</pd:resourceType>\n"
                + "    <config><MethodInfo><classPath>/Libs/Lib.aliaslib</classPath>"
                + "<className>com.acme.Util</className></MethodInfo></config>\n"
                + "  </pd:activity>\n"
                + "  <pd:group name=\"Loop\">\n"
                + "    <pd:type>com.tibco.pe.core.LoopGroup</pd:type>\n"
                + "    <pd:resourceType>ae.process.group</pd:resourceType>\n"
                + "    <pd:activity name=\"Missing palette\">\n"
                + "      <pd:type>*MISSING: ae.activities.unknown.data.model.class</pd:type>\n"
                + "      <pd:resourceType>ae.activities.unknown</pd:resourceType>\n"
                + "    </pd:activity>\n"
                + "  </pd:group>\n"
                + "</pd:ProcessDefinition>\n";
    }

    static final String JDBC = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<BWSharedResource><name>DB</name>"
            + "<resourceType>ae.shared.JDBCSharedResource</resourceType>"
            + "<config><driver>%%DB/Driver%%</driver><connectionType>JDBC</connectionType></config></BWSharedResource>";

    static final String JMS = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<BWSharedResource><name>JMS</name>"
            + "<resourceType>ae.shared.JMSConnectionKey</resourceType><config><NamingEnvironment>"
            + "<UseJNDI>true</UseJNDI><NamingInitialContextFactory>%%JMS/Factory%%</NamingInitialContextFactory>"
            + "</NamingEnvironment></config></BWSharedResource>";

    static final String JAVA_GLOBAL = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<BWSharedResource><name>G</name>"
            + "<resourceType>ae.shared.JavaGlobalServiceAgent</resourceType><config>"
            + "<ConstructorInfo><className>com.acme.Global</className></ConstructorInfo></config></BWSharedResource>";

    static final String ALIASLIB = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<Repository:repository xmlns:Repository=\"http://www.tibco.com/xmlns/repo/types/2002\">"
            + "<name name=\"Lib\"><FILE_ALIASES_LIST>"
            + "&lt;java class=\"java.beans.XMLDecoder\"&gt;&lt;object class=\"java.util.ArrayList\"&gt;"
            + aliasEntry("util.jar", true) + aliasEntry("other", false)
            + "&lt;/object&gt;&lt;/java&gt;</FILE_ALIASES_LIST></name></Repository:repository>";

    private static String aliasEntry(String name, boolean include) {
        return "&lt;void method=\"add\"&gt;&lt;object class=\"java.util.HashMap\"&gt;"
                + "&lt;void method=\"put\"&gt;&lt;string&gt;isClasspathFile&lt;/string&gt;&lt;boolean&gt;true&lt;/boolean&gt;&lt;/void&gt;"
                + "&lt;void method=\"put\"&gt;&lt;string&gt;includeInDeployment&lt;/string&gt;&lt;boolean&gt;" + include
                + "&lt;/boolean&gt;&lt;/void&gt;"
                + "&lt;void method=\"put\"&gt;&lt;string&gt;name&lt;/string&gt;&lt;string&gt;" + name
                + "&lt;/string&gt;&lt;/void&gt;&lt;/object&gt;&lt;/void&gt;";
    }

    static final String AAR_TIBCO_XML = "<?xml version=\"1.0\"?><DeploymentDescriptors xmlns=\"http://www.tibco.com/xmlns/dd\">"
            + "<StartAsOneOf><ComponentSoftwareReference><componentSoftwareName>adb</componentSoftwareName>"
            + "<minimumComponentSoftwareVersion>7.3.2.0</minimumComponentSoftwareVersion>"
            + "</ComponentSoftwareReference></StartAsOneOf></DeploymentDescriptors>";

    static final String CUSTOM_FUNCTION_TEMPLATE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<ns0:java-xpath xmlns:ns0=\"http://www.tibco.com/bw/javaxpath/2003\">"
            + "<ns0:suggestedPrefix>Fn</ns0:suggestedPrefix><ns0:bytecode>%s</ns0:bytecode></ns0:java-xpath>";

    /** A complete EAR exercising every kind of requirement. */
    public static byte[] sampleEar() {
        String b64 = Base64.getMimeEncoder().encodeToString(TestFiles.classBytes(SampleJavaCode.class));
        String helperB64 = Base64.getEncoder().encodeToString(TestFiles.classBytes(SampleJavaCode.Helper.class));
        byte[] par = TestFiles.zip(TestFiles.entries(
                "TIBCO.xml", "<x/>",
                "Processes/Main.process", process(b64)));
        byte[] sar = TestFiles.zip(TestFiles.entries(
                "Connections/DB.sharedjdbc", JDBC,
                "Connections/JMS.sharedjmscon", JMS,
                "Java/G.serviceagent", JAVA_GLOBAL,
                "Libs/Lib.aliaslib", ALIASLIB,
                "Functions/Fn.javaxpath", String.format(CUSTOM_FUNCTION_TEMPLATE, helperB64),
                "Schemas/a.xsd", "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\"/>",
                "Copybooks/c.cpy", "       01 REC PIC X."));
        byte[] aar = TestFiles.zip(TestFiles.entries("TIBCO.xml", AAR_TIBCO_XML, "/x.adb", "<adb/>"));
        byte[] lib = TestFiles.zip(TestFiles.entries("WEB-INF/lib/util-1.0.jar", TestFiles.jarWithClasses("com.acme.Util")));
        return TestFiles.zip(TestFiles.entries(
                "lib.zip", lib,
                "TIBCO.xml", EAR_TIBCO_XML,
                "MyApp.par", par,
                "Shared Archive.sar", sar,
                "MyApp.aar", aar));
    }

    @Test
    public void extractsEveryKindOfRequirement() throws IOException {
        EarModel m = new EarAnalyzer().analyze("MyApp.ear", sampleEar());

        assertEquals(List.of("MyApp.par", "Shared Archive.sar", "MyApp.aar"), m.archives);
        assertEquals("5", m.globalVariables.get("DB/Max"), "typed NameValuePair variants are read");

        List<String> types = m.activities.stream().map(a -> a.type).collect(Collectors.toList());
        assertEquals(List.of("com.tibco.plugin.bwmq.QueueListenerActivity", "com.tibco.plugin.java.JavaActivity",
                "com.tibco.plugin.java.JavaMethodActivity", "*MISSING: ae.activities.unknown.data.model.class",
                "com.tibco.pe.core.LoopGroup"), types);

        List<String> resources = m.resources.stream().map(r -> r.resourceType).collect(Collectors.toList());
        assertEquals(List.of("ae.shared.JDBCSharedResource", "ae.shared.JMSConnectionKey",
                "ae.shared.JavaGlobalServiceAgent"), resources);

        assertEquals(1, m.adapters.size());
        assertEquals("adb", m.adapters.get(0).component);
        assertEquals("7.3.2.0", m.adapters.get(0).minimumVersion);

        Map<String, JavaKind> java = m.javaRequirements.stream()
                .collect(Collectors.toMap(j -> j.className, j -> j.kind, (a, b) -> a));
        assertEquals(JavaKind.JDBC_DRIVER, java.get("oracle.jdbc.OracleDriver"),
                "GV resolved and the Designer label suffix removed: " + java);
        assertEquals(JavaKind.ACTIVITY_CLASS, java.get("com.acme.Util"));
        assertEquals(JavaKind.JAVA_GLOBAL_CLASS, java.get("com.acme.Global"));
        assertEquals(JavaKind.COMPILED_CODE_REFERENCE, java.get("java.util.Date"));
        assertTrue(java.containsKey("java.lang.StringBuilder"), "custom function byte code is read: " + java);

        assertTrue(m.definedClasses.containsKey(SampleJavaCode.class.getName()));
        assertTrue(m.definedClasses.containsKey(SampleJavaCode.Helper.class.getName()));

        assertEquals(1, m.unresolved.size(), "empty JNDI factory GV cannot be verified");
        assertEquals(JavaKind.JNDI_CONTEXT_FACTORY, m.unresolved.get(0).kind);

        assertEquals(1, m.bundledJars.size());
        assertEquals(2, m.aliasLibraries.size());
        EarModel.AliasLibraryEntry util = m.aliasLibraries.get(0);
        assertEquals("util-1.0.jar", util.fileName);
        assertTrue(util.includeInDeployment && util.bundledInEar);
        EarModel.AliasLibraryEntry other = m.aliasLibraries.get(1);
        assertEquals("other-2.jar", other.fileName, "Windows alias path reduced to the file name");
        assertTrue(!other.includeInDeployment && !other.bundledInEar);
        assertTrue(m.warnings.isEmpty(), m.warnings.toString());
    }

    @Test
    public void jndiJdbcConnectionsHaveNoDriverRequirement() throws IOException {
        String jdbc = JDBC.replace("<connectionType>JDBC</connectionType>", "<connectionType>JNDI</connectionType>");
        byte[] sar = TestFiles.zip(TestFiles.entries("DB.sharedjdbc", jdbc));
        byte[] ear = TestFiles.zip(TestFiles.entries("TIBCO.xml", EAR_TIBCO_XML, "S.sar", sar));
        EarModel m = new EarAnalyzer().analyze("x.ear", ear);
        assertTrue(m.javaRequirements.isEmpty());
        assertTrue(m.unresolved.isEmpty());
    }

    @Test
    public void rejectsArchivesWithoutDescriptor() {
        byte[] notEar = TestFiles.zip(TestFiles.entries("a.txt", "x"));
        IOException e = assertThrows(IOException.class, () -> new EarAnalyzer().analyze("x.ear", notEar));
        assertTrue(e.getMessage().contains("TIBCO.xml"));
    }

    @Test
    public void externalEntitiesAreNotResolved() throws IOException {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<BWSharedResource><resourceType>&e;</resourceType></BWSharedResource>";
        byte[] sar = TestFiles.zip(TestFiles.entries("Evil.sharedjdbc", evil));
        byte[] ear = TestFiles.zip(TestFiles.entries("TIBCO.xml", EAR_TIBCO_XML, "S.sar", sar));
        EarModel m = new EarAnalyzer().analyze("x.ear", ear);
        assertTrue(m.resources.isEmpty(), "documents with a DOCTYPE are rejected");
    }
}
