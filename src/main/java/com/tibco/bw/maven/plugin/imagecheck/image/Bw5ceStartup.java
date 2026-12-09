package com.tibco.bw.maven.plugin.imagecheck.image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tibco.bw.maven.plugin.imagecheck.fs.ImageFs;
import com.tibco.bw.maven.plugin.imagecheck.fs.OverlayImageFs;

/**
 * Replays, on an {@link OverlayImageFs}, what the start-up scripts of the BW5 container base image
 * ({@code /scripts/start.sh} and the scripts it sources) do to the file system before the engine
 * starts:
 * <ul>
 *   <li>{@code artifactshandler.sh}: every {@code /app/artifacts/contribs/<name>} with a
 *       {@code contribution.json} has its zips unzipped into {@code $TIBCO_HOME/adapter/} (when the
 *       {@code imageId} contains "adapter") or into {@code $TIBCO_HOME/bw/plugins/lib/} (with
 *       {@code plugins_temp/*} moved to {@code $TIBCO_HOME/bw/plugins/}); supplements of
 *       {@code /app/artifacts/supplements/<name>} are copied/unzipped to the destinations listed in
 *       {@code supplement.filePaths}, the TPCL lib destination being redirected to
 *       {@code /resources/addons/jars};</li>
 *   <li>{@code start.sh}: {@code /resources/addons/jars/*} copied to {@code $TIBCO_HOME/tpcl/<v>/lib};</li>
 *   <li>{@code trautils.sh}: {@code $TIBCO_HOME/bw/plugins/<x>/lib} directories prepended to
 *       {@code CUSTOM_EXT_PREPEND_CP}; EAR {@code lib.zip} jars added to the classpath.</li>
 * </ul>
 * Only file names and the content needed later (jars, palettes, descriptors) are kept in memory.
 */
public final class Bw5ceStartup {

    public static final String ARTIFACTS = "/app/artifacts";
    public static final String ADDON_JARS = "/resources/addons/jars";

    /** Order of the checks in artifactshandler.sh, which sets APP_ADAPTER_NAME from the image id. */
    private static final String[] ADAPTER_IDS = {
        "adfiles", "adb", "adldap", "adr3", "adsbl", "adpsft8", "adjdexe", "adas400", "adtuxedo"
    };

    private final ObjectMapper json = new ObjectMapper();

    /** True when the image looks like the BW5 container base image. */
    public static boolean detect(ImageFs fs) {
        return fs.isFile("/scripts/start.sh") && fs.isFile("/scripts/artifactshandler.sh");
    }

    /** Result of the replay. */
    public static final class Result {
        public final List<Contribution> contributions = new ArrayList<>();
        public final List<String> problems = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
        /** Value APP_ADAPTER_NAME would get from the contributions, or {@code null}. */
        public String appAdapterName;
    }

    public Result apply(OverlayImageFs fs, String tibcoHome) throws IOException {
        Result r = new Result();
        String contribs = ARTIFACTS + "/contribs";
        String supplements = ARTIFACTS + "/supplements";
        boolean useSupplements = !fs.list(supplements).isEmpty();
        List<String> names = fs.list(contribs);
        if (names.isEmpty()) {
            r.notes.add("No contributions in " + contribs);
        }
        for (String el : names) {
            String dir = contribs + "/" + el;
            if (!fs.isDirectory(dir)) {
                continue;
            }
            String descriptor = dir + "/contribution.json";
            if (!fs.isFile(descriptor)) {
                r.notes.add("Contribution " + el + " ignored by the start-up script: no contribution.json");
                continue;
            }
            JsonNode cj = json.readTree(fs.read(descriptor));
            String imageId = cj.path("imageId").asText("");
            String tag = cj.path("tag").asText("").replace("-tci-2.0", "");
            boolean adapter = imageId.contains("adapter");
            String adapterName = null;
            if (adapter) {
                for (String id : ADAPTER_IDS) {
                    if (imageId.contains(id)) {
                        adapterName = id;
                        break;
                    }
                }
            }
            JsonNode supp = cj.path("supplement");
            Contribution c = new Contribution(el, tag, imageId, adapter, adapterName,
                    supp.path("required").asBoolean(false));
            r.contributions.add(c);
            if (!"customlibs".equals(el)) {
                for (String f : fs.list(dir)) {
                    if (!f.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                        continue;
                    }
                    String zip = dir + "/" + f;
                    c.zips.add(zip);
                    if (adapter) {
                        unzip(fs, fs.read(zip), tibcoHome + "/adapter", null, "contribution " + el);
                        if (adapterName != null) {
                            r.appAdapterName = adapterName;
                        }
                    } else {
                        unzip(fs, fs.read(zip), tibcoHome + "/bw/plugins/lib", tibcoHome + "/bw/plugins",
                                "contribution " + el);
                    }
                }
                if (c.zips.isEmpty()) {
                    r.problems.add("Contribution " + el + " has a contribution.json but no zip file");
                }
            }
            String suppDir = supplements + "/" + el;
            List<String> suppFiles = fs.list(suppDir);
            for (String s : suppFiles) {
                c.supplementFiles.add(suppDir + "/" + s);
            }
            if (c.supplementRequired && suppFiles.isEmpty()) {
                r.problems.add("Contribution " + el + " declares its supplement as required (contribution.json)"
                        + " but " + suppDir + " is missing or empty");
            }
            if (useSupplements) {
                for (JsonNode fp : supp.path("filePaths")) {
                    String dest = fp.path("destination").asText("");
                    if (dest.isEmpty()) {
                        continue;
                    }
                    if ("/opt/tibco/tpcl/5.13/lib/".equals(dest)) {
                        dest = ADDON_JARS;
                    }
                    if (dest.contains("*")) {
                        String resolved = glob(fs, dest);
                        if (resolved == null) {
                            r.problems.add("Supplement destination " + dest + " of contribution " + el
                                    + " matches nothing in the image");
                            continue;
                        }
                        dest = resolved;
                    }
                    for (String s : suppFiles) {
                        String src = suppDir + "/" + s;
                        if (!fs.isFile(src)) {
                            continue;
                        }
                        if (s.endsWith(".zip")) {
                            unzip(fs, fs.read(src), dest, null, "supplement " + el);
                        } else {
                            fs.addFile(dest + "/" + s, keep(s) ? fs.read(src) : null, "supplement " + el);
                        }
                    }
                }
            }
        }

        // start.sh: cp -r /resources/addons/jars/* $TIBCO_HOME/tpcl/*/lib
        List<String> tpcl = fs.list(tibcoHome + "/tpcl");
        if (!fs.list(ADDON_JARS).isEmpty()) {
            if (tpcl.isEmpty()) {
                r.problems.add(ADDON_JARS + " is not empty but there is no " + tibcoHome + "/tpcl/<version> to copy it to");
            } else {
                copyTree(fs, ADDON_JARS, tibcoHome + "/tpcl/" + tpcl.get(0) + "/lib", "addon jars");
            }
        }
        return r;
    }

    /**
     * Installs contribution zips that are not wrapped in {@code contribs/<name>/contribution.json}
     * (plain files taken from a path). Without the descriptor the kind is deduced from the zip layout:
     * an entry {@code <name>/<version>/bin/...} makes it an adapter (unzipped into
     * {@code $TIBCO_HOME/adapter}), anything else is a plugin (unzipped into
     * {@code $TIBCO_HOME/bw/plugins/lib}, {@code plugins_temp/*} moved to {@code bw/plugins}), exactly
     * what the start-up script does with the zips of a contribution.
     */
    public void applyZips(OverlayImageFs fs, String tibcoHome, List<Path> zips, Result r) throws IOException {
        for (Path zip : zips) {
            String file = String.valueOf(zip.getFileName());
            String name = file.toLowerCase(Locale.ROOT).endsWith(".zip") ? file.substring(0, file.length() - 4) : file;
            byte[] data = Files.readAllBytes(zip);
            String adapterDir = adapterTopDirectory(data);
            boolean adapter = adapterDir != null;
            String adapterName = null;
            if (adapter) {
                for (String id : ADAPTER_IDS) {
                    if (adapterDir.contains(id)) {
                        adapterName = id;
                        break;
                    }
                }
            }
            Contribution c = new Contribution(name, "", "zip " + zip, adapter, adapterName, false);
            c.zips.add(zip.toString());
            r.contributions.add(c);
            String origin = "contribution " + name;
            if (adapter) {
                unzip(fs, data, tibcoHome + "/adapter", null, origin);
                if (adapterName != null) {
                    r.appAdapterName = adapterName;
                }
            } else {
                unzip(fs, data, tibcoHome + "/bw/plugins/lib", tibcoHome + "/bw/plugins", origin);
            }
        }
    }

    /** First path segment of an {@code <name>/<version>/bin/} entry, or {@code null} for a plugin zip. */
    static String adapterTopDirectory(byte[] zip) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String[] seg = e.getName().split("/");
                if (seg.length >= 3 && !seg[1].isEmpty() && Character.isDigit(seg[1].charAt(0))
                        && "bin".equals(seg[2])) {
                    return seg[0];
                }
            }
        }
        return null;
    }

    /** Returns the classpath directories trautils.sh prepends ({@code $TIBCO_HOME/bw/plugins/<x>/lib}). */
    public static List<String> pluginLibDirs(ImageFs fs, String tibcoHome) {
        List<String> out = new ArrayList<>();
        String plugins = tibcoHome + "/bw/plugins";
        for (String x : fs.list(plugins)) {
            String lib = plugins + "/" + x + "/lib";
            if (fs.isDirectory(lib)) {
                out.add(lib);
            }
        }
        return out;
    }

    private void copyTree(OverlayImageFs fs, String src, String dest, String origin) throws IOException {
        for (String n : fs.list(src)) {
            String s = src + "/" + n;
            if (fs.isDirectory(s)) {
                copyTree(fs, s, dest + "/" + n, origin);
            } else if (fs.isFile(s)) {
                fs.addFile(dest + "/" + n, keep(n) ? fs.read(s) : null, origin);
            }
        }
    }

    /**
     * Unzips {@code zip} into {@code dest}. When {@code tempTarget} is set, entries below
     * {@code plugins_temp/} go to {@code tempTarget} instead (BW-21125 handling of the script).
     */
    static void unzip(OverlayImageFs fs, byte[] zip, String dest, String tempTarget, String origin) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) {
                    continue;
                }
                String name = ImageFs.normalize(e.getName()).substring(1);
                String target;
                if (tempTarget != null && name.startsWith("plugins_temp/")) {
                    target = tempTarget + "/" + name.substring("plugins_temp/".length());
                } else {
                    target = dest + "/" + name;
                }
                fs.addFile(target, keep(name) ? readEntry(zin) : null, origin);
            }
        }
    }

    private static byte[] readEntry(InputStream in) throws IOException {
        return in.readAllBytes();
    }

    /** Content needed later: jars/zips (class index), palettes and descriptors. */
    static boolean keep(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jar") || n.endsWith(".zip") || n.endsWith(".tra") || n.endsWith(".json")
                || n.endsWith("prodinfo.xml");
    }

    /** First match of a path with {@code *} segments (like {@code ls -d $dest | head -n1}). */
    static String glob(ImageFs fs, String pattern) {
        List<String> current = new ArrayList<>();
        current.add("/");
        for (String seg : ImageFs.normalize(pattern).substring(1).split("/")) {
            List<String> next = new ArrayList<>();
            for (String base : current) {
                if (seg.contains("*")) {
                    String regex = ("\\Q" + seg + "\\E").replace("*", "\\E.*\\Q");
                    for (String c : fs.list(base)) {
                        if (c.matches(regex)) {
                            next.add(ImageFs.join(base, c));
                        }
                    }
                } else {
                    String p = ImageFs.join(base, seg);
                    if (fs.isDirectory(p) || fs.isFile(p)) {
                        next.add(p);
                    }
                }
            }
            current = next;
            if (current.isEmpty()) {
                return null;
            }
        }
        return current.get(0);
    }
}
