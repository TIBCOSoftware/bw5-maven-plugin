package com.tibco.bw.maven.plugin.descriptor;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The AppManage export of an application replaces the EAR's global variable values. */
public class CurrentValuesReaderTest {

    private static final String EXPORT =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<application xmlns=\"http://www.tibco.com/xmlns/ApplicationManagement\" name=\"MyApp\">\n"
            + "  <repoInstanceName>%%DOMAIN%%-MyApp</repoInstanceName>\n"
            + "  <NVPairs name=\"Global Variables\">\n"
            + "    <NameValuePair><name>DirTrace</name><value>/var/trace</value></NameValuePair>\n"
            + "    <NameValuePair><name>HTTP/Host</name><value>prod.example.com</value></NameValuePair>\n"
            + "    <NameValuePairInteger><name>HTTP/Port</name><value>8443</value></NameValuePairInteger>\n"
            + "    <NameValuePairPassword><name>Db/password</name><value>#!abc</value></NameValuePairPassword>\n"
            + "    <NameValuePairPassword><name>Jms/password</name><value></value></NameValuePairPassword>\n"
            + "    <NameValuePair><name>NotInTheEar</name><value>x</value></NameValuePair>\n"
            + "  </NVPairs>\n"
            + "  <NVPairs name=\"Adapter SDK Properties\">\n"
            + "    <NameValuePair><name>DirTrace</name><value>ignored</value></NameValuePair>\n"
            + "  </NVPairs>\n"
            + "</application>\n";

    private static SubstVarParser.GlobalVariable gv(String name, String value, String type) {
        SubstVarParser.GlobalVariable v = new SubstVarParser.GlobalVariable();
        v.name = name;
        v.value = value;
        v.defaultValue = value;
        v.type = type;
        return v;
    }

    private static Map<String, String> read(String xml) throws IOException {
        return new CurrentValuesReader().read(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "export.xml");
    }

    @Test
    public void readsOnlyTheGlobalVariablesBlock() throws IOException {
        Map<String, String> current = read(EXPORT);
        assertEquals(6, current.size());
        assertEquals("/var/trace", current.get("DirTrace"));
        assertEquals("8443", current.get("HTTP/Port"));
    }

    @Test
    public void theExportedValueWinsAndTheRestKeepTheEarValue() throws IOException {
        List<SubstVarParser.GlobalVariable> vars = new ArrayList<>();
        vars.add(gv("DirTrace", ".", "String"));
        vars.add(gv("HTTP/Host", "localhost", "String"));
        vars.add(gv("OnlyInEar", "keep", "String"));
        vars.add(gv("Db/password", "", "Password"));

        CurrentValuesReader.Result r = new CurrentValuesReader().apply(vars, read(EXPORT));

        assertEquals("/var/trace", vars.get(0).value);
        assertEquals("prod.example.com", vars.get(1).value);
        assertEquals("keep", vars.get(2).value);
        assertEquals("#!abc", vars.get(3).value);
        assertEquals(3, r.replaced);
        // the design-time value stays available for the per-service Runtime Variables
        assertEquals(".", vars.get(0).defaultValue);
        assertTrue(r.unknown.contains("NotInTheEar"));
    }

    @Test
    public void anEmptyPasswordInTheExportKeepsTheEarValue() throws IOException {
        List<SubstVarParser.GlobalVariable> vars = new ArrayList<>();
        vars.add(gv("Jms/password", "fromEar", "Password"));

        CurrentValuesReader.Result r = new CurrentValuesReader().apply(vars, read(EXPORT));

        assertEquals("fromEar", vars.get(0).value);
        assertTrue(r.emptyPasswords.contains("Jms/password"));
    }

    @Test
    public void anEmptyNonPasswordValueIsReal() throws IOException {
        List<SubstVarParser.GlobalVariable> vars = new ArrayList<>();
        vars.add(gv("Opcode", "x", "String"));
        String xml = EXPORT.replace("<name>NotInTheEar</name><value>x</value>",
                "<name>Opcode</name><value></value>");

        new CurrentValuesReader().apply(vars, read(xml));

        assertEquals("", vars.get(0).value);
    }

    @Test(expected = IOException.class)
    public void aFileWithoutGlobalVariablesIsRejected() throws IOException {
        read("<application xmlns=\"http://www.tibco.com/xmlns/ApplicationManagement\"/>");
    }
}
