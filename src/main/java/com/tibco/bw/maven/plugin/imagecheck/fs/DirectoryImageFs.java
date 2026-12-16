package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Image file system backed by a directory on the local disk: either a real root file system
 * (for instance {@code /} of a machine where TIBCO is installed) or a root extracted from an
 * image archive.
 *
 * <p>Symbolic links of an extracted image are not created on disk (their targets are image
 * paths, possibly absolute, and must never point at the host). They are kept in {@code links}
 * (image path to image target) and resolved here.</p>
 */
public final class DirectoryImageFs implements ImageFs {

    private static final int MAX_LINK_HOPS = 20;

    private final Path root;
    private final Map<String, String> links;
    private final String description;

    public DirectoryImageFs(Path root, String description) {
        this(root, Collections.emptyMap(), description);
    }

    public DirectoryImageFs(Path root, Map<String, String> links, String description) {
        this.root = root.toAbsolutePath().normalize();
        this.links = new TreeMap<>(links);
        this.description = description;
    }

    /** Rewrites {@code path} through the recorded symbolic links. */
    String resolveLinks(String path) {
        String p = ImageFs.normalize(path);
        for (int hop = 0; hop < MAX_LINK_HOPS && !links.isEmpty(); hop++) {
            String rewritten = null;
            String cur = p;
            while (true) {
                String target = links.get(cur);
                if (target != null) {
                    String base = target.startsWith("/") ? target : ImageFs.parent(cur) + "/" + target;
                    rewritten = ImageFs.normalize(base + p.substring(cur.length()));
                    break;
                }
                if ("/".equals(cur)) {
                    break;
                }
                cur = ImageFs.parent(cur);
            }
            if (rewritten == null || rewritten.equals(p)) {
                return p;
            }
            p = rewritten;
        }
        return p;
    }

    private Path toLocal(String path) {
        String p = resolveLinks(path);
        return "/".equals(p) ? root : root.resolve(p.substring(1));
    }

    @Override
    public boolean isFile(String path) {
        return Files.isRegularFile(toLocal(path));
    }

    @Override
    public boolean isDirectory(String path) {
        return Files.isDirectory(toLocal(path));
    }

    @Override
    public List<String> list(String dir) {
        TreeSet<String> names = new TreeSet<>();
        Path d = toLocal(dir);
        if (Files.isDirectory(d)) {
            try (Stream<Path> s = Files.list(d)) {
                s.forEach(c -> names.add(String.valueOf(c.getFileName())));
            } catch (IOException ignored) {
                // unreadable directory: treated as empty
            }
        }
        String norm = ImageFs.normalize(dir);
        for (String link : links.keySet()) {
            if (ImageFs.parent(link).equals(norm) && !"/".equals(link)) {
                names.add(ImageFs.fileName(link));
            }
        }
        return new ArrayList<>(names);
    }

    @Override
    public InputStream open(String path) throws IOException {
        return Files.newInputStream(toLocal(path));
    }

    @Override
    public Optional<Path> localPath(String path) {
        Path p = toLocal(path);
        return Files.exists(p) ? Optional.of(p) : Optional.empty();
    }

    @Override
    public String describe() {
        return description;
    }
}
