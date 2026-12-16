package com.tibco.bw.maven.plugin.imagecheck.image;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A palette declared by an {@code .aepalette} file inside a jar: its name, version and the
 * activity/resource types it provides ({@code palette.entry type="..."} and
 * {@code palette.objectfactory type="..."}, e.g. {@code ae.process.group}). These types are what the
 * {@code pd:resourceType} of activities and the {@code resourceType} of shared resources refer to.
 */
public final class PaletteInfo {

    private static final Pattern PALETTE = Pattern.compile("<palette\\b([^>]*)>");
    private static final Pattern ATTR = Pattern.compile("(\\w+)=\"([^\"]*)\"");
    private static final Pattern ENTRY =
            Pattern.compile("<palette\\.(?:entry|objectfactory)\\b[^>]*\\btype=\"([^\"]+)\"");
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    public final String name;
    public final String version;
    public final String jar;
    public final Set<String> types;

    public PaletteInfo(String name, String version, String jar, Set<String> types) {
        this.name = name;
        this.version = version;
        this.jar = jar;
        this.types = Collections.unmodifiableSet(types);
    }

    public static PaletteInfo parse(String raw, String jar) {
        String content = COMMENT.matcher(raw).replaceAll("");
        String name = "";
        String version = "";
        Matcher p = PALETTE.matcher(content);
        if (p.find()) {
            Matcher a = ATTR.matcher(p.group(1));
            while (a.find()) {
                if ("name".equals(a.group(1))) {
                    name = a.group(2);
                } else if ("version".equals(a.group(1))) {
                    version = a.group(2);
                }
            }
        }
        Set<String> types = new LinkedHashSet<>();
        Matcher e = ENTRY.matcher(content);
        while (e.find()) {
            types.add(e.group(1));
        }
        return new PaletteInfo(name, version, jar, types);
    }
}
