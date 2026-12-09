package com.tibco.bw.maven.plugin.imagecheck.image;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only view of a TIBCO {@code .tra} launcher file.
 *
 * <p>Entries are written either {@code key=value} or {@code key value} and one file mixes both
 * (same rules as the {@code TraFile} helper of the Maven plugin). When a key appears more than once
 * the last occurrence wins, which is how the start-up scripts of the container image override
 * entries (they append lines).</p>
 */
public final class TraFile {

    private static final Pattern VAR = Pattern.compile("%([A-Za-z0-9_]+)%");

    private final Map<String, String> entries;

    private TraFile(Map<String, String> entries) {
        this.entries = entries;
    }

    public static TraFile parse(byte[] content) throws IOException {
        Map<String, String> map = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(content),
                StandardCharsets.ISO_8859_1))) {
            String line;
            while ((line = r.readLine()) != null) {
                String l = line.trim();
                if (l.isEmpty() || l.startsWith("#")) {
                    continue;
                }
                int sep = -1;
                for (int i = 0; i < l.length(); i++) {
                    char c = l.charAt(i);
                    if (c == '=' || c == ' ' || c == '\t') {
                        sep = i;
                        break;
                    }
                }
                if (sep <= 0) {
                    continue;
                }
                map.put(l.substring(0, sep), l.substring(sep + 1).trim());
            }
        }
        return new TraFile(map);
    }

    public String get(String key) {
        return entries.get(key);
    }

    /** Overrides an entry (to replay what a start-up script does to the file). */
    public void put(String key, String value) {
        entries.put(key, value);
    }

    /**
     * Expands {@code %NAME%} references with the {@code tibco.env.NAME} entries, recursively.
     * Unknown variables are left in place.
     */
    public String expand(String value) {
        if (value == null) {
            return null;
        }
        String v = value;
        for (int depth = 0; depth < 10; depth++) {
            Matcher m = VAR.matcher(v);
            StringBuffer sb = new StringBuffer();
            boolean changed = false;
            while (m.find()) {
                String repl = entries.get("tibco.env." + m.group(1));
                if (repl != null) {
                    changed = true;
                    m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                }
            }
            m.appendTail(sb);
            v = sb.toString();
            if (!changed) {
                break;
            }
        }
        return v;
    }

    /**
     * Classpath entries of {@code key} after expansion. Both {@code :} and {@code ;} are taken as
     * separators (the shipped {@code bwengine.tra} contains {@code %TPCL_HOME%/native-jdbc;%TPCL_HOME%/jdbc}),
     * and entries still containing an unresolved variable are dropped.
     */
    public List<String> classpath(String key) {
        List<String> out = new ArrayList<>();
        String v = expand(get(key));
        if (v == null) {
            return out;
        }
        for (String s : v.split("[:;]")) {
            String t = s.trim();
            if (!t.isEmpty() && !t.contains("%")) {
                out.add(t);
            }
        }
        return out;
    }
}
