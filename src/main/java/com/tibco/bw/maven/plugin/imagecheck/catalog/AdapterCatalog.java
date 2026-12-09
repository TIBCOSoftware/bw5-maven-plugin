package com.tibco.bw.maven.plugin.imagecheck.catalog;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Relation between the adapter software named by an AAR ({@code componentSoftwareName} of its
 * {@code TIBCO.xml}), its installation directory under {@code $TIBCO_HOME/adapter} and the
 * {@code APP_ADAPTER_NAME} the BW5 container start-up script uses to launch it.
 */
public final class AdapterCatalog {

    /** Component names whose installation directory differs from the component name. */
    private static final Map<String, String> INSTALL_DIR = Map.of(
            "adb", "adadb",
            "adr3TID", "adr3");

    /** Component names launched under another APP_ADAPTER_NAME. */
    private static final Map<String, String> START_NAME = Map.of(
            "adr3TID", "adr3");

    /** Adapters the BW5 container start-up script (adapterutils.sh) knows how to start. */
    public static final Set<String> CONTAINER_STARTABLE = Set.of(
            "adfiles", "adb", "adldap", "adsbl", "adpsft8", "adr3", "adjdexe", "adas400", "adtuxedo");

    private AdapterCatalog() {
    }

    /** Candidate installation directory names for a component. */
    public static List<String> installDirs(String component) {
        String mapped = INSTALL_DIR.get(component);
        if (mapped != null) {
            return List.of(mapped);
        }
        return component.startsWith("ad") ? List.of(component) : List.of(component, "ad" + component);
    }

    /** APP_ADAPTER_NAME value that starts this component in the container image. */
    public static String startName(String component) {
        return START_NAME.getOrDefault(component, component);
    }
}
