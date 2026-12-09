package com.tibco.bw.maven.plugin.imagecheck.check;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.tibco.bw.maven.plugin.imagecheck.catalog.AdapterCatalog;
import com.tibco.bw.maven.plugin.imagecheck.catalog.PaletteCatalog;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarModel;
import com.tibco.bw.maven.plugin.imagecheck.image.ClassIndex;
import com.tibco.bw.maven.plugin.imagecheck.image.Contribution;
import com.tibco.bw.maven.plugin.imagecheck.image.JdkClasses;
import com.tibco.bw.maven.plugin.imagecheck.image.PaletteInfo;
import com.tibco.bw.maven.plugin.imagecheck.image.RuntimeInventory;
import com.tibco.bw.maven.plugin.imagecheck.report.Report;
import com.tibco.bw.maven.plugin.imagecheck.report.Report.Severity;
import com.tibco.bw.maven.plugin.imagecheck.report.Report.Status;

/**
 * Compares what an EAR needs ({@link EarModel}) with what an image provides ({@link RuntimeInventory}).
 *
 * <p>Checks, all by name only (nothing is loaded or executed):</p>
 * <ol>
 *   <li>every activity class ({@code pd:type}) is on the engine classpath;</li>
 *   <li>every palette type ({@code pd:resourceType} of activities, {@code resourceType} of shared
 *       resources) is declared by an {@code .aepalette} on the engine classpath;</li>
 *   <li>every adapter (AAR) has its adapter software installed, and in the container image the
 *       start-up script would launch it;</li>
 *   <li>every Java class the custom code needs (classes referenced by compiled Java code, Java
 *       Method / Java To XML / Java Global classes, JDBC drivers, JNDI factories) is in the EAR,
 *       the Java runtime of the image or the engine classpath.</li>
 * </ol>
 * Add-on plugins and adapters installed but not used are listed as information.
 */
public final class Checker {

    private static final int MAX_USAGES = 5;
    private static final String UNKNOWN_ACTIVITY = "ae.activities.unknown";

    public Report check(EarModel ear, RuntimeInventory inv, JdkClasses jdk, String imageSource, String version) {
        Report r = new Report();
        r.version = version;
        describeEar(ear, r);
        describeImage(inv, jdk, imageSource, r);

        ClassIndex earIndex = new ClassIndex();
        for (Map.Entry<String, byte[]> j : ear.bundledJars.entrySet()) {
            earIndex.addJar("EAR " + j.getKey(), j.getValue());
        }

        Map<String, PaletteInfo> requiredPalettes = new TreeMap<>();
        Map<String, Set<String>> paletteTypes = new TreeMap<>();
        Map<String, Set<String>> missingPluginTypes = new TreeMap<>();
        Map<String, String> firstUse = new TreeMap<>();
        checkActivityClasses(ear, inv.index, r, missingPluginTypes, firstUse);
        checkPaletteTypes(ear, inv.index, r, requiredPalettes, paletteTypes, missingPluginTypes, firstUse);
        reportPlugins(inv.index, requiredPalettes, paletteTypes, missingPluginTypes, firstUse, r);
        checkAdapters(ear, inv, r);
        checkJava(ear, inv.index, earIndex, jdk, r);
        checkAliasLibraries(ear, inv.index, r);

        for (String w : ear.warnings) {
            r.add(Severity.WARNING, "ear", w);
        }
        for (String u : inv.index.unreadable()) {
            r.add(Severity.WARNING, "image", "Unreadable jar on the engine classpath: " + u);
        }
        summarize(r);
        return r;
    }

    // ------------------------------------------------------------------ description

    private static void describeEar(EarModel ear, Report r) {
        r.ear.name = ear.name;
        r.ear.archives.addAll(ear.archives);
        r.ear.activities = ear.activities.size();
        r.ear.sharedResources = ear.resources.size();
        r.ear.bundledJars = ear.bundledJars.size();
        r.ear.compiledClasses = ear.definedClasses.size();
    }

    private static void describeImage(RuntimeInventory inv, JdkClasses jdk, String source, Report r) {
        Report.ImageInfo i = r.image;
        i.source = source;
        i.layout = inv.layout;
        i.tibcoHome = inv.tibcoHome;
        i.bwHome = inv.bwHome;
        i.engineTra = inv.engineTra;
        i.javaRuntime = jdk.description();
        i.appAdapterName = inv.appAdapterName;
        i.classpathJars = inv.index.jarCount();
        i.classesIndexed = inv.index.classCount();
        for (RuntimeInventory.ClasspathEntry c : inv.classpath) {
            i.classpath.add(c.path + (c.exists ? " (" + c.jars + " jars)" : " (missing)"));
        }
        for (Contribution c : inv.contributions) {
            i.contributions.add(c.name + (c.tag.isEmpty() ? "" : " " + c.tag) + " [" + (c.adapter ? "adapter" : "plugin")
                    + ", imageId " + c.imageId + ", " + c.zips.size() + " zip(s), " + c.supplementFiles.size()
                    + " supplement file(s)]");
        }
        i.installedProducts.addAll(inv.products);
        i.notes.addAll(inv.notes);
        for (String p : inv.problems) {
            r.add(Severity.ERROR, "image", p);
        }
        if (!jdk.fromImage()) {
            r.add(Severity.WARNING, "java", "Java runtime classes checked against " + jdk.description());
        }
    }

    // ------------------------------------------------------------------ activities and palettes

    private static void checkActivityClasses(EarModel ear, ClassIndex index, Report r,
            Map<String, Set<String>> missingPluginTypes, Map<String, String> firstUse) {
        Map<String, List<EarModel.ActivityUse>> byType = new TreeMap<>();
        for (EarModel.ActivityUse a : ear.activities) {
            byType.computeIfAbsent(a.type, k -> new ArrayList<>()).add(a);
        }
        for (Map.Entry<String, List<EarModel.ActivityUse>> e : byType.entrySet()) {
            String type = e.getKey();
            List<EarModel.ActivityUse> uses = e.getValue();
            Report.TypeItem t = typeItem(type, "activity class", uses.size());
            for (int i = 0; i < Math.min(MAX_USAGES, uses.size()); i++) {
                t.usedIn.add(uses.get(i).origin.toString());
            }
            String resourceType = uses.get(0).resourceType;
            if (type.startsWith("*MISSING") || UNKNOWN_ACTIVITY.equals(resourceType)) {
                t.status = Status.MISSING;
                r.add(Severity.ERROR, "activity", uses.size() + " activities were saved by Designer without their"
                        + " palette ('" + type + "'), so the engine cannot run them; first in " + t.usedIn.get(0));
            } else {
                t.providedBy = index.classProvider(type);
                if (t.providedBy != null) {
                    t.status = Status.OK;
                } else {
                    t.status = Status.MISSING;
                    String hint = PaletteCatalog.pluginHint(type, resourceType);
                    t.plugin = hint == null ? null : PaletteCatalog.displayName(hint);
                    missingPluginTypes.computeIfAbsent(hint == null ? "?" : hint, k -> new TreeSet<>()).add(type);
                    firstUse.putIfAbsent(hint == null ? "?" : hint, t.usedIn.get(0));
                    if (hint == null) {
                        r.add(Severity.ERROR, "plugin", "Activity class " + type + " is not on the engine classpath"
                                + " (providing plugin unknown); used by " + uses.size() + " activities, first in "
                                + t.usedIn.get(0));
                    }
                }
            }
            r.types.add(t);
        }
    }

    private static void checkPaletteTypes(EarModel ear, ClassIndex index, Report r,
            Map<String, PaletteInfo> requiredPalettes, Map<String, Set<String>> paletteTypes,
            Map<String, Set<String>> missingPluginTypes, Map<String, String> firstUse) {
        Map<String, List<EarModel.Origin>> byType = new TreeMap<>();
        for (EarModel.ActivityUse a : ear.activities) {
            if (a.resourceType != null && !a.resourceType.isEmpty() && !UNKNOWN_ACTIVITY.equals(a.resourceType)) {
                byType.computeIfAbsent(a.resourceType, k -> new ArrayList<>()).add(a.origin);
            }
        }
        for (EarModel.ResourceUse res : ear.resources) {
            byType.computeIfAbsent(res.resourceType, k -> new ArrayList<>()).add(res.origin);
        }
        for (Map.Entry<String, List<EarModel.Origin>> e : byType.entrySet()) {
            String type = e.getKey();
            List<EarModel.Origin> uses = e.getValue();
            Report.TypeItem t = typeItem(type, "palette type", uses.size());
            for (int i = 0; i < Math.min(MAX_USAGES, uses.size()); i++) {
                t.usedIn.add(uses.get(i).toString());
            }
            PaletteInfo p = index.paletteFor(type);
            if (p != null) {
                t.status = Status.OK;
                t.providedBy = p.jar;
                t.plugin = p.name;
                if (!PaletteCatalog.isBuiltIn(p.name) && !PaletteCatalog.isAdapterPalette(p.name)) {
                    requiredPalettes.putIfAbsent(p.name, p);
                    paletteTypes.computeIfAbsent(p.name, k -> new TreeSet<>()).add(type);
                }
            } else {
                t.status = Status.MISSING;
                String hint = PaletteCatalog.knownPaletteOf(type);
                t.plugin = hint;
                missingPluginTypes.computeIfAbsent(hint == null ? "?" : hint, k -> new TreeSet<>()).add(type);
                firstUse.putIfAbsent(hint == null ? "?" : hint, t.usedIn.get(0));
                if (hint == null) {
                    r.add(Severity.ERROR, "plugin", "Palette type " + type + " is not declared by any palette on the"
                            + " engine classpath (providing plugin unknown); used " + uses.size() + " times, first in "
                            + t.usedIn.get(0));
                }
            }
            r.types.add(t);
        }
    }

    private static Report.TypeItem typeItem(String type, String kind, int usages) {
        Report.TypeItem t = new Report.TypeItem();
        t.type = type;
        t.kind = kind;
        t.usages = usages;
        return t;
    }

    private static void reportPlugins(ClassIndex index, Map<String, PaletteInfo> required,
            Map<String, Set<String>> paletteTypes, Map<String, Set<String>> missing, Map<String, String> firstUse,
            Report r) {
        for (Map.Entry<String, PaletteInfo> e : required.entrySet()) {
            Report.PluginItem p = new Report.PluginItem();
            p.palette = e.getKey();
            p.name = PaletteCatalog.displayName(e.getKey());
            p.status = Status.OK;
            p.installedVersion = e.getValue().version;
            p.providedBy = e.getValue().jar;
            p.typesUsed.addAll(paletteTypes.get(e.getKey()));
            r.plugins.add(p);
        }
        for (Map.Entry<String, Set<String>> e : missing.entrySet()) {
            String palette = e.getKey();
            if ("?".equals(palette)) {
                Report.PluginItem p = new Report.PluginItem();
                p.name = "Unknown plugin";
                p.status = Status.MISSING;
                p.typesUsed.addAll(e.getValue());
                r.plugins.add(p);
                continue;
            }
            if (required.containsKey(palette)) {
                r.add(Severity.ERROR, "plugin", "Plugin " + PaletteCatalog.displayName(palette) + " (" + palette + " "
                        + required.get(palette).version + ") is installed but does not provide " + e.getValue()
                        + " (different plugin version?); first used in " + firstUse.get(palette));
                continue;
            }
            Report.PluginItem p = new Report.PluginItem();
            p.palette = palette;
            p.name = PaletteCatalog.isBuiltIn(palette) ? "BusinessWorks built-in palette " + palette
                    : PaletteCatalog.displayName(palette);
            p.status = Status.MISSING;
            p.typesUsed.addAll(e.getValue());
            r.plugins.add(p);
            r.add(Severity.ERROR, "plugin", (PaletteCatalog.isBuiltIn(palette) ? p.name
                    : "Plugin " + p.name + " (palette " + palette + ")") + " is not installed: "
                    + e.getValue().size() + " type(s) not provided " + e.getValue() + "; first used in "
                    + firstUse.get(palette));
        }
        Set<String> seen = new LinkedHashSet<>(required.keySet());
        seen.addAll(missing.keySet());
        Map<String, PaletteInfo> installed = new TreeMap<>();
        for (PaletteInfo p : index.palettes()) {
            if (!PaletteCatalog.isBuiltIn(p.name) && !PaletteCatalog.isAdapterPalette(p.name)) {
                installed.putIfAbsent(p.name, p);
            }
        }
        for (PaletteInfo p : installed.values()) {
            if (seen.contains(p.name)) {
                continue;
            }
            Report.PluginItem item = new Report.PluginItem();
            item.palette = p.name;
            item.name = PaletteCatalog.displayName(p.name);
            item.status = Status.NOT_USED;
            item.installedVersion = p.version;
            item.providedBy = p.jar;
            r.plugins.add(item);
            r.add(Severity.INFO, "plugin", "Plugin " + item.name + " (" + p.name + " " + p.version
                    + ") is installed but the EAR does not use it");
        }
    }

    // ------------------------------------------------------------------ adapters

    private static void checkAdapters(EarModel ear, RuntimeInventory inv, Report r) {
        Set<String> requiredDirs = new TreeSet<>();
        Set<String> startNames = new TreeSet<>();
        for (EarModel.AdapterUse a : ear.adapters) {
            Report.AdapterItem item = new Report.AdapterItem();
            item.component = a.component;
            item.requiredBy = a.aar;
            item.minimumVersion = a.minimumVersion;
            List<String> dirs = AdapterCatalog.installDirs(a.component);
            requiredDirs.addAll(dirs);
            RuntimeInventory.InstalledAdapter found = null;
            for (RuntimeInventory.InstalledAdapter ia : inv.adapters) {
                if (dirs.contains(ia.name)) {
                    found = ia;
                }
            }
            if (found == null) {
                item.status = Status.MISSING;
                r.add(Severity.ERROR, "adapter", "Adapter " + a.component + " needed by " + a.aar + " is not installed"
                        + " (expected " + inv.tibcoHome + "/adapter/" + dirs.get(0) + "/<version>/bin"
                        + ("bw5ce".equals(inv.layout) ? ", or an adapter contribution in /app/artifacts/contribs" : "")
                        + ")");
            } else {
                item.status = Status.OK;
                item.installedVersion = found.version;
                item.installedPath = found.path;
                item.source = found.source;
            }
            r.adapters.add(item);
            if ("bw5ce".equals(inv.layout)) {
                String start = AdapterCatalog.startName(a.component);
                startNames.add(start);
                if (!AdapterCatalog.CONTAINER_STARTABLE.contains(start)) {
                    r.add(Severity.ERROR, "adapter", "The container start-up script cannot start adapter "
                            + a.component + " (" + a.aar + "); it supports " + new TreeSet<>(AdapterCatalog.CONTAINER_STARTABLE));
                }
            }
        }
        if ("bw5ce".equals(inv.layout) && !ear.adapters.isEmpty()) {
            if (startNames.size() > 1) {
                r.add(Severity.ERROR, "adapter", "The EAR needs adapters " + startNames + " but the container start-up"
                        + " script starts a single adapter type (APP_ADAPTER_NAME)");
            }
            if (inv.appAdapterName == null) {
                r.add(Severity.WARNING, "adapter", "No adapter contribution sets APP_ADAPTER_NAME and the image does"
                        + " not define it: the start-up script will only start the adapter if APP_ADAPTER_NAME="
                        + String.join("|", startNames) + " is set in the container environment");
            } else if (startNames.size() == 1 && !startNames.contains(inv.appAdapterName)) {
                r.add(Severity.ERROR, "adapter", "The image would start adapter '" + inv.appAdapterName
                        + "' (APP_ADAPTER_NAME) but the EAR needs " + startNames);
            }
        }
        Set<String> reported = new TreeSet<>();
        for (RuntimeInventory.InstalledAdapter ia : inv.adapters) {
            if (requiredDirs.contains(ia.name) || !reported.add(ia.name)) {
                continue;
            }
            Report.AdapterItem item = new Report.AdapterItem();
            item.component = ia.name;
            item.status = Status.NOT_USED;
            item.installedVersion = ia.version;
            item.installedPath = ia.path;
            item.source = ia.source;
            r.adapters.add(item);
            r.add(Severity.INFO, "adapter", "Adapter " + ia.name + " " + ia.version + " is installed but the EAR does"
                    + " not use it");
        }
    }

    // ------------------------------------------------------------------ Java

    private static void checkJava(EarModel ear, ClassIndex index, ClassIndex earIndex, JdkClasses jdk, Report r) {
        Map<String, List<EarModel.JavaRequirement>> byClass = new TreeMap<>();
        for (EarModel.JavaRequirement j : ear.javaRequirements) {
            byClass.computeIfAbsent(j.className, k -> new ArrayList<>()).add(j);
        }
        for (Map.Entry<String, List<EarModel.JavaRequirement>> e : byClass.entrySet()) {
            String cls = e.getKey();
            List<EarModel.JavaRequirement> reqs = e.getValue();
            Report.JavaClassItem item = new Report.JavaClassItem();
            item.className = cls;
            item.usages = reqs.size();
            Set<String> kinds = new TreeSet<>();
            for (EarModel.JavaRequirement j : reqs) {
                kinds.add(j.kind.name());
            }
            item.kinds.addAll(kinds);
            for (int i = 0; i < Math.min(MAX_USAGES, reqs.size()); i++) {
                EarModel.JavaRequirement j = reqs.get(i);
                item.usedIn.add(j.origin + (j.configuredValue == null ? "" : " via " + j.configuredValue));
            }
            item.providedBy = provider(cls, ear, index, earIndex, jdk);
            item.status = item.providedBy == null ? Status.MISSING : Status.OK;
            if (item.providedBy == null) {
                r.add(Severity.ERROR, "java", describeKinds(kinds) + " " + cls + " is not in the EAR, the Java runtime"
                        + " or the engine classpath" + hint(cls) + "; used " + reqs.size() + " times, first in "
                        + item.usedIn.get(0));
            }
            r.javaClasses.add(item);
        }
        r.javaClasses.sort(Comparator.comparing((Report.JavaClassItem j) -> j.status != Status.MISSING)
                .thenComparing(j -> j.className));
        for (EarModel.UnresolvedSetting u : ear.unresolved) {
            r.add(Severity.WARNING, "java", "Cannot verify " + u.kind.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ') + " '"
                    + u.configuredValue + "' of " + u.origin + ": its value depends on the deployment");
        }
    }

    private static String hint(String cls) {
        if (cls.startsWith("tibcosoftwareinc.jdbc.")) {
            return " (DataDirect driver bundled with older BusinessWorks releases, not part of this installation)";
        }
        if (cls.startsWith("java.") || cls.startsWith("javax.") || cls.startsWith("sun.") || cls.startsWith("jdk.")
                || cls.startsWith("com.sun.")) {
            return " (Java platform class: the image Java runtime may have been reduced with jlink and lack its module)";
        }
        return "";
    }

    private static String describeKinds(Set<String> kinds) {
        if (kinds.contains("JDBC_DRIVER")) {
            return "JDBC driver";
        }
        if (kinds.contains("JNDI_CONTEXT_FACTORY")) {
            return "JNDI context factory";
        }
        if (kinds.contains("JAVA_GLOBAL_CLASS")) {
            return "Java Global Instance class";
        }
        if (kinds.contains("ACTIVITY_CLASS")) {
            return "Java activity class";
        }
        return "Class referenced by custom Java code";
    }

    private static String provider(String cls, EarModel ear, ClassIndex index, ClassIndex earIndex, JdkClasses jdk) {
        if (ear.definedClasses.containsKey(cls)) {
            return "EAR (compiled in " + ear.definedClasses.get(cls) + ")";
        }
        String p = earIndex.classProvider(cls);
        if (p != null) {
            return p;
        }
        if (jdk.has(cls)) {
            return "Java runtime";
        }
        return index.classProvider(cls);
    }

    private static void checkAliasLibraries(EarModel ear, ClassIndex index, Report r) {
        Map<String, Report.AliasLibraryItem> items = new LinkedHashMap<>();
        for (EarModel.AliasLibraryEntry a : ear.aliasLibraries) {
            String key = a.library + "|" + a.fileName;
            if (items.containsKey(key)) {
                continue;
            }
            Report.AliasLibraryItem item = new Report.AliasLibraryItem();
            item.library = a.library;
            item.file = a.fileName;
            item.includeInDeployment = a.includeInDeployment;
            if (a.bundledInEar) {
                item.providedBy = "EAR lib.zip";
            } else {
                item.providedBy = index.jarByName(a.fileName);
                if (item.providedBy == null) {
                    r.add(Severity.WARNING, "java", "Alias library " + a.library + " file " + a.fileName
                            + " is neither in the EAR" + (a.includeInDeployment ? " (marked include in deployment)" : "")
                            + " nor on the engine classpath by that name; the classes it must provide are checked"
                            + " individually");
                }
            }
            items.put(key, item);
        }
        r.aliasLibraries.addAll(items.values());
    }

    // ------------------------------------------------------------------ summary

    private static void summarize(Report r) {
        Report.Summary s = r.summary;
        for (Report.Finding f : r.findings) {
            if (f.severity == Severity.ERROR) {
                s.errors++;
            } else if (f.severity == Severity.WARNING) {
                s.warnings++;
            }
        }
        for (Report.PluginItem p : r.plugins) {
            if (p.status != Status.NOT_USED) {
                s.pluginsRequired++;
            }
            if (p.status == Status.MISSING) {
                s.pluginsMissing++;
            }
            if (p.status == Status.NOT_USED) {
                s.pluginsNotUsed++;
            }
        }
        for (Report.AdapterItem a : r.adapters) {
            if (a.status != Status.NOT_USED) {
                s.adaptersRequired++;
            }
            if (a.status == Status.MISSING) {
                s.adaptersMissing++;
            }
        }
        for (Report.TypeItem t : r.types) {
            if ("activity class".equals(t.kind)) {
                s.activityTypes++;
            } else {
                s.resourceTypes++;
            }
        }
        s.javaClassesChecked = r.javaClasses.size();
        s.javaClassesMissing = (int) r.javaClasses.stream().filter(j -> j.status == Status.MISSING).count();
        s.result = r.failed() ? "FAIL" : "PASS";
        r.findings.sort(Comparator.comparing((Report.Finding f) -> f.severity));
    }
}
