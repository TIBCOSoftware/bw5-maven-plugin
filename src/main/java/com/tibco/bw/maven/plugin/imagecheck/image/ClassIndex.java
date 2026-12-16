package com.tibco.bw.maven.plugin.imagecheck.image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Index of what a classpath provides: class names (first jar wins, as in the JVM), palettes
 * declared by {@code .aepalette} files, and jar file names. Only entry names are read, classes are
 * never loaded.
 */
public final class ClassIndex {

    private final Map<String, String> classes = new HashMap<>();
    private final List<PaletteInfo> palettes = new ArrayList<>();
    private final Map<String, PaletteInfo> paletteTypes = new HashMap<>();
    private final Map<String, String> jarNames = new LinkedHashMap<>();
    private final List<String> unreadable = new ArrayList<>();
    private int jarCount;

    /** Adds a jar read from {@code in}; {@code location} is what the report shows. */
    public void addJar(String location, InputStream in) {
        jarCount++;
        String fileName = location.substring(location.lastIndexOf('/') + 1);
        jarNames.putIfAbsent(fileName, location);
        try (ZipInputStream zin = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName();
                if (n.endsWith(".class")) {
                    if (n.startsWith("META-INF/") || n.endsWith("module-info.class")) {
                        continue;
                    }
                    classes.putIfAbsent(n.substring(0, n.length() - 6).replace('/', '.'), location);
                } else if (n.endsWith(".aepalette")) {
                    PaletteInfo p = PaletteInfo.parse(new String(zin.readAllBytes(), StandardCharsets.UTF_8),
                            location);
                    palettes.add(p);
                    for (String t : p.types) {
                        paletteTypes.putIfAbsent(t, p);
                    }
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            unreadable.add(location + ": " + e.getMessage());
        }
    }

    public void addJar(String location, byte[] content) {
        addJar(location, new ByteArrayInputStream(content));
    }

    /** Jar providing the class, or {@code null}. */
    public String classProvider(String className) {
        return classes.get(className);
    }

    /** Palette declaring the type, or {@code null}. */
    public PaletteInfo paletteFor(String type) {
        return paletteTypes.get(type);
    }

    public List<PaletteInfo> palettes() {
        return palettes;
    }

    /** Location of a jar with this file name, or {@code null}. */
    public String jarByName(String fileName) {
        return jarNames.get(fileName);
    }

    public int classCount() {
        return classes.size();
    }

    public int jarCount() {
        return jarCount;
    }

    public List<String> unreadable() {
        return unreadable;
    }
}
