package org.jboss.pnc.antmanipulator.it;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jboss.pnc.antmanipulator.cli.Cli;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

/**
 * End-to-end tests for reusing an {@code alignmentReport.json} already in the tree (GME's NCL-9971 for
 * {@code manipulation.json}): a build on top of an earlier alignment, e.g. LIGHTWELL_NOVEL on a LIGHTWELL base, is
 * looked up from the version that alignment published.
 */
class ExistingAlignmentReportIT {

    private static final String LOOKUP = "/lookup/maven/latest";

    @TempDir
    Path projectDir;

    private WireMockServer daServer;

    @AfterEach
    void stopDaServer() {
        if (daServer != null) {
            daServer.stop();
        }
    }

    @Test
    void novelBuildOnAnAlignedTreeStartsFromTheAlignedVersion() throws IOException {
        File build = xalanProject();
        daServer = daServer("[]");

        // LIGHTWELL base: no report in the tree yet.
        int first = run(
                build,
                "-Dalignment.version=2.6.0",
                "-DrestMode=PERSISTENT_LIGHTWELL",
                "-DversionIncrementalSuffix=rhlw");
        assertThat(first).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00001\"");

        // LIGHTWELL_NOVEL on the aligned tree, which now carries that report.
        daServer.resetRequests();
        int second = run(
                build,
                "-DrestMode=TEMPORARY_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=temporary-n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(second).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00001"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00001-temporary-n-00001\"");
        assertThat(read(build)).contains("name=\"impl.version\" value=\"2.6.0.rhlw-00001-temporary-n-00001\"")
                .contains("token=\"impl.version\" value=\"2.6.0.rhlw-00001-temporary-n-00001\"");
    }

    @Test
    void serialIsIncrementedFromTheLatestBuildOfTheAlignedVersion() throws IOException {
        File build = xalanProject();
        existingReport("xalan", "xalan", "2.6.0.rhlw-00001");
        daServer = daServer(
                "[{\"groupId\":\"xalan\",\"artifactId\":\"xalan\",\"version\":\"2.6.0.rhlw-00001\","
                        + "\"latestVersion\":\"2.6.0.rhlw-00001-n-00002\"}]");

        int exitCode = run(
                build,
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00001-n-00003\"");
    }

    @Test
    void versionOverrideTakesPrecedenceOverExistingVersion() throws IOException {
        File build = xalanProject();
        existingReport("xalan", "xalan", "2.6.0.rhlw-00001");
        daServer = daServer("[]");

        int exitCode = run(
                build,
                "-DversionOverride=3.0",
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("3.0"))));
        assertThat(report()).contains("\"version\" : \"3.0.0.n-00001\"");
    }

    @Test
    void existingVersionTakesPrecedenceOverAlignmentVersion() throws IOException {
        // Ant configs inject a coordinate's version with alignment.version; an earlier alignment supersedes it.
        File build = xalanProject();
        existingReport("xalan", "xalan", "2.6.0.rhlw-00001");
        daServer = daServer("[]");

        int exitCode = run(
                build,
                "-Dalignment.version=2.6.0.rhlw-00000",
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00001"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00001-n-00001\"");
    }

    @Test
    void eachCoordinateStartsFromItsOwnReportedVersion() throws IOException {
        File build = widgetAndGadgetProject("1.0", "2.0");
        Files.write(
                projectDir.resolve("alignmentReport.json"),
                ("{ \"executionRoot\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\","
                        + " \"version\" : \"1.0.rhlw-00001\" }, \"modules\" : ["
                        + " { \"gav\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\", \"version\" : \"1.0.rhlw-00001\" } },"
                        + " { \"gav\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"gadget\", \"version\" : \"2.0.rhlw-00003\" } } ] }")
                        .getBytes(StandardCharsets.UTF_8));
        daServer = daServer("[]");

        int exitCode = novelRun(build);

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.artifacts[?(@.artifactId == 'widget')].version",
                                        equalTo("1.0.rhlw-00001")))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.artifacts[?(@.artifactId == 'gadget')].version",
                                        equalTo("2.0.rhlw-00003"))));
        assertThat(read(build)).contains("name=\"widget.version\" value=\"1.0.0.rhlw-00001-n-00001\"")
                .contains("name=\"gadget.version\" value=\"2.0.0.rhlw-00003-n-00001\"");
    }

    @Test
    void snapshotDeclaredVersionStartsFromTheReportedVersion() throws IOException {
        File build = widgetAndGadgetProject("1.0-SNAPSHOT", null);
        Files.write(
                projectDir.resolve("alignmentReport.json"),
                ("{ \"executionRoot\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\","
                        + " \"version\" : \"1.0.rhlw-00001\" } }").getBytes(StandardCharsets.UTF_8));
        daServer = daServer("[]");

        int exitCode = novelRun(build);

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("1.0.rhlw-00001"))));
        assertThat(report()).contains("\"version\" : \"1.0.0.rhlw-00001-n-00001\"")
                .contains("\"originalGAV\" : \"org.acme:widget:1.0-SNAPSHOT\"");
        assertThat(read(build)).contains("name=\"widget.version\" value=\"1.0.0.rhlw-00001-n-00001\"");
    }

    @Test
    void coordinateMissingFromTheReportKeepsItsOwnVersion() throws IOException {
        File build = xalanProject();
        existingReport("org.acme", "other", "9.9.rhlw-00001");
        daServer = daServer("[]");

        int exitCode = run(
                build,
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000-n-00001\"");
    }

    @Test
    void blankReportedVersionKeepsItsOwnVersion() throws IOException {
        File build = xalanProject();
        existingReport("xalan", "xalan", "");
        daServer = daServer("[]");

        int exitCode = run(
                build,
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00000"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000-n-00001\"");
    }

    @Test
    void reportIsNotReadWithoutASuffix() throws IOException {
        // Without a suffix there is no DA lookup to feed: the file is not read, so even an unparsable one is harmless.
        File build = xalanProject();
        Files.write(projectDir.resolve("alignmentReport.json"), "{ not json".getBytes(StandardCharsets.UTF_8));

        int overrideOnly = new Cli().run(
                new String[] {
                        "-f",
                        build.getAbsolutePath(),
                        "-Dalignment.groupId=xalan",
                        "-Dalignment.artifactId=xalan",
                        "-DversionOverride=3.0" });

        assertThat(overrideOnly).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"3.0\"");
    }

    @Test
    void reportIsNotReadForAPrefixOnlyRun() throws IOException {
        File build = xalanProject();
        Files.write(projectDir.resolve("alignmentReport.json"), "{ not json".getBytes(StandardCharsets.UTF_8));

        int exitCode = new Cli().run(
                new String[] {
                        "-f",
                        build.getAbsolutePath(),
                        "-Dalignment.groupId=xalan",
                        "-Dalignment.artifactId=xalan",
                        "-Dalignment.version=2.6.0",
                        "-DenforceVersionPrefix=rhlw" });

        assertThat(exitCode).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000\"");
    }

    @Test
    void unreadableReportFailsWithoutTouchingFiles() throws IOException {
        File build = xalanProject();
        Files.write(projectDir.resolve("alignmentReport.json"), "{ not json".getBytes(StandardCharsets.UTF_8));
        String before = read(build);
        daServer = daServer("[]");

        int exitCode = run(
                build,
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DenforceVersionPrefix=rhlw");

        assertThat(exitCode).isEqualTo(10);
        assertThat(read(build)).isEqualTo(before);
        daServer.verify(0, postRequestedFor(urlEqualTo(LOOKUP)));
    }

    private int run(File build, String... extra) {
        String[] base = {
                "-f",
                build.getAbsolutePath(),
                "-Dalignment.groupId=xalan",
                "-Dalignment.artifactId=xalan",
                "-DrestURL=http://localhost:" + daServer.port(),
                "-DversionIncrementalSuffixPadding=5" };
        String[] args = new String[base.length + extra.length];
        System.arraycopy(base, 0, args, 0, base.length);
        System.arraycopy(extra, 0, args, base.length, extra.length);
        return new Cli().run(args);
    }

    /** The version properties and the manifest filter of Xalan 2.6.0's build.xml. */
    private File xalanProject() throws IOException {
        Path path = projectDir.resolve("build.xml");
        Files.write(
                path,
                ("<project name=\"Xalan\" default=\"jar\">\n"
                        + "  <property name=\"version.VERSION\" value=\"2\"/>\n"
                        + "  <property name=\"version.RELEASE\" value=\"6\"/>\n"
                        + "  <property name=\"version.MINOR\" value=\"0\"/>\n"
                        + "  <property name=\"version\" value=\"${version.VERSION}_${version.RELEASE}_${version.MINOR}\"/>\n"
                        + "  <property name=\"impl.version\" value=\"${version.VERSION}.${version.RELEASE}.${version.MINOR}\"/>\n"
                        + "  <target name=\"jar\">\n"
                        + "    <filter token=\"impl.version\" value=\"${impl.version}\"/>\n"
                        + "  </target>\n"
                        + "</project>\n").getBytes(StandardCharsets.UTF_8));
        return path.toFile();
    }

    /** {@code org.acme:widget} (and {@code org.acme:gadget} when its version is given) declared by pom templates. */
    private File widgetAndGadgetProject(String widgetVersion, String gadgetVersion) throws IOException {
        Files.createDirectories(projectDir.resolve("src/maven"));
        StringBuilder props = new StringBuilder(
                "  <property name=\"widget.version\" value=\"" + widgetVersion + "\"/>\n");
        pomTemplate("widget");
        if (gadgetVersion != null) {
            pomTemplate("gadget");
            props.append("  <property name=\"gadget.version\" value=\"").append(gadgetVersion).append("\"/>\n");
        }
        Path path = projectDir.resolve("build.xml");
        Files.write(
                path,
                ("<project name=\"widget\" default=\"all\">\n" + props + "  <target name=\"all\"/>\n</project>\n")
                        .getBytes(StandardCharsets.UTF_8));
        return path.toFile();
    }

    private void pomTemplate(String artifactId) throws IOException {
        Files.write(
                projectDir.resolve("src/maven/" + artifactId + ".pom"),
                ("<project>\n  <modelVersion>4.0.0</modelVersion>\n  <groupId>org.acme</groupId>\n  <artifactId>"
                        + artifactId
                        + "</artifactId>\n  <version>${" + artifactId + ".version}</version>\n</project>\n")
                        .getBytes(StandardCharsets.UTF_8));
    }

    /** A LIGHTWELL_NOVEL run on a project that declares its own coordinates (no alignment.* injection). */
    private int novelRun(File build) {
        return new Cli().run(
                new String[] {
                        "-f",
                        build.getAbsolutePath(),
                        "-DrestURL=http://localhost:" + daServer.port(),
                        "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                        "-DversionIncrementalSuffix=n",
                        "-DversionIncrementalSuffixPadding=5",
                        "-DenforceVersionPrefix=rhlw" });
    }

    private void existingReport(String groupId, String artifactId, String version) throws IOException {
        Files.write(
                projectDir.resolve("alignmentReport.json"),
                ("{ \"executionRoot\" : { \"groupId\" : \"" + groupId + "\", \"artifactId\" : \"" + artifactId
                        + "\", \"version\" : \"" + version + "\" } }").getBytes(StandardCharsets.UTF_8));
    }

    private WireMockServer daServer(String body) {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        server.stubFor(
                post(urlEqualTo(LOOKUP)).willReturn(
                        aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body)));
        return server;
    }

    private String report() throws IOException {
        return Files.readString(projectDir.resolve("alignmentReport.json"));
    }

    private static String read(File file) throws IOException {
        return Files.readString(file.toPath());
    }
}
