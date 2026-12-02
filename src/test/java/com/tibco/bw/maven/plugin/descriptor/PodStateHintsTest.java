package com.tibco.bw.maven.plugin.descriptor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Local-state hints for the standalone values file: Checkpoint activities (nested in groups too)
 * and File Poller starters, read from the process definitions.
 */
public class PodStateHintsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ProcessParser.ProcessMetadata process(String name, String starterType,
            String... activityTypes) throws Exception {
        StringBuilder xml = new StringBuilder();
        xml.append("<pd:ProcessDefinition xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\">\n");
        xml.append("  <pd:name>").append(name).append("</pd:name>\n");
        if (starterType != null) {
            xml.append("  <pd:starter name=\"Start\"><pd:type>").append(starterType)
               .append("</pd:type></pd:starter>\n");
        }
        // every activity inside a group, as the parser must look below the top level
        xml.append("  <pd:group name=\"Loop\">\n");
        for (String type : activityTypes) {
            xml.append("    <pd:activity name=\"A\"><pd:type>").append(type)
               .append("</pd:type></pd:activity>\n");
        }
        xml.append("  </pd:group>\n</pd:ProcessDefinition>\n");
        File f = tmp.newFile();
        Files.write(f.toPath(), xml.toString().getBytes(StandardCharsets.UTF_8));
        return new ProcessParser().parse(f);
    }

    @Test
    public void parserCollectsActivityTypesInsideGroups() throws Exception {
        ProcessParser.ProcessMetadata p = process("A.process", null,
            "com.tibco.pe.core.AssignActivity", PodStateHints.CHECKPOINT);
        assertEquals(Arrays.asList("com.tibco.pe.core.AssignActivity", PodStateHints.CHECKPOINT),
            new ArrayList<>(p.activityTypes));
    }

    @Test
    public void checkpointsAndFilePollersAreReportedPerKindWithTheirProcesses() throws Exception {
        List<PodStateHints.Hint> hints = PodStateHints.find(Arrays.asList(
            process("Z/Poll.process", PodStateHints.FILE_POLLER),
            process("B/Save.process", null, PodStateHints.CHECKPOINT, PodStateHints.CHECKPOINT),
            process("A/Save.process", "com.tibco.plugin.timer.TimerEventSource",
                PodStateHints.CHECKPOINT),
            process("C/Plain.process", "com.tibco.plugin.http.HTTPEventSource",
                "com.tibco.pe.core.AssignActivity")));

        assertEquals(2, hints.size());
        assertEquals(PodStateHints.CHECKPOINT_KIND, hints.get(0).kind);
        assertEquals(Arrays.asList("/A/Save.process", "/B/Save.process"), hints.get(0).processes);
        assertEquals(PodStateHints.FILE_POLLER_KIND, hints.get(1).kind);
        assertEquals(Arrays.asList("/Z/Poll.process"), hints.get(1).processes);
    }

    @Test
    public void nothingToReportForStatelessProcesses() throws Exception {
        assertTrue(PodStateHints.find(Arrays.asList(
            process("C/Plain.process", "com.tibco.plugin.http.HTTPEventSource"))).isEmpty());
        assertTrue(PodStateHints.find(null).isEmpty());
    }
}
