package com.tibco.bw.maven.plugin.imagecheck.image;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.tibco.bw.maven.plugin.imagecheck.fs.ImageFs;
import com.tibco.bw.maven.plugin.imagecheck.fs.LoadedImage;
import com.tibco.bw.maven.plugin.imagecheck.fs.OverlayImageFs;

/**
 * What the image offers to a BW5 application once started: the engine classpath and what it
 * contains (classes and palettes), the installed adapters and TIBCO products.
 *
 * <p>Two layouts are handled:</p>
 * <ul>
 *   <li><b>bw5ce</b>: the BW5 container base image; plugins and adapters arrive as contributions in
 *       {@code /app/artifacts} and are installed by the start-up scripts, which are replayed by
 *       {@link Bw5ceStartup};</li>
 *   <li><b>standard</b>: everything already installed in the standard TIBCO locations.</li>
 * </ul>
 * Both are combined when they coexist (contributions on top of pre-installed products).
 */
public final class RuntimeInventory {

    /** An adapter installation ({@code $TIBCO_HOME/adapter/<name>/<version>}). */
    public static final class InstalledAdapter {
        public final String name;
        public final String version;
        public final String path;
        public final String source;

        InstalledAdapter(String name, String version, String path, String source) {
            this.name = name;
            this.version = version;
            this.path = path;
            this.source = source;
        }
    }

    /** One entry of the engine classpath. */
    public static final class ClasspathEntry {
        public final String path;
        public final boolean exists;
        public final int jars;

        ClasspathEntry(String path, boolean exists, int jars) {
            this.path = path;
            this.exists = exists;
            this.jars = jars;
        }
    }

    public String layout;
    public String tibcoHome;
    public String bwHome;
    public String engineTra;
    public String javaHome;
    public final List<ClasspathEntry> classpath = new ArrayList<>();
    public final ClassIndex index = new ClassIndex();
    public final List<InstalledAdapter> adapters = new ArrayList<>();
    public final List<String> products = new ArrayList<>();
    public final List<Contribution> contributions = new ArrayList<>();
    /** Problems of the image itself (independent of the EAR). */
    public final List<String> problems = new ArrayList<>();
    public final List<String> notes = new ArrayList<>();
    /** Value of APP_ADAPTER_NAME at start-up (bw5ce layout), or {@code null}. */
    public String appAdapterName;
    /** EARs found in /app/artifacts (bw5ce layout). */
    public final List<String> earsInImage = new ArrayList<>();
    public OverlayImageFs fs;

    private RuntimeInventory() {
    }

    /**
     * @param artifactsDir optional local directory mounted on {@code /app/artifacts}
     * @param tibcoHomeOverride optional TIBCO_HOME; else the image env or {@code /opt/tibco}
     */
    public static RuntimeInventory build(LoadedImage image, Path artifactsDir, String tibcoHomeOverride)
            throws IOException {
        return build(image, artifactsDir, List.of(), tibcoHomeOverride);
    }

    /**
     * @param contribZips contribution zips taken from a path (no {@code contribution.json}), installed
     *        like the start-up script installs the zips of a contribution
     */
    public static RuntimeInventory build(LoadedImage image, Path artifactsDir, List<Path> contribZips,
            String tibcoHomeOverride) throws IOException {
        RuntimeInventory inv = new RuntimeInventory();
        OverlayImageFs fs = new OverlayImageFs(image.fs());
        inv.fs = fs;
        if (artifactsDir != null) {
            fs.mount(Bw5ceStartup.ARTIFACTS, new com.tibco.bw.maven.plugin.imagecheck.fs.DirectoryImageFs(artifactsDir,
                    "artifacts directory " + artifactsDir));
        }
        Map<String, String> env = image.env();
        inv.tibcoHome = ImageFs.normalize(tibcoHomeOverride != null ? tibcoHomeOverride
                : env.getOrDefault("TIBCO_HOME", "/opt/tibco"));
        inv.notes.addAll(image.notes());
        if (!fs.isDirectory(inv.tibcoHome)) {
            inv.problems.add("TIBCO home " + inv.tibcoHome + " does not exist in the image");
        }

        boolean bw5ce = Bw5ceStartup.detect(fs);
        inv.layout = bw5ce ? "bw5ce" : "standard";
        if (bw5ce) {
            Bw5ceStartup.Result r = new Bw5ceStartup().apply(fs, inv.tibcoHome);
            inv.contributions.addAll(r.contributions);
            inv.problems.addAll(r.problems);
            inv.notes.addAll(r.notes);
            inv.appAdapterName = r.appAdapterName != null ? r.appAdapterName : env.get("APP_ADAPTER_NAME");
            for (String f : fs.list(Bw5ceStartup.ARTIFACTS)) {
                if (f.toLowerCase(Locale.ROOT).endsWith(".ear")) {
                    inv.earsInImage.add(Bw5ceStartup.ARTIFACTS + "/" + f);
                }
            }
        }

        if (!contribZips.isEmpty()) {
            Bw5ceStartup.Result r = new Bw5ceStartup.Result();
            new Bw5ceStartup().applyZips(fs, inv.tibcoHome, contribZips, r);
            inv.contributions.addAll(r.contributions);
            if (r.appAdapterName != null) {
                inv.appAdapterName = r.appAdapterName;
            }
        }

        inv.buildClasspath(bw5ce || !contribZips.isEmpty());
        inv.findAdapters();
        inv.findProducts();
        return inv;
    }

    private void buildClasspath(boolean bw5ce) throws IOException {
        bwHome = firstVersionDir(tibcoHome + "/bw");
        TraFile tra = null;
        if (bwHome != null && fs.isFile(bwHome + "/bin/bwengine.tra")) {
            engineTra = bwHome + "/bin/bwengine.tra";
            tra = TraFile.parse(fs.read(engineTra));
        }
        List<String> entries = new ArrayList<>();
        if (tra != null) {
            if (bw5ce) {
                // trautils.sh prepends the plugin lib directories to CUSTOM_EXT_PREPEND_CP.
                List<String> pluginLibs = Bw5ceStartup.pluginLibDirs(fs, tibcoHome);
                if (!pluginLibs.isEmpty()) {
                    String cur = tra.get("tibco.env.CUSTOM_EXT_PREPEND_CP");
                    tra.put("tibco.env.CUSTOM_EXT_PREPEND_CP",
                            String.join(":", pluginLibs) + (cur == null || cur.isEmpty() ? "" : ":" + cur));
                }
            }
            entries.addAll(tra.classpath("tibco.class.path.extended"));
            String jh = tra.expand(tra.get("tibco.env.TIB_JAVA_HOME"));
            if (jh != null && !jh.contains("%")) {
                javaHome = ImageFs.normalize(jh);
            }
        } else {
            problems.add("Engine launcher file bwengine.tra not found under " + tibcoHome
                    + "/bw/<version>/bin; the standard BW/TRA library directories are assumed");
            for (String d : new String[] {"/hotfix/lib", "/lib", "/lib/palettes"}) {
                if (bwHome != null) {
                    entries.add(bwHome + d);
                }
            }
            entries.add(tibcoHome + "/bw/plugins/lib");
            entries.add(tibcoHome + "/bw/plugins/lib/palettes");
            String traHome = firstVersionDir(tibcoHome + "/tra");
            if (traHome != null) {
                for (String d : new String[] {"/hotfix/lib", "/lib", "/hotfix/lib/palettes", "/lib/palettes"}) {
                    entries.add(traHome + d);
                }
            }
            String tpcl = firstVersionDir(tibcoHome + "/tpcl");
            if (tpcl != null) {
                entries.add(tpcl + "/lib");
            }
        }
        if (javaHome == null) {
            String jdir = firstVersionDir(tibcoHome + "/tibcojre64");
            javaHome = jdir;
        }

        Set<String> seenJars = new LinkedHashSet<>();
        for (String raw : entries) {
            String e = ImageFs.normalize(raw);
            if (fs.isDirectory(e)) {
                // The TRA launcher adds the jars of a classpath directory.
                int n = 0;
                for (String c : fs.list(e)) {
                    String lower = c.toLowerCase(Locale.ROOT);
                    String p = e + "/" + c;
                    if ((lower.endsWith(".jar") || lower.endsWith(".zip")) && fs.isFile(p)) {
                        n++;
                        indexJar(p, seenJars);
                    }
                }
                classpath.add(new ClasspathEntry(e, true, n));
            } else if (fs.isFile(e)) {
                indexJar(e, seenJars);
                classpath.add(new ClasspathEntry(e, true, 1));
            } else {
                classpath.add(new ClasspathEntry(e, false, 0));
            }
        }
    }

    private void indexJar(String path, Set<String> seen) {
        if (!seen.add(path)) {
            return;
        }
        String origin = fs.origin(path);
        String location = origin == null ? path : path + " (" + origin + ")";
        try (InputStream in = fs.open(path)) {
            index.addJar(location, in);
        } catch (IOException e) {
            index.unreadable().add(location + ": " + e.getMessage());
        }
    }

    private void findAdapters() {
        String base = tibcoHome + "/adapter";
        for (String name : fs.list(base)) {
            if ("sdk".equals(name)) {
                continue;
            }
            for (String version : fs.list(base + "/" + name)) {
                String dir = base + "/" + name + "/" + version;
                if (fs.isDirectory(dir + "/bin")) {
                    String origin = null;
                    for (String f : fs.list(dir + "/bin")) {
                        origin = fs.origin(dir + "/bin/" + f);
                        if (origin != null) {
                            break;
                        }
                    }
                    adapters.add(new InstalledAdapter(name, version, dir, origin == null ? "image" : origin));
                }
            }
        }
    }

    private void findProducts() {
        String info = tibcoHome + "/_installInfo";
        for (String f : fs.list(info)) {
            if (f.endsWith("_prodInfo.xml")) {
                products.add(f.substring(0, f.length() - "_prodInfo.xml".length()));
            }
        }
    }

    /** Highest-sorted version subdirectory ({@code /opt/tibco/bw} gives {@code /opt/tibco/bw/5.16}). */
    private String firstVersionDir(String dir) {
        String found = null;
        for (String c : fs.list(dir)) {
            if (!c.isEmpty() && Character.isDigit(c.charAt(0)) && fs.isDirectory(dir + "/" + c)) {
                found = dir + "/" + c;
            }
        }
        return found;
    }

    /** Local directory of the image JRE, when materialized on disk. */
    public Optional<Path> localJavaHome() {
        return javaHome == null ? Optional.empty() : fs.localPath(javaHome);
    }
}
