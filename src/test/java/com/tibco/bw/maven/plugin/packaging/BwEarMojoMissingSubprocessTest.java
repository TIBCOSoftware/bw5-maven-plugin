package com.tibco.bw.maven.plugin.packaging;

import org.apache.maven.plugin.logging.SystemStreamLog;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A process calling a subprocess that is in neither the project nor its libraries — e.g. a
 * library built without it — used to be dropped silently: the EAR built, but the call could
 * not run, while buildear refuses such a project. It is now reported.
 */
public class BwEarMojoMissingSubprocessTest {

    private static final String PD = "xmlns:pd=\"http://xmlns.tibco.com/bw/process/2003\"";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<String> warnings = new ArrayList<>();

    private BwEarMojo mojo() {
        BwEarMojo mojo = new BwEarMojo();
        mojo.setLog(new SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });
        return mojo;
    }

    private Object bwFile(String rel, String content) throws Exception {
        File f = new File(tmp.getRoot(), rel);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        for (Class<?> c : BwEarMojo.class.getDeclaredClasses()) {
            if ("BwFile".equals(c.getSimpleName())) {
                Constructor<?> ctor = c.getDeclaredConstructor(File.class, String.class);
                ctor.setAccessible(true);
                return ctor.newInstance(f, rel);
            }
        }
        throw new IllegalStateException("BwFile not found");
    }

    private static String caller(String callee) {
        return "<pd:ProcessDefinition " + PD + "><pd:activity name=\"Call\"><config>"
            + "<processName>" + callee + "</processName></config></pd:activity></pd:ProcessDefinition>";
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void analyse(List parFiles) throws Exception {
        Method m = BwEarMojo.class.getDeclaredMethod("applyTransitiveDependencyAnalysis",
            List.class, List.class, List.class, List.class, boolean.class);
        m.setAccessible(true);
        m.invoke(mojo(), parFiles, new ArrayList<>(), Collections.emptyList(),
            Collections.emptyList(), false);
    }

    @Test
    public void reportsCallToMissingSubprocess() throws Exception {
        List<Object> par = new ArrayList<>();
        par.add(bwFile("Lib/Receive.process", caller("/Lib/Process.process")));

        analyse(par);

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).startsWith(
            "/Lib/Receive.process calls /Lib/Process.process, which is neither"));
    }

    @Test
    public void staysQuietWhenSubprocessExists() throws Exception {
        List<Object> par = new ArrayList<>();
        par.add(bwFile("Lib/Receive.process", caller("/Lib/Process.process")));
        par.add(bwFile("Lib/Process.process", "<pd:ProcessDefinition " + PD + "/>"));

        analyse(par);

        assertEquals(Collections.emptyList(), warnings);
    }

    @Test
    public void staysQuietWhenMissingProcessIsOnlyNamed() throws Exception {
        // An Engine Command asks for a process's statistics; it does not call it.
        List<Object> par = new ArrayList<>();
        par.add(bwFile("Lib/Check.process", "<pd:ProcessDefinition " + PD + ">"
            + "<pd:activity name=\"Stats\"><config><command>GetProcessStarterStats</command>"
            + "<processDefinition>/Lib/Gone.process</processDefinition></config></pd:activity>"
            + "</pd:ProcessDefinition>"));

        analyse(par);

        assertEquals(Collections.emptyList(), warnings);
    }
}
