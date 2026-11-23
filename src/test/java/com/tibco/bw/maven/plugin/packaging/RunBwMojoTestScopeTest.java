package com.tibco.bw.maven.plugin.packaging;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for test-scoped dependencies in {@code bw5:run}: a BW testing framework or mocks
 * delivered as {@code <scope>test</scope>} projlibs and JARs.
 *
 * <p>Two things must hold. With {@code bw5.run.includeTestScope} the engine gets their aliases
 * and classpath, staged apart from {@code bw-lib}, which the EAR is built from. And without it,
 * a test-scoped projlib that {@code bw5:designer-setup} recorded in {@code .designtimelibs} must
 * still get its alias — the engine refuses to start when any name listed there is undefined
 * ({@code BWENGINE-100088}), and the file keeps the entry once it is there.</p>
 */
public class RunBwMojoTestScopeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String TEST_LIB_COORD = "com.example.testing:TestFramework:1.0.0:projlib";

    private Artifact artifact(String artifactId, String type, String scope) throws IOException {
        DefaultArtifact a = new DefaultArtifact("com.example.testing", artifactId, "1.0.0", scope,
            type, null, new DefaultArtifactHandler(type));
        File f = tmp.newFile(artifactId + "." + type);
        Files.write(f.toPath(), artifactId.getBytes(StandardCharsets.UTF_8));
        a.setFile(f);
        return a;
    }

    /** A mojo over a project whose BW sources declare the test framework in .designtimelibs. */
    private RunBwMojo mojo(boolean includeTestScope, Artifact... artifacts) throws Exception {
        File src = tmp.newFolder("bw-src");
        Files.write(new File(src, ".designtimelibs").toPath(),
            ("#Design time libraries\n0=" + TEST_LIB_COORD.replace(":", "\\:") + "\\=\n")
                .getBytes(StandardCharsets.ISO_8859_1));

        RunBwMojo mojo = new RunBwMojo();
        MavenProject project = new MavenProject();
        project.setArtifacts(new HashSet<>(Arrays.asList(artifacts)));
        mojo.project = project;
        mojo.bwSourcesDirectory = src;
        Field flag = RunBwMojo.class.getDeclaredField("includeTestScope");
        flag.setAccessible(true);
        flag.setBoolean(mojo, includeTestScope);
        return mojo;
    }

    @Test
    public void designtimeTestLibIsAliasedEvenWithoutIncludeTestScope() throws Exception {
        Artifact testLib = artifact("TestFramework", "projlib", Artifact.SCOPE_TEST);
        Artifact appLib = artifact("AppLib", "projlib", Artifact.SCOPE_COMPILE);

        Map<String, String> aliases = mojo(false, testLib, appLib).aliasEntries();

        assertEquals("the .designtimelibs name must be defined or the engine will not start",
            testLib.getFile().getAbsolutePath(), aliases.get("tibco.alias." + TEST_LIB_COORD));
        assertFalse("the test library is otherwise left out",
            aliases.containsKey("tibco.alias.TestFramework.projlib"));
        assertTrue(aliases.containsKey("tibco.alias.AppLib.projlib"));
    }

    @Test
    public void includeTestScopeAliasesTestProjlibsAndJars() throws Exception {
        Artifact testLib = artifact("TestFramework", "projlib", Artifact.SCOPE_TEST);
        Artifact testJar = artifact("test-support", "jar", Artifact.SCOPE_TEST);

        Map<String, String> aliases = mojo(true, testLib, testJar).aliasEntries();

        assertTrue(aliases.containsKey("tibco.alias.TestFramework.projlib"));
        assertTrue(aliases.containsKey("tibco.alias.test-support-1.0.0.jar"));
    }

    @Test
    public void testScopedJarsAreLeftOutByDefault() throws Exception {
        Artifact testJar = artifact("test-support", "jar", Artifact.SCOPE_TEST);

        assertFalse(mojo(false, testJar).aliasEntries()
            .containsKey("tibco.alias.test-support-1.0.0.jar"));
    }

    // -----------------------------------------------------------------------
    //  target/bw-test-lib staging (classpathMode=libDir)
    // -----------------------------------------------------------------------

    @Test
    public void stagingCopiesTheTestArtifactsUnderTheirVersionedNames() throws Exception {
        File dir = new File(tmp.getRoot(), "bw-test-lib");

        assertTrue(RunBwMojo.stageTestDependencies(Arrays.asList(
            artifact("TestFramework", "projlib", Artifact.SCOPE_TEST),
            artifact("test-support", "jar", Artifact.SCOPE_TEST)), dir));

        assertTrue(new File(dir, "TestFramework-1.0.0.projlib").isFile());
        assertTrue(new File(dir, "test-support-1.0.0.jar").isFile());
    }

    /** A dependency dropped from the POM must not stay on the engine classpath. */
    @Test
    public void stagingRemovesArtifactsLeftFromAPreviousRun() throws Exception {
        File dir = tmp.newFolder("bw-test-lib");
        File stale = new File(dir, "old-mock-0.9.jar");
        Files.write(stale.toPath(), new byte[] {1});

        RunBwMojo.stageTestDependencies(Collections.singletonList(
            artifact("test-support", "jar", Artifact.SCOPE_TEST)), dir);

        assertFalse(stale.exists());
    }

    @Test
    public void stagingNothingReportsThatNothingWasStaged() throws Exception {
        assertFalse(RunBwMojo.stageTestDependencies(Collections.emptyList(),
            new File(tmp.getRoot(), "bw-test-lib")));
    }

    // -----------------------------------------------------------------------
    //  Both goals must resolve the test scope, or there is nothing to include
    // -----------------------------------------------------------------------

    private static String resolutionOf(String goal) throws IOException {
        InputStream in = RunBwMojoTestScopeTest.class.getResourceAsStream("/META-INF/maven/plugin.xml");
        assertNotNull("plugin.xml is generated at process-classes — run this through Maven", in);
        String xml;
        try {
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
        Matcher m = Pattern.compile("<goal>" + goal + "</goal>.*?<requiresDependencyResolution>"
            + "([^<]*)</requiresDependencyResolution>", Pattern.DOTALL).matcher(xml);
        assertTrue(goal + " must declare its dependency resolution", m.find());
        return m.group(1);
    }

    @Test
    public void runAndDesignerSetupResolveTheTestScope() throws Exception {
        assertEquals("test", resolutionOf("run"));
        assertEquals("test", resolutionOf("designer-setup"));
    }

    /** Packaging goals must keep excluding test dependencies from the EAR. */
    @Test
    public void packagingGoalsDoNotResolveTheTestScope() throws Exception {
        assertEquals("compile+runtime", resolutionOf("bwear"));
        assertEquals("compile+runtime", resolutionOf("resolve-dependencies"));
    }
}
