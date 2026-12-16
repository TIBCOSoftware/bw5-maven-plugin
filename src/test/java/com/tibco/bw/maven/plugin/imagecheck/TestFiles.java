package com.tibco.bw.maven.plugin.imagecheck;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builders for the zip/jar/EAR fixtures of the tests. */
public final class TestFiles {

    private TestFiles() {
    }

    /** Zip with the given entries (String values are written as UTF-8). */
    public static byte[] zip(Map<String, ?> entries) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bo)) {
                for (Map.Entry<String, ?> e : entries.entrySet()) {
                    z.putNextEntry(new ZipEntry(e.getKey()));
                    Object v = e.getValue();
                    z.write(v instanceof byte[] ? (byte[]) v : String.valueOf(v).getBytes(StandardCharsets.UTF_8));
                    z.closeEntry();
                }
            }
            return bo.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Map<String, Object> entries(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /** A jar with empty class files for the given class names. */
    public static byte[] jarWithClasses(String... classNames) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String c : classNames) {
            m.put(c.replace('.', '/') + ".class", new byte[] {(byte) 0xCA, (byte) 0xFE});
        }
        return zip(m);
    }

    /** Bytes of a class of the test class path. */
    public static byte[] classBytes(Class<?> c) {
        String res = "/" + c.getName().replace('.', '/') + ".class";
        try (InputStream in = c.getResourceAsStream(res)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String palette(String name, String version, String... types) {
        StringBuilder sb = new StringBuilder("<palette name=\"" + name + "\" version=\"" + version + "\">\n");
        for (String t : types) {
            sb.append("  <palette.entry type=\"").append(t).append("\"/>\n");
        }
        return sb.append("</palette>\n").toString();
    }
}
