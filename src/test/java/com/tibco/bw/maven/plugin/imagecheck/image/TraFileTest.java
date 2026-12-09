package com.tibco.bw.maven.plugin.imagecheck.image;

import static com.tibco.bw.maven.plugin.imagecheck.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Test;

public class TraFileTest {

    private static TraFile tra(String s) throws IOException {
        return TraFile.parse(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test
    public void mixesSeparatorsExpandsVariablesAndSplitsOnBothSeparators() throws IOException {
        TraFile t = tra("# comment\n"
                + "tibco.env.PSP=:\n"
                + "tibco.env.TPCL_HOME=/opt/tibco/tpcl/5.13\n"
                + "tibco.env.BW_HOME /opt/tibco/bw/5.16\n"
                + "tibco.env.CUSTOM_EXT_PREPEND_CP=%TPCL_HOME%/lib/a.jar%PSP%%BW_HOME%/hotfix/lib\n"
                + "tibco.env.STD_EXT_CP %BW_HOME%/lib:%TPCL_HOME%/native-jdbc;%TPCL_HOME%/jdbc:%UNKNOWN%/x\n"
                + "tibco.env.CUSTOM_EXT_APPEND_CP=\n"
                + "tibco.class.path.extended %CUSTOM_EXT_PREPEND_CP%:%STD_EXT_CP%:%CUSTOM_EXT_APPEND_CP%\n");
        assertEquals(List.of("/opt/tibco/tpcl/5.13/lib/a.jar", "/opt/tibco/bw/5.16/hotfix/lib", "/opt/tibco/bw/5.16/lib",
                "/opt/tibco/tpcl/5.13/native-jdbc", "/opt/tibco/tpcl/5.13/jdbc"),
                t.classpath("tibco.class.path.extended"));
    }

    @Test
    public void lastOccurrenceWinsLikeAppendedScriptLines() throws IOException {
        TraFile t = tra("tibco.env.X=/a\ntibco.env.X=/b\n");
        assertEquals("/b", t.get("tibco.env.X"));
    }
}
