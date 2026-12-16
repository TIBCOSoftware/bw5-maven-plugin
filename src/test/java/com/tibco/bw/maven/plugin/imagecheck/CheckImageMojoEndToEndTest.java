package com.tibco.bw.maven.plugin.imagecheck;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertThrows;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarAnalyzerTest;

/**
 * The goal as Maven runs it: a {@code docker save} tarball of a synthetic image and the sample
 * EAR in, build result and JSON report out.
 */
public class CheckImageMojoEndToEndTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Map<String, byte[]> image = new LinkedHashMap<>();
    private File ear;
    private File archive;
    private File report;

    @Before
    public void baseImage() throws IOException {
        String tra = "tibco.env.PSP=:\n"
                + "tibco.env.TPCL_HOME=/opt/tibco/tpcl/5.13\n"
                + "tibco.env.BW_HOME=/opt/tibco/bw/5.16\n"
                + "tibco.env.BW_PLUGINS_HOME=/opt/tibco/bw/plugins\n"
                + "tibco.env.TIB_JAVA_HOME=/opt/tibco/tibcojre64/17\n"
                + "tibco.env.STD_EXT_CP %BW_HOME%/lib:%BW_PLUGINS_HOME%/lib:%BW_PLUGINS_HOME%/lib/palettes:%TPCL_HOME%/lib\n"
                + "tibco.class.path.extended %STD_EXT_CP%\n";
        image.put("opt/tibco/bw/5.16/bin/bwengine.tra", tra.getBytes(StandardCharsets.ISO_8859_1));
        image.put("opt/tibco/bw/5.16/lib/plugins.jar", TestFiles.zip(TestFiles.entries(
                "com/tibco/pe/core/LoopGroup.class", "x",
                "com/tibco/plugin/java/JavaActivity.class", "x",
                "com/tibco/plugin/java/JavaMethodActivity.class", "x",
                "process.aepalette", "<palette name=\"ae.process.palette\" version=\"5.16.1\">"
                        + "<palette.objectfactory type=\"ae.process.group\"/></palette>",
                "java.aepalette", TestFiles.palette("ae.palette.java.palette", "5.16.1", "ae.javapalette.javaActivity",
                        "ae.activities.JavaMethodActivity", "ae.shared.JavaGlobalServiceAgent"),
                "jdbc.aepalette", TestFiles.palette("ae.palette.JDBCpalette", "5.16.1", "ae.shared.JDBCSharedResource"),
                "jms.aepalette", TestFiles.palette("ae.palette.JMS.palette", "5.16.1", "ae.shared.JMSConnectionKey"))));
        image.put("opt/tibco/tpcl/5.13/lib/ojdbc.jar", TestFiles.jarWithClasses("oracle.jdbc.OracleDriver"));

        ear = folder.newFile("MyApp.ear");
        Files.write(ear.toPath(), EarAnalyzerTest.sampleEar());
        archive = new File(folder.getRoot(), "image.tar");
        report = new File(folder.getRoot(), "out/image-check.json");
    }

    private static byte[] layer(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(bo)) {
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                put(t, e.getKey(), e.getValue());
            }
        }
        return bo.toByteArray();
    }

    private static void put(TarArchiveOutputStream t, String name, byte[] data) throws IOException {
        TarArchiveEntry e = new TarArchiveEntry(name);
        e.setSize(data.length);
        t.putArchiveEntry(e);
        t.write(data);
        t.closeArchiveEntry();
    }

    /** Writes {@link #image} as a {@code docker save} tarball. */
    private void saveImage() throws IOException {
        String manifest = "[{\"Config\":\"cfg.json\",\"RepoTags\":[\"my-bw5-base:1.0\"],\"Layers\":[\"l1/layer.tar\"]}]";
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(Files.newOutputStream(archive.toPath()))) {
            put(t, "manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
            put(t, "cfg.json", "{\"config\":{\"Env\":[\"TIBCO_HOME=/opt/tibco\"]}}".getBytes(StandardCharsets.UTF_8));
            put(t, "l1/layer.tar", layer(image));
        }
    }

    private CheckImageMojo mojo(boolean failOnError) throws ReflectiveOperationException {
        CheckImageMojo m = new CheckImageMojo();
        set(m, "ear", ear);
        set(m, "imageArchive", archive);
        set(m, "jsonReport", report);
        set(m, "failOnError", failOnError);
        set(m, "tempDir", folder.getRoot());
        return m;
    }

    private static void set(CheckImageMojo m, String name, Object value) throws ReflectiveOperationException {
        Field f = CheckImageMojo.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(m, value);
    }

    private JsonNode jsonReport() throws IOException {
        return new ObjectMapper().readTree(report);
    }

    @Test
    public void incompleteImageFailsTheBuildAndWritesTheReport() throws Exception {
        saveImage();
        MojoFailureException e = assertThrows(MojoFailureException.class, mojo(true)::execute);
        assertTrue(e.getMessage().contains("MyApp.ear"), e.getMessage());
        assertTrue(e.getMessage().contains("error(s)"), e.getMessage());
        JsonNode json = jsonReport();
        assertEquals("FAIL", json.at("/summary/result").asText());
        assertTrue(json.toString().contains("plugin.bwmq"), "the missing IBM MQ palette is in the report");
    }

    @Test
    public void failOnErrorFalseOnlyLogsTheProblems() throws Exception {
        saveImage();
        mojo(false).execute();
        assertEquals("FAIL", jsonReport().at("/summary/result").asText());
    }

    @Test
    public void contributionZipOfTheMissingPluginIsPickedUpFromTheContribsDir() throws Exception {
        // the container layout: the startup scripts are what install the contributions
        image.put("scripts/start.sh", new byte[0]);
        image.put("scripts/artifactshandler.sh", new byte[0]);
        saveImage();
        File contribs = folder.newFolder("contribs");
        Files.write(new File(contribs, "bwmq.zip").toPath(), TestFiles.zip(TestFiles.entries(
                "palettes/bwmqPlugin.jar", TestFiles.zip(TestFiles.entries(
                        "com/tibco/plugin/bwmq/QueueListenerActivity.class", "x",
                        "com/tibco/plugin/bwmq/BWMQ.aepalette",
                        TestFiles.palette("plugin.bwmq", "7.8.0.5", "plugin.bwmq.QueueListenerResource"))))));
        CheckImageMojo m = mojo(false);
        set(m, "contribsDir", contribs);
        m.execute();
        JsonNode plugin = null;
        for (JsonNode p : jsonReport().get("plugins")) {
            if ("plugin.bwmq".equals(p.get("palette").asText())) {
                plugin = p;
            }
        }
        assertTrue(plugin != null, "plugin.bwmq listed");
        assertEquals("OK", plugin.get("status").asText());
    }

    @Test
    public void anEarWithNoRequirementsPasses() throws Exception {
        File empty = folder.newFile("Empty.ear");
        Files.write(empty.toPath(), TestFiles.zip(TestFiles.entries("TIBCO.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<application xmlns=\"http://www.tibco.com/xmlns/ApplicationManagement\"/>")));
        saveImage();
        CheckImageMojo m = mojo(true);
        set(m, "ear", empty);
        m.execute();
        assertEquals("PASS", jsonReport().at("/summary/result").asText());
    }

    @Test
    public void skipDoesNothing() throws Exception {
        CheckImageMojo m = mojo(true);
        set(m, "skipImageCheck", true);
        m.execute();
        assertTrue(!report.exists(), "no report when skipped");
    }
}
