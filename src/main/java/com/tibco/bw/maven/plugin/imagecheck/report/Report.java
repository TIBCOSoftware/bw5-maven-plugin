package com.tibco.bw.maven.plugin.imagecheck.report;

import java.util.ArrayList;
import java.util.List;

/** Result of a check; serialized as is to JSON. */
public final class Report {

    public enum Severity { ERROR, WARNING, INFO }

    public enum Status { OK, MISSING, NOT_USED, UNVERIFIED }

    /** A message with a severity; any {@code ERROR} makes the check fail. */
    public static final class Finding {
        public final Severity severity;
        public final String category;
        public final String message;

        public Finding(Severity severity, String category, String message) {
            this.severity = severity;
            this.category = category;
            this.message = message;
        }
    }

    public static final class Summary {
        public String result;
        public int errors;
        public int warnings;
        public int pluginsRequired;
        public int pluginsMissing;
        public int pluginsNotUsed;
        public int adaptersRequired;
        public int adaptersMissing;
        public int activityTypes;
        public int resourceTypes;
        public int javaClassesChecked;
        public int javaClassesMissing;
    }

    public static final class EarInfo {
        public String name;
        public List<String> archives = new ArrayList<>();
        public int activities;
        public int sharedResources;
        public int bundledJars;
        public int compiledClasses;
    }

    public static final class ImageInfo {
        public String source;
        public String layout;
        public String tibcoHome;
        public String bwHome;
        public String engineTra;
        public String javaRuntime;
        public String appAdapterName;
        public int classpathJars;
        public int classesIndexed;
        public List<String> classpath = new ArrayList<>();
        public List<String> contributions = new ArrayList<>();
        public List<String> installedProducts = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
    }

    /** An add-on plugin (palette) required by the EAR and/or installed in the image. */
    public static final class PluginItem {
        public String palette;
        public String name;
        public Status status;
        public String installedVersion;
        public String providedBy;
        public List<String> typesUsed = new ArrayList<>();
    }

    public static final class AdapterItem {
        public String component;
        public Status status;
        public String requiredBy;
        public String minimumVersion;
        public String installedVersion;
        public String installedPath;
        public String source;
    }

    /** An activity class or palette type and where it is provided. */
    public static final class TypeItem {
        public String type;
        public String kind;
        public Status status;
        public String providedBy;
        public String plugin;
        public int usages;
        public List<String> usedIn = new ArrayList<>();
    }

    public static final class JavaClassItem {
        public String className;
        public List<String> kinds = new ArrayList<>();
        public Status status;
        public String providedBy;
        public int usages;
        public List<String> usedIn = new ArrayList<>();
    }

    public static final class AliasLibraryItem {
        public String library;
        public String file;
        public boolean includeInDeployment;
        public String providedBy;
    }

    public String tool = "bw5-image-checker";
    public String version;
    public Summary summary = new Summary();
    public EarInfo ear = new EarInfo();
    public ImageInfo image = new ImageInfo();
    public List<PluginItem> plugins = new ArrayList<>();
    public List<AdapterItem> adapters = new ArrayList<>();
    public List<TypeItem> types = new ArrayList<>();
    public List<JavaClassItem> javaClasses = new ArrayList<>();
    public List<AliasLibraryItem> aliasLibraries = new ArrayList<>();
    public List<Finding> findings = new ArrayList<>();

    public void add(Severity s, String category, String message) {
        findings.add(new Finding(s, category, message));
    }

    public boolean failed() {
        return findings.stream().anyMatch(f -> f.severity == Severity.ERROR);
    }
}
