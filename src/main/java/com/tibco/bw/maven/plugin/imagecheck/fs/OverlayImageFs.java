package com.tibco.bw.maven.plugin.imagecheck.fs;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A base image file system plus:
 * <ul>
 *   <li>mounts: a whole directory replaced by another file system (like a container volume,
 *       e.g. an artifacts directory given on the command line mounted on {@code /app/artifacts});</li>
 *   <li>virtual files: files the container would create at start-up (plugin zips unzipped,
 *       supplements copied...). Their content is kept only when it is needed later
 *       ({@code data == null} means "exists, content not retained").</li>
 * </ul>
 */
public final class OverlayImageFs implements ImageFs {

    private final ImageFs base;
    private final TreeMap<String, ImageFs> mounts = new TreeMap<>();
    private final TreeMap<String, byte[]> files = new TreeMap<>();
    private final TreeSet<String> dirs = new TreeSet<>();
    private final TreeMap<String, String> origins = new TreeMap<>();

    public OverlayImageFs(ImageFs base) {
        this.base = base;
    }

    public void mount(String mountPoint, ImageFs fs) {
        mounts.put(ImageFs.normalize(mountPoint), fs);
        addParents(ImageFs.normalize(mountPoint));
        dirs.add(ImageFs.normalize(mountPoint));
    }

    /**
     * Adds (or replaces) a virtual file.
     *
     * @param origin free text telling where the file comes from (shown in the report)
     */
    public void addFile(String path, byte[] data, String origin) {
        String p = ImageFs.normalize(path);
        files.put(p, data);
        origins.put(p, origin);
        addParents(p);
    }

    /** Origin recorded for a virtual file, or {@code null} for files of the image itself. */
    public String origin(String path) {
        return origins.get(ImageFs.normalize(path));
    }

    private void addParents(String p) {
        String d = ImageFs.parent(p);
        while (!"/".equals(d)) {
            dirs.add(d);
            d = ImageFs.parent(d);
        }
    }

    private Map.Entry<String, ImageFs> mountFor(String p) {
        for (Map.Entry<String, ImageFs> m : mounts.descendingMap().entrySet()) {
            if (ImageFs.isUnder(p, m.getKey())) {
                return m;
            }
        }
        return null;
    }

    private static String inMount(String p, String mountPoint) {
        return ImageFs.normalize(p.substring(mountPoint.length()));
    }

    @Override
    public boolean isFile(String path) {
        String p = ImageFs.normalize(path);
        if (files.containsKey(p)) {
            return true;
        }
        Map.Entry<String, ImageFs> m = mountFor(p);
        return m != null ? m.getValue().isFile(inMount(p, m.getKey())) : base.isFile(p);
    }

    @Override
    public boolean isDirectory(String path) {
        String p = ImageFs.normalize(path);
        if (dirs.contains(p)) {
            return true;
        }
        Map.Entry<String, ImageFs> m = mountFor(p);
        return m != null ? m.getValue().isDirectory(inMount(p, m.getKey())) : base.isDirectory(p);
    }

    @Override
    public List<String> list(String dir) {
        String d = ImageFs.normalize(dir);
        TreeSet<String> names = new TreeSet<>();
        Map.Entry<String, ImageFs> m = mountFor(d);
        if (m != null) {
            names.addAll(m.getValue().list(inMount(d, m.getKey())));
        } else {
            names.addAll(base.list(d));
        }
        String prefix = "/".equals(d) ? "/" : d + "/";
        for (String f : files.tailMap(prefix, true).keySet()) {
            if (!f.startsWith(prefix)) {
                break;
            }
            names.add(f.substring(prefix.length()).split("/")[0]);
        }
        for (String f : dirs.tailSet(prefix, true)) {
            if (!f.startsWith(prefix)) {
                break;
            }
            names.add(f.substring(prefix.length()).split("/")[0]);
        }
        return new ArrayList<>(names);
    }

    @Override
    public InputStream open(String path) throws IOException {
        String p = ImageFs.normalize(path);
        if (files.containsKey(p)) {
            byte[] data = files.get(p);
            if (data == null) {
                throw new IOException("Content of " + p + " was not retained (" + origins.get(p) + ")");
            }
            return new ByteArrayInputStream(data);
        }
        Map.Entry<String, ImageFs> m = mountFor(p);
        return m != null ? m.getValue().open(inMount(p, m.getKey())) : base.open(p);
    }

    @Override
    public Optional<Path> localPath(String path) {
        String p = ImageFs.normalize(path);
        if (files.containsKey(p)) {
            return Optional.empty();
        }
        Map.Entry<String, ImageFs> m = mountFor(p);
        return m != null ? m.getValue().localPath(inMount(p, m.getKey())) : base.localPath(p);
    }

    @Override
    public String describe() {
        StringBuilder sb = new StringBuilder(base.describe());
        for (Map.Entry<String, ImageFs> m : mounts.entrySet()) {
            sb.append(" + ").append(m.getValue().describe()).append(" mounted on ").append(m.getKey());
        }
        return sb.toString();
    }
}
