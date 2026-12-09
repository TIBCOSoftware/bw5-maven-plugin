package com.tibco.bw.maven.plugin.imagecheck.check;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertFalse;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertNotNull;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import com.tibco.bw.maven.plugin.imagecheck.ImageChecker;
import com.tibco.bw.maven.plugin.imagecheck.TestFiles;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarAnalyzerTest;
import com.tibco.bw.maven.plugin.imagecheck.report.Report;
import com.tibco.bw.maven.plugin.imagecheck.report.Report.Severity;
import com.tibco.bw.maven.plugin.imagecheck.report.Report.Status;

/**
 * End to end: the sample EAR of {@link EarAnalyzerTest} against synthetic images with the two
 * supported layouts (standard installation, BW5 container base image plus artifacts).
 */
public class CheckerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    Path tmp;

    Path root;
    Path ear;

    static final String TRA = "tibco.env.PSP=:\n"
            + "tibco.env.TPCL_HOME=/opt/tibco/tpcl/5.13\n"
            + "tibco.env.BW_HOME=/opt/tibco/bw/5.16\n"
            + "tibco.env.BW_PLUGINS_HOME=/opt/tibco/bw/plugins\n"
            + "tibco.env.TIB_JAVA_HOME=/opt/tibco/tibcojre64/17\n"
            + "tibco.env.CUSTOM_EXT_PREPEND_CP=%BW_HOME%/hotfix/lib\n"
            + "tibco.env.STD_EXT_CP %BW_HOME%/lib:%BW_PLUGINS_HOME%/lib:%BW_PLUGINS_HOME%/lib/palettes:%TPCL_HOME%/lib\n"
            + "tibco.class.path.extended %CUSTOM_EXT_PREPEND_CP%:%STD_EXT_CP%:%CUSTOM_EXT_APPEND_CP%\n";

    @Before
    public void baseInstallation() throws IOException {
        tmp = folder.getRoot().toPath();
        root = tmp.resolve("rootfs");
        write("/opt/tibco/bw/5.16/bin/bwengine.tra", TRA.getBytes(StandardCharsets.ISO_8859_1));
        byte[] engine = TestFiles.zip(TestFiles.entries(
                "com/tibco/pe/core/LoopGroup.class", "x",
                "com/tibco/plugin/java/JavaActivity.class", "x",
                "com/tibco/plugin/java/JavaMethodActivity.class", "x",
                "process.aepalette", "<palette name=\"ae.process.palette\" version=\"5.16.1\">"
                        + "<palette.objectfactory type=\"ae.process.group\"/></palette>",
                "java.aepalette", TestFiles.palette("ae.palette.java.palette", "5.16.1", "ae.javapalette.javaActivity",
                        "ae.activities.JavaMethodActivity", "ae.shared.JavaGlobalServiceAgent"),
                "jdbc.aepalette", TestFiles.palette("ae.palette.JDBCpalette", "5.16.1", "ae.shared.JDBCSharedResource"),
                "jms.aepalette", TestFiles.palette("ae.palette.JMS.palette", "5.16.1", "ae.shared.JMSConnectionKey")));
        write("/opt/tibco/bw/5.16/lib/plugins.jar", engine);
        write("/opt/tibco/tpcl/5.13/lib/ojdbc.jar", TestFiles.jarWithClasses("oracle.jdbc.OracleDriver"));
        ear = tmp.resolve("MyApp.ear");
        Files.write(ear, EarAnalyzerTest.sampleEar());
    }

    private void write(String imagePath, byte[] content) throws IOException {
        Path p = root.resolve(imagePath.substring(1));
        Files.createDirectories(p.getParent());
        Files.write(p, content);
    }

    private static byte[] mqPluginJar() {
        return TestFiles.zip(TestFiles.entries(
                "com/tibco/plugin/bwmq/QueueListenerActivity.class", "x",
                "com/tibco/plugin/bwmq/BWMQ.aepalette",
                TestFiles.palette("plugin.bwmq", "7.8.0.5", "plugin.bwmq.QueueListenerResource")));
    }

    private Report run(Path artifacts) throws IOException {
        ImageChecker.Options o = new ImageChecker.Options();
        o.rootDirectory = root;
        o.ear = ear;
        o.artifactsDir = artifacts;
        return new ImageChecker().run(o);
    }

    private static List<String> errors(Report r) {
        return r.findings.stream().filter(f -> f.severity == Severity.ERROR).map(f -> f.message)
                .collect(Collectors.toList());
    }

    private static Report.PluginItem plugin(Report r, String palette) {
        return r.plugins.stream().filter(p -> palette.equals(p.palette)).findFirst().orElse(null);
    }

    private static Report.JavaClassItem javaClass(Report r, String name) {
        return r.javaClasses.stream().filter(j -> name.equals(j.className)).findFirst().orElse(null);
    }

    @Test
    public void standardLayoutReportsWhatIsMissingAndWhatIsNotUsed() throws IOException {
        write("/opt/tibco/bw/plugins/lib/palettes/kafka.jar", TestFiles.zip(TestFiles.entries("k.aepalette",
                TestFiles.palette("ae.palette.kafka.palette", "5.0.1", "ae.shared.KafkaConnection"))));

        Report r = run(null);

        assertEquals("standard", r.image.layout);
        assertEquals("FAIL", r.summary.result);
        Report.PluginItem mq = plugin(r, "plugin.bwmq");
        assertEquals(Status.MISSING, mq.status);
        assertEquals("IBM MQ", mq.name, "missing plugin named from the reference catalog");
        assertEquals(Status.NOT_USED, plugin(r, "ae.palette.kafka.palette").status);

        assertEquals(Status.MISSING, r.adapters.get(0).status);
        assertEquals(Status.OK, javaClass(r, "oracle.jdbc.OracleDriver").status);
        assertEquals(Status.OK, javaClass(r, "com.acme.Util").status);
        assertTrue(javaClass(r, "com.acme.Util").providedBy.contains("lib.zip"));
        assertEquals(Status.MISSING, javaClass(r, "com.acme.Global").status);
        assertEquals("Java runtime", javaClass(r, "java.util.Date").providedBy);
        assertTrue(javaClass(r, "com.tibco.bw.maven.plugin.imagecheck.fixture.SampleJavaCode$Helper").providedBy
                .startsWith("EAR (compiled"), "class compiled into the EAR (custom function) satisfies the Java Code");

        List<String> errors = errors(r);
        assertTrue(errors.stream().anyMatch(e -> e.startsWith("Plugin IBM MQ (palette plugin.bwmq) is not installed")),
                errors.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("saved by Designer without their palette")), errors.toString());
        assertTrue(errors.stream().anyMatch(e -> e.startsWith("Adapter adb needed by MyApp.aar is not installed")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("Java Global Instance class com.acme.Global")));
        assertEquals(4, errors.size(), errors.toString());
        assertTrue(r.findings.stream().anyMatch(f -> f.severity == Severity.WARNING
                && f.message.contains("jndi context factory")), "unresolvable JNDI factory reported as warning");
    }

    @Test
    public void standardLayoutPassesWhenEverythingIsInstalled() throws IOException {
        write("/opt/tibco/bw/plugins/lib/palettes/bwmqPlugin.jar", mqPluginJar());
        write("/opt/tibco/adapter/adadb/7.3/bin/adbagent", new byte[0]);
        write("/opt/tibco/tpcl/5.13/lib/global.jar", TestFiles.jarWithClasses("com.acme.Global"));
        // The EAR still contains an activity saved without its palette: only that error remains.
        Report r = run(null);
        assertEquals(1, errors(r).size(), errors(r).toString());
        assertEquals(Status.OK, plugin(r, "plugin.bwmq").status);
        assertEquals("7.8.0.5", plugin(r, "plugin.bwmq").installedVersion);
        assertEquals(Status.OK, r.adapters.get(0).status);
        assertEquals("7.3", r.adapters.get(0).installedVersion);
    }

    @Test
    public void containerLayoutInstallsContributionsLikeTheStartupScripts() throws IOException {
        write("/scripts/start.sh", new byte[0]);
        write("/scripts/artifactshandler.sh", new byte[0]);
        Path artifacts = tmp.resolve("artifacts");
        Path mq = artifacts.resolve("contribs/mq");
        Files.createDirectories(mq);
        Files.writeString(mq.resolve("contribution.json"),
                "{\"tag\":\"7.8.0-tci-2.0\",\"imageId\":\"bw5-plugin-mq\",\"supplement\":{\"required\":true,"
                        + "\"filePaths\":[{\"name\":\"client\",\"destination\":\"/opt/tibco/tpcl/5.13/lib/\"}]}}");
        Files.write(mq.resolve("mq.zip"), TestFiles.zip(TestFiles.entries(
                "palettes/bwmqPlugin.jar", mqPluginJar(),
                "plugins_temp/mq/lib/mq-extra.jar", TestFiles.jarWithClasses("com.acme.MqExtra"))));
        Path adb = artifacts.resolve("contribs/adb");
        Files.createDirectories(adb);
        Files.writeString(adb.resolve("contribution.json"), "{\"tag\":\"7.3.2\",\"imageId\":\"bw5-adapter-adb\"}");
        Files.write(adb.resolve("adb.zip"), TestFiles.zip(TestFiles.entries("adadb/7.3/bin/adbagent", "")));
        Path supp = artifacts.resolve("supplements/mq");
        Files.createDirectories(supp);
        Files.write(supp.resolve("global.jar"), TestFiles.jarWithClasses("com.acme.Global"));

        Report r = run(artifacts);

        assertEquals("bw5ce", r.image.layout);
        assertEquals("adb", r.image.appAdapterName);
        assertEquals(Status.OK, plugin(r, "plugin.bwmq").status);
        assertTrue(plugin(r, "plugin.bwmq").providedBy.contains("contribution mq"));
        assertEquals(Status.OK, r.adapters.get(0).status);
        assertEquals("contribution adb", r.adapters.get(0).source);
        Report.JavaClassItem global = javaClass(r, "com.acme.Global");
        assertEquals(Status.OK, global.status, "supplement redirected to addons jars, then copied to tpcl lib");
        assertTrue(global.providedBy.startsWith("/opt/tibco/tpcl/5.13/lib/global.jar"), global.providedBy);
        assertTrue(r.image.classpath.stream().anyMatch(c -> c.startsWith("/opt/tibco/bw/plugins/mq/lib")),
                "plugins/<x>/lib prepended like trautils.sh: " + r.image.classpath);
        assertEquals(1, errors(r).size(), "only the activity saved without palette: " + errors(r));
    }

    @Test
    public void containerLayoutFlagsMissingRequiredSupplementAndAdapterNotStarted() throws IOException {
        write("/scripts/start.sh", new byte[0]);
        write("/scripts/artifactshandler.sh", new byte[0]);
        write("/opt/tibco/adapter/adadb/7.3/bin/adbagent", new byte[0]);
        Path artifacts = tmp.resolve("artifacts");
        Path mq = artifacts.resolve("contribs/mq");
        Files.createDirectories(mq);
        Files.writeString(mq.resolve("contribution.json"),
                "{\"imageId\":\"bw5-plugin-mq\",\"supplement\":{\"required\":true}}");
        Files.write(mq.resolve("mq.zip"), TestFiles.zip(TestFiles.entries("palettes/bwmqPlugin.jar", mqPluginJar())));

        Report r = run(artifacts);

        List<String> errors = errors(r);
        assertTrue(errors.stream().anyMatch(e -> e.contains("declares its supplement as required")), errors.toString());
        assertEquals(Status.OK, r.adapters.get(0).status, "adapter pre-installed in the standard location");
        assertTrue(r.findings.stream().anyMatch(f -> f.severity == Severity.WARNING
                && f.message.contains("APP_ADAPTER_NAME=adb")), "no contribution sets APP_ADAPTER_NAME");
        assertNotNull(plugin(r, "plugin.bwmq"));
        assertFalse(r.image.contributions.isEmpty());
    }

    @Test
    public void contributionZipsFromAPathAreInstalledWithoutDescriptor() throws IOException {
        Path zips = tmp.resolve("zips");
        Files.createDirectories(zips);
        Files.write(zips.resolve("bwpluginmq_7.8.0.zip"), TestFiles.zip(TestFiles.entries(
                "palettes/bwmqPlugin.jar", mqPluginJar(),
                "plugins_temp/mq/lib/mq-extra.jar", TestFiles.jarWithClasses("com.acme.MqExtra"))));
        Files.write(zips.resolve("adadb_7.3.2.zip"), TestFiles.zip(TestFiles.entries("adadb/7.3/bin/adbagent", "")));
        ImageChecker.Options o = new ImageChecker.Options();
        o.rootDirectory = root;
        o.ear = ear;
        o.contribZips.add(zips.resolve("adadb_7.3.2.zip"));
        o.contribZips.add(zips.resolve("bwpluginmq_7.8.0.zip"));

        Report r = new ImageChecker().run(o);

        assertEquals(Status.OK, plugin(r, "plugin.bwmq").status);
        assertTrue(plugin(r, "plugin.bwmq").providedBy.contains("contribution bwpluginmq_7.8.0"));
        assertEquals(Status.OK, r.adapters.get(0).status);
        assertEquals("adb", r.image.appAdapterName);
        assertTrue(r.image.contributions.stream().anyMatch(c -> c.startsWith("adadb_7.3.2") && c.contains("adapter")),
                r.image.contributions.toString());
        assertTrue(r.image.classpath.stream().anyMatch(c -> c.startsWith("/opt/tibco/bw/plugins/mq/lib")),
                r.image.classpath.toString());
    }
}
