package com.tibco.bw.maven.plugin.imagecheck.report;

import java.io.PrintStream;

import com.tibco.bw.maven.plugin.imagecheck.report.Report.Status;

/** Console rendering of a {@link Report}. */
public final class TextReport {

    private TextReport() {
    }

    public static void print(Report r, PrintStream out, boolean verbose) {
        Report.Summary s = r.summary;
        out.println("BW5 image check: " + s.result + " (" + s.errors + " error(s), " + s.warnings + " warning(s))");
        out.println("  EAR:   " + r.ear.name + " - " + r.ear.activities + " activities, " + r.ear.sharedResources
                + " resources, " + r.ear.compiledClasses + " compiled Java classes, " + r.ear.bundledJars + " bundled jars");
        out.println("  Image: " + r.image.source + " - layout " + r.image.layout + ", " + r.image.classpathJars
                + " jars / " + r.image.classesIndexed + " classes on the engine classpath");
        out.println("  Java:  " + r.image.javaRuntime);
        if (r.image.appAdapterName != null) {
            out.println("  APP_ADAPTER_NAME: " + r.image.appAdapterName);
        }
        for (String c : r.image.contributions) {
            out.println("  Contribution: " + c);
        }

        out.println();
        out.println("Plugins (" + s.pluginsRequired + " required, " + s.pluginsMissing + " missing, " + s.pluginsNotUsed
                + " installed and not used):");
        if (r.plugins.isEmpty()) {
            out.println("  (none: the EAR only uses built-in palettes and no add-on is installed)");
        }
        for (Report.PluginItem p : r.plugins) {
            out.println("  " + tag(p.status) + p.name + (p.palette == null || p.palette.equals(p.name) ? "" : " [" + p.palette + "]")
                    + (p.installedVersion == null ? "" : " " + p.installedVersion)
                    + (p.status == Status.MISSING ? " - needs " + p.typesUsed : ""));
        }

        out.println();
        out.println("Adapters (" + s.adaptersRequired + " required, " + s.adaptersMissing + " missing):");
        if (r.adapters.isEmpty()) {
            out.println("  (none)");
        }
        for (Report.AdapterItem a : r.adapters) {
            out.println("  " + tag(a.status) + a.component
                    + (a.requiredBy == null ? "" : " for " + a.requiredBy)
                    + (a.installedPath == null ? "" : " - " + a.installedPath)
                    + (a.source == null || "image".equals(a.source) ? "" : " (" + a.source + ")"));
        }

        out.println();
        out.println("Java classes (" + s.javaClassesChecked + " checked, " + s.javaClassesMissing + " missing):");
        for (Report.JavaClassItem j : r.javaClasses) {
            if (verbose || j.status != Status.OK || !"Java runtime".equals(j.providedBy)) {
                out.println("  " + tag(j.status) + j.className + " " + j.kinds
                        + (j.providedBy == null ? "" : " <- " + j.providedBy));
            }
        }
        if (!verbose) {
            out.println("  (classes of the Java runtime omitted; use --verbose to list them)");
        }
        for (Report.AliasLibraryItem a : r.aliasLibraries) {
            out.println("  Alias library " + a.library + ": " + a.file + " <- "
                    + (a.providedBy == null ? "not found" : a.providedBy));
        }

        if (verbose) {
            out.println();
            out.println("Activity classes and palette types (" + s.activityTypes + " + " + s.resourceTypes + "):");
            for (Report.TypeItem t : r.types) {
                out.println("  " + tag(t.status) + t.type + " (" + t.kind + ", " + t.usages + "x)"
                        + (t.providedBy == null ? "" : " <- " + t.providedBy));
            }
            out.println();
            out.println("Engine classpath:");
            for (String c : r.image.classpath) {
                out.println("  " + c);
            }
        }

        if (!r.findings.isEmpty()) {
            out.println();
            out.println("Findings:");
            for (Report.Finding f : r.findings) {
                out.println("  " + f.severity + " [" + f.category + "] " + f.message);
            }
        }
    }

    private static String tag(Status s) {
        switch (s) {
            case OK:
                return "[OK]       ";
            case MISSING:
                return "[MISSING]  ";
            case NOT_USED:
                return "[NOT USED] ";
            default:
                return "[?]        ";
        }
    }
}
