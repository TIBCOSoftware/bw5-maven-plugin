package com.tibco.bw.maven.plugin.packaging;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests for {@link StarterScanner}: which process starters and service agents {@code bw5:run}
 * keeps from starting ({@code EnableOnStartup.<path>=false}). The engine keys that property by
 * the repository path without leading slash, for processes and service agents alike, and a
 * projlib process keeps its library-relative path.
 */
public class StarterScannerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String TIMER = "com.tibco.plugin.timer.TimerEventSource";
    private static final String JMS = "com.tibco.plugin.jms.JMSQueueEventSource";

    private static String process(String name, String starterName, String starterType) {
        String starter = starterType == null ? ""
            : "  <pd:starter name=\"" + starterName + "\"><pd:type>" + starterType + "</pd:type></pd:starter>\n";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<pd:ProcessDefinition xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\">\n"
            + "  <pd:name>" + name + "</pd:name>\n" + starter
            + "</pd:ProcessDefinition>\n";
    }

    private static String serviceAgent(String name, String type) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<BWSharedResource>\n  <name>" + name
            + "</name>\n  <resourceType>" + type + "</resourceType>\n  <config><name>" + name
            + "</name></config>\n</BWSharedResource>\n";
    }

    private static void write(File root, String path, String content) throws Exception {
        File f = new File(root, path);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private File project() throws Exception {
        File root = tmp.newFolder();
        write(root, "App/Poll.process", process("App/Poll.process", "Timer", TIMER));
        write(root, "App/Receive.process", process("App/Receive.process", "JMS Queue Receiver", JMS));
        write(root, "App/Sub.process", process("App/Sub.process", null, null));
        write(root, "App/Cache.serviceagent", serviceAgent("Cache", "ae.shared.JavaGlobalServiceAgent"));
        return root;
    }

    private static List<String> paths(List<StarterScanner.Starter> starters) {
        List<String> out = new ArrayList<>();
        for (StarterScanner.Starter s : starters) out.add(s.path);
        Collections.sort(out);
        return out;
    }

    @Test
    public void scanFindsStartersAndServiceAgentsButNotSubProcesses() throws Exception {
        assertEquals(Arrays.asList("App/Cache.serviceagent", "App/Poll.process", "App/Receive.process"),
            paths(StarterScanner.scanDirectory(project())));
    }

    @Test
    public void projlibProcessesKeepTheirLibraryRelativePath() throws Exception {
        File lib = new File(tmp.getRoot(), "MyLib-1.0.0.projlib");
        try (OutputStream os = Files.newOutputStream(lib.toPath()); ZipOutputStream zos = new ZipOutputStream(os)) {
            zos.putNextEntry(new ZipEntry("/MyLib/Checks/Heartbeat.process"));
            zos.write(process("MyLib/Checks/Heartbeat.process", "Timer", TIMER).getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        List<StarterScanner.Starter> starters = StarterScanner.scanProjlib(lib);

        assertEquals(Collections.singletonList("MyLib/Checks/Heartbeat.process"), paths(starters));
        assertEquals(TIMER, starters.get(0).type);
    }

    private Set<String> select(List<String> names, List<String> types, List<String> unmatched)
            throws Exception {
        return StarterScanner.select(StarterScanner.scanDirectory(project()), names, types, unmatched);
    }

    @Test
    public void namePatternMatchesPathWithOrWithoutSlashAndExtension() throws Exception {
        List<String> none = new ArrayList<>();
        assertEquals(Collections.singleton("App/Poll.process"),
            select(Collections.singletonList("App/Poll.process"), null, none));
        assertEquals(Collections.singleton("App/Poll.process"),
            select(Collections.singletonList("/App/Poll"), null, none));
        assertEquals(new LinkedHashSet<>(Arrays.asList("App/Poll.process", "App/Receive.process")),
            select(Collections.singletonList("App/*.process"), null, none));
        assertTrue(none.isEmpty());
    }

    @Test
    public void namePatternMatchesTheStarterName() throws Exception {
        assertEquals(Collections.singleton("App/Receive.process"),
            select(Collections.singletonList("JMS Queue Receiver"), null, new ArrayList<>()));
    }

    @Test
    public void typePatternMatchesFullOrSimpleTypeIncludingServiceAgents() throws Exception {
        List<String> none = new ArrayList<>();
        assertEquals(Collections.singleton("App/Poll.process"),
            select(null, Collections.singletonList("TimerEventSource"), none));
        assertEquals(Collections.singleton("App/Receive.process"),
            select(null, Collections.singletonList("*JMS*EventSource"), none));
        assertEquals("a service agent is selected by its resource type",
            Collections.singleton("App/Cache.serviceagent"),
            select(null, Collections.singletonList("ae.shared.JavaGlobalServiceAgent"), none));
    }

    /** A pattern that selects nothing is reported, so typos and renamed processes show up. */
    @Test
    public void unmatchedPatternsAreReported() throws Exception {
        List<String> unmatched = new ArrayList<>();
        select(Collections.singletonList("App/Typo*"), Collections.singletonList("FileEventSource"), unmatched);
        assertEquals(Arrays.asList("App/Typo*", "FileEventSource"), unmatched);
    }

    @Test
    public void globIsCaseSensitiveAndQuotesRegexCharacters() {
        assertTrue(StarterScanner.glob("App/Poll?.process").matcher("App/Poll1.process").matches());
        assertTrue(!StarterScanner.glob("app/*").matcher("App/Poll.process").matches());
        assertTrue(!StarterScanner.glob("App/Poll.process").matcher("App/PollXprocess").matches());
    }
}
