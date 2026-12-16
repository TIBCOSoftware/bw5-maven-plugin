package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Read-only view of a container file system. Paths are absolute image paths
 * ({@code /opt/tibco/...}) and always use {@code /}.
 */
public interface ImageFs {

    boolean isFile(String path);

    boolean isDirectory(String path);

    /** Names of the direct children of {@code dir}, sorted; empty when it is not a directory. */
    List<String> list(String dir);

    InputStream open(String path) throws IOException;

    /** Location on the local disk when the file is materialized there (used to read the image JRE). */
    default Optional<Path> localPath(String path) {
        return Optional.empty();
    }

    /** Human readable description of where the content comes from. */
    String describe();

    default byte[] read(String path) throws IOException {
        try (InputStream in = open(path)) {
            return in.readAllBytes();
        }
    }

    /**
     * Normalizes an image path: leading {@code /}, no trailing {@code /}, no {@code .} segments and
     * {@code ..} resolved without ever leaving the root. Backslashes are not separators.
     */
    static String normalize(String path) {
        Deque<String> parts = new ArrayDeque<>();
        for (String s : path.split("/")) {
            if (s.isEmpty() || ".".equals(s)) {
                continue;
            }
            if ("..".equals(s)) {
                parts.pollLast();
            } else {
                parts.addLast(s);
            }
        }
        return "/" + String.join("/", parts);
    }

    static String join(String dir, String name) {
        return normalize(dir + "/" + name);
    }

    static String parent(String path) {
        String p = normalize(path);
        int i = p.lastIndexOf('/');
        return i <= 0 ? "/" : p.substring(0, i);
    }

    static String fileName(String path) {
        String p = normalize(path);
        return p.substring(p.lastIndexOf('/') + 1);
    }

    /** True when {@code path} is {@code dir} itself or lies below it. */
    static boolean isUnder(String path, String dir) {
        String p = normalize(path);
        String d = normalize(dir);
        return "/".equals(d) || p.equals(d) || p.startsWith(d + "/");
    }
}
