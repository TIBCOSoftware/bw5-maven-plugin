package com.tibco.bw.maven.plugin.imagecheck.ear;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertFalse;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertThrows;
import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertTrue;

import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Test;

import com.tibco.bw.maven.plugin.imagecheck.TestFiles;
import com.tibco.bw.maven.plugin.imagecheck.fixture.SampleJavaCode;

public class ClassFileRefsTest {

    @Test
    public void readsClassNameAndReferencedClasses() throws IOException {
        ClassFileRefs refs = ClassFileRefs.parse(TestFiles.classBytes(SampleJavaCode.class));

        assertEquals(SampleJavaCode.class.getName(), refs.className());
        Set<String> r = refs.references();
        assertTrue(r.contains("java.util.Date"), r.toString());
        assertTrue(r.contains("java.util.List"), "method descriptor types are included: " + r);
        assertTrue(r.contains(SampleJavaCode.Helper.class.getName()), r.toString());
        assertTrue(r.contains("java.lang.Exception"), "declared exceptions are classes too: " + r);
        assertFalse(r.contains(SampleJavaCode.class.getName()), "the class itself is not a reference");
    }

    @Test
    public void descriptorsGiveElementTypesOfArraysAndSkipPrimitives() {
        Set<String> out = new TreeSet<>();
        ClassFileRefs.addDescriptor("([Ljava/lang/String;IJ[[Lcom/acme/Foo;)Lcom/acme/Bar;", out);
        assertEquals(Set.of("java.lang.String", "com.acme.Foo", "com.acme.Bar"), out);
    }

    @Test
    public void rejectsNonClassFiles() {
        assertThrows(IOException.class, () -> ClassFileRefs.parse(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}));
    }
}
