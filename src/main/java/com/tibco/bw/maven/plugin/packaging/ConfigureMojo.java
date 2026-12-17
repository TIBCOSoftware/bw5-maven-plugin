package com.tibco.bw.maven.plugin.packaging;

import com.tibco.bw.maven.plugin.descriptor.DeploymentConfigGenerator;
import com.tibco.bw.maven.plugin.descriptor.PodStateHints;
import com.tibco.bw.maven.plugin.descriptor.ProcessParser;
import com.tibco.bw.maven.plugin.descriptor.PropertyMerger;
import com.tibco.bw.maven.plugin.descriptor.SubstVarParser;
import com.tibco.bw.maven.plugin.descriptor.SubstVarWriter;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.*;

/**
 * Merges environment-specific property overrides into the BW5 project's
 * substitution variables and regenerates all deployment configuration files.
 *
 * <h3>Two-level override model</h3>
 * <ol>
 *   <li><b>Global level</b> — values shared across <em>all</em> BW5 projects in a
 *       multi-module build (infrastructure hostnames, shared credentials, etc.).
 *       Provided via {@code bw5.deployConfig.globalPropertiesFile} and/or Maven
 *       properties prefixed with {@code bw5.global.}.</li>
 *   <li><b>Project level</b> — values specific to <em>this</em> application
 *       (queue names, service endpoints unique to this app, etc.).
 *       Provided via {@code bw5.deployConfig.projectPropertiesFile} and/or Maven
 *       properties prefixed with {@code bw5.project.}.</li>
 * </ol>
 *
 * <h3>Merge priority (lowest → highest)</h3>
 * <ol>
 *   <li>.substvar default values</li>
 *   <li>Global properties file ({@code bw5.deployConfig.globalPropertiesFile})</li>
 *   <li>Maven properties prefixed {@code bw5.global.*}</li>
 *   <li>Project properties file ({@code bw5.deployConfig.projectPropertiesFile})</li>
 *   <li>Maven properties prefixed {@code bw5.project.*}</li>
 * </ol>
 *
 * <h3>Outputs</h3>
 * <p>After merging, the following files are regenerated under
 * {@code target/} with the merged values:</p>
 * <ul>
 *   <li>{@code <finalName>-deploy.xml} — AppManage XML</li>
 *   <li>{@code <finalName>-deploy.properties} — flat key=value</li>
 *   <li>{@code <finalName>-values.yaml} — Helm override values (BW5 Platform)</li>
 *   <li>{@code <finalName>-values-standalone.yaml} — values for the {@code bw5-app} chart of
 *       BW5 Containers</li>
 * </ul>
 *
 * <p>Optionally, the merged values can be written back into the source
 * {@code .substvar} files by setting {@code bw5.deployConfig.updateSubstVarFiles=true}.</p>
 *
 * <h3>Example pom.xml</h3>
 * <pre>{@code
 * <plugin>
 *   <groupId>com.tibco.bw</groupId>
 *   <artifactId>bw5-maven-plugin</artifactId>
 *   <configuration>
 *     <globalPropertiesFile>${project.basedir}/../config/global.properties</globalPropertiesFile>
 *     <projectPropertiesFile>${project.basedir}/config/project.properties</projectPropertiesFile>
 *   </configuration>
 * </plugin>
 * }</pre>
 *
 * <p>Or via command line:</p>
 * <pre>
 *   mvn bw5:deploy-config -Dbw5.global.JmsHost=mq.prod.example.com \
 *                     -Dbw5.project.AppQueueName=PROD.ORDER.IN
 * </pre>
 */
@Mojo(
    name = "deploy-config",
    defaultPhase = LifecyclePhase.GENERATE_RESOURCES,
    requiresDependencyResolution = ResolutionScope.NONE,
    threadSafe = false
)
public class ConfigureMojo extends AbstractBw5Mojo {

    /**
     * Path to a Java {@code .properties} file containing <em>global</em> variable
     * overrides, applied to every BW5 project in a multi-module build.
     *
     * <p>Keys must match the global variable names defined in the {@code .substvar}
     * files exactly (e.g. {@code JmsProviderUrl=tcp://mq.prod.example.com:7222}).</p>
     *
     * <p>Values from Maven properties prefixed with {@code bw5.global.} take
     * precedence over values in this file.</p>
     */
    @Parameter(property = "bw5.deployConfig.globalPropertiesFile")
    private File globalPropertiesFile;

    /**
     * Path to a Java {@code .properties} file containing <em>per-project</em>
     * variable overrides, applied only to this Maven module.
     *
     * <p>Takes precedence over {@code globalPropertiesFile}.</p>
     * <p>Values from Maven properties prefixed with {@code bw5.project.} take
     * precedence over values in this file.</p>
     */
    @Parameter(property = "bw5.deployConfig.projectPropertiesFile")
    private File projectPropertiesFile;

    /**
     * When {@code true}, the merged variable values are written back into the
     * source {@code .substvar} files, updating the {@code &lt;value&gt;} element
     * of each variable in-place.
     *
     * <p><b>Warning:</b> this modifies your source files. Only use this in a
     * dedicated environment-configuration step, not during a standard build.</p>
     *
     * <p>Default: {@code false}.</p>
     */
    @Parameter(defaultValue = "false", property = "bw5.deployConfig.updateSubstVarFiles")
    private boolean updateSubstVarFiles;

    /**
     * Generate an AppManage-compatible XML deployment configuration file
     * ({@code <finalName>-deploy.xml}) with the merged values.
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.generateDeployXml")
    private boolean generateDeployXml;

    /**
     * Generate a flat {@code .properties} deployment configuration file
     * ({@code <finalName>-deploy.properties}) with the merged values.
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.generateProperties")
    private boolean generateProperties;

    /**
     * Generate a Helm {@code values.yaml} deployment configuration file
     * with the merged values.
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.generateValuesYaml")
    private boolean generateValuesYaml;

    /**
     * Generate the values file for the {@code bw5-app} Helm chart of BW5 Containers
     * ({@code <finalName>-values-standalone.yaml}) with the merged values. Its
     * {@code appConfig.adapterApp} comes from the {@code -services.properties} of a prior
     * {@code bw5:bwear} run; without one it is left commented out.
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.generateStandaloneValuesYaml")
    private boolean generateStandaloneValuesYaml;

    /**
     * Application image repository written to {@code image.repository} of the
     * {@code -values-standalone.yaml}, e.g. {@code registry.example.com/apps/my-app}. When not
     * set, a placeholder flagged for change is written.
     */
    @Parameter(property = "bw5.image.repository")
    private String imageRepository;

    /**
     * Application image tag written to {@code image.tag} of the {@code -values-standalone.yaml}.
     * Defaults to the project version.
     */
    @Parameter(property = "bw5.image.tag")
    private String imageTag;

    /**
     * Workload of the {@code bw5-app} chart written to the {@code values-standalone.yaml}:
     * {@code deployment} or {@code statefulset}, as in {@code bw5:bwear}. Unset leaves it to the
     * chart default.
     */
    @Parameter(property = "bw5.workload")
    private String workload;

    /**
     * Path to a Java {@code .properties} file with <em>service</em> overrides
     * ({@code bw[<par>]/...} keys) merged into an existing {@code -services.properties}.
     * Also honours {@code bw5.service.*} Maven properties.
     *
     * <p>This goal does not assemble the EAR, so it re-merges overrides onto the
     * {@code <finalName>-services.properties} produced by a prior {@code bw5:bwear} run. When that
     * file is absent, the service step is skipped (run {@code package}/{@code bw5:bwear} first).</p>
     */
    @Parameter(property = "bw5.deployConfig.servicePropertiesFile")
    private File servicePropertiesFile;

    /**
     * Path to a Java {@code .properties} file with <em>common/global service</em> overrides
     * ({@code bw[<par>]/...} keys) shared across projects, merged at a lower priority than
     * {@code servicePropertiesFile} (unless {@code projectPropertiesPrecedence=false}).
     * Mirrors the two-level model already available for global variables.
     */
    @Parameter(property = "bw5.deployConfig.globalServicePropertiesFile")
    private File globalServicePropertiesFile;

    /**
     * Controls which override level wins when both a global/common file and a per-project file
     * define the same key, for both global variables and service properties.
     *
     * <p>{@code true} (default): the project-level file wins over the global/common file.
     * {@code false}: the global/common file wins.</p>
     */
    @Parameter(defaultValue = "true", property = "bw5.deployConfig.projectPropertiesPrecedence")
    private boolean projectPropertiesPrecedence;

    /**
     * Value for the application {@code <description>} element of the generated {@code -deploy.xml}
     * (empty by default). The legacy {@code -Ddeploy.description} property is also honoured.
     */
    @Parameter(property = "bw5.deploy.description")
    private String deployDescription;

    /**
     * Value for the application {@code <contact>} element of the generated {@code -deploy.xml}
     * (empty by default). The legacy {@code -Ddeploy.contact} property is also honoured.
     */
    @Parameter(property = "bw5.deploy.contact")
    private String deployContact;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("bw5:deploy-config skipped.");
            return;
        }

        validateBwProjectPath();
        try {
            DeploymentConfigGenerator.normalizeWorkload(workload);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException("bw5.workload: " + e.getMessage(), e);
        }

        File srcDir = getEffectiveSourceDir();
        getLog().info("Configuring BW5 project: " + project.getArtifactId());
        getLog().info("Source dir : " + srcDir.getAbsolutePath());

        logConfiguredSources();

        try {
            // 1. Collect all .substvar files
            List<File> substVarFiles = findSubstVarFiles(srcDir);
            getLog().info("Found " + substVarFiles.size() + " .substvar file(s)");

            // 2. Parse all global variables
            SubstVarParser parser = new SubstVarParser();
            List<SubstVarParser.GlobalVariable> allVars = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (File f : substVarFiles) {
                try {
                    String relativePath = srcDir.toURI().relativize(f.toURI()).getPath();
                    String prefix = computeGvPrefix(relativePath);
                    List<SubstVarParser.GlobalVariable> vars = parser.parse(f);
                    for (SubstVarParser.GlobalVariable v : vars) {
                        v.substVarFile = f.getName();
                        v.name = prefix + v.name;
                        if (seen.add(v.name)) {
                            allVars.add(v);
                        }
                    }
                } catch (Exception e) {
                    getLog().warn("Could not parse " + f.getName() + ": " + e.getMessage());
                }
            }
            getLog().info("Total global variables: " + allVars.size());

            // 3. Merge overrides
            PropertyMerger merger = new PropertyMerger();
            Map<String, String> mavenProps = getAllMavenProperties();
            List<SubstVarParser.GlobalVariable> mergedVars =
                merger.merge(allVars, globalPropertiesFile, projectPropertiesFile, mavenProps,
                        projectPropertiesPrecedence);

            logMergeStats(allVars, mergedVars);

            // 4. Optionally write merged values back to .substvar files
            if (updateSubstVarFiles) {
                getLog().info("Writing merged values back to .substvar files...");
                SubstVarWriter writer = new SubstVarWriter();
                for (File f : substVarFiles) {
                    try {
                        writer.updateValues(f, mergedVars);
                        getLog().info("  Updated: " + f.getName());
                    } catch (Exception e) {
                        getLog().warn("  Could not update " + f.getName() + ": " + e.getMessage());
                    }
                }
            }

            // 5. Generate deployment config files with merged values
            generateConfigs(mergedVars, srcDir);

        } catch (MojoExecutionException e) {
            throw e;
        } catch (Exception e) {
            throw new MojoExecutionException("bw5:deploy-config failed: " + e.getMessage(), e);
        }
    }

    // -----------------------------------------------------------------------

    private void generateConfigs(List<SubstVarParser.GlobalVariable> vars, File srcDir)
            throws MojoExecutionException {

        if (!generateDeployXml && !generateProperties && !generateValuesYaml
                && !generateStandaloneValuesYaml) {
            return;
        }

        String finalName  = project.getBuild().getFinalName();
        String appName    = project.getArtifactId();
        String appVersion = project.getVersion();
        File   targetDir  = packageDirectory();
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new MojoExecutionException("Failed to create directory: " + targetDir.getAbsolutePath());
        }

        DeploymentConfigGenerator gen = new DeploymentConfigGenerator();
        try {
            if (generateDeployXml) {
                File out = deployXmlFile(targetDir, finalName);
                ensureParentDir(out);
                // deploy-config re-merges global variables only — it does not assemble the EAR, so
                // it has no per-PAR service model. The <services> block (bindings/processes) comes
                // from bw5:bwear; here it is omitted.
                gen.generateDeployXml(out, appName, appVersion,
                        resolveWithFallback(deployDescription, "deploy.description"),
                        resolveWithFallback(deployContact, "deploy.contact"),
                        vars, Collections.emptyList(), null);
                getLog().info("Generated deploy XML    : " + out.getPath());
            }
            if (generateProperties) {
                File out = new File(targetDir, finalName + "-deploy.properties");
                gen.generateProperties(out, appName, appVersion, vars);
                getLog().info("Generated properties    : " + out.getName());
            }
            if (generateValuesYaml) {
                File out = new File(targetDir, finalName + "-values.yaml");
                gen.generateValuesYaml(out, appName, appVersion, vars);
                getLog().info("Generated values.yaml   : " + out.getName());
            }
            if (generateStandaloneValuesYaml) {
                File out = new File(targetDir, finalName + "-values-standalone.yaml");
                DeploymentConfigGenerator.StandaloneSettings settings =
                        new DeploymentConfigGenerator.StandaloneSettings();
                settings.adapterApp = shipsAdapterArchive(
                        new File(targetDir, finalName + "-services.properties")).orElse(null);
                settings.imageRepository = imageRepository;
                settings.imageTag = imageTag;
                settings.workload = workload;
                settings.stateHints = PodStateHints.find(parseProjectProcesses(srcDir));
                List<String> skipped = gen.generateStandaloneValuesYaml(out, appName, appVersion,
                        settings, vars);
                getLog().info("Generated standalone    : " + out.getName());
                AbstractDeployConfigMojo.warnPodState(getLog(), settings.stateHints, workload, out);
                for (String name : skipped) {
                    getLog().warn("Global variable '" + name + "' is not a valid ConfigMap key once"
                            + " encoded; left commented out in " + out.getName());
                }
            }
            remergeServiceProperties(gen, targetDir, finalName, appName, appVersion);
        } catch (MojoExecutionException e) {
            throw e;
        } catch (Exception e) {
            throw new MojoExecutionException("Failed to generate config files: " + e.getMessage(), e);
        }
    }

    /**
     * Whether the EAR built by {@code bw5:bwear} ships an adapter archive, read from its
     * {@code -services.properties}: every AAR has {@code adapter[<aar>]/...} keys there.
     * Empty when that file is absent or unreadable, as nothing else here tells.
     */
    static Optional<Boolean> shipsAdapterArchive(File servicesProperties) {
        if (!servicesProperties.isFile()) return Optional.empty();
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(servicesProperties.toPath())) {
            p.load(in);
        } catch (IOException e) {
            return Optional.empty();
        }
        for (String key : p.stringPropertyNames()) {
            if (key.startsWith("adapter[")) return Optional.of(Boolean.TRUE);
        }
        return Optional.of(Boolean.FALSE);
    }

    /**
     * Re-applies {@code servicePropertiesFile} / {@code bw5.service.*} overrides onto the
     * {@code -services.properties} produced by a prior {@code bw5:bwear} run and rewrites it.
     * No-op (with an info log) when no override source is configured or the base file is absent.
     */
    private void remergeServiceProperties(DeploymentConfigGenerator gen, File targetDir,
            String finalName, String appName, String appVersion) throws Exception {
        boolean hasOverride = servicePropertiesFile != null
                || globalServicePropertiesFile != null
                || countMavenProps(PropertyMerger.SERVICE_PREFIX) > 0;
        if (!hasOverride) return;

        File out = new File(targetDir, finalName + "-services.properties");
        if (!out.isFile()) {
            getLog().info("Service overrides configured but " + out.getName()
                    + " not found — run bw5:bwear (package) first; skipping.");
            return;
        }
        PropertyMerger merger = new PropertyMerger();
        Map<String, String> base = merger.loadProperties(out);
        Map<String, String> mavenProps = getAllMavenProperties();
        Map<String, String> merged = merger.mergeServiceProperties(
                base, globalServicePropertiesFile, servicePropertiesFile,
                mavenProps, projectPropertiesPrecedence);
        java.util.Set<String> explicit = merger.collectServiceOverrideKeys(
                globalServicePropertiesFile, servicePropertiesFile, mavenProps);
        merged = gen.resolveServiceBindings(merged, explicit);
        gen.generateServicesProperties(out, appName, appVersion, merged);
        getLog().info("Re-merged service props : " + out.getName());
    }

    /**
     * The project's own processes, for the local-state hints. Unlike {@code bw5:bwear} this goal
     * does not open the projlibs, so their processes are not looked at.
     */
    private List<ProcessParser.ProcessMetadata> parseProjectProcesses(File srcDir) {
        List<ProcessParser.ProcessMetadata> result = new ArrayList<>();
        ProcessParser parser = new ProcessParser();
        for (File f : findFiles(srcDir, ".process")) {
            try {
                result.add(parser.parse(f));
            } catch (Exception e) {
                getLog().debug("Could not parse " + f + ": " + e.getMessage());
            }
        }
        return result;
    }

    private static List<File> findFiles(File dir, String extension) {
        List<File> result = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return result;
        for (File f : files) {
            if (f.isDirectory() && !f.getName().startsWith(".")) {
                result.addAll(findFiles(f, extension));
            } else if (f.isFile() && f.getName().endsWith(extension)) {
                result.add(f);
            }
        }
        return result;
    }

    private List<File> findSubstVarFiles(File dir) {
        List<File> result = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return result;
        for (File f : files) {
            if (f.isDirectory() && !f.getName().startsWith(".")) {
                result.addAll(findSubstVarFiles(f));
            } else if (f.isFile() && f.getName().endsWith(".substvar")) {
                result.add(f);
            }
        }
        return result;
    }

    private void logConfiguredSources() {
        if (globalPropertiesFile != null) {
            getLog().info("Global properties  : " + globalPropertiesFile.getAbsolutePath()
                + (globalPropertiesFile.isFile() ? "" : " (not found)"));
        }
        if (projectPropertiesFile != null) {
            getLog().info("Project properties : " + projectPropertiesFile.getAbsolutePath()
                + (projectPropertiesFile.isFile() ? "" : " (not found)"));
        }
        if (globalServicePropertiesFile != null) {
            getLog().info("Common services    : " + globalServicePropertiesFile.getAbsolutePath()
                + (globalServicePropertiesFile.isFile() ? "" : " (not found)"));
        }
        if (servicePropertiesFile != null) {
            getLog().info("Project services   : " + servicePropertiesFile.getAbsolutePath()
                + (servicePropertiesFile.isFile() ? "" : " (not found)"));
        }
        getLog().info("Project properties precedence: "
                + (projectPropertiesPrecedence ? "project wins" : "global/common wins"));
        // Count inline Maven property overrides
        long globalCount  = countMavenProps(PropertyMerger.GLOBAL_PREFIX);
        long projectCount = countMavenProps(PropertyMerger.PROJECT_PREFIX);
        if (globalCount > 0)  getLog().info("Inline bw5.global.*  overrides: " + globalCount);
        if (projectCount > 0) getLog().info("Inline bw5.project.* overrides: " + projectCount);
    }

    private long countMavenProps(String prefix) {
        return getAllMavenProperties().keySet().stream()
            .filter(k -> k.startsWith(prefix))
            .count();
    }

    private void logMergeStats(List<SubstVarParser.GlobalVariable> original,
                               List<SubstVarParser.GlobalVariable> merged) {
        int changed = 0;
        Map<String, String> origMap = new LinkedHashMap<>();
        for (SubstVarParser.GlobalVariable v : original) origMap.put(v.name, v.value);
        for (SubstVarParser.GlobalVariable v : merged) {
            String origVal = origMap.get(v.name);
            if (origVal == null ? v.value != null : !origVal.equals(v.value)) {
                changed++;
                getLog().debug("  Override: " + v.name + " = " + v.value
                    + " (was: " + origVal + ")");
            }
        }
        if (changed > 0) {
            getLog().info("Applied overrides to " + changed + " of " + merged.size() + " variable(s)");
        } else {
            getLog().info("No overrides applied (all variables at default values)");
        }
    }

}
