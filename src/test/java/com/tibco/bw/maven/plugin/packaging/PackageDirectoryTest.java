package com.tibco.bw.maven.plugin.packaging;

import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;

/**
 * Poms written for the fastconnect plugin set {@code project.package.directory} and
 * {@code deploy.descriptor.final}; when they are there the deliverables follow them, otherwise
 * they stay in {@code target/} with the usual names.
 */
public class PackageDirectoryTest {

    private static final File BASEDIR = new File("/work/app");
    private static final File BUILD_DIR = new File("/work/app/target");
    private static final File PACKAGE_DIR = new File("/work/app/target/package");

    @Test
    public void deliverablesStayInTheBuildDirectoryUnlessAPackageDirectoryIsSet() {
        assertEquals(BUILD_DIR, AbstractBw5Mojo.resolvePackageDirectory(null, BASEDIR, BUILD_DIR));
        assertEquals(BUILD_DIR, AbstractBw5Mojo.resolvePackageDirectory("  ", BASEDIR, BUILD_DIR));
    }

    @Test
    public void aPackageDirectoryIsTakenAsGivenOrRelativeToTheProject() {
        assertEquals(PACKAGE_DIR, AbstractBw5Mojo.resolvePackageDirectory(
                "/work/app/target/package", BASEDIR, BUILD_DIR));
        assertEquals(new File(BASEDIR, "target/package"),
                AbstractBw5Mojo.resolvePackageDirectory("target/package", BASEDIR, BUILD_DIR));
    }

    @Test
    public void aPackageDirectoryMavenCouldNotResolveIsIgnored() {
        assertEquals(BUILD_DIR, AbstractBw5Mojo.resolvePackageDirectory(
                "${project.build.dir}/package", BASEDIR, BUILD_DIR));
    }

    @Test
    public void theDeployXmlKeepsItsUsualNameUnlessAFinalDescriptorIsSet() {
        assertEquals(new File(BUILD_DIR, "MyApp-1.0-deploy.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile(null, BASEDIR, BUILD_DIR, "MyApp-1.0"));
        assertEquals(new File(PACKAGE_DIR, "MyApp-1.0-deploy.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile("", BASEDIR, PACKAGE_DIR, "MyApp-1.0"));
    }

    @Test
    public void theFinalDescriptorNamesTheDeployXml() {
        assertEquals(new File(PACKAGE_DIR, "MyApp-1.0-qa-final.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile("/work/app/target/package/MyApp-1.0-qa-final.xml",
                        BASEDIR, BUILD_DIR, "MyApp-1.0"));
        assertEquals(new File(BASEDIR, "out/MyApp-1.0-qa-final.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile("out/MyApp-1.0-qa-final.xml",
                        BASEDIR, BUILD_DIR, "MyApp-1.0"));
    }

    @Test
    public void anUndefinedPackageDirectoryInTheFinalDescriptorIsTheEffectiveOne() {
        // A pom that no longer inherits fastconnect's parent leaves the placeholder unresolved.
        String value = "${project.package.directory}/MyApp-1.0-qa-final.xml";
        assertEquals(new File(BUILD_DIR, "MyApp-1.0-qa-final.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile(value, BASEDIR, BUILD_DIR, "MyApp-1.0"));
        assertEquals(new File(PACKAGE_DIR, "MyApp-1.0-qa-final.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile(value, BASEDIR, PACKAGE_DIR, "MyApp-1.0"));
    }

    @Test
    public void aFinalDescriptorWithOtherUnresolvedPlaceholdersFallsBack() {
        assertEquals(new File(BUILD_DIR, "MyApp-1.0-deploy.xml"),
                AbstractBw5Mojo.resolveDeployXmlFile("${env.OUT}/MyApp-qa-final.xml",
                        BASEDIR, BUILD_DIR, "MyApp-1.0"));
    }
}
