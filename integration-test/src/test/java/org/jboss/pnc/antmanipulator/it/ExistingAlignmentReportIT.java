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
    void existingVersionTakesPrecedenceOverVersionOverride() throws IOException {
        // As in GME: the existing version replaces the lookup input, whatever the override says.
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
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00001"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00001-n-00001\"");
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
    void reportIsNotUsedWithoutASuffix() throws IOException {
        // Without a suffix there is no DA lookup to feed, so the override is published as in GME.
        File build = xalanProject();
        existingReport("xalan", "xalan", "2.6.0.rhlw-00001");

        int exitCode = new Cli().run(
                new String[] {
                        "-f",
                        build.getAbsolutePath(),
                        "-Dalignment.groupId=xalan",
                        "-Dalignment.artifactId=xalan",
                        "-DversionOverride=3.0" });

        assertThat(exitCode).isEqualTo(0);
        assertThat(report()).contains("\"version\" : \"3.0\"");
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
