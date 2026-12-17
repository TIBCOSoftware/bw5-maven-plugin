package com.tibco.bw.maven.plugin.packaging;

import com.tibco.bw.maven.plugin.descriptor.CurrentValuesReader;
import com.tibco.bw.maven.plugin.descriptor.EarModelReader;
import com.tibco.bw.maven.plugin.descriptor.SubstVarParser;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Generates the deployment files from an EAR that is already built — by {@code buildear}, TIBCO
 * Designer or {@code bw5:bwear} — with no Maven project around it:
 *
 * <pre>
 *   mvn com.tibco.bw:bw5-maven-plugin:ear-config -Dbw5.ear=MyApp.ear \
 *       -Dbw5.deployConfig.projectPropertiesFile=config/qa/MyApp-gv.properties
 * </pre>
 *
 * <p>It writes the same files as {@code bw5:bwear} ({@code -deploy.xml}, {@code -deploy.properties},
 * {@code -services.properties}, {@code -values.yaml}, {@code -values-standalone.yaml}), named after
 * the EAR file, and takes the same properties to switch them off and to override global variables
 * and services. The model is read from the EAR's deployment descriptors, as AppManage does when it
 * exports a configuration from an EAR.</p>
 *
 * <p>The files go to {@code target/} under the current directory, or to
 * {@code project.package.directory} / {@code deploy.descriptor.final} when defined.</p>
 */
@Mojo(
    name = "ear-config",
    requiresProject = false,
    requiresDependencyResolution = ResolutionScope.NONE,
    threadSafe = true
)
public class EarConfigMojo extends AbstractDeployConfigMojo {

    /** The EAR to read. */
    @Parameter(property = "bw5.ear", required = true)
    private File ear;

    /**
     * Base name of the generated files ({@code <finalName>-deploy.xml}, …). Defaults to the EAR
     * file name without {@code .ear}.
     */
    @Parameter(property = "bw5.ear.finalName")
    private String finalName;

    /**
     * Application version written in the files' headers and used as the default image tag.
     * Defaults to what follows {@code <application name>-} in the EAR file name (so
     * {@code MyApp-1.2.0.ear} gives {@code 1.2.0}), otherwise {@code 1.0.0}.
     */
    @Parameter(property = "bw5.ear.appVersion")
    private String appVersion;

    /**
     * XML that AppManage exports from the Administrator for the deployed application (the
     * application configuration, with its {@code Global Variables}). Its values replace those of
     * the EAR in every generated file; variables it does not have keep the EAR's value. Explicit
     * property overrides ({@code bw5.deployConfig.*}, {@code bw5.global.*}) still win over it.
     */
    @Parameter(property = "bw5.ear.currentValues")
    private File currentValues;

    @Override
    public void execute() throws MojoExecutionException {
        if (skip) {
            getLog().info("bw5:ear-config skipped.");
            return;
        }
        validateWorkload();
        if (ear == null || !ear.isFile()) {
            throw new MojoExecutionException("bw5.ear: EAR not found: "
                    + (ear == null ? "(not set)" : ear.getAbsolutePath()));
        }

        EarModelReader.EarModel model;
        try {
            model = new EarModelReader().read(ear);
        } catch (IOException e) {
            throw new MojoExecutionException("Could not read " + ear.getName() + ": " + e.getMessage(), e);
        }
        for (String w : model.warnings) getLog().warn(w);

        String baseName = ear.getName().replaceFirst("(?i)\\.ear$", "");
        String name = finalName != null && !finalName.isEmpty() ? finalName : baseName;
        String appName = model.appName != null && !model.appName.isEmpty() ? model.appName : baseName;
        String version = appVersion != null && !appVersion.isEmpty()
                ? appVersion : versionFromFileName(baseName, appName);

        getLog().info("EAR        : " + ear.getAbsolutePath());
        getLog().info("Application: " + appName + " " + version + " - " + model.globalVars.size()
                + " global variable(s), " + model.services.size() + " process archive(s), "
                + model.adapters.size() + " adapter archive(s)");

        applyCurrentValues(model.globalVars);
        List<SubstVarParser.GlobalVariable> vars = applyPropertyOverrides(model.globalVars);
        generateDeploymentConfigs(name, appName, version, vars, model.services, model.adapters,
                model.processes, model.moduleOrder);
    }

    private void applyCurrentValues(List<SubstVarParser.GlobalVariable> vars)
            throws MojoExecutionException {
        if (currentValues == null) return;
        if (!currentValues.isFile()) {
            throw new MojoExecutionException("bw5.ear.currentValues: file not found: "
                    + currentValues.getAbsolutePath());
        }
        CurrentValuesReader reader = new CurrentValuesReader();
        CurrentValuesReader.Result result;
        int exported;
        try {
            java.util.Map<String, String> current = reader.read(currentValues);
            exported = current.size();
            result = reader.apply(vars, current);
        } catch (IOException e) {
            throw new MojoExecutionException("bw5.ear.currentValues: " + e.getMessage(), e);
        }
        getLog().info("Current values: " + currentValues.getName() + " - " + exported
                + " variable(s), " + result.replaced + " value(s) differ from the EAR");
        for (String name : result.unknown) {
            getLog().warn("Current values: '" + name + "' is not a global variable of the EAR; ignored");
        }
        for (String name : result.emptyPasswords) {
            getLog().warn("Current values: password '" + name + "' is empty in the export;"
                    + " keeping the EAR's value");
        }
    }

    /**
     * Without a pom Maven's placeholder project leaves {@code ${project.basedir}} unresolved in
     * its build directory: the files then go to {@code target/} under the current directory.
     */
    @Override
    protected File buildDirectory() {
        String dir = project.getBuild().getDirectory();
        if (dir == null || dir.contains("${")) {
            return new File(session.getExecutionRootDirectory(), "target");
        }
        return new File(dir);
    }

    /**
     * {@code MyApp-1.2.0} with application {@code MyApp} gives {@code 1.2.0}; anything else
     * gives {@code 1.0.0}.
     */
    static String versionFromFileName(String baseName, String appName) {
        String prefix = appName + "-";
        if (baseName.startsWith(prefix) && baseName.length() > prefix.length()
                && Character.isDigit(baseName.charAt(prefix.length()))) {
            return baseName.substring(prefix.length());
        }
        return "1.0.0";
    }
}
