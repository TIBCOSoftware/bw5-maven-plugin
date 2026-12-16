package com.tibco.bw.maven.plugin.imagecheck.ear;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Everything an EAR needs from the runtime, as found by {@link EarAnalyzer}. */
public final class EarModel {

    /** Where something was found: archive entry plus the activity/resource inside it. */
    public static final class Origin {
        public final String archive;
        public final String path;
        public final String detail;

        public Origin(String archive, String path, String detail) {
            this.archive = archive;
            this.path = path;
            this.detail = detail;
        }

        @Override
        public String toString() {
            return archive + ":" + path + (detail == null || detail.isEmpty() ? "" : " [" + detail + "]");
        }
    }

    /** An activity, starter or group of a process. */
    public static final class ActivityUse {
        public final String type;
        public final String resourceType;
        public final Origin origin;

        public ActivityUse(String type, String resourceType, Origin origin) {
            this.type = type;
            this.resourceType = resourceType;
            this.origin = origin;
        }
    }

    /** A shared resource ({@code BWSharedResource} root) or any other typed resource. */
    public static final class ResourceUse {
        public final String resourceType;
        public final Origin origin;

        public ResourceUse(String resourceType, Origin origin) {
            this.resourceType = resourceType;
            this.origin = origin;
        }
    }

    /** An adapter archive (AAR) and the adapter software it runs on. */
    public static final class AdapterUse {
        public final String aar;
        public final String component;
        public final String minimumVersion;

        public AdapterUse(String aar, String component, String minimumVersion) {
            this.aar = aar;
            this.component = component;
            this.minimumVersion = minimumVersion;
        }
    }

    /** Kinds of Java class requirement. */
    public enum JavaKind {
        /** Class referenced by code compiled into the EAR (Java Code, Java Event Source, custom function). */
        COMPILED_CODE_REFERENCE,
        /** Class named in a Java Method, Java To XML / XML To Java activity. */
        ACTIVITY_CLASS,
        /** Class of a Java Global Instance shared resource. */
        JAVA_GLOBAL_CLASS,
        /** JDBC driver class of a JDBC connection. */
        JDBC_DRIVER,
        /** JNDI initial context factory of a JMS connection. */
        JNDI_CONTEXT_FACTORY
    }

    /** A class that must be loadable at runtime. */
    public static final class JavaRequirement {
        public final String className;
        public final JavaKind kind;
        public final Origin origin;
        /** Raw configured value when it went through a global variable, else {@code null}. */
        public final String configuredValue;

        public JavaRequirement(String className, JavaKind kind, Origin origin, String configuredValue) {
            this.className = className;
            this.kind = kind;
            this.origin = origin;
            this.configuredValue = configuredValue;
        }
    }

    /** A configured class name that could not be determined (e.g. empty global variable). */
    public static final class UnresolvedSetting {
        public final JavaKind kind;
        public final String configuredValue;
        public final Origin origin;

        public UnresolvedSetting(JavaKind kind, String configuredValue, Origin origin) {
            this.kind = kind;
            this.configuredValue = configuredValue;
            this.origin = origin;
        }
    }

    /** One file entry of an alias library. */
    public static final class AliasLibraryEntry {
        public final String library;
        public final String alias;
        public final String fileName;
        public final boolean includeInDeployment;
        public final boolean bundledInEar;

        public AliasLibraryEntry(String library, String alias, String fileName, boolean includeInDeployment,
                boolean bundledInEar) {
            this.library = library;
            this.alias = alias;
            this.fileName = fileName;
            this.includeInDeployment = includeInDeployment;
            this.bundledInEar = bundledInEar;
        }
    }

    public String name;
    public final List<String> archives = new ArrayList<>();
    public final Map<String, String> globalVariables = new TreeMap<>();
    public final Map<String, String> fileAliases = new TreeMap<>();
    public final List<ActivityUse> activities = new ArrayList<>();
    public final List<ResourceUse> resources = new ArrayList<>();
    public final List<AdapterUse> adapters = new ArrayList<>();
    public final List<JavaRequirement> javaRequirements = new ArrayList<>();
    public final List<UnresolvedSetting> unresolved = new ArrayList<>();
    public final List<AliasLibraryEntry> aliasLibraries = new ArrayList<>();
    /** Classes compiled into the EAR itself (Java Code activities, custom functions...): name to origin. */
    public final Map<String, Origin> definedClasses = new TreeMap<>();
    /** Jars shipped inside the EAR (lib.zip or inside the archives): name to bytes. */
    public final Map<String, byte[]> bundledJars = new LinkedHashMap<>();
    public final List<String> warnings = new ArrayList<>();
}
