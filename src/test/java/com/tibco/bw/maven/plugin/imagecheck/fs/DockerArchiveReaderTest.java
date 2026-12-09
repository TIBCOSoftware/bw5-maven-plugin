package com.tibco.bw.maven.plugin.imagecheck.fs;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertArrayEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertFalse;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.Test;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

public class DockerArchiveReaderTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    Path tmp;

    @Before
    public void tempDirectory() {
        tmp = folder.getRoot().toPath();
    }

    /** Builds a layer tar; a value starting with "->" is a symbolic link, null a directory. */
    private static byte[] layer(Object... kv) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(bo)) {
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (int i = 0; i < kv.length; i += 2) {
                String name = (String) kv[i];
                Object v = kv[i + 1];
                TarArchiveEntry e;
                if (v == null) {
                    e = new TarArchiveEntry(name.endsWith("/") ? name : name + "/");
                    t.putArchiveEntry(e);
                } else if (v instanceof String && ((String) v).startsWith("->")) {
                    e = new TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK);
                    e.setLinkName(((String) v).substring(2));
                    t.putArchiveEntry(e);
                } else {
                    byte[] data = String.valueOf(v).getBytes(StandardCharsets.UTF_8);
                    e = new TarArchiveEntry(name);
                    e.setSize(data.length);
                    t.putArchiveEntry(e);
                    t.write(data);
                }
                t.closeArchiveEntry();
            }
        }
        return bo.toByteArray();
    }

    private static byte[] gzip(byte[] b) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) {
            g.write(b);
        }
        return bo.toByteArray();
    }

    @Test
    public void appliesLayersWithWhiteoutsAndRecordsLinks() throws IOException {
        Path root = tmp.resolve("rootfs");
        Files.createDirectories(root);
        Map<String, String> links = new HashMap<>();
        DockerArchiveReader.applyLayer(new ByteArrayInputStream(layer(
                "opt/tibco/a.jar", "A1",
                "opt/tibco/old/x.jar", "X",
                "opt/tibco/keep/k.jar", "K",
                "etc/passwd", "ignored by the filter",
                "../../escape.txt", "normalized inside the root")), root, DockerArchiveReader.DEFAULT_INCLUDE, links);
        DockerArchiveReader.applyLayer(new ByteArrayInputStream(layer(
                "opt/tibco/a.jar", "A2",
                "opt/tibco/.wh.old", "",
                "opt/tibco/keep/.wh..wh..opq", "",
                "opt/tibco/keep/new.jar", "N",
                "opt/tibco/jre", "->jre17",
                "opt/tibco/jre17/lib/x", "J")), root, DockerArchiveReader.DEFAULT_INCLUDE, links);

        DirectoryImageFs fs = new DirectoryImageFs(root, links, "test");
        assertArrayEquals("A2".getBytes(StandardCharsets.UTF_8), fs.read("/opt/tibco/a.jar"));
        assertFalse(fs.isDirectory("/opt/tibco/old"), "whiteout removes the directory of the lower layer");
        assertEquals(List.of("new.jar"), fs.list("/opt/tibco/keep"), "opaque whiteout hides lower content");
        assertFalse(Files.exists(root.resolve("etc/passwd")));
        assertFalse(Files.exists(tmp.resolve("escape.txt")));
        assertTrue(fs.isFile("/opt/tibco/jre/lib/x"), "relative symbolic link resolved in the image");
        assertTrue(fs.list("/opt/tibco").contains("jre"));
        assertFalse(Files.exists(root.resolve("opt/tibco/jre")), "links are never created on the local disk");
    }

    @Test
    public void absoluteLinksStayInsideTheImage() throws IOException {
        Path root = tmp.resolve("rootfs");
        Files.createDirectories(root.resolve("opt/tibco/real"));
        Files.writeString(root.resolve("opt/tibco/real/f"), "inside");
        DirectoryImageFs fs = new DirectoryImageFs(root, Map.of("/opt/tibco/link", "/opt/tibco/real",
                "/opt/tibco/host", "/etc"), "test");
        assertEquals("inside", new String(fs.read("/opt/tibco/link/f"), StandardCharsets.UTF_8));
        assertFalse(fs.isFile("/opt/tibco/host/passwd"), "an absolute target is an image path, not a host path");
    }

    @Test
    public void readsDockerArchiveWithGzipLayersAndConfigEnv() throws IOException {
        byte[] l1 = gzip(layer("opt/tibco/a.jar", "A1", "scripts/start.sh", "#!/bin/sh"));
        byte[] l2 = layer("opt/tibco/a.jar", "A2");
        String config = "{\"config\":{\"Env\":[\"TIBCO_HOME=/opt/tibco\",\"PATH=/bin\"]}}";
        String manifest = "[{\"Config\":\"cfg.json\",\"RepoTags\":[\"x:1\"],\"Layers\":[\"l1/layer.tar\",\"l2/layer.tar\"]}]";
        Path archive = tmp.resolve("image.tar");
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(Files.newOutputStream(archive))) {
            put(t, "manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
            put(t, "cfg.json", config.getBytes(StandardCharsets.UTF_8));
            put(t, "l1/layer.tar", l1);
            put(t, "l2/layer.tar", l2);
        }
        Path work = tmp.resolve("work");
        Files.createDirectories(work);
        try (LoadedImage img = new DockerArchiveReader().read(archive, work, DockerArchiveReader.DEFAULT_INCLUDE, "t")) {
            assertEquals("/opt/tibco", img.env().get("TIBCO_HOME"));
            assertArrayEquals("A2".getBytes(StandardCharsets.UTF_8), img.fs().read("/opt/tibco/a.jar"));
            assertTrue(img.fs().isFile("/scripts/start.sh"));
        }
        assertFalse(Files.exists(work), "temporary root file system removed on close");
    }

    private static void put(TarArchiveOutputStream t, String name, byte[] data) throws IOException {
        TarArchiveEntry e = new TarArchiveEntry(name);
        e.setSize(data.length);
        t.putArchiveEntry(e);
        t.write(data);
        t.closeArchiveEntry();
    }
}
