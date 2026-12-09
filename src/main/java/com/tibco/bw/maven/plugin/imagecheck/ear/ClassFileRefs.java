package com.tibco.bw.maven.plugin.imagecheck.ear;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;

/**
 * Minimal class-file reader: returns the name of the class and every class it references through
 * its constant pool ({@code CONSTANT_Class} entries plus the types that appear in field and method
 * descriptors). That is what the JVM has to resolve when the code runs, without loading it.
 */
public final class ClassFileRefs {

    private final String className;
    private final Set<String> references;

    private ClassFileRefs(String className, Set<String> references) {
        this.className = className;
        this.references = references;
    }

    /** Binary name with dots ({@code a.b.C$D}). */
    public String className() {
        return className;
    }

    /** Referenced classes with dots, excluding the class itself and primitive types. */
    public Set<String> references() {
        return references;
    }

    public static ClassFileRefs parse(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != 0xCAFEBABE) {
            throw new IOException("Not a class file");
        }
        in.readUnsignedShort();
        in.readUnsignedShort();
        int count = in.readUnsignedShort();
        String[] utf8 = new String[count];
        int[] classIdx = new int[count];
        int[] descIdx = new int[count];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1:
                    utf8[i] = in.readUTF();
                    break;
                case 7:
                    classIdx[i] = in.readUnsignedShort();
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    if (tag == 16) {
                        descIdx[i] = in.readUnsignedShort();
                    } else {
                        in.readUnsignedShort();
                    }
                    break;
                case 3:
                case 4:
                    in.readInt();
                    break;
                case 5:
                case 6:
                    in.readLong();
                    i++;
                    break;
                case 9:
                case 10:
                case 11:
                case 17:
                case 18:
                    in.readInt();
                    break;
                case 12:
                    in.readUnsignedShort();
                    descIdx[i] = in.readUnsignedShort();
                    break;
                case 15:
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                    break;
                default:
                    throw new IOException("Unknown constant pool tag " + tag);
            }
        }
        in.readUnsignedShort();
        int thisIdx = in.readUnsignedShort();
        String self = utf8[classIdx[thisIdx]].replace('/', '.');

        Set<String> refs = new TreeSet<>();
        for (int i = 1; i < count; i++) {
            if (classIdx[i] != 0 && utf8[classIdx[i]] != null) {
                addInternalName(utf8[classIdx[i]], refs);
            }
            if (descIdx[i] != 0 && utf8[descIdx[i]] != null) {
                addDescriptor(utf8[descIdx[i]], refs);
            }
        }
        // Descriptors of the class's own fields and methods.
        in.readUnsignedShort();
        int interfaces = in.readUnsignedShort();
        for (int i = 0; i < interfaces; i++) {
            in.readUnsignedShort();
        }
        for (int kind = 0; kind < 2; kind++) {
            int members = in.readUnsignedShort();
            for (int m = 0; m < members; m++) {
                in.readUnsignedShort();
                in.readUnsignedShort();
                int d = in.readUnsignedShort();
                if (utf8[d] != null) {
                    addDescriptor(utf8[d], refs);
                }
                skipAttributes(in);
            }
        }
        refs.remove(self);
        return new ClassFileRefs(self, refs);
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int n = in.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            in.readUnsignedShort();
            long len = in.readInt() & 0xffffffffL;
            in.skipNBytes(len);
        }
    }

    /** {@code java/lang/String} or an array descriptor such as {@code [Ljava/lang/String;}. */
    private static void addInternalName(String name, Set<String> out) {
        if (name.startsWith("[")) {
            addDescriptor(name, out);
        } else {
            out.add(name.replace('/', '.'));
        }
    }

    /** Extracts every {@code L...;} type from a field or method descriptor. */
    static void addDescriptor(String desc, Set<String> out) {
        int i = 0;
        while (i < desc.length()) {
            if (desc.charAt(i) == 'L') {
                int end = desc.indexOf(';', i);
                if (end < 0) {
                    return;
                }
                out.add(desc.substring(i + 1, end).replace('/', '.'));
                i = end + 1;
            } else {
                i++;
            }
        }
    }
}
