package com.tibco.bw.maven.plugin.imagecheck.image;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Answers "is this a class of the Java runtime?". Preferably against the JRE of the image itself,
 * read through the {@code jrt:/} file system of that installation (needs its {@code lib/jrt-fs.jar}
 * and a checker JVM at least as recent). Otherwise falls back to the JVM running the checker,
 * which is reported because the answer may then differ from the image (e.g. classes removed in
 * recent Java versions).
 */
public final class JdkClasses implements AutoCloseable {

    private final FileSystem jrt;
    private final String description;
    private final boolean fromImage;
    private final Map<String, List<String>> packageModules = new HashMap<>();

    private JdkClasses(FileSystem jrt, String description, boolean fromImage) {
        this.jrt = jrt;
        this.description = description;
        this.fromImage = fromImage;
    }

    /**
     * @param javaHome local directory of the image JRE, or {@code null} when not available
     */
    public static JdkClasses open(Path javaHome, String imageJavaHome) {
        String fallbackReason = "image JRE not found";
        if (javaHome != null) {
            if (Files.isRegularFile(javaHome.resolve("lib/jrt-fs.jar"))) {
                try {
                    FileSystem fs = FileSystems.newFileSystem(URI.create("jrt:/"),
                            Map.of("java.home", javaHome.toString()));
                    return new JdkClasses(fs, "image JRE " + imageJavaHome + " (" + release(javaHome) + ")", true);
                } catch (IOException | RuntimeException | UnsupportedClassVersionError e) {
                    fallbackReason = "image JRE " + imageJavaHome + " not readable: " + e;
                }
            } else {
                fallbackReason = "image JRE " + imageJavaHome + " has no lib/jrt-fs.jar";
            }
        }
        return new JdkClasses(null, "JVM running the checker (Java " + Runtime.version() + "); " + fallbackReason,
                false);
    }

    private static String release(Path javaHome) {
        Path rel = javaHome.resolve("release");
        try {
            for (String l : Files.readAllLines(rel)) {
                if (l.startsWith("JAVA_VERSION=")) {
                    return "Java " + l.substring("JAVA_VERSION=".length()).replace("\"", "");
                }
            }
        } catch (IOException ignored) {
            // no release file
        }
        return "version unknown";
    }

    public boolean has(String className) {
        String resource = className.replace('.', '/') + ".class";
        if (jrt == null) {
            return ClassLoader.getPlatformClassLoader().getResource(resource) != null;
        }
        int i = className.lastIndexOf('.');
        String pkg = i < 0 ? "" : className.substring(0, i);
        List<String> modules = packageModules.computeIfAbsent(pkg, this::modulesOf);
        for (String m : modules) {
            if (Files.exists(jrt.getPath("/modules", m, resource))) {
                return true;
            }
        }
        return false;
    }

    private List<String> modulesOf(String pkg) {
        List<String> out = new ArrayList<>();
        Path dir = jrt.getPath("/packages", pkg);
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(p -> out.add(String.valueOf(p.getFileName())));
        } catch (IOException ignored) {
            // treated as not found
        }
        return out;
    }

    public String description() {
        return description;
    }

    public boolean fromImage() {
        return fromImage;
    }

    @Override
    public void close() throws IOException {
        if (jrt != null) {
            try {
                jrt.close();
            } catch (UnsupportedOperationException ignored) {
                // the default jrt file system cannot be closed
            }
        }
    }
}
