package com.tibco.bw.maven.plugin.packaging;

import org.jdom2.Attribute;
import org.jdom2.Document;
import org.jdom2.Element;
import org.jdom2.JDOMException;
import org.jdom2.filter.Filters;
import org.jdom2.input.SAXBuilder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;

/**
 * Computes the resources a project library must carry for the ones its {@code .libbuilder}
 * lists to work: the subprocesses they call, the schemas and shared resources they use, and
 * so on transitively — what TIBCO's {@code buildlibrary} adds on its own.
 *
 * <p>Only resources of the library's own project are followed. References into other
 * libraries are left out: the project that imports this library imports those as well and
 * resolves them through its own aliases.</p>
 *
 * <p>Detection is content-based: any element text or attribute value that names a file of
 * the project — with or without its leading slash or a {@code #fragment} — is a reference,
 * so it needs no knowledge of individual palettes. Relative {@code schemaLocation} and
 * {@code location} values, namespace-only {@code xsd:import}s and unqualified
 * {@code <term ref>}s are resolved as well.</p>
 */
final class ProjlibClosure {

    /** Files that are never parsed for references. */
    private static final Set<String> BINARY_EXTENSIONS = new LinkedHashSet<>(Arrays.asList(
        ".jar", ".zip", ".class", ".projlib", ".ear", ".par", ".sar", ".dat"));

    private final NavigableMap<String, File> index;
    private Map<String, String> namespaceIndex;
    private Map<String, String> elementIndex;

    /**
     * @param files the project's files, keyed by path relative to the project root
     *              without a leading slash
     */
    ProjlibClosure(Map<String, File> files) {
        // BW5 resolves paths case-insensitively (Designer runs on Windows).
        this.index = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        this.index.putAll(files);
    }

    /**
     * The given resources plus everything they reference, transitively, as project-relative
     * paths in the case used on disk. Roots that are not project files are ignored.
     */
    Set<String> resolve(Collection<String> roots) {
        Set<String> closure = new LinkedHashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        for (String root : roots) {
            enqueue(root, closure, queue);
        }
        while (!queue.isEmpty()) {
            String path = queue.poll();
            for (String ref : references(path)) {
                enqueue(ref, closure, queue);
            }
        }
        return closure;
    }

    private void enqueue(String candidate, Set<String> closure, Queue<String> queue) {
        String path = lookup(candidate);
        if (path != null && closure.add(path)) {
            queue.add(path);
            // Shared variables keep their initial value in a companion .xml.
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".sharedvariable") || lower.endsWith(".jobsharedvariable")) {
                enqueue(path.substring(0, path.lastIndexOf('.')) + ".xml", closure, queue);
            }
        }
    }

    /** The on-disk path of {@code candidate} when it names a project file, else {@code null}. */
    private String lookup(String candidate) {
        if (candidate == null) return null;
        String s = candidate.trim().replace('\\', '/');
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        while (s.contains("//")) s = s.replace("//", "/");
        if (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty() || s.length() > 1024 || s.indexOf('\n') >= 0) return null;
        // The index is case-insensitive; return the key as stored (the on-disk case).
        return index.containsKey(s) ? index.ceilingKey(s) : null;
    }

    /** Every candidate reference found in the resource at {@code path}. */
    private Set<String> references(String path) {
        Set<String> refs = new LinkedHashSet<>();
        String lower = path.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot >= 0 && BINARY_EXTENSIONS.contains(lower.substring(dot))) {
            return refs;
        }
        Document doc;
        try {
            doc = new SAXBuilder().build(index.get(path));
        } catch (JDOMException | IOException | RuntimeException e) {
            // Not XML (copybooks, certificates, ...): it references nothing.
            return refs;
        }
        String parentDir = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
        for (Element e : doc.getDescendants(Filters.element())) {
            refs.add(e.getTextTrim());
            for (Attribute a : e.getAttributes()) {
                String value = a.getValue();
                refs.add(value);
                if (("schemaLocation".equals(a.getName()) || "location".equals(a.getName()))
                        && !value.startsWith("/") && !value.contains(":")) {
                    refs.add(Paths.get(parentDir + value).normalize().toString()
                        .replace(File.separatorChar, '/'));
                }
            }
            if ("import".equals(e.getName()) && e.getAttribute("schemaLocation") == null) {
                String ns = e.getAttributeValue("namespace");
                if (ns != null) refs.add(xsdByNamespace().get(ns));
            }
            if ("term".equals(e.getName())) {
                String ref = e.getAttributeValue("ref");
                if (ref != null && !ref.contains(":")) refs.add(xsdByElement().get(ref));
            }
        }
        refs.remove(null);
        return refs;
    }

    /** {@code targetNamespace} → project XSD declaring it, for imports without a location. */
    private Map<String, String> xsdByNamespace() {
        if (namespaceIndex == null) indexSchemas();
        return namespaceIndex;
    }

    /** Top-level element → no-namespace project XSD declaring it, for unqualified term refs. */
    private Map<String, String> xsdByElement() {
        if (elementIndex == null) indexSchemas();
        return elementIndex;
    }

    private void indexSchemas() {
        namespaceIndex = new HashMap<>();
        elementIndex = new HashMap<>();
        for (Map.Entry<String, File> entry : index.entrySet()) {
            if (!entry.getKey().toLowerCase(Locale.ROOT).endsWith(".xsd")) continue;
            try {
                Element root = new SAXBuilder().build(entry.getValue()).getRootElement();
                String ns = root.getAttributeValue("targetNamespace");
                if (ns != null && !ns.isEmpty()) {
                    namespaceIndex.putIfAbsent(ns, entry.getKey());
                } else {
                    for (Element child : root.getChildren()) {
                        String name = child.getAttributeValue("name");
                        if ("element".equals(child.getName()) && name != null) {
                            elementIndex.putIfAbsent(name, entry.getKey());
                        }
                    }
                }
            } catch (JDOMException | IOException | RuntimeException ignored) {
                // Unreadable schema: it cannot be the target of a namespace lookup.
            }
        }
    }
}
