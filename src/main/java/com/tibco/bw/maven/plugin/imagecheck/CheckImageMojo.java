package com.tibco.bw.maven.plugin.imagecheck;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.tibco.bw.maven.plugin.imagecheck.report.Report;
import com.tibco.bw.maven.plugin.imagecheck.report.TextReport;
import com.tibco.bw.maven.plugin.packaging.AbstractBw5Mojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checks that a container image provides everything the application EAR needs at runtime:
 * activity classes, palettes, adapters, classes used by custom Java code, JDBC drivers, alias
 * libraries. Nothing is executed; the EAR and the image are inspected statically.
 *
 * <p>The base is an image known to the local Docker engine ({@code bw5.imageCheck.image}, pulled
 * from its registry when it is not available locally) or a {@code docker save} tarball
 * ({@code bw5.imageCheck.imageArchive}). Plugin and adapter contributions that the container
 * would receive at start-up can be given as plain zips available on disk
 * ({@code bw5.imageCheck.contribsDir} / {@code bw5.imageCheck.contribZips}) or as a full
 * artifacts directory ({@code bw5.imageCheck.artifactsDir}).</p>
 */
@Mojo(
    name = "check-image",
    defaultPhase = LifecyclePhase.VERIFY,
    requiresDependencyResolution = ResolutionScope.NONE,
    threadSafe = false
)
public class CheckImageMojo extends AbstractBw5Mojo {

    /** Image reference (local, or remote: it is pulled when missing). */
    @Parameter(property = "bw5.imageCheck.image")
    private String image;

    /** Tarball produced by {@code docker save} (Docker or OCI layout). */
    @Parameter(property = "bw5.imageCheck.imageArchive")
    private File imageArchive;

    /** EAR to check. Default: {@code <finalName>.ear} in the package directory. */
    @Parameter(property = "bw5.imageCheck.ear")
    private File ear;

    /** Directory with plugin / adapter contribution zips (every {@code *.zip}, no descriptor needed). */
    @Parameter(property = "bw5.imageCheck.contribsDir")
    private File contribsDir;

    /** Individual contribution zips, added to those of {@code contribsDir}. */
    @Parameter
    private List<File> contribZips;

    /** Directory mounted on {@code /app/artifacts} (contribs/&lt;name&gt;/contribution.json, supplements). */
    @Parameter(property = "bw5.imageCheck.artifactsDir")
    private File artifactsDir;

    /** TIBCO home inside the image (default: TIBCO_HOME of the image, else /opt/tibco). */
    @Parameter(property = "bw5.imageCheck.tibcoHome")
    private String imageTibcoHome;

    /** Where the image is unpacked temporarily (default: java.io.tmpdir). */
    @Parameter(property = "bw5.imageCheck.tempDir")
    private File tempDir;

    /** Also write the report as JSON. */
    @Parameter(property = "bw5.imageCheck.jsonReport")
    private File jsonReport;

    /** List every type, Java runtime class and classpath entry. */
    @Parameter(defaultValue = "false", property = "bw5.imageCheck.verbose")
    private boolean verbose;

    /** Fail the build when something is missing. When false the problems are logged as warnings. */
    @Parameter(defaultValue = "true", property = "bw5.imageCheck.failOnError")
    private boolean failOnError;

    /** Fail the build on warnings too. */
    @Parameter(defaultValue = "false", property = "bw5.imageCheck.failOnWarning")
    private boolean failOnWarning;

    /** Skip this goal. */
    @Parameter(defaultValue = "false", property = "bw5.imageCheck.skip")
    private boolean skipImageCheck;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip || skipImageCheck) {
            getLog().info("bw5:check-image skipped.");
            return;
        }
        ImageChecker.Options o = new ImageChecker.Options();
        o.dockerImage = image;
        o.imageArchive = imageArchive == null ? null : imageArchive.toPath();
        o.artifactsDir = artifactsDir == null ? null : artifactsDir.toPath();
        o.tibcoHome = imageTibcoHome;
        o.tempDir = tempDir == null ? null : tempDir.toPath();
        File earFile = ear != null ? ear
                : new File(packageDirectory(), project.getBuild().getFinalName() + ".ear");
        if (!earFile.isFile()) {
            throw new MojoExecutionException("EAR to check not found: " + earFile
                    + " (run bw5:bwear first or set bw5.imageCheck.ear)");
        }
        o.ear = earFile.toPath();
        try {
            o.contribZips.addAll(collectZips());
            Report r = new ImageChecker().run(o);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (PrintStream ps = new PrintStream(bo, false, StandardCharsets.UTF_8)) {
                TextReport.print(r, ps, verbose);
            }
            boolean bad = r.failed() || (failOnWarning && r.summary.warnings > 0);
            for (String line : bo.toString(StandardCharsets.UTF_8).split("\\R")) {
                if (line.startsWith("  ERROR")) {
                    getLog().error(line);
                } else if (line.startsWith("  WARNING")) {
                    getLog().warn(line);
                } else {
                    getLog().info(line);
                }
            }
            if (jsonReport != null) {
                ensureParentDir(jsonReport);
                mapper().writeValue(jsonReport, r);
                getLog().info("JSON report written to " + jsonReport);
            }
            if (bad) {
                String msg = "The image does not provide everything " + earFile.getName() + " needs ("
                        + r.summary.errors + " error(s), " + r.summary.warnings + " warning(s))";
                if (failOnError) {
                    throw new MojoFailureException(msg);
                }
                getLog().warn(msg);
            }
        } catch (IllegalArgumentException | IOException e) {
            throw new MojoExecutionException("Image check failed: " + e.getMessage(), e);
        }
    }

    private List<Path> collectZips() throws IOException {
        List<Path> zips = new ArrayList<>();
        if (contribsDir != null) {
            if (!contribsDir.isDirectory()) {
                throw new IOException("bw5.imageCheck.contribsDir is not a directory: " + contribsDir);
            }
            try (Stream<Path> s = Files.list(contribsDir.toPath())) {
                zips.addAll(s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                        .sorted().collect(Collectors.toList()));
            }
        }
        if (contribZips != null) {
            for (File f : contribZips) {
                if (!f.isFile()) {
                    throw new IOException("Contribution zip not found: " + f);
                }
                zips.add(f.toPath());
            }
        }
        return zips;
    }

    private static ObjectMapper mapper() {
        ObjectMapper m = new ObjectMapper();
        m.setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.PUBLIC_ONLY);
        m.setVisibility(PropertyAccessor.GETTER, JsonAutoDetect.Visibility.NONE);
        m.setVisibility(PropertyAccessor.IS_GETTER, JsonAutoDetect.Visibility.NONE);
        m.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        m.enable(SerializationFeature.INDENT_OUTPUT);
        return m;
    }
}
