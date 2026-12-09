package com.tibco.bw.maven.plugin.imagecheck.fixture;

import java.util.Date;
import java.util.List;

/** Compiled test fixture standing for the byte code of a Java Code activity. */
public class SampleJavaCode {

    protected String out = "";

    public void invoke(List<String> in) throws Exception {
        out = new Date().toString() + Helper.NAME + in.size();
    }

    /** Referenced class that the "EAR" will not provide. */
    public static class Helper {
        public static final String NAME = new StringBuilder("x").toString();
    }
}
