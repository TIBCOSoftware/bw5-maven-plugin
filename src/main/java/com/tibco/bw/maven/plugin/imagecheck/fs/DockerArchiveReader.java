package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Reads an image archive produced by {@code docker save} (Docker format with {@code manifest.json},
 * or OCI layout with {@code index.json}) and materializes the merged root file system of the
 * image in a local directory, applying the layers in order with their whiteouts.
 *
 * <p>Only paths accepted by the include filter are written (by default the TIBCO tree and the
 * start-up artifacts); everything else of the image is irrelevant for the check. Symbolic links
 * are recorded rather than created, see {@link DirectoryImageFs}.</p>
 */
public final class DockerArchiveReader {

    /** Top-level directories extracted by default. */
    public static final Predicate<String> DEFAULT_INCLUDE = p ->
            ImageFs.isUnder(p, "/opt") || ImageFs.isUnder(p, "/app") || ImageFs.isUnder(p, "/resources")
                    || ImageFs.isUnder(p, "/scripts");

    private static final String WHITEOUT_PREFIX = ".wh.";
    private static final String OPAQUE_WHITEOUT = ".wh..wh..opq";

    private final ObjectMapper json = new ObjectMapper();

    /**
     * @param archive tar written by {@code docker save}
     * @param workDir empty directory that receives the root file system (in {@code rootfs/})
     * @param include filter on image paths
     */
    public LoadedImage read(Path archive, Path workDir, Predicate<String> include, String description)
            throws IOException {
        Path rootfs = workDir.resolve("rootfs");
        Files.createDirectories(rootfs);
        List<String> notes = new ArrayList<>();
        Map<String, String> links = new HashMap<>();
        Map<String, String> env;

        try (TarFile outer = new TarFile(archive.toFile())) {
            Map<String, TarArchiveEntry> entries = new HashMap<>();
            for (TarArchiveEntry e : outer.getEntries()) {
                entries.put(stripDot(e.getName()), e);
            }
            ImageManifest manifest = readManifest(outer, entries, notes);
            env = readEnv(outer, entries, manifest.config);
            for (String layer : manifest.layers) {
                TarArchiveEntry le = entries.get(layer);
                if (le == null) {
                    throw new IOException("Layer " + layer + " listed in the manifest is not in " + archive);
                }
                try (InputStream raw = outer.getInputStream(le)) {
                    applyLayer(decompress(raw, layer), rootfs, include, links);
                }
            }
        }
        if (!links.isEmpty()) {
            notes.add(links.size() + " symbolic links resolved virtually");
        }
        return new LoadedImage(new DirectoryImageFs(rootfs, links, description), env, notes, workDir);
    }

    private static final class ImageManifest {
        String config;
        final List<String> layers = new ArrayList<>();
    }

    private ImageManifest readManifest(TarFile outer, Map<String, TarArchiveEntry> entries, List<String> notes)
            throws IOException {
        ImageManifest m = new ImageManifest();
        TarArchiveEntry docker = entries.get("manifest.json");
        if (docker != null) {
            JsonNode root = readJson(outer, docker);
            if (!root.isArray() || root.size() == 0) {
                throw new IOException("manifest.json does not describe any image");
            }
            if (root.size() > 1) {
                notes.add("Archive contains " + root.size() + " images; the first one is checked");
            }
            JsonNode img = root.get(0);
            m.config = img.path("Config").asText(null);
            for (JsonNode l : img.path("Layers")) {
                m.layers.add(stripDot(l.asText()));
            }
            return m;
        }
        TarArchiveEntry index = entries.get("index.json");
        if (index == null) {
            throw new IOException("Not an image archive: neither manifest.json nor index.json found");
        }
        JsonNode node = readJson(outer, index);
        // Follow nested indexes (multi-platform) down to an image manifest; prefer linux/amd64.
        for (int depth = 0; depth < 5; depth++) {
            JsonNode manifests = node.path("manifests");
            if (!manifests.isArray() || manifests.size() == 0) {
                break;
            }
            JsonNode chosen = manifests.get(0);
            for (JsonNode d : manifests) {
                if ("amd64".equals(d.path("platform").path("architecture").asText())
                        && "linux".equals(d.path("platform").path("os").asText())) {
                    chosen = d;
                    break;
                }
            }
            node = readJson(outer, blob(entries, chosen.path("digest").asText()));
        }
        JsonNode layers = node.path("layers");
        if (!layers.isArray()) {
            throw new IOException("index.json does not lead to an image manifest");
        }
        m.config = blobPath(node.path("config").path("digest").asText());
        for (JsonNode l : layers) {
            m.layers.add(blobPath(l.path("digest").asText()));
        }
        return m;
    }

    private Map<String, String> readEnv(TarFile outer, Map<String, TarArchiveEntry> entries, String config)
            throws IOException {
        Map<String, String> env = new LinkedHashMap<>();
        TarArchiveEntry ce = config == null ? null : entries.get(stripDot(config));
        if (ce == null) {
            return env;
        }
        for (JsonNode v : readJson(outer, ce).path("config").path("Env")) {
            String s = v.asText();
            int i = s.indexOf('=');
            if (i > 0) {
                env.put(s.substring(0, i), s.substring(i + 1));
            }
        }
        return env;
    }

    private static String blobPath(String digest) {
        int i = digest.indexOf(':');
        return "blobs/" + digest.substring(0, i) + "/" + digest.substring(i + 1);
    }

    private static TarArchiveEntry blob(Map<String, TarArchiveEntry> entries, String digest) throws IOException {
        TarArchiveEntry e = entries.get(blobPath(digest));
        if (e == null) {
            throw new IOException("Blob " + digest + " not found in the archive");
        }
        return e;
    }

    private JsonNode readJson(TarFile outer, TarArchiveEntry e) throws IOException {
        try (InputStream in = outer.getInputStream(e)) {
            return json.readTree(in);
        }
    }

    private static String stripDot(String name) {
        String n = name;
        while (n.startsWith("./") || n.startsWith("/")) {
            n = n.startsWith("./") ? n.substring(2) : n.substring(1);
        }
        return n;
    }

    static InputStream decompress(InputStream raw, String layer) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw, 1 << 16);
        in.mark(4);
        byte[] magic = new byte[4];
        int n = in.readNBytes(magic, 0, 4);
        in.reset();
        if (n >= 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b) {
            return new BufferedInputStream(new GZIPInputStream(in, 1 << 16), 1 << 16);
        }
        if (n == 4 && (magic[0] & 0xff) == 0x28 && (magic[1] & 0xff) == 0xb5 && (magic[2] & 0xff) == 0x2f
                && (magic[3] & 0xff) == 0xfd) {
            throw new IOException("Layer " + layer + " is zstd-compressed, which is not supported;"
                    + " re-export the image with gzip or uncompressed layers");
        }
        return in;
    }

    /** Applies one layer tar on top of {@code rootfs}. Package-private for tests. */
    static void applyLayer(InputStream layer, Path rootfs, Predicate<String> include, Map<String, String> links)
            throws IOException {
        TarArchiveInputStream tar = new TarArchiveInputStream(layer);
        TarArchiveEntry e;
        while ((e = tar.getNextEntry()) != null) {
            String path = ImageFs.normalize(e.getName());
            if ("/".equals(path)) {
                continue;
            }
            String name = ImageFs.fileName(path);
            String dir = ImageFs.parent(path);
            if (OPAQUE_WHITEOUT.equals(name)) {
                clearDirectory(local(rootfs, dir));
                links.keySet().removeIf(l -> ImageFs.isUnder(l, dir) && !l.equals(dir));
                continue;
            }
            if (name.startsWith(WHITEOUT_PREFIX)) {
                String victim = ImageFs.join(dir, name.substring(WHITEOUT_PREFIX.length()));
                deleteRecursively(local(rootfs, victim));
                links.keySet().removeIf(l -> ImageFs.isUnder(l, victim));
                continue;
            }
            if (!include.test(path)) {
                continue;
            }
            Path target = local(rootfs, path);
            links.remove(path);
            if (e.isSymbolicLink()) {
                deleteRecursively(target);
                links.put(path, e.getLinkName());
            } else if (e.isDirectory()) {
                if (Files.exists(target) && !Files.isDirectory(target)) {
                    Files.delete(target);
                }
                Files.createDirectories(target);
            } else if (e.isLink()) {
                Path src = local(rootfs, ImageFs.normalize(e.getLinkName()));
                if (Files.isRegularFile(src)) {
                    prepareFile(target);
                    Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } else if (e.isFile()) {
                prepareFile(target);
                Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static Path local(Path rootfs, String imagePath) {
        String p = ImageFs.normalize(imagePath);
        return "/".equals(p) ? rootfs : rootfs.resolve(p.substring(1));
    }

    private static void prepareFile(Path target) throws IOException {
        if (Files.isDirectory(target)) {
            deleteRecursively(target);
        }
        Path parent = target.getParent();
        // A parent that is a regular file in an older layer was replaced by a directory.
        Path p = parent;
        while (p != null && !Files.exists(p)) {
            p = p.getParent();
        }
        if (p != null && Files.isRegularFile(p)) {
            Files.delete(p);
        }
        Files.createDirectories(parent);
    }

    private static void clearDirectory(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            for (Path c : (Iterable<Path>) s::iterator) {
                deleteRecursively(c);
            }
        }
    }

    private static void deleteRecursively(Path p) throws IOException {
        if (!Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path c : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(c);
            }
        }
    }
}
