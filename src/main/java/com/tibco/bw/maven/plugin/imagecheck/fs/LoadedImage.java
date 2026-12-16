package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * An image file system together with the image configuration (environment variables) and the
 * temporary directory that has to be removed once the check is done.
 */
public final class LoadedImage implements AutoCloseable {

    private final ImageFs fs;
    private final Map<String, String> env;
    private final List<String> notes;
    private final Path tempDir;

    public LoadedImage(ImageFs fs, Map<String, String> env, List<String> notes, Path tempDir) {
        this.fs = fs;
        this.env = Collections.unmodifiableMap(new LinkedHashMap<>(env));
        this.notes = new ArrayList<>(notes);
        this.tempDir = tempDir;
    }

    public ImageFs fs() {
        return fs;
    }

    /** Environment of the image configuration ({@code ENV} instructions); empty for a plain directory. */
    public Map<String, String> env() {
        return env;
    }

    public List<String> notes() {
        return notes;
    }

    @Override
    public void close() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (Stream<Path> s = Files.walk(tempDir)) {
                for (Path p : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
