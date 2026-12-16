package com.tibco.bw.maven.plugin.imagecheck.catalog;

import com.tibco.bw.maven.plugin.doc.PluginRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Static knowledge about palettes:
 * <ul>
 *   <li>the palettes shipped with BusinessWorks 5.16 / TRA 5.13 themselves (found in the BW5 container
 *       base image, which has no add-on installed) - anything else on the engine classpath is an
 *       add-on plugin;</li>
 *   <li>design-time palettes installed by adapters (not plugins);</li>
 *   <li>friendly names of the add-on palettes;</li>
 *   <li>a catalog type to palette taken from a reference installation with many add-ons
 *       ({@code known-palette-types.tsv}), only used to name what is missing.</li>
 * </ul>
 */
public final class PaletteCatalog {

    /** Palettes of the BW 5.16 / TRA 5.13 base installation. */
    public static final Set<String> BUILT_IN = Set.of(
            "aa.adapteradministrator.palette", "ae.aepalette.ae.palette", "ae.palette.Filepalette",
            "ae.palette.FTPpalette", "ae.palette.GeneralPalette", "ae.palette.java.palette",
            "ae.palette.JDBCpalette", "ae.palette.JMS.palette", "ae.palette.jrmi.palette",
            "ae.palette.Mail.palette", "ae.palette.parsepalette", "ae.palette.Policy", "ae.palette.rvpalette",
            "ae.palette.SOAPpalette", "ae.palette.transaction.palette", "ae.palette.xml.palette",
            "ae.pallette.tcp.pallette", "ae.process.palette", "ae.repo.palette", "httppalette.httpplugins",
            "palette.ae.metadata", "palette.generalpalette", "service.palette", "turbo.palette",
            "wsdlresource.palette");

    /** Design-time palettes of adapters (adapter software is checked separately). */
    public static final Set<String> ADAPTER_PALETTES = Set.of(
            "adb.palette", "as400.palette", "FileAdapter.palette", "jde.palette", "ldapadapter.palette",
            "r3.aer3adapter.palette");

    private static final Map<String, String> DISPLAY = Map.ofEntries(
            Map.entry("plugin.bwmq", "IBM MQ"),
            Map.entry("ae.palette.kafka.palette", "Apache Kafka"),
            Map.entry("ae.palette.copybookpalette", "COBOL Copybook"),
            Map.entry("ae.palette.jsonpalette", "REST and JSON"),
            Map.entry("wadlresource.palette", "REST and JSON (WADL)"),
            Map.entry("ae.palette.Salesforcepalette", "Salesforce"),
            Map.entry("xref.palette", "Smart Mapper / XRef"),
            Map.entry("ae.palette.SFTPpalette", "SFTP"),
            Map.entry("ae.palette.mongodb.palette", "MongoDB"),
            Map.entry("ae.palette.pulsar", "Apache Pulsar"),
            Map.entry("ae.palette.facebook", "Facebook"),
            Map.entry("ae.palette.iProcess.palette", "iProcess"),
            Map.entry("ae.palette.B2B", "BusinessConnect"),
            Map.entry("bw.palette.hl7", "HL7"),
            Map.entry("plugin.cicspi", "IBM CICS PI"),
            Map.entry("adswift.palette.swiftcheck", "SWIFT"),
            Map.entry("adswift.palette.swiftmxcheck", "SWIFT MX"));

    private static final Map<String, String[]> KNOWN_TYPES = load();

    private PaletteCatalog() {
    }

    private static Map<String, String[]> load() {
        Map<String, String[]> m = new HashMap<>();
        try (InputStream in = PaletteCatalog.class.getResourceAsStream(
                "/com/tibco/bw/maven/plugin/imagecheck/known-palette-types.tsv");
                BufferedReader r = in == null ? null
                        : new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            if (r == null) {
                return m;
            }
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#") || line.isEmpty()) {
                    continue;
                }
                String[] f = line.split("\t");
                if (f.length >= 2) {
                    m.put(f[0], new String[] {f[1], f.length > 2 ? f[2] : ""});
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return m;
    }

    public static boolean isBuiltIn(String palette) {
        return BUILT_IN.contains(palette);
    }

    public static boolean isAdapterPalette(String palette) {
        return ADAPTER_PALETTES.contains(palette);
    }

    /** Friendly name of a palette, or the palette name itself. */
    public static String displayName(String palette) {
        return DISPLAY.getOrDefault(palette, palette);
    }

    /** Palette that declares the type in the reference installation, or {@code null}. */
    public static String knownPaletteOf(String type) {
        String[] v = KNOWN_TYPES.get(type);
        return v == null ? null : v[0];
    }

    /**
     * Best guess of the plugin providing an activity: the palette of its resource type, else the
     * plugin registry of the Maven plugin documentation.
     */
    public static String pluginHint(String activityClass, String resourceType) {
        if (resourceType != null) {
            String p = knownPaletteOf(resourceType);
            if (p != null) {
                return p;
            }
        }
        if (activityClass != null) {
            String code = PluginRegistry.getPlugin(activityClass);
            if (code != null) {
                return PluginRegistry.getPluginInfo(code)[0];
            }
        }
        return null;
    }
}
