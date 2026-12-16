package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Entry points to obtain an {@link ImageFs}:
 * <ul>
 *   <li>{@link #fromDockerImage(String, Path)}: image reference known to the local Docker engine
 *       (exported with {@code docker save});</li>
 *   <li>{@link #fromArchive(Path, Path)}: tarball produced by {@code docker save};</li>
 *   <li>{@link #fromRootDirectory(Path)}: an already unpacked root file system, or {@code /} of a
 *       machine where TIBCO is installed in the standard locations.</li>
 * </ul>
 */
public final class ImageLoader {

    private ImageLoader() {
    }

    public static LoadedImage fromDockerImage(String reference, Path tempBase) throws IOException {
        pullIfMissing(reference);
        Path work = Files.createTempDirectory(tempBase, "bw5-image-");
        Path tar = work.resolve("image.tar");
        List<String> cmd = List.of("docker", "save", "-o", tar.toString(), reference);
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Process p = pb.start();
        String output;
        try (InputStream in = p.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            in.transferTo(bo);
            output = bo.toString(StandardCharsets.UTF_8).trim();
        }
        try {
            if (!p.waitFor(30, TimeUnit.MINUTES) || p.exitValue() != 0) {
                new LoadedImage(new DirectoryImageFs(work, ""), Collections.emptyMap(), List.of(), work).close();
                throw new IOException("'docker save " + reference + "' failed: " + output);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while exporting " + reference, e);
        }
        LoadedImage img = new DockerArchiveReader().read(tar, work, DockerArchiveReader.DEFAULT_INCLUDE,
                "docker image " + reference);
        Files.deleteIfExists(tar);
        return img;
    }

    /** A reference not known to the local Docker engine is pulled from its registry first. */
    private static void pullIfMissing(String reference) throws IOException {
        if (docker("image", "inspect", reference) == 0) {
            return;
        }
        if (docker("pull", reference) != 0) {
            throw new IOException("Image " + reference + " is not available locally and 'docker pull' failed");
        }
    }

    private static int docker(String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add("docker");
        Collections.addAll(cmd, args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            return p.waitFor(30, TimeUnit.MINUTES) ? p.exitValue() : -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running docker " + args[0], e);
        }
    }

    public static LoadedImage fromArchive(Path archive, Path tempBase) throws IOException {
        Path work = Files.createTempDirectory(tempBase, "bw5-image-");
        try {
            return new DockerArchiveReader().read(archive, work, DockerArchiveReader.DEFAULT_INCLUDE,
                    "image archive " + archive);
        } catch (IOException | RuntimeException e) {
            new LoadedImage(new DirectoryImageFs(work, ""), Collections.emptyMap(), List.of(), work).close();
            throw e;
        }
    }

    public static LoadedImage fromRootDirectory(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            throw new IOException("Not a directory: " + root);
        }
        return new LoadedImage(new DirectoryImageFs(root, "root directory " + root), Collections.emptyMap(),
                new ArrayList<>(), null);
    }
}
