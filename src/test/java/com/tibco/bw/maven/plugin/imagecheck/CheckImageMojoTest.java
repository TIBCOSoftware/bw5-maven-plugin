package com.tibco.bw.maven.plugin.imagecheck;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertThrows;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Field;

import org.apache.maven.plugin.MojoExecutionException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CheckImageMojoTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static void set(CheckImageMojo m, String name, Object value) throws ReflectiveOperationException {
        Field f = CheckImageMojo.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(m, value);
    }

    @Test
    public void failsClearlyWhenTheEarDoesNotExist() throws Exception {
        CheckImageMojo m = new CheckImageMojo();
        set(m, "ear", new File(folder.getRoot(), "missing.ear"));
        MojoExecutionException e = assertThrows(MojoExecutionException.class, m::execute);
        assertTrue(e.getMessage().contains("EAR to check not found"), e.getMessage());
    }

    @Test
    public void rejectsAContribsDirThatIsNotADirectory() throws Exception {
        File ear = folder.newFile("a.ear");
        CheckImageMojo m = new CheckImageMojo();
        set(m, "ear", ear);
        set(m, "image", "any:image");
        set(m, "contribsDir", folder.newFile("not-a-dir"));
        MojoExecutionException e = assertThrows(MojoExecutionException.class, m::execute);
        assertTrue(e.getMessage().contains("not a directory"), e.getMessage());
    }

    @Test
    public void rejectsMissingOrMultipleImageSources() throws Exception {
        File ear = folder.newFile("b.ear");
        CheckImageMojo m = new CheckImageMojo();
        set(m, "ear", ear);
        MojoExecutionException e = assertThrows(MojoExecutionException.class, m::execute);
        assertTrue(e.getMessage().contains("Exactly one"), e.getMessage());
    }
}
