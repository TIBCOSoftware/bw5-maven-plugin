package com.tibco.bw.maven.plugin.packaging;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Optional;

import static org.junit.Assert.assertEquals;

/**
 * {@code bw5:deploy-config} does not assemble the EAR, so the {@code appConfig.adapterApp} of the
 * standalone values file is read from the {@code -services.properties} a prior {@code bw5:bwear}
 * run left behind.
 */
public class ConfigureMojoAdapterAppTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File services(String content) throws Exception {
        File f = tmp.newFile("app-services.properties");
        Files.write(f.toPath(), content.getBytes(StandardCharsets.ISO_8859_1));
        return f;
    }

    @Test
    public void anAdapterServiceMeansTheEarShipsAnAdapterArchive() throws Exception {
        File f = services("bw[App.par]/enabled=true\n"
                + "adapter[App-Adapter.aar]/enabled=true\n");
        assertEquals(Optional.of(Boolean.TRUE), ConfigureMojo.shipsAdapterArchive(f));
    }

    @Test
    public void onlyProcessServicesMeansNoAdapterArchive() throws Exception {
        File f = services("bw[App.par]/enabled=true\n");
        assertEquals(Optional.of(Boolean.FALSE), ConfigureMojo.shipsAdapterArchive(f));
    }

    @Test
    public void unknownWithoutAPriorBwearRun() {
        assertEquals(Optional.empty(),
                ConfigureMojo.shipsAdapterArchive(new File(tmp.getRoot(), "missing.properties")));
    }
}
