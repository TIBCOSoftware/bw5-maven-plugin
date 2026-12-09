package com.tibco.bw.maven.plugin.imagecheck.image;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertFalse;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public class JdkClassesTest {

    @Test
    public void fallsBackToTheCheckerJvmWithoutImageJre() throws IOException {
        try (JdkClasses jdk = JdkClasses.open(null, null)) {
            assertFalse(jdk.fromImage());
            assertTrue(jdk.has("java.lang.String"));
            assertTrue(jdk.has("java.sql.Driver"), "platform modules are visible");
            assertFalse(jdk.has("com.acme.Nope"));
        }
    }

    /** Uses a TIBCO JRE 17 when the machine has one (skipped otherwise). */
    @Test
    public void readsTheJavaRuntimeOfTheImage() throws IOException {
        Path jre = Path.of(System.getProperty("bw5.test.jre", "/opt/tibco/tibcojre64/17"));
        assumeTrue(Files.isRegularFile(jre.resolve("lib/jrt-fs.jar")), "no JRE 17 at " + jre);
        try (JdkClasses jdk = JdkClasses.open(jre, "/opt/tibco/tibcojre64/17")) {
            assertTrue(jdk.fromImage(), jdk.description());
            assertTrue(jdk.has("java.util.Date"));
            assertFalse(jdk.has("javax.xml.bind.DatatypeConverter"), "JAXB was removed from the JDK in Java 11");
            assertFalse(jdk.has("sun.misc.BASE64Encoder"), "removed in Java 9");
        }
    }
}
