package com.tibco.bw.maven.plugin.imagecheck.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * Small DOM helpers. Archive content is untrusted, so DTDs and external entities are disabled.
 * Parsing is not namespace aware: BW5 files are matched by local name ({@code pd:activity} and
 * {@code activity} are treated alike), which keeps the code independent of the prefix in use.
 */
public final class Xml {

    private Xml() {
    }

    public static Document parse(byte[] content) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b.parse(new ByteArrayInputStream(content));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Invalid XML: " + e.getMessage(), e);
        }
    }

    /** Local part of an element name ({@code pd:type} gives {@code type}). */
    public static String localName(Node n) {
        String name = n.getNodeName();
        int i = name.indexOf(':');
        return i < 0 ? name : name.substring(i + 1);
    }

    /** Direct child elements of {@code parent} whose local name is {@code name}. */
    public static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        if (parent == null) {
            return out;
        }
        for (Node c = parent.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c.getNodeType() == Node.ELEMENT_NODE && (name == null || name.equals(localName(c)))) {
                out.add((Element) c);
            }
        }
        return out;
    }

    /** First direct child element with the given local name, or {@code null}. */
    public static Element child(Element parent, String name) {
        List<Element> l = children(parent, name);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Trimmed text of the first direct child with the given local name, or {@code null}. */
    public static String childText(Element parent, String name) {
        Element c = child(parent, name);
        return c == null ? null : c.getTextContent().trim();
    }

    /** Every descendant element (depth first) whose local name is {@code name}. */
    public static List<Element> descendants(Element root, String name) {
        List<Element> out = new ArrayList<>();
        collect(root, name, out);
        return out;
    }

    private static void collect(Element e, String name, List<Element> out) {
        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c.getNodeType() == Node.ELEMENT_NODE) {
                if (name.equals(localName(c))) {
                    out.add((Element) c);
                }
                collect((Element) c, name, out);
            }
        }
    }
}
