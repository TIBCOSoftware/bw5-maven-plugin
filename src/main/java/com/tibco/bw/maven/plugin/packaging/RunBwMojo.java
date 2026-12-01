package com.tibco.bw.maven.plugin.packaging;

import com.tibco.bw.maven.plugin.descriptor.DesignTimeLibsParser;
import com.tibco.bw.maven.plugin.tra.TraFile;
import org.apache.commons.io.FileUtils;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs a TIBCO BusinessWorks 5.x application locally using the BW Engine.
 *
 * <p>Launches the {@code bwengine} executable found under
 * {@code <tibcoHome>/bw/<bwVersion>/bin/bwengine[.exe]} against the BW project
 * directory ({@code bwProjectPath}, defaults to {@code ${basedir}}).</p>
 *
 * <p>The engine process can run in the foreground (Maven waits for it) or in
 * the background (Maven continues immediately). When run in the foreground,
 * a JVM shutdown hook stops the engine when Maven exits.</p>
 *
 * <h3>Required configuration</h3>
 * <p>At minimum you must provide {@code tibcoHome} and {@code bwVersion}.
 * These can be set in your {@code settings.xml} so they do not pollute the
 * project POM:</p>
 * <pre>{@code
 * <!-- ~/.m2/settings.xml -->
 * <profiles>
 *   <profile>
 *     <id>tibco-local</id>
 *     <properties>
 *       <bw5.tibcoHome>/opt/tibco</bw5.tibcoHome>
 *       <bw5.bwVersion>5.13.0</bw5.bwVersion>
 *     </properties>
 *   </profile>
 * </profiles>
 * }</pre>
 *
 * <h3>Usage</h3>
 * <pre>
 *   mvn bw5:run
 *   mvn bw5:run -Dbw5.run.background=true
 *   mvn bw5:run -Dbw5.run.includeTestScope=true
 *   mvn bw5:run -Dbw5.tibcoHome=/opt/tibco -Dbw5.bwVersion=5.13.0
 * </pre>
 *
 * <p>The goal resolves the test scope so that {@code bw5.run.includeTestScope} can put
 * test-scoped projlibs and JARs (a BW testing framework, mocks) in front of the engine, and so
 * that a test-scoped projlib named in {@code .designtimelibs} can always be aliased.</p>
 *
 * <h3>Extending</h3>
 * <p>A goal in another plugin (a test runner, say) can extend this one and reuse its whole engine
 * setup through a small, stable API, instead of reaching into its internals:</p>
 * <ul>
 *   <li>{@link #additionalEngineProperties()} and {@link #additionalClasspathEntries()} — override
 *       to add {@code bwengine.properties} entries or classpath entries;</li>
 *   <li>{@link #prepareEngineLaunch()} — generates the files and the command line, starts
 *       nothing;</li>
 *   <li>{@link #startEngineProcess(EngineLaunch)} and {@link #stopEngineProcess(Process)} — run
 *       and stop it with the output going to the Maven log; or start
 *       {@link EngineLaunch#getCommand()} yourself for full control.</li>
 * </ul>
 * <p>The goal's own parameters ({@code disabledProcessStarters}, {@code classpathMode}, ...) are
 * inherited and apply as usual. Everything else in this class is internal and may change.</p>
 * <pre>{@code
 * EngineLaunch launch = prepareEngineLaunch();
 * Process engine = startEngineProcess(launch);
 * try {
 *     // talk to the engine
 * } finally {
 *     stopEngineProcess(engine);
 * }
 * }</pre>
 */
@Mojo(
    name = "run",
    requiresDependencyResolution = ResolutionScope.TEST,
    threadSafe = false
)
public class RunBwMojo extends AbstractBw5Mojo {

    /**
     * TIBCO BusinessWorks 5.x version string (e.g. {@code 5.13.0}).
     * Used to locate the {@code bw/<version>/bin/bwengine} executable under
     * {@code tibcoHome}.
     */
    @Parameter(defaultValue = "5.13.0", property = "bw5.bwVersion")
    private String bwVersion;

    /** {@code classpathMode} value: add nothing to the engine classpath. */
    static final String CP_MODE_NONE = "none";

    /**
     * {@code classpathMode} value: add the {@code target/bw-lib} staging directory (default).
     */
    static final String CP_MODE_LIB_DIR = "libDir";

    /** {@code classpathMode} value: add each resolved JAR from the local repository. */
    static final String CP_MODE_DEPENDENCIES = "dependencies";

    /** {@code classpathPosition} value: inject into {@code CUSTOM_EXT_PREPEND_CP} (default). */
    static final String CP_POSITION_PREPEND = "prepend";

    /** {@code classpathPosition} value: inject into {@code CUSTOM_EXT_APPEND_CP}. */
    static final String CP_POSITION_APPEND = "append";

    /**
     * What to put on the BW engine's Java classpath, on top of the TIBCO defaults.
     *
     * <p>{@code tibco.alias.*} entries in {@code bwengine.properties} only resolve projlib and
     * resource references; the Java classes behind Java activities and custom functions have to be
     * on the real JVM classpath, which the TRA launcher builds from the {@code CUSTOM_EXT_*_CP}
     * variables. This is the runtime counterpart of the design-time classpath that
     * {@code bw5:designer-setup} injects into {@code designer.tra}.</p>
     *
     * <ul>
     *   <li>{@code libDir} (default) — add {@code target/bw-lib}, where {@code bw5:initialize}
     *       stages the resolved projlibs and JARs. The TRA launcher expands a directory into the
     *       JARs it contains, so one entry covers every dependency. Requires the staging step to
     *       have run (e.g. {@code mvn package bw5:run}); if the directory is not there, nothing is
     *       added and a warning says so.</li>
     *   <li>{@code dependencies} — add each resolved JAR individually, straight from the local
     *       Maven repository. Works without staging.</li>
     *   <li>{@code none} — add nothing; the engine runs with the installation classpath, as it did
     *       before this parameter existed.</li>
     * </ul>
     *
     * <p>The default is {@code libDir} because a project whose Java activities or custom functions
     * come from Maven dependencies cannot start without them: the engine fails with a
     * {@code ClassNotFoundException} the moment a process reaches one. Declaring the dependency is
     * the developer saying the engine needs it, so it goes on the classpath. Set {@code none} to
     * get the pre-{@code 1.0.0} behaviour back.</p>
     */
    @Parameter(defaultValue = CP_MODE_LIB_DIR, property = "bw5.run.classpathMode")
    private String classpathMode;

    /**
     * Where the entries selected by {@code classpathMode} go relative to the TIBCO classpath:
     * {@code prepend} (default) writes them to {@code tibco.env.CUSTOM_EXT_PREPEND_CP}, in front of
     * the standard entries; {@code append} writes them to {@code tibco.env.CUSTOM_EXT_APPEND_CP},
     * behind them.
     *
     * <p>Prepending gives the project's own versions precedence, which is usually what you want
     * while developing. It also puts them ahead of the TIBCO hotfix, bouncycastle and Rendezvous
     * entries that ship in {@code CUSTOM_EXT_PREPEND_CP}, so a transitive {@code xerces},
     * {@code log4j} or {@code commons-*} can shadow a library the engine itself depends on. Switch
     * to {@code append} if the engine starts behaving oddly once dependencies are on the
     * classpath.</p>
     */
    @Parameter(defaultValue = CP_POSITION_PREPEND, property = "bw5.run.classpathPosition")
    private String classpathPosition;

    /**
     * When {@code true}, the generated {@code bwengine.tra} sets {@code java.property.user.home} to
     * the build directory, so the engine JVM sees {@code target/} as the home directory.
     *
     * <p>Anything the engine or a Java activity resolves against {@code ~} then lands inside
     * {@code target/} — {@code ~/.TIBCO}, cache and temp files, and whatever a JDBC driver or
     * logging framework decides to write. That makes a run self-contained and disposable with
     * {@code mvn clean}, at the cost of hiding configuration the developer keeps in their real home
     * directory, which is why it is off by default.</p>
     *
     * <p>The process working directory is a separate concern, already covered by
     * {@code bw5.run.workingDir}.</p>
     */
    @Parameter(defaultValue = "false", property = "bw5.run.projectUserHome")
    private boolean projectUserHome;

    /**
     * When {@code true}, test-scoped projlibs and JARs are made available to the engine as well:
     * they get {@code tibco.alias.*} entries and join the engine classpath. Use it to run a BW
     * testing framework or mocks delivered as {@code <scope>test</scope>} dependencies.
     *
     * <p>With {@code classpathMode=libDir} the test-scoped artifacts are staged into their own
     * directory, {@code target/bw-test-lib}, added after {@code target/bw-lib} — the staged
     * {@code bw-lib} itself never contains test dependencies, because the EAR is built from it.
     * With {@code classpathMode=dependencies} they are added from the local repository.</p>
     *
     * <p>Independently of this flag, a test-scoped projlib named in the project's
     * {@code .designtimelibs} always gets its alias, because the engine refuses to start when any
     * name listed there is undefined (see {@link #designtimeAliasEntries}).</p>
     */
    @Parameter(defaultValue = "false", property = "bw5.run.includeTestScope")
    private boolean includeTestScope;

    /** Engine property that keeps a starter from starting; see {@link #disabledProcessStarters}. */
    static final String ENABLE_ON_STARTUP_PREFIX = "EnableOnStartup.";

    /**
     * Process starters and service agents to keep from starting, as glob patterns ({@code *},
     * {@code ?}; case-sensitive) matched against the repository path — with or without the
     * leading slash and the {@code .process}/{@code .serviceagent} extension — and against the
     * starter's name. Processes inside imported projlibs are included under their
     * library-relative path.
     *
     * <p>Each match becomes {@code EnableOnStartup.<path>=false} in {@code bwengine.properties},
     * the property TIBCO's own deployment writes for a {@code <bwprocess>} whose
     * {@code <enabled>} is {@code false}. The engine applies it when it starts: the starter does
     * not create jobs, but its shared resources are still initialised, and a later engine resume
     * re-enables it. Typical use: silence timers and pollers that would hit real systems while
     * running locally or under test.</p>
     *
     * <pre>
     * &lt;disabledProcessStarters&gt;
     *   &lt;processStarter&gt;Billing/Retry*&lt;/processStarter&gt;
     * &lt;/disabledProcessStarters&gt;
     * </pre>
     */
    @Parameter(property = "bw5.run.disabledProcessStarters")
    private List<String> disabledProcessStarters;

    /**
     * Starter types to keep from starting, as glob patterns matched against the starter's
     * {@code <pd:type>} — or a service agent's {@code <resourceType>} — and its simple name,
     * e.g. {@code TimerEventSource} or {@code *JMS*EventSource}. See
     * {@link #disabledProcessStarters} for what disabling does.
     */
    @Parameter(property = "bw5.run.disabledStarterTypes")
    private List<String> disabledStarterTypes;

    /** TRA entry that becomes {@code -Duser.home} on the engine JVM. */
    private static final String USER_HOME_KEY = "java.property.user.home";

    /**
     * When {@code true}, the BW engine is started as a background process and
     * Maven returns immediately after the engine has started.
     * When {@code false} (default), Maven blocks until the engine process exits.
     */
    @Parameter(defaultValue = "false", property = "bw5.run.background")
    private boolean background;

    /**
     * Number of seconds to wait for the engine to start before reporting an error.
     * Only meaningful when {@code background=true}.
     * Set to {@code 0} to disable the startup check and return immediately.
     * Default: {@code 30} seconds.
     */
    @Parameter(defaultValue = "30", property = "bw5.run.startupWaitSeconds")
    private int startupWaitSeconds;

    /**
     * Path to a BW domain home directory.
     * When provided, the {@code -d} flag is added to the engine command line.
     * Leave empty (default) to run without a domain (stand-alone / test mode).
     */
    @Parameter(property = "bw5.run.domainHome")
    private File domainHome;

    /**
     * Additional arguments appended verbatim to the {@code bwengine} command line.
     * Each element in the list becomes a separate token.
     *
     * <p>Example:</p>
     * <pre>{@code
     * <extraArgs>
     *   <arg>-t</arg>
     *   <arg>trace</arg>
     * </extraArgs>
     * }</pre>
     */
    @Parameter
    private String[] extraArgs;

    /**
     * Working directory for the engine process.
     * Defaults to {@code ${project.build.directory}}.
     */
    @Parameter(defaultValue = "${project.build.directory}", property = "bw5.run.workingDir")
    private File workingDir;

    /**
     * Optional properties file whose entries are merged into the generated
     * {@code bwengine.properties} and take precedence over auto-generated aliases.
     *
     * <p>Use this to supply engine control variables and global variable overrides, e.g.:</p>
     * <pre>
     * tibco.clientVar.defaultVars/MyApp/Connections/DB_URL=jdbc:oracle:thin:@localhost:1521/XE
     * bw.plugin.jms.recoverOnStartupError=true
     * </pre>
     *
     * <p>When not set, only the auto-generated alias entries are written to
     * {@code target/bwengine.properties}.</p>
     */
    @Parameter(property = "bw5.run.propertiesFile")
    private File propertiesFile;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("bw5:run skipped.");
            return;
        }

        EngineLaunch launch = prepareEngineLaunch();
        getLog().info("Background : " + background);

        try {
            if (background) {
                startEngineProcess(launch);
                getLog().info("BW engine running in background.");
                // No shutdown hook in background mode: engine must outlive Maven (PRD §4 Non-Goals)
            } else {
                // Foreground: pipe stdout to Maven log, block until exit
                Process proc = launch(launch);
                registerShutdownHook(proc);
                pipeToLog(proc);
                int exit = proc.waitFor();
                if (exit != 0) {
                    throw new MojoExecutionException("BW engine exited with code " + exit);
                }
            }
        } catch (MojoExecutionException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("bw5:run interrupted", e);
        } catch (Exception e) {
            throw new MojoExecutionException("Failed to start BW engine: " + e.getMessage(), e);
        }
    }

    // -----------------------------------------------------------------------
    //  Extension API — for goals that extend bw5:run (e.g. to run tests)
    // -----------------------------------------------------------------------

    /**
     * Extra entries for {@code bwengine.properties}. They are written after the user's
     * {@code bw5.run.propertiesFile}, so they win over it; the {@code EnableOnStartup.*} entries of
     * {@code disabledProcessStarters} / {@code disabledStarterTypes} still come last. An alias added
     * here to a {@code .projlib} is scanned for starters like any other.
     *
     * <p>Called once per {@link #prepareEngineLaunch()}. Empty by default.</p>
     */
    protected Map<String, String> additionalEngineProperties() {
        return Collections.emptyMap();
    }

    /**
     * Extra entries for the engine classpath, injected together with the ones selected by
     * {@code classpathMode}. With {@code classpathPosition=prepend} they go in front of those
     * (so a test double wins over the class it replaces); with {@code append}, behind them.
     *
     * <p>Called once per {@link #prepareEngineLaunch()}. Empty by default.</p>
     */
    protected List<String> additionalClasspathEntries() {
        return Collections.emptyList();
    }

    /**
     * Prepares everything {@code bw5:run} runs — {@code bwengine.properties}, the project-local
     * {@code bwengine.tra} and the command line — without starting anything. Run the result with
     * {@link #startEngineProcess(EngineLaunch)}, or start it yourself.
     */
    protected EngineLaunch prepareEngineLaunch() throws MojoExecutionException {
        File engine      = resolveEngineExecutable();
        File engineProps = generateEngineProperties();
        File engineTra   = prepareEngineTra(new File(engine.getParentFile(), "bwengine.tra"),
                                            engineTraFile(),
                                            engineClasspathKey(classpathPosition),
                                            withAdditionalEntries(engineClasspathEntries(),
                                                additionalClasspathEntries(), classpathPosition),
                                            projectUserHome
                                                ? project.getBuild().getDirectory() : null);

        List<String> cmd = buildCommand(engine, engineProps, engineTra);
        File dir = workingDir != null ? workingDir : new File(project.getBuild().getDirectory());

        getLog().info("BW Engine  : " + engine.getAbsolutePath());
        getLog().info("App name   : " + project.getArtifactId());
        getLog().info("Props file : " + engineProps.getAbsolutePath());
        getLog().info("BW project : " + getEffectiveSourceDir().getAbsolutePath());
        getLog().info("Command    : " + String.join(" ", cmd));

        return new EngineLaunch(engine, cmd, dir, engineProps, engineTra);
    }

    /**
     * Starts a prepared engine and returns once it reports it has started — or after
     * {@code bw5.run.startupWaitSeconds}, with a warning, whichever comes first; {@code 0} returns
     * at once. Its output keeps going to the Maven log from a daemon thread.
     *
     * <p>No shutdown hook is registered: stop the engine with
     * {@link #stopEngineProcess(Process)}, or register a hook if it must not outlive Maven.</p>
     */
    protected Process startEngineProcess(EngineLaunch launch) throws MojoExecutionException {
        Process proc = launch(launch);
        if (startupWaitSeconds > 0) {
            waitForStartupThenLog(proc, startupWaitSeconds);
        } else {
            streamToLogInBackground(new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8)));
        }
        return proc;
    }

    /**
     * Stops an engine: asks it to terminate, and kills it if it is still running
     * {@value #STOP_TIMEOUT_SECONDS} seconds later. Does nothing if it is {@code null} or has
     * already exited.
     */
    protected void stopEngineProcess(Process engine) {
        stopEngineProcess(engine, STOP_TIMEOUT_SECONDS);
    }

    /** Seconds {@link #stopEngineProcess(Process)} waits for a graceful exit. */
    static final int STOP_TIMEOUT_SECONDS = 30;

    void stopEngineProcess(Process engine, int timeoutSeconds) {
        if (engine == null || !engine.isAlive()) {
            return;
        }
        getLog().info("Stopping BW engine...");
        engine.destroy();
        try {
            if (!engine.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                getLog().warn("BW engine did not stop within " + timeoutSeconds + "s — killing it.");
                engine.destroyForcibly().waitFor(timeoutSeconds, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            engine.destroyForcibly();
        }
    }

    /**
     * {@code extra} in front of {@code entries} for {@code prepend}, behind them otherwise.
     * Package-private for testing.
     */
    static List<String> withAdditionalEntries(List<String> entries, List<String> extra,
            String position) {
        List<String> result = new ArrayList<>(entries);
        if (extra == null || extra.isEmpty()) {
            return result;
        }
        if (CP_POSITION_PREPEND.equalsIgnoreCase(position)) {
            result.addAll(0, extra);
        } else {
            result.addAll(extra);
        }
        return result;
    }

    /** Creates the working directory and starts the engine process, stderr merged into stdout. */
    private Process launch(EngineLaunch launch) throws MojoExecutionException {
        File dir = launch.getWorkingDir();
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new MojoExecutionException("Failed to create directory: " + dir.getAbsolutePath());
        }
        ProcessBuilder pb = new ProcessBuilder(launch.getCommand());
        pb.directory(dir);
        pb.redirectErrorStream(true);   // merge stderr into stdout
        try {
            return pb.start();
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to start BW engine: " + e.getMessage(), e);
        }
    }

    // -----------------------------------------------------------------------
    //  Resolution helpers
    // -----------------------------------------------------------------------

    /**
     * Returns the filename-form alias key for a projlib dependency
     * ({@code tibco.alias.<artifactId>.projlib}). Package-private for testing.
     *
     * <h3>The plugin does not choose the alias name</h3>
     * <p>{@code bw5:run} points the engine at the project source directory, not at a built EAR, so
     * {@code RepoLoader.handleImports} reads the project's own {@code .designtimelibs} and then
     * looks up {@code tibco.alias.<name>} in the {@code -p} properties file for each File Alias
     * name declared there. If that name is not defined, it fails with
     * {@code BWENGINE-100088 "Library alias undefined"} and prints the name it wanted.</p>
     *
     * <p>Which name that is depends on who wrote the entry: {@code bw5:designer-setup} writes
     * {@code groupId:artifactId:version:projlib}, while an entry added in Designer by hand is a
     * file path. Guessing one form breaks the other, which has now happened in both directions —
     * coordinate-only failed on a path project (98735cd), filename-only then failed on a
     * designer-setup project. So the names are read from {@code .designtimelibs} rather than
     * guessed; see {@link #designtimeAliasEntries(List, Map)}.</p>
     *
     * <p>This filename key is still emitted for every projlib dependency as a baseline, for
     * projects that have no {@code .designtimelibs} at all. An alias nothing asks for is never
     * looked up, so it costs nothing.</p>
     */
    static String projlibAliasKey(String artifactId) {
        return "tibco.alias." + artifactId + ".projlib";
    }

    /**
     * Returns the filename-form alias key for a JAR dependency
     * ({@code tibco.alias.<artifactId>-<version>.jar}), which is the name a project's
     * {@code .aliaslib} records for a JAR. Package-private for testing.
     */
    static String jarAliasKey(Artifact artifact) {
        return "tibco.alias." + artifact.getArtifactId() + "-" + artifact.getVersion() + ".jar";
    }

    /**
     * Unescapes a raw {@code .designtimelibs} entry into the File Alias name the engine asks for:
     * drops the trailing {@code \=} description separator and unescapes {@code \:}.
     * Package-private for testing.
     */
    static String aliasNameFromDesigntimeEntry(String rawEntry) {
        String name = rawEntry.trim();
        if (name.endsWith("\\=")) {
            name = name.substring(0, name.length() - 2);
        }
        return name.replace("\\:", ":");
    }

    /**
     * Maps every File Alias name declared in {@code .designtimelibs} to the resolved projlib file
     * it refers to, so the engine finds each import under the exact name the project recorded.
     *
     * <p>Entries whose library is not a Maven dependency of this project are skipped: they are
     * resolved some other way and there is no path to offer for them. Package-private for
     * testing.</p>
     *
     * @param rawEntries        raw entries as returned by {@link DesignTimeLibsParser#parse(File)}
     * @param projlibPathsByLib resolved projlib paths, keyed by library name (the artifactId)
     */
    static Map<String, String> designtimeAliasEntries(List<String> rawEntries,
            Map<String, String> projlibPathsByLib) {
        Map<String, String> aliases = new LinkedHashMap<>();
        for (String raw : rawEntries) {
            String path = projlibPathsByLib.get(DesignTimeLibsParser.extractLibName(raw));
            if (path != null) {
                aliases.put("tibco.alias." + aliasNameFromDesigntimeEntry(raw), path);
            }
        }
        return aliases;
    }

    private File resolveEngineExecutable() throws MojoExecutionException {
        File home = resolvedTibcoHome();
        if (home == null || !home.isDirectory()) {
            throw new MojoExecutionException(
                "bw5.tibcoHome is not set or does not exist: " + home
                + "\nSet -Dbw5.tibcoHome=/opt/tibco or the TIBCO_HOME environment variable.");
        }

        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String exeName    = isWindows ? "bwengine.exe" : "bwengine";

        // Primary location: <tibcoHome>/bw/<bwVersion>/bin/bwengine
        File engine = Paths.get(home.getAbsolutePath(), "bw", bwVersion, "bin", exeName).toFile();
        if (engine.isFile()) return engine;

        // Fallback: some installations use a flat <tibcoHome>/bw/bin/bwengine
        File fallback = Paths.get(home.getAbsolutePath(), "bw", "bin", exeName).toFile();
        if (fallback.isFile()) return fallback;

        throw new MojoExecutionException(
            "Cannot find bwengine executable. Looked in:\n"
            + "  " + engine.getAbsolutePath() + "\n"
            + "  " + fallback.getAbsolutePath() + "\n"
            + "Check that bw5.tibcoHome=" + home + " and bw5.bwVersion=" + bwVersion + " are correct.");
    }

    /**
     * Reads the project's {@code .designtimelibs}, if it has one, and returns the aliases it
     * declares for libraries this project resolves through Maven. A missing or unreadable file is
     * not an error: the filename aliases alone are enough for a project that has no design-time
     * library list.
     */
    private Map<String, String> readDesigntimeAliases(Map<String, String> projlibPathsByLib) {
        File designtimeLibs = new File(getEffectiveSourceDir(), ".designtimelibs");
        if (!designtimeLibs.isFile()) {
            return Collections.emptyMap();
        }
        List<String> rawEntries;
        try {
            rawEntries = new DesignTimeLibsParser().parse(designtimeLibs);
        } catch (IOException e) {
            getLog().warn("Could not read " + designtimeLibs + ": " + e.getMessage()
                + " — only filename aliases will be generated.");
            return Collections.emptyMap();
        }
        Map<String, String> aliases = designtimeAliasEntries(rawEntries, projlibPathsByLib);
        if (!aliases.isEmpty()) {
            getLog().info("Alias names read from .designtimelibs: " + aliases.keySet());
        }
        return aliases;
    }

    /**
     * The {@code tibco.alias.*} entries for the engine. The filename form is the baseline, for
     * the projlibs and JARs in scope; the names the engine actually asks for are then read from
     * the project's {@code .designtimelibs}, because that is where the imports are declared and
     * the plugin has no way to guess them (see {@link #projlibAliasKey(String)}).
     *
     * <p>The {@code .designtimelibs} names are mapped against <em>every</em> resolved projlib,
     * test-scoped ones included, whatever {@code includeTestScope} says. Running
     * {@code bw5:designer-setup} with test scope records a testing framework there, and the
     * file keeps it afterwards; leaving its alias undefined would make every later
     * {@code bw5:run} fail with {@code BWENGINE-100088}. Defining an alias loads nothing — only
     * imports do.</p>
     */
    Map<String, String> aliasEntries() {
        Map<String, String> entries = new LinkedHashMap<>();
        for (Artifact projlib : getProjectlibDependencies(includeTestScope)) {
            entries.put(projlibAliasKey(projlib.getArtifactId()), projlib.getFile().getAbsolutePath());
        }
        Map<String, String> designtimePaths = new LinkedHashMap<>();
        for (Artifact projlib : getProjectlibDependencies(true)) {
            designtimePaths.put(projlib.getArtifactId(), projlib.getFile().getAbsolutePath());
        }
        entries.putAll(readDesigntimeAliases(designtimePaths));
        for (Artifact jar : getJarDependencies(includeTestScope)) {
            entries.put(jarAliasKey(jar), jar.getFile().getAbsolutePath());
        }
        return entries;
    }

    /**
     * Engine names of the starters selected by {@code disabledProcessStarters} /
     * {@code disabledStarterTypes}, scanned from the project sources and from every projlib an
     * alias in {@code entries} points at — exactly what the engine can load, including libraries
     * aliased only by the user's properties file.
     */
    private Set<String> disabledStarterNames(Map<String, String> entries) throws MojoExecutionException {
        boolean none = (disabledProcessStarters == null || disabledProcessStarters.isEmpty())
            && (disabledStarterTypes == null || disabledStarterTypes.isEmpty());
        if (none) {
            return Collections.emptySet();
        }
        List<StarterScanner.Starter> starters = new ArrayList<>();
        try {
            starters.addAll(StarterScanner.scanDirectory(getEffectiveSourceDir()));
            Set<String> scanned = new LinkedHashSet<>();
            for (Map.Entry<String, String> e : entries.entrySet()) {
                File lib = new File(e.getValue());
                if (e.getKey().startsWith("tibco.alias.") && e.getValue().endsWith(".projlib")
                        && lib.exists() && scanned.add(lib.getAbsolutePath())) {
                    starters.addAll(StarterScanner.scanProjlib(lib));
                }
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to scan process starters: " + e.getMessage(), e);
        }
        List<String> unmatched = new ArrayList<>();
        Set<String> selected = StarterScanner.select(starters, disabledProcessStarters,
            disabledStarterTypes, unmatched);
        for (String pattern : unmatched) {
            getLog().warn("No process starter or service agent matches '" + pattern + "'.");
        }
        if (!selected.isEmpty()) {
            getLog().info("Disabled on startup (" + selected.size() + "): " + selected);
        }
        return selected;
    }

    private File generateEngineProperties() throws MojoExecutionException {
        // LinkedHashMap preserves insertion order: aliases first, then user overrides
        Map<String, String> entries = new LinkedHashMap<>();

        // 1. Auto-generate tibco.alias entries from Maven dependencies.
        entries.putAll(aliasEntries());
        getLog().info("Generated " + entries.size() + " alias entrie(s) from Maven dependencies.");

        // 2. Merge user-provided properties (user wins over generated aliases)
        if (propertiesFile != null) {
            if (!propertiesFile.isFile()) {
                throw new MojoExecutionException(
                    "bw5.run.propertiesFile does not exist: " + propertiesFile.getAbsolutePath());
            }
            Properties userProps = new Properties();
            try (InputStream is = java.nio.file.Files.newInputStream(propertiesFile.toPath())) {
                userProps.load(is);
            } catch (IOException e) {
                throw new MojoExecutionException(
                    "Failed to load properties file: " + propertiesFile + ": " + e.getMessage(), e);
            }
            for (String key : userProps.stringPropertyNames()) {
                entries.put(key, userProps.getProperty(key));
            }
            getLog().info("Merged " + userProps.size() + " user properties from " + propertiesFile);
        }

        // 3. Properties added by a goal extending this one (win over the user's file).
        Map<String, String> additional = additionalEngineProperties();
        if (additional != null && !additional.isEmpty()) {
            entries.putAll(additional);
            getLog().info("Added " + additional.size() + " engine properties from "
                + getClass().getSimpleName());
        }

        // 4. Starters to keep from starting. Written after the user properties: a starter
        //    selected explicitly in the plugin configuration must not be re-enabled by the file.
        for (String name : disabledStarterNames(entries)) {
            entries.put(ENABLE_ON_STARTUP_PREFIX + name, "false");
        }

        // 5. Write in the format the engine reads it back with (java.util.Properties): see
        //    escapeProperty. Written by hand only to keep the entries in insertion order.
        File outFile = new File(project.getBuild().getDirectory(), "bwengine.properties");
        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(java.nio.file.Files.newOutputStream(outFile.toPath()),
                    StandardCharsets.ISO_8859_1))) {
            writer.write("# Generated by bw5:run - edit and set bw5.run.propertiesFile to customise");
            writer.newLine();
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                writer.write(escapeProperty(entry.getKey(), true) + "="
                    + escapeProperty(entry.getValue(), false));
                writer.newLine();
            }
        } catch (IOException e) {
            throw new MojoExecutionException(
                "Failed to write bwengine.properties: " + e.getMessage(), e);
        }
        return outFile;
    }

    /**
     * Escapes a key or value of {@code bwengine.properties} exactly as
     * {@link Properties#store(java.io.OutputStream, String)} does, because the engine reads the
     * {@code -p} file with {@link Properties} semantics (ISO-8859-1). Package-private for testing.
     *
     * <ul>
     *   <li>Keys: a space, {@code =} or {@code :} would end the key early — a process named
     *       {@code Process Definition.process} would turn into key {@code ...Process}; a Maven
     *       coordinate would be cut at its first colon.</li>
     *   <li>Values: a backslash starts an escape sequence, so a Windows path such as
     *       {@code C:\Users\dev\.m2\...} would lose its backslashes.</li>
     *   <li>Both: characters outside printable ASCII become Unicode escapes (backslash, 'u',
     *       four hex digits), since the file is read as ISO-8859-1.</li>
     * </ul>
     */
    static String escapeProperty(String s, boolean key) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int control = "\\\t\n\r\f".indexOf(c);
            if (control >= 0) {
                out.append('\\').append("\\tnrf".charAt(control));
            } else if (c == ' ') {
                out.append(key || i == 0 ? "\\ " : " ");
            } else if ("=:#!".indexOf(c) >= 0) {
                out.append(key ? "\\" + c : String.valueOf(c));
            } else if (c < 0x20 || c > 0x7e) {
                out.append(String.format("\\u%04X", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** Location of the project-local bwengine.tra copy: {@code target/.TIBCO/bwengine.tra}. */
    private File engineTraFile() {
        return new File(project.getBuild().getDirectory(), ".TIBCO/bwengine.tra");
    }

    /**
     * The TRA classpath variable selected by {@code classpathPosition}. Both are combined by
     * {@code tibco.class.path.extended %CUSTOM_EXT_PREPEND_CP%:%STD_EXT_CP%:%CUSTOM_EXT_APPEND_CP%},
     * so the choice only decides whether the project's entries win or lose against the standard
     * ones. Package-private for testing.
     *
     * @throws MojoExecutionException if the value is not {@code prepend} or {@code append}
     */
    static String engineClasspathKey(String position) throws MojoExecutionException {
        if (CP_POSITION_PREPEND.equalsIgnoreCase(position)) {
            return "tibco.env.CUSTOM_EXT_PREPEND_CP";
        }
        if (CP_POSITION_APPEND.equalsIgnoreCase(position)) {
            return "tibco.env.CUSTOM_EXT_APPEND_CP";
        }
        throw new MojoExecutionException("Invalid bw5.run.classpathPosition: '" + position
            + "'. Expected '" + CP_POSITION_PREPEND + "' or '" + CP_POSITION_APPEND + "'.");
    }

    /**
     * The classpath entries selected by {@code mode}. Kept free of Maven state so the mode dispatch
     * can be tested on its own. Package-private for testing.
     *
     * @param mode       one of {@code none}, {@code libDir}, {@code dependencies}
     * @param libDirPath absolute path of the staging directory, or {@code null} when it does not
     *                   exist — an absent directory yields no entries rather than a broken one
     * @param jarPaths   absolute paths of the resolved JAR dependencies
     * @throws MojoExecutionException if {@code mode} is not one of the three accepted values
     */
    static List<String> classpathEntries(String mode, String libDirPath, List<String> jarPaths)
            throws MojoExecutionException {

        if (CP_MODE_NONE.equalsIgnoreCase(mode)) {
            return new ArrayList<>();
        }
        if (CP_MODE_LIB_DIR.equalsIgnoreCase(mode)) {
            return libDirPath == null
                ? new ArrayList<String>()
                : new ArrayList<>(Arrays.asList(libDirPath));
        }
        if (CP_MODE_DEPENDENCIES.equalsIgnoreCase(mode)) {
            return new ArrayList<>(jarPaths);
        }
        throw new MojoExecutionException("Invalid bw5.run.classpathMode: '" + mode + "'. Expected '"
            + CP_MODE_NONE + "', '" + CP_MODE_LIB_DIR + "' or '" + CP_MODE_DEPENDENCIES + "'.");
    }

    /** Resolves {@code classpathMode} against the project, warning about a missing staging dir. */
    private List<String> engineClasspathEntries() throws MojoExecutionException {
        if (CP_MODE_NONE.equalsIgnoreCase(classpathMode)) {
            return new ArrayList<>();
        }

        String libDirPath = null;
        if (bwLibDirectory != null && bwLibDirectory.isDirectory()) {
            libDirPath = bwLibDirectory.getAbsolutePath();
        } else if (CP_MODE_LIB_DIR.equalsIgnoreCase(classpathMode)) {
            getLog().warn("bw5.run.classpathMode=" + CP_MODE_LIB_DIR + " but " + bwLibDirectory
                + " does not exist — nothing added to the engine classpath. Run bw5:initialize first"
                + " (e.g. 'mvn package bw5:run'), or use bw5.run.classpathMode="
                + CP_MODE_DEPENDENCIES + ".");
        }

        List<String> jarPaths = new ArrayList<>();
        for (Artifact jar : getJarDependencies(includeTestScope)) {
            jarPaths.add(jar.getFile().getAbsolutePath());
        }
        List<String> entries = classpathEntries(classpathMode, libDirPath, jarPaths);

        // bw-lib is staged without test dependencies (the EAR is built from it), so in libDir
        // mode the test-scoped artifacts get a directory of their own.
        if (includeTestScope && CP_MODE_LIB_DIR.equalsIgnoreCase(classpathMode)) {
            File testLibDir = new File(project.getBuild().getDirectory(), "bw-test-lib");
            if (stageTestDependencies(testScoped(), testLibDir)) {
                entries.add(testLibDir.getAbsolutePath());
            }
        }
        return entries;
    }

    /** The resolved test-scoped projlibs and JARs. */
    private List<Artifact> testScoped() {
        List<Artifact> result = new ArrayList<>();
        for (Artifact a : getProjectlibDependencies(true)) {
            if (Artifact.SCOPE_TEST.equals(a.getScope())) result.add(a);
        }
        for (Artifact a : getJarDependencies(true)) {
            if (Artifact.SCOPE_TEST.equals(a.getScope())) result.add(a);
        }
        return result;
    }

    /**
     * Copies {@code artifacts} into {@code dir} as {@code <artifactId>-<version>.<type>},
     * emptying it first so a dependency removed from the POM does not linger on the classpath.
     * Package-private for testing.
     *
     * @return {@code true} when anything was staged (the directory is then worth adding)
     */
    static boolean stageTestDependencies(List<Artifact> artifacts, File dir)
            throws MojoExecutionException {
        try {
            if (dir.isDirectory()) {
                FileUtils.cleanDirectory(dir);
            }
            if (artifacts.isEmpty()) {
                return false;
            }
            for (Artifact a : artifacts) {
                FileUtils.copyFile(a.getFile(),
                    new File(dir, a.getArtifactId() + "-" + a.getVersion() + "." + a.getType()));
            }
            return true;
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to stage test dependencies into " + dir
                + ": " + e.getMessage(), e);
        }
    }

    /**
     * Generates {@code target/.TIBCO/bwengine.tra}: a copy of the {@code bwengine.tra} that sits next
     * to the engine binary. The engine is then started with {@code --propFile <this copy>}, so the
     * project can adjust launcher settings without ever writing to the TIBCO installation — which is
     * typically shared, and often read-only, on a developer machine. This mirrors what
     * {@code bw5:designer-setup} already does with {@code designer.tra}.
     *
     * <p>The copy is rewritten on every run so a patched or hot-fixed installation is always picked
     * up; it must never be committed or cached.</p>
     *
     * @param baseTra          the installed {@code bwengine.tra} to copy from
     * @param traCopy          where to write the project-local copy
     * @param classpathKey     TRA variable to inject {@code classpathEntries} into
     * @param classpathEntries entries to add to the engine classpath; empty leaves the copy verbatim
     * @param userHome         value for {@code java.property.user.home}, or {@code null} to keep the
     *                         installed one; see {@code bw5.run.projectUserHome}
     * @return the generated copy, or {@code null} when {@code baseTra} does not exist — in which case
     *         the engine is started with the installation defaults, exactly as before this goal
     *         generated a TRA file at all
     */
    File prepareEngineTra(File baseTra, File traCopy, String classpathKey,
            List<String> classpathEntries, String userHome) throws MojoExecutionException {

        if (!baseTra.isFile()) {
            if (!classpathEntries.isEmpty()) {
                getLog().warn("bwengine.tra was not found at " + baseTra.getAbsolutePath()
                    + " — the engine classpath cannot be extended, so the entries selected by"
                    + " bw5.run.classpathMode are dropped.");
            }
            getLog().warn("bwengine.tra not found at " + baseTra.getAbsolutePath()
                + " — starting the engine with the installation defaults (no --propFile).");
            return null;
        }

        List<String> lines;
        try {
            lines = TraFile.read(baseTra);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to read " + baseTra + ": " + e.getMessage(), e);
        }

        if (!classpathEntries.isEmpty()) {
            lines = TraFile.injectClasspath(lines, classpathKey, classpathEntries, File.pathSeparator);
            getLog().info("Engine CP  : " + classpathKey + " += "
                + String.join(File.pathSeparator, classpathEntries));
        }

        if (userHome != null) {
            lines = TraFile.setProperty(lines, USER_HOME_KEY, TraFile.escapePath(userHome));
            getLog().info("User home  : " + userHome + " (engine JVM -Duser.home)");
        }

        File parent = traCopy.getParentFile();
        if (!parent.mkdirs() && !parent.isDirectory()) {
            throw new MojoExecutionException("Failed to create directory: " + parent.getAbsolutePath());
        }
        try {
            TraFile.write(traCopy, lines);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to write " + traCopy + ": " + e.getMessage(), e);
        }
        getLog().info("Generated: " + traCopy.getAbsolutePath()
            + " (copied from " + baseTra.getAbsolutePath() + ")");
        return traCopy;
    }

    private List<String> buildCommand(File engine, File engineProps, File engineTra) {
        List<String> cmd = new ArrayList<>();
        cmd.add(engine.getAbsolutePath());

        // Project-local bwengine.tra copy; null when the installed one could not be found.
        if (engineTra != null) {
            cmd.add("--propFile");
            cmd.add(engineTra.getAbsolutePath());
            getLog().info("TRA file   : " + engineTra.getAbsolutePath());
        }

        // Application name
        cmd.add("-n");
        cmd.add(project.getArtifactId());

        // Generated properties file (aliases + user overrides)
        cmd.add("-p");
        cmd.add(engineProps.getAbsolutePath());

        // Optional domain home
        if (domainHome != null && domainHome.isDirectory()) {
            cmd.add("-d");
            cmd.add(domainHome.getAbsolutePath());
        }

        // Extra args
        if (extraArgs != null) {
            cmd.addAll(Arrays.asList(extraArgs));
        }

        // BW project path — positional, must be last. Use the effective source dir so a build's
        // processed sources (target/bw-src, with compiled JCF bytecode) are run when present,
        // falling back to the configured bwProjectPath when running standalone.
        cmd.add(getEffectiveSourceDir().getAbsolutePath());

        return cmd;
    }

    // -----------------------------------------------------------------------
    //  Process management helpers
    // -----------------------------------------------------------------------

    /**
     * Startup markers scanned in bwengine stdout to detect a successful start.
     * Package-private for testing.
     */
    static final String[] START_MARKERS = {
        "BWENGINE-300002",        // BW 5.16+: "BWENGINE-300002 Engine <hostname> started"
        "Engine Initialized",     // older BW 5.x variants
        "Application started",
        "bwengine started",
        "BusinessWorks started",
        "Deployed application"
    };

    /** Returns {@code true} when {@code line} contains any known startup marker. Package-private for testing. */
    static boolean detectStartupMarker(String line) {
        for (String marker : START_MARKERS) {
            if (line.contains(marker)) return true;
        }
        return false;
    }

    /**
     * Returns {@code true} when a JVM shutdown hook should be registered to kill the engine.
     * The hook is needed only in foreground mode; in background mode the engine must outlive Maven.
     * Package-private for testing.
     */
    static boolean isShutdownHookNeeded(boolean background) {
        return !background;
    }

    /**
     * Reads from the engine's stdout until a startup marker is found or the deadline passes,
     * logging every line to the Maven log. Then transfers stream ownership to a daemon thread
     * that continues logging until EOF.
     *
     * A single reader is used for the entire lifetime of the stream, eliminating the race that
     * would occur if startBackgroundLogging and waitForStartup each opened their own reader
     * on the same underlying InputStream.
     */
    @SuppressWarnings("PMD.CloseResource") // reader ownership transferred to streamToLogInBackground
    void waitForStartupThenLog(Process proc, int seconds) {
        long deadline = System.currentTimeMillis() + (long) seconds * 1000;
        // Reader ownership is transferred to streamToLogInBackground via finally — do NOT use
        // try-with-resources here or the stream would be closed before the thread can read it.
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        try {
            while (System.currentTimeMillis() < deadline && proc.isAlive()) {
                if (reader.ready()) {
                    String line = reader.readLine();
                    if (line != null) {
                        getLog().info("[bwengine] " + line);
                        if (detectStartupMarker(line)) {
                            getLog().info("BW engine startup detected.");
                            return;
                        }
                    }
                } else {
                    Thread.sleep(200);
                }
            }
            getLog().warn("BW engine startup marker not detected within " + seconds
                + "s. The process may still be starting.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            getLog().warn("Error reading engine output: " + e.getMessage());
        } finally {
            streamToLogInBackground(reader);
        }
    }

    /** Transfers reader ownership to a daemon thread that logs remaining output to Maven log. */
    private void streamToLogInBackground(BufferedReader reader) {
        Thread t = new Thread(() -> {
            try (BufferedReader br = reader) {
                String line;
                while ((line = br.readLine()) != null) {
                    getLog().info("[bwengine] " + line);
                }
            } catch (IOException ignored) {
            }
        }, "bwengine-log");
        t.setDaemon(true);
        t.start();
    }

    /** Pipes the engine's stdout/stderr to the Maven log (blocking). */
    private void pipeToLog(Process proc) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                getLog().info("[bwengine] " + line);
            }
        } catch (IOException e) {
            getLog().warn("Error reading engine output: " + e.getMessage());
        }
    }

    /** Registers a JVM shutdown hook that destroys the engine process on exit. */
    private void registerShutdownHook(Process proc) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (proc.isAlive()) {
                getLog().info("Stopping BW engine...");
                proc.destroy();
                try { proc.waitFor(); } catch (InterruptedException ignored) { }
            }
        }, "bwengine-shutdown"));
    }
}
