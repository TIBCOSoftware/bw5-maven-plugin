package com.tibco.bw.maven.plugin.imagecheck.image;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;

import java.util.Set;

import org.junit.Test;

public class PaletteInfoTest {

    @Test
    public void readsEntriesAndObjectFactoriesIgnoringComments() {
        String xml = "<!-- header -->\n<palette\n  name=\"ae.process.palette\"\n  bundle=\"a,b\" version=\"5.16.1\">\n"
                + "  <palette.entry type=\"ae.process.procdefn\"/>\n"
                + "  <!--palette.entry type=\"bw.explorer.resource\"/-->\n"
                + "  <palette.category category=\"ae.resource\"/>\n"
                + "  <!--palette.objectfactory type=\"ae.process.group\"/-->\n"
                + "  <palette.objectfactory type=\"ae.process.group\"/>\n"
                + "</palette>";
        PaletteInfo p = PaletteInfo.parse(xml, "/x.jar");
        assertEquals("ae.process.palette", p.name);
        assertEquals("5.16.1", p.version);
        assertEquals(Set.of("ae.process.procdefn", "ae.process.group"), p.types);
    }
}
