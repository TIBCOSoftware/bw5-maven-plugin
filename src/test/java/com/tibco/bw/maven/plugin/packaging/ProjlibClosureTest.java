package com.tibco.bw.maven.plugin.packaging;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;

/**
 * A projlib must carry what its {@code .libbuilder} resources reference: a library listing
 * only its entry process used to ship without the subprocesses and schemas it calls, and the
 * project importing it failed validation ("Could not find process definition").
 */
public class ProjlibClosureTest {

    private static final String PD = "xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\"";
    private static final String XS = "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\"";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final Map<String, File> files = new TreeMap<>();

    private void write(String path, String content) throws Exception {
        File f = new File(tmp.getRoot(), path);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        files.put(path, f);
    }

    private Set<String> resolve(String... roots) {
        return new ProjlibClosure(files).resolve(Arrays.asList(roots));
    }

    private static Set<String> setOf(String... paths) {
        return new HashSet<>(Arrays.asList(paths));
    }

    @Test
    public void followsSubprocessCallsAndSchemasTransitively() throws Exception {
        write("Lib/Receive.process", "<pd:ProcessDefinition " + PD + ">"
            + "<pd:activity name=\"Call\"><config><processName>/Lib/Process.process</processName>"
            + "</config></pd:activity>"
            // Call into another library: not a file of this project, left to the importer.
            + "<pd:activity name=\"Log\"><config><processName>/Common/Log.process</processName>"
            + "</config></pd:activity></pd:ProcessDefinition>");
        write("Lib/Process.process", "<pd:ProcessDefinition " + PD + ">"
            + "<xsd:import " + XS + " namespace=\"urn:p\" schemaLocation=\"/Lib/Schemas/P.xsd\"/>"
            + "<pd:activity name=\"Map\"><config><processName>/Lib/Mapping.process</processName>"
            + "</config></pd:activity></pd:ProcessDefinition>");
        write("Lib/Mapping.process", "<pd:ProcessDefinition " + PD + ">"
            + "<pd:activity name=\"Parse\"><config><sharedResource>"
            + "/Lib/Shared/Entry.sharedparse</sharedResource></config></pd:activity>"
            + "</pd:ProcessDefinition>");
        write("Lib/Shared/Entry.sharedparse", "<sharedparse><schema>/Lib/Schemas/E.xsd</schema></sharedparse>");
        write("Lib/Schemas/P.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:p\"/>");
        write("Lib/Schemas/E.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:e\"/>");
        write("Lib/Tester.process", "<pd:ProcessDefinition " + PD + "/>");

        assertEquals(setOf("Lib/Receive.process", "Lib/Process.process", "Lib/Mapping.process",
                "Lib/Shared/Entry.sharedparse", "Lib/Schemas/P.xsd", "Lib/Schemas/E.xsd"),
            resolve("Lib/Receive.process"));
    }

    @Test
    public void resolvesRelativeAndNamespaceOnlySchemaImports() throws Exception {
        write("S/A.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:a\">"
            + "<xsd:include schemaLocation=\"../Common/B.xsd\"/>"
            + "<xsd:import namespace=\"urn:c\"/></xsd:schema>");
        write("Common/B.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:a\"/>");
        write("Other/C.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:c\"/>");
        write("Other/Unused.xsd", "<xsd:schema " + XS + " targetNamespace=\"urn:u\"/>");

        assertEquals(setOf("S/A.xsd", "Common/B.xsd", "Other/C.xsd"), resolve("S/A.xsd"));
    }

    @Test
    public void matchesReferencesWithFragmentsRelativeFormAndOtherCase() throws Exception {
        write("P/Main.process", "<pd:ProcessDefinition " + PD + ">"
            + "<pd:activity name=\"A\"><config>"
            + "<adapterService>/P/Conn.adb#adapterService.Pub</adapterService>"
            + "<copyBook>P/Books//Layout.cpy</copyBook>"
            + "<sharedResource>/p/shared/http.sharedhttp</sharedResource>"
            + "</config></pd:activity></pd:ProcessDefinition>");
        write("P/Conn.adb", "<adb/>");
        write("P/Books/Layout.cpy", "01 RECORD.\n   05 FIELD PIC X(10).\n");
        write("P/Shared/Http.sharedhttp", "<http/>");

        assertEquals(setOf("P/Main.process", "P/Conn.adb", "P/Books/Layout.cpy",
                "P/Shared/Http.sharedhttp"),
            resolve("/P/Main.process"));
    }

    @Test
    public void addsSharedVariableInitialValue() throws Exception {
        write("V/Main.process", "<pd:ProcessDefinition " + PD + ">"
            + "<pd:activity name=\"Get\"><config><variableConfig>/V/Cache.sharedvariable"
            + "</variableConfig></config></pd:activity></pd:ProcessDefinition>");
        write("V/Cache.sharedvariable", "<sharedvariable/>");
        write("V/Cache.xml", "<value/>");

        assertEquals(setOf("V/Main.process", "V/Cache.sharedvariable", "V/Cache.xml"),
            resolve("V/Main.process"));
    }

    @Test
    public void ignoresRootsThatAreNotProjectFiles() throws Exception {
        write("A.process", "<pd:ProcessDefinition " + PD + "/>");

        assertEquals(Collections.emptySet(), resolve("Missing.process"));
    }
}
