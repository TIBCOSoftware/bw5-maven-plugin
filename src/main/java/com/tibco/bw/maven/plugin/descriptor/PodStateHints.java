package com.tibco.bw.maven.plugin.descriptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds the processes of an application that keep state on the pod's own disk, so the
 * generated {@code -values-standalone.yaml} can say so and point at {@code workload: statefulset}.
 *
 * <p>These are hints, not a verdict: whether the state really is on local disk depends on
 * deployment settings the build cannot see (a checkpoint repository in a database, a polled
 * directory on a shared volume). So they are reported, never used to choose the workload.</p>
 */
public final class PodStateHints {

    /** Checkpoint activity type. */
    static final String CHECKPOINT = "com.tibco.pe.core.CheckpointActivity";
    /** File Poller starter type. */
    static final String FILE_POLLER = "com.tibco.plugin.file.FileEventSource";

    static final String CHECKPOINT_KIND = "Checkpoint (the engine's checkpoint repository is a"
            + " local file unless a database one is configured)";
    static final String FILE_POLLER_KIND = "File Poller (the polled directory must be on a"
            + " volume, per pod or shared by all pods)";

    /** One kind of local state and the processes that use it, sorted. */
    public static final class Hint {
        public final String kind;
        public final List<String> processes;

        Hint(String kind, List<String> processes) {
            this.kind = kind;
            this.processes = Collections.unmodifiableList(processes);
        }

        @Override
        public String toString() {
            return kind + ": " + String.join(", ", processes);
        }
    }

    private PodStateHints() {
    }

    /** One hint per kind of local state found, in a stable order; empty when there is none. */
    public static List<Hint> find(List<ProcessParser.ProcessMetadata> processes) {
        Map<String, TreeSet<String>> byKind = new TreeMap<>();
        if (processes != null) {
            for (ProcessParser.ProcessMetadata p : processes) {
                String name = p.getReferencePath();
                if (p.activityTypes.contains(CHECKPOINT)) {
                    byKind.computeIfAbsent(CHECKPOINT_KIND, k -> new TreeSet<>()).add(name);
                }
                if (FILE_POLLER.equals(p.starterType)) {
                    byKind.computeIfAbsent(FILE_POLLER_KIND, k -> new TreeSet<>()).add(name);
                }
            }
        }
        List<Hint> hints = new ArrayList<>();
        for (Map.Entry<String, TreeSet<String>> e : byKind.entrySet()) {
            hints.add(new Hint(e.getKey(), new ArrayList<>(e.getValue())));
        }
        return hints;
    }
}
