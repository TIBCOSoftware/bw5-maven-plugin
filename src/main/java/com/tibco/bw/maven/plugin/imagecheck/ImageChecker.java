package com.tibco.bw.maven.plugin.imagecheck;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import com.tibco.bw.maven.plugin.imagecheck.check.Checker;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarAnalyzer;
import com.tibco.bw.maven.plugin.imagecheck.ear.EarModel;
import com.tibco.bw.maven.plugin.imagecheck.fs.ImageLoader;
import com.tibco.bw.maven.plugin.imagecheck.fs.LoadedImage;
import com.tibco.bw.maven.plugin.imagecheck.image.JdkClasses;
import com.tibco.bw.maven.plugin.imagecheck.image.RuntimeInventory;
import com.tibco.bw.maven.plugin.imagecheck.report.Report;
import com.tibco.bw.maven.plugin.imagecheck.report.Report.Severity;

/**
 * Programmatic entry point (what a Maven goal would call): checks an EAR against an image.
 */
public final class ImageChecker {

    /** How to obtain the image. Exactly one source must be set. */
    public static final class Options {
        public String dockerImage;
        public Path imageArchive;
        public Path rootDirectory;
        /** Local directory mounted on /app/artifacts (contribs, supplements, EAR). */
        public Path artifactsDir;
        /** Contribution zips (plugins, adapters) available on the local disk, without contribution.json. */
        public java.util.List<Path> contribZips = new java.util.ArrayList<>();
        /** EAR on the local disk; when null the EAR of /app/artifacts in the image is used. */
        public Path ear;
        public String tibcoHome;
        public Path tempDir;
    }

    public static String version() {
        String v = ImageChecker.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    public Report run(Options o) throws IOException {
        int sources = (o.dockerImage != null ? 1 : 0) + (o.imageArchive != null ? 1 : 0)
                + (o.rootDirectory != null ? 1 : 0);
        if (sources != 1) {
            throw new IllegalArgumentException("Exactly one of docker image, image archive or root directory is required");
        }
        Path temp = o.tempDir != null ? o.tempDir : Path.of(System.getProperty("java.io.tmpdir"));
        String source;
        LoadedImage image;
        if (o.dockerImage != null) {
            source = "docker image " + o.dockerImage;
            image = ImageLoader.fromDockerImage(o.dockerImage, temp);
        } else if (o.imageArchive != null) {
            source = "image archive " + o.imageArchive;
            image = ImageLoader.fromArchive(o.imageArchive, temp);
        } else {
            source = "root directory " + o.rootDirectory;
            image = ImageLoader.fromRootDirectory(o.rootDirectory);
        }
        if (o.artifactsDir != null) {
            source += " + artifacts " + o.artifactsDir;
        }
        if (!o.contribZips.isEmpty()) {
            source += " + " + o.contribZips.size() + " contribution zip(s)";
        }
        try (LoadedImage img = image) {
            RuntimeInventory inv = RuntimeInventory.build(img, o.artifactsDir, o.contribZips, o.tibcoHome);
            EarModel ear = readEar(o, inv);
            try (JdkClasses jdk = JdkClasses.open(inv.localJavaHome().orElse(null), inv.javaHome)) {
                Report r = new Checker().check(ear, inv, jdk, source, version());
                if (o.ear != null && !inv.earsInImage.isEmpty()) {
                    r.add(Severity.INFO, "ear", "Checked " + o.ear + "; the image also contains " + inv.earsInImage);
                } else if (o.ear == null && inv.earsInImage.size() > 1) {
                    r.add(Severity.WARNING, "ear", "Several EARs in /app/artifacts " + inv.earsInImage
                            + "; the start-up script only deploys the first one, which was checked");
                }
                return r;
            }
        }
    }

    private static EarModel readEar(Options o, RuntimeInventory inv) throws IOException {
        EarAnalyzer analyzer = new EarAnalyzer();
        if (o.ear != null) {
            try (InputStream in = Files.newInputStream(o.ear)) {
                return analyzer.analyze(Objects.toString(o.ear.getFileName()), in);
            }
        }
        if (inv.earsInImage.isEmpty()) {
            throw new IOException("No EAR given and none found in /app/artifacts of the image");
        }
        String path = inv.earsInImage.get(0);
        try (InputStream in = inv.fs.open(path)) {
            return analyzer.analyze(path, in);
        }
    }
}
