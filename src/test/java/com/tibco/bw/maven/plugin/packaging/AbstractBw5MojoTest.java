package com.tibco.bw.maven.plugin.packaging;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the shared BW source-directory resolution used by every goal, so the
 * {@code bwProjectPath} property is honored consistently across all mojos.
 */
public class AbstractBw5MojoTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Minimal concrete subclass to exercise the protected resolver. */
    private static final class TestMojo extends AbstractBw5Mojo {
        @Override public void execute() { /* no-op */ }

        void setDirs(File projectPath, File sourcesDir) {
            this.bwProjectPath = projectPath;
            this.bwSourcesDirectory = sourcesDir;
        }

        void setArtifacts(Artifact... artifacts) {
            MavenProject mavenProject = new MavenProject();
            mavenProject.setArtifacts(new HashSet<>(Arrays.asList(artifacts)));
            this.project = mavenProject;
        }

        List<Artifact> projlibs(boolean includeTestScope) {
            return getProjectlibDependencies(includeTestScope);
        }

        List<Artifact> jars(boolean includeTestScope) {
            return getJarDependencies(includeTestScope);
        }
    }

    private static Artifact artifact(String artifactId, String type, String scope) {
        return new DefaultArtifact("com.example", artifactId, "1.0.0", scope, type, null,
            new DefaultArtifactHandler(type));
    }

    @Test
    public void testScopedProjlibsAreOptIn() {
        Artifact compileProjlib = artifact("compile-lib", "projlib", Artifact.SCOPE_COMPILE);
        Artifact testProjlib = artifact("test-lib", "projlib", Artifact.SCOPE_TEST);
        TestMojo mojo = new TestMojo();
        mojo.setArtifacts(compileProjlib, testProjlib);

        assertEquals(1, mojo.projlibs(false).size());
        assertTrue(mojo.projlibs(false).contains(compileProjlib));
        assertEquals(2, mojo.projlibs(true).size());
        assertTrue(mojo.projlibs(true).contains(testProjlib));
    }

    @Test
    public void testScopedJarsAreOptInAndProvidedJarsStayExcluded() {
        Artifact compileJar = artifact("compile-jar", "jar", Artifact.SCOPE_COMPILE);
        Artifact testJar = artifact("test-jar", "jar", Artifact.SCOPE_TEST);
        Artifact providedJar = artifact("provided-jar", "jar", Artifact.SCOPE_PROVIDED);
        TestMojo mojo = new TestMojo();
        mojo.setArtifacts(compileJar, testJar, providedJar);

        assertEquals(1, mojo.jars(false).size());
        assertTrue(mojo.jars(false).contains(compileJar));
        assertEquals(2, mojo.jars(true).size());
        assertTrue(mojo.jars(true).contains(testJar));
        assertFalse(mojo.jars(true).contains(providedJar));
    }

    @Test
    public void usesStagedSourcesWhenPresent() throws Exception {
        File project = tmp.newFolder("bwproject");
        File staged = tmp.newFolder("target", "bw-src"); // exists
        TestMojo m = new TestMojo();
        m.setDirs(project, staged);
        assertEquals(staged, m.getEffectiveSourceDir());
    }

    @Test
    public void fallsBackToProjectPathWhenNoStagedSources() throws Exception {
        File project = tmp.newFolder("bwproject2");
        File staged = new File(tmp.getRoot(), "target/bw-src-missing"); // does NOT exist
        TestMojo m = new TestMojo();
        m.setDirs(project, staged);
        assertEquals(project, m.getEffectiveSourceDir());
    }

    @Test
    public void fallsBackToProjectPathWhenStagedDirIsNull() throws Exception {
        File project = tmp.newFolder("bwproject3");
        TestMojo m = new TestMojo();
        m.setDirs(project, null);
        assertEquals(project, m.getEffectiveSourceDir());
    }

    // -----------------------------------------------------------------------
    //  resolveBwSourceDir — auto-detect the BW project root (vcrepo.dat)
    // -----------------------------------------------------------------------

    @Test
    public void usesProjectPathWhenItHasVcrepo() throws Exception {
        File project = tmp.newFolder("proj-with-vcrepo");
        new File(project, "vcrepo.dat").createNewFile();
        TestMojo m = new TestMojo();
        m.setDirs(project, null);
        assertEquals(project, m.resolveBwSourceDir());
    }

    @Test
    public void autoDetectsBwProjectUnderSrcMainTibco() throws Exception {
        // pom at module root; real BW project under src/main/tibco/<name> (has vcrepo.dat)
        File moduleRoot = tmp.newFolder("module");
        File bwProject = new File(moduleRoot, "src/main/tibco/MyApp");
        assertTrue(bwProject.mkdirs());
        new File(bwProject, "vcrepo.dat").createNewFile();
        TestMojo m = new TestMojo();
        m.setDirs(moduleRoot, null);
        assertEquals(bwProject.getCanonicalFile(), m.resolveBwSourceDir().getCanonicalFile());
    }

    @Test
    public void returnsProjectPathWhenNoVcrepoAnywhere() throws Exception {
        File moduleRoot = tmp.newFolder("module-none");
        new File(moduleRoot, "src/main/bw").mkdirs(); // no vcrepo.dat
        TestMojo m = new TestMojo();
        m.setDirs(moduleRoot, null);
        assertEquals(moduleRoot, m.resolveBwSourceDir());
    }
}
