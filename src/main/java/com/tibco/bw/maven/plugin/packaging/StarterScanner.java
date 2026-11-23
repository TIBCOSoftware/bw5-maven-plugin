package com.tibco.bw.maven.plugin.packaging;

import com.tibco.bw.maven.plugin.descriptor.ProcessParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds the process starters and service agents of a BW project and of the project libraries it
 * imports, and selects which of them {@code bw5:run} should keep from starting.
 *
 * <p>The engine skips a starter at startup when its {@code EnableOnStartup.<name>} property is
 * {@code false}. {@code <name>} is the BW repository path without the leading slash —
 * {@code Folder/Receive.process}, {@code Folder/Global.serviceagent} — for processes and service
 * agents alike; it is also the key TIBCO's deployment agent writes for each {@code <bwprocess>}
 * of a deployment config. A process inside a projlib keeps its library-relative path.</p>
 */
final class StarterScanner {

    private StarterScanner() { /* utility class */ }

    /** A process starter or service agent: its engine name, starter name and type. */
    static final class Starter {
        /** Repository path without leading slash — the {@code EnableOnStartup.} key. */
        final String path;
        /** Starter activity name (process) or {@code <config><name>} (service agent). */
        final String name;
        /** Starter {@code <pd:type>} (process) or {@code <resourceType>} (service agent). */
        final String type;

        Starter(String path, String name, String type) {
            this.path = path;
            this.name = name != null ? name : "";
            this.type = type != null ? type : "";
        }
    }

    /** Starters of the BW sources under {@code root}; files that cannot be parsed are skipped. */
    static List<Starter> scanDirectory(File root) throws IOException {
        List<Starter> starters = new ArrayList<>();
        if (!root.isDirectory()) {
            return starters;
        }
        Path base = root.toPath();
        try (Stream<Path> walk = Files.walk(base)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String relative = base.relativize(p).toString().replace(File.separatorChar, '/');
                if (Files.isRegularFile(p) && isCandidate(relative)) {
                    try (InputStream in = Files.newInputStream(p)) {
                        addIfStarter(starters, relative, in);
                    }
                }
            }
        }
        return starters;
    }

    /** Starters inside a {@code .projlib} archive (or an exploded library directory). */
    static List<Starter> scanProjlib(File projlib) throws IOException {
        if (projlib.isDirectory()) {
            return scanDirectory(projlib);
        }
        List<Starter> starters = new ArrayList<>();
        try (ZipFile zip = new ZipFile(projlib)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("/")) {
                    name = name.substring(1);
                }
                if (!e.isDirectory() && isCandidate(name)) {
                    try (InputStream in = zip.getInputStream(e)) {
                        addIfStarter(starters, name, in);
                    }
                }
            }
        }
        return starters;
    }

    private static boolean isCandidate(String relative) {
        String lower = relative.toLowerCase(Locale.ROOT);
        return (lower.endsWith(".process") || lower.endsWith(".serviceagent"))
            && !relative.startsWith("target/");
    }

    /** Adds the resource at {@code path} when it is a starter; unparseable files are skipped. */
    private static boolean addIfStarter(List<Starter> starters, String path, InputStream in) {
        ProcessParser parser = new ProcessParser();
        ProcessParser.ProcessMetadata meta;
        try {
            meta = path.toLowerCase(Locale.ROOT).endsWith(".serviceagent")
                ? parser.parseServiceAgent(in) : parser.parse(in);
        } catch (Exception e) {
            // Not well-formed or not a BW resource: nothing that can be started.
            return false;
        }
        return meta.hasStarter && starters.add(new Starter(path, meta.starterName, meta.starterType));
    }

    /**
     * Engine names of the starters matched by any name or type pattern, in scan order.
     * Patterns use the glob wildcards {@code *} and {@code ?} and are case-sensitive.
     *
     * <ul>
     *   <li>A name pattern is tried against the path with and without its leading slash and
     *       extension, and against the starter's own name.</li>
     *   <li>A type pattern is tried against the full type and its simple name
     *       ({@code TimerEventSource}).</li>
     * </ul>
     *
     * @param unmatched receives every pattern that selected nothing, so typos can be reported
     */
    static Set<String> select(List<Starter> starters, List<String> namePatterns,
            List<String> typePatterns, Collection<String> unmatched) {
        Set<String> selected = new LinkedHashSet<>();
        for (String pattern : nonNull(namePatterns)) {
            Pattern rx = glob(pattern);
            boolean hit = false;
            for (Starter s : starters) {
                if (anyMatches(rx, nameCandidates(s))) {
                    selected.add(s.path);
                    hit = true;
                }
            }
            if (!hit) unmatched.add(pattern);
        }
        for (String pattern : nonNull(typePatterns)) {
            Pattern rx = glob(pattern);
            boolean hit = false;
            for (Starter s : starters) {
                int dot = s.type.lastIndexOf('.');
                if (anyMatches(rx, s.type, dot >= 0 ? s.type.substring(dot + 1) : s.type)) {
                    selected.add(s.path);
                    hit = true;
                }
            }
            if (!hit) unmatched.add(pattern);
        }
        return selected;
    }

    private static String[] nameCandidates(Starter s) {
        int dot = s.path.lastIndexOf('.');
        String bare = dot > 0 ? s.path.substring(0, dot) : s.path;
        return new String[] {s.path, "/" + s.path, bare, "/" + bare, s.name};
    }

    private static boolean anyMatches(Pattern rx, String... candidates) {
        for (String c : candidates) {
            if (!c.isEmpty() && rx.matcher(c).matches()) return true;
        }
        return false;
    }

    private static List<String> nonNull(List<String> patterns) {
        return patterns != null ? patterns : Collections.emptyList();
    }

    /** Glob → regex: {@code *} any run of characters, {@code ?} one character. */
    static Pattern glob(String glob) {
        StringBuilder rx = new StringBuilder();
        StringBuilder literal = new StringBuilder();
        for (char c : glob.trim().toCharArray()) {
            if (c == '*' || c == '?') {
                if (literal.length() > 0) {
                    rx.append(Pattern.quote(literal.toString()));
                    literal.setLength(0);
                }
                rx.append(c == '*' ? ".*" : ".");
            } else {
                literal.append(c);
            }
        }
        if (literal.length() > 0) rx.append(Pattern.quote(literal.toString()));
        return Pattern.compile(rx.toString());
    }
}
