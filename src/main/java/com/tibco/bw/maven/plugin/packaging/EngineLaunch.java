package com.tibco.bw.maven.plugin.packaging;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A BW engine run prepared by {@link RunBwMojo#prepareEngineLaunch()}: the command line, the
 * directory to run it in, and the files generated for it. Nothing has been started yet.
 *
 * <p>Part of the extension API of {@code bw5:run}: a goal that needs to drive the engine itself
 * starts it from here, or hands it to {@link RunBwMojo#startEngineProcess(EngineLaunch)}.</p>
 */
public final class EngineLaunch {

    private final File engine;
    private final List<String> command;
    private final File workingDir;
    private final File propertiesFile;
    private final File traFile;

    EngineLaunch(File engine, List<String> command, File workingDir, File propertiesFile,
            File traFile) {
        this.engine = engine;
        this.command = Collections.unmodifiableList(new ArrayList<>(command));
        this.workingDir = workingDir;
        this.propertiesFile = propertiesFile;
        this.traFile = traFile;
    }

    /** The {@code bwengine} executable. */
    public File getEngine() {
        return engine;
    }

    /** The full command line, executable first; unmodifiable. */
    public List<String> getCommand() {
        return command;
    }

    /** The directory the engine is to run in; created by {@code startEngineProcess} if missing. */
    public File getWorkingDir() {
        return workingDir;
    }

    /** The generated {@code bwengine.properties} passed with {@code -p}. */
    public File getPropertiesFile() {
        return propertiesFile;
    }

    /**
     * The project-local {@code bwengine.tra} passed with {@code --propFile}, or {@code null} when
     * the installed one was not found and the engine runs with the installation defaults.
     */
    public File getTraFile() {
        return traFile;
    }
}
