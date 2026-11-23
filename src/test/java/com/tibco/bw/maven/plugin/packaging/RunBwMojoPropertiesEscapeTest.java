package com.tibco.bw.maven.plugin.packaging;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.Assert.assertEquals;

/**
 * Regression tests for the escaping of {@code target/bwengine.properties}. The engine reads the
 * {@code -p} file with {@link Properties} semantics, so every entry must survive a
 * {@link Properties#load} round trip. Before, only {@code :} in keys was escaped: a key with a
 * space was cut short (an {@code EnableOnStartup.Process Definition.process} entry had no
 * effect, verified on a BW 5.16 engine), and a Windows path in a value lost its backslashes.
 */
public class RunBwMojoPropertiesEscapeTest {

    private static String roundTrip(String key, String value) throws IOException {
        String line = RunBwMojo.escapeProperty(key, true) + "=" + RunBwMojo.escapeProperty(value, false);
        Properties p = new Properties();
        p.load(new ByteArrayInputStream(line.getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("exactly one entry: " + line, 1, p.size());
        return p.getProperty(key);
    }

    @Test
    public void keyWithSpacesIsKeptWhole() throws IOException {
        assertEquals("false", roundTrip("EnableOnStartup.Process Definition.process", "false"));
    }

    @Test
    public void mavenCoordinateKeyIsKeptWhole() throws IOException {
        assertEquals("/m2/MyLib-1.0.0.projlib",
            roundTrip("tibco.alias.com.example:MyLib:1.0.0:projlib", "/m2/MyLib-1.0.0.projlib"));
    }

    @Test
    public void windowsPathValueKeepsItsBackslashes() throws IOException {
        String path = "C:\\Users\\dev\\.m2\\repository\\com\\example\\MyLib-1.0.0.projlib";
        assertEquals(path, roundTrip("tibco.alias.MyLib.projlib", path));
    }

    @Test
    public void nonAsciiAndSeparatorsSurvive() throws IOException {
        assertEquals("/data/año=1#x", roundTrip("tibco.clientVar.Dir/Año=x", "/data/año=1#x"));
    }

    @Test
    public void leadingSpaceInValueSurvives() throws IOException {
        assertEquals(" padded", roundTrip("k", " padded"));
    }
}
