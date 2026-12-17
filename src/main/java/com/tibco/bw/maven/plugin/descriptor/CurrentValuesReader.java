package com.tibco.bw.maven.plugin.descriptor;

import org.jdom2.Element;
import org.jdom2.JDOMException;
import org.jdom2.input.SAXBuilder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the "current values" of an application: the XML that AppManage exports from the
 * Administrator ({@code AppManage -export -app ...}), with the {@code Global Variables} block
 * of {@code <NameValuePair*>} entries.
 *
 * <p>Applied over the variables read from an EAR, the exported value wins; variables that the
 * file does not mention keep the value of the EAR.</p>
 */
public class CurrentValuesReader {

    /** Outcome of {@link #apply}. */
    public static class Result {
        /** Variables whose value was replaced by the exported one. */
        public int replaced;
        /** Variables of the export that the EAR does not define. */
        public final Set<String> unknown = new LinkedHashSet<>();
        /** Password variables the export has empty, which keep the value of the EAR. */
        public final Set<String> emptyPasswords = new LinkedHashSet<>();
    }

    /** Name to value of the exported global variables, in file order. */
    public Map<String, String> read(File file) throws IOException {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            return read(in, file.getName());
        }
    }

    Map<String, String> read(InputStream in, String what) throws IOException {
        Element root;
        try {
            SAXBuilder builder = new SAXBuilder();
            builder.setExpandEntities(false);
            root = builder.build(in).getRootElement();
        } catch (JDOMException e) {
            throw new IOException("Could not read " + what + ": " + e.getMessage(), e);
        }
        Element block = globalVariablesBlock(root);
        if (block == null) {
            throw new IOException(what + " has no 'Global Variables' block: not an AppManage"
                    + " application export");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (Element pair : block.getChildren()) {
            if (!pair.getName().startsWith("NameValuePair") || "NameValuePairs".equals(pair.getName())) {
                continue;
            }
            String name = childText(pair, "name");
            if (!name.isEmpty()) values.put(name, valueOf(pair));
        }
        return values;
    }

    /**
     * Replaces the value of each variable of {@code vars} that {@code current} has. A password the
     * export has empty is not replaced: AppManage leaves it blank when it does not export it.
     */
    public Result apply(List<SubstVarParser.GlobalVariable> vars, Map<String, String> current) {
        Result result = new Result();
        Set<String> known = new LinkedHashSet<>();
        for (SubstVarParser.GlobalVariable gv : vars) {
            known.add(gv.name);
            String value = current.get(gv.name);
            if (value == null) continue;
            if (value.isEmpty() && "password".equalsIgnoreCase(gv.type)) {
                result.emptyPasswords.add(gv.name);
                continue;
            }
            if (!value.equals(gv.value)) result.replaced++;
            gv.value = value;
        }
        for (String name : current.keySet()) {
            if (!known.contains(name)) result.unknown.add(name);
        }
        return result;
    }

    private static Element globalVariablesBlock(Element root) {
        for (Element child : root.getChildren()) {
            String tag = child.getName();
            if (!tag.equals("NVPairs") && !tag.equals("NameValuePairs")) continue;
            // AppManage writes the block's name as an attribute; EAR descriptors as an element.
            String name = child.getAttributeValue("name");
            if (name == null) name = childText(child, "name");
            if ("Global Variables".equals(name)) return child;
        }
        return null;
    }

    private static String valueOf(Element pair) {
        Element v = pair.getChild("value", pair.getNamespace());
        // Not trimmed: a value may legitimately carry leading or trailing blanks.
        return v != null ? v.getText() : "";
    }

    private static String childText(Element parent, String name) {
        Element child = parent.getChild(name, parent.getNamespace());
        return child != null ? child.getTextTrim() : "";
    }
}
