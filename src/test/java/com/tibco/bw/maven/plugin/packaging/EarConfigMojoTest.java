package com.tibco.bw.maven.plugin.packaging;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Without a pom, {@code bw5:ear-config} takes the version from the EAR file name. */
public class EarConfigMojoTest {

    @Test
    public void theVersionFollowsTheApplicationNameInTheFileName() {
        assertEquals("1.2.0", EarConfigMojo.versionFromFileName("MyApp-1.2.0", "MyApp"));
        assertEquals("1.0.0-SNAPSHOT", EarConfigMojo.versionFromFileName("MyApp-1.0.0-SNAPSHOT", "MyApp"));
    }

    @Test
    public void otherwiseTheVersionIsADefault() {
        assertEquals("1.0.0", EarConfigMojo.versionFromFileName("MyApp", "MyApp"));
        assertEquals("1.0.0", EarConfigMojo.versionFromFileName("MyApp-LB", "MyApp"));
        assertEquals("1.0.0", EarConfigMojo.versionFromFileName("Other-1.2.0", "MyApp"));
    }
}
