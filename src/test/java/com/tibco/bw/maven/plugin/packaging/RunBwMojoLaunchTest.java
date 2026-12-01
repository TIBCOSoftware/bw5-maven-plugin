package com.tibco.bw.maven.plugin.packaging;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.model.Build;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Runs {@code bw5:run} end to end against a stand-in {@code bwengine} — a shell script that
 * records the arguments it was started with — and pins down everything the goal hands the
 * engine: the command line, {@code bwengine.properties} and the project-local
 * {@code bwengine.tra}.
 */
public class RunBwMojoLaunchTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File tibcoHome;
    private File target;
    private File src;
    private File userProps;
    private File jar;
    private File projlib;
    private MavenProject project;
    private RunBwMojo mojo;

    private static final String ENGINE_SCRIPT = "#!/bin/sh\n"
        + "for a in \"$@\"; do printf '%s\\n' \"$a\"; done > \"$PWD/engine-args.txt\"\n"
        + "echo 'BWENGINE-300002 Engine test started'\n"
        + "exit ${FAKE_EXIT:-0}\n";

    @Before
    public void setUp() throws Exception {
        Assume.assumeFalse("needs a POSIX shell for the stand-in engine",
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"));

        tibcoHome = tmp.newFolder("tibco");
        File bin = new File(tibcoHome, "bw/5.16/bin");
        assertTrue(bin.mkdirs());
        File engine = new File(bin, "bwengine");
        write(engine, ENGINE_SCRIPT);
        assertTrue(engine.setExecutable(true));
        write(new File(bin, "bwengine.tra"), "tibco.env.TIB_HOME=/opt/tibco\n"
            + "tibco.env.CUSTOM_EXT_PREPEND_CP=/opt/tibco/bw/5.16/hotfix/lib\n"
            + "java.property.user.home=/home/someone\n");

        target = tmp.newFolder("target");
        assertTrue(new File(target, "bw-lib").mkdirs());
        src = tmp.newFolder("src");
        write(new File(src, "vcrepo.dat"), "");
        write(new File(src, "Timers/Process Definition.process"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<pd:ProcessDefinition xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\">\n"
            + "  <pd:name>Timers/Process Definition.process</pd:name>\n"
            + "  <pd:starter name=\"Timer\"><pd:type>com.tibco.plugin.timer.TimerEventSource"
            + "</pd:type></pd:starter>\n</pd:ProcessDefinition>\n");
        userProps = new File(tmp.getRoot(), "user.properties");
        write(userProps, "tibco.clientVar.Port=8080\n");

        jar = new File(tmp.getRoot(), "dep-1.0.jar");
        write(jar, "jar");
        projlib = new File(tmp.getRoot(), "Lib.projlib");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(projlib.toPath()))) {
            zip.putNextEntry(new ZipEntry("/library.manifest"));
            zip.write("<library/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        project = new MavenProject();
        project.setArtifactId("demo-app");
        Build build = new Build();
        build.setDirectory(target.getAbsolutePath());
        project.setBuild(build);
        project.setArtifacts(new HashSet<>(Arrays.asList(
            artifact("dep", "1.0", "jar", jar), artifact("Lib", "2.0", "projlib", projlib))));

        mojo = configure(new RunBwMojo());
    }

    /** Points {@code m} at the stand-in installation and project built by {@link #setUp()}. */
    private <T extends RunBwMojo> T configure(T m) throws Exception {
        m.project = project;
        m.tibcoHome = tibcoHome;
        m.bwProjectPath = src;
        m.bwLibDirectory = new File(target, "bw-lib");
        set(m, "bwVersion", "5.16");
        set(m, "classpathMode", RunBwMojo.CP_MODE_LIB_DIR);
        set(m, "classpathPosition", RunBwMojo.CP_POSITION_PREPEND);
        set(m, "workingDir", target);
        set(m, "propertiesFile", userProps);
        set(m, "startupWaitSeconds", 10);
        set(m, "extraArgs", new String[] {"-t", "trace"});
        set(m, "disabledStarterTypes", Arrays.asList("TimerEventSource"));
        return m;
    }

    @Test
    public void foregroundRunHandsTheEngineTheGeneratedFiles() throws Exception {
        mojo.execute();

        assertEquals(Arrays.asList(
                "--propFile", new File(target, ".TIBCO/bwengine.tra").getAbsolutePath(),
                "-n", "demo-app",
                "-p", new File(target, "bwengine.properties").getAbsolutePath(),
                "-t", "trace",
                src.getAbsolutePath()),
            engineArgs());
        assertEquals(Arrays.asList(
                "# Generated by bw5:run - edit and set bw5.run.propertiesFile to customise",
                "tibco.alias.Lib.projlib=" + projlib.getAbsolutePath(),
                "tibco.alias.dep-1.0.jar=" + jar.getAbsolutePath(),
                "tibco.clientVar.Port=8080",
                "EnableOnStartup.Timers/Process\\ Definition.process=false"),
            sortedAliases(read(new File(target, "bwengine.properties"))));
        assertEquals(Arrays.asList(
                "tibco.env.TIB_HOME=/opt/tibco",
                "tibco.env.CUSTOM_EXT_PREPEND_CP=" + new File(target, "bw-lib").getAbsolutePath()
                    + File.pathSeparator + "/opt/tibco/bw/5.16/hotfix/lib",
                "java.property.user.home=/home/someone"),
            read(new File(target, ".TIBCO/bwengine.tra")));
    }

    @Test
    public void backgroundRunReturnsOnceTheEngineReportsItStarted() throws Exception {
        set(mojo, "background", true);

        mojo.execute();

        waitForFile(new File(target, "engine-args.txt"));
        assertEquals("demo-app", engineArgs().get(3));
    }

    @Test
    public void foregroundRunFailsWhenTheEngineExitsWithAnError() throws Exception {
        write(new File(tibcoHome, "bw/5.16/bin/bwengine"), ENGINE_SCRIPT.replace("${FAKE_EXIT:-0}", "3"));
        try {
            mojo.execute();
            fail("a failing engine must fail the build");
        } catch (MojoExecutionException e) {
            assertEquals("BW engine exited with code 3", e.getMessage());
        }
    }

    // -----------------------------------------------------------------------
    //  Extension API
    // -----------------------------------------------------------------------

    /** What a test runner extending bw5:run looks like. */
    static class ExtendingMojo extends RunBwMojo {
        Map<String, String> properties = Collections.emptyMap();
        List<String> classpath = Collections.emptyList();

        @Override
        protected Map<String, String> additionalEngineProperties() {
            return properties;
        }

        @Override
        protected List<String> additionalClasspathEntries() {
            return classpath;
        }
    }

    @Test
    public void extensionPropertiesWinOverTheUserFileButNotOverDisabledStarters() throws Exception {
        ExtendingMojo ext = configure(new ExtendingMojo());
        ext.properties = new LinkedHashMap<>();
        ext.properties.put("tibco.clientVar.Port", "9999");
        ext.properties.put("tibco.clientVar.Mode", "test");
        ext.properties.put("EnableOnStartup.Timers/Process Definition.process", "true");

        EngineLaunch launch = ext.prepareEngineLaunch();

        List<String> props = sortedAliases(read(launch.getPropertiesFile()));
        assertEquals(Arrays.asList(
                "tibco.clientVar.Port=9999",
                "tibco.clientVar.Mode=test",
                "EnableOnStartup.Timers/Process\\ Definition.process=false"),
            props.subList(3, props.size()));
    }

    @Test
    public void extensionClasspathEntriesGoInFrontWhenPrepending() throws Exception {
        ExtendingMojo ext = configure(new ExtendingMojo());
        ext.classpath = Arrays.asList("/mocks/jms-mock.jar");

        EngineLaunch launch = ext.prepareEngineLaunch();

        assertEquals("tibco.env.CUSTOM_EXT_PREPEND_CP=/mocks/jms-mock.jar" + File.pathSeparator
                + new File(target, "bw-lib").getAbsolutePath()
                + File.pathSeparator + "/opt/tibco/bw/5.16/hotfix/lib",
            read(launch.getTraFile()).get(1));
    }

    @Test
    public void additionalEntriesArePlacedByClasspathPosition() {
        List<String> base = Arrays.asList("bw-lib");
        List<String> extra = Arrays.asList("mock.jar");

        assertEquals(Arrays.asList("mock.jar", "bw-lib"),
            RunBwMojo.withAdditionalEntries(base, extra, "prepend"));
        assertEquals(Arrays.asList("bw-lib", "mock.jar"),
            RunBwMojo.withAdditionalEntries(base, extra, "append"));
        assertEquals(base, RunBwMojo.withAdditionalEntries(base, null, "prepend"));
        assertEquals(extra, RunBwMojo.withAdditionalEntries(Collections.<String>emptyList(), extra,
            "prepend"));
    }

    @Test
    public void prepareEngineLaunchGeneratesEverythingButStartsNothing() throws Exception {
        EngineLaunch launch = mojo.prepareEngineLaunch();

        assertFalse("nothing may be started", new File(target, "engine-args.txt").exists());
        assertEquals(new File(tibcoHome, "bw/5.16/bin/bwengine"), launch.getEngine());
        assertEquals(launch.getEngine().getAbsolutePath(), launch.getCommand().get(0));
        assertEquals(src.getAbsolutePath(),
            launch.getCommand().get(launch.getCommand().size() - 1));
        assertEquals(target, launch.getWorkingDir());
        assertEquals(new File(target, "bwengine.properties"), launch.getPropertiesFile());
        assertEquals(new File(target, ".TIBCO/bwengine.tra"), launch.getTraFile());
        assertTrue(launch.getPropertiesFile().isFile());
        assertTrue(launch.getTraFile().isFile());

        // What execute() runs is exactly what prepareEngineLaunch() describes.
        mojo.execute();
        assertEquals(launch.getCommand().subList(1, launch.getCommand().size()), engineArgs());
    }

    @Test
    public void startEngineReturnsTheRunningEngineAndStopEngineStopsIt() throws Exception {
        engineScript("echo 'BWENGINE-300002 Engine test started'\nexec sleep 30\n");

        Process engine = mojo.startEngineProcess(mojo.prepareEngineLaunch());
        try {
            assertTrue("the engine must still be running", engine.isAlive());
            assertEquals("demo-app", engineArgs().get(3));
        } finally {
            mojo.stopEngineProcess(engine);
        }
        assertFalse("stopEngineProcess must stop it", engine.isAlive());
    }

    @Test
    public void stopEngineKillsAnEngineThatIgnoresTermination() throws Exception {
        engineScript("trap '' TERM\necho 'BWENGINE-300002 Engine test started'\n"
            + "while :; do sleep 1; done\n");
        Process engine = mojo.startEngineProcess(mojo.prepareEngineLaunch());

        mojo.stopEngineProcess(engine, 1);

        assertFalse("an engine ignoring SIGTERM must be killed", engine.isAlive());
    }

    @Test
    public void stopEngineIgnoresMissingOrFinishedEngines() throws Exception {
        mojo.stopEngineProcess(null);
        Process done = mojo.startEngineProcess(mojo.prepareEngineLaunch());
        done.waitFor();
        mojo.stopEngineProcess(done);
        assertEquals(0, done.exitValue());
    }

    /**
     * A test runner built before the extension API reaches these members by reflection; they must
     * keep their names and signatures until it has moved over.
     */
    @Test
    public void keepsTheMembersExistingExtensionsReachByReflection() throws Exception {
        RunBwMojo.class.getDeclaredMethod("resolveEngineExecutable");
        RunBwMojo.class.getDeclaredMethod("generateEngineProperties");
        RunBwMojo.class.getDeclaredMethod("engineTraFile");
        RunBwMojo.class.getDeclaredMethod("engineClasspathEntries");
        RunBwMojo.class.getDeclaredMethod("prepareEngineTra", File.class, File.class,
            String.class, List.class, String.class);
        RunBwMojo.class.getDeclaredMethod("buildCommand", File.class, File.class, File.class);
        RunBwMojo.class.getDeclaredMethod("engineClasspathKey", String.class);
        RunBwMojo.class.getDeclaredField("propertiesFile");
        RunBwMojo.class.getDeclaredField("workingDir");
        RunBwMojo.class.getDeclaredField("classpathPosition");
        RunBwMojo.class.getDeclaredField("projectUserHome");
    }

    // -----------------------------------------------------------------------

    /** Replaces the stand-in engine's behaviour after it has recorded its arguments. */
    private void engineScript(String body) throws Exception {
        write(new File(tibcoHome, "bw/5.16/bin/bwengine"), "#!/bin/sh\n"
            + "for a in \"$@\"; do printf '%s\\n' \"$a\"; done > \"$PWD/engine-args.txt\"\n" + body);
    }

    private List<String> engineArgs() throws Exception {
        return read(new File(target, "engine-args.txt"));
    }

    /** The two alias lines come from a HashSet of artifacts: compare them in a fixed order. */
    private static List<String> sortedAliases(List<String> lines) {
        if (lines.get(1).startsWith("tibco.alias.dep")) {
            String jarLine = lines.get(1);
            lines.set(1, lines.get(2));
            lines.set(2, jarLine);
        }
        return lines;
    }

    private static void waitForFile(File f) throws InterruptedException {
        for (int i = 0; i < 50 && !f.isFile(); i++) {
            Thread.sleep(100);
        }
    }

    private static void set(RunBwMojo m, String name, Object value) throws Exception {
        Field f = RunBwMojo.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(m, value);
    }

    private static Artifact artifact(String id, String version, String type, File file) {
        DefaultArtifact a = new DefaultArtifact("com.example", id, version, Artifact.SCOPE_COMPILE,
            type, null, new DefaultArtifactHandler(type));
        a.setFile(file);
        return a;
    }

    private static void write(File f, String content) throws Exception {
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> read(File f) throws Exception {
        return Files.readAllLines(f.toPath(), StandardCharsets.ISO_8859_1);
    }
}
