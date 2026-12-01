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
 * End-to-end tests for {@code -DenforceVersionPrefix} (PME parity). PNC passes {@code -DenforceVersionPrefix=rhlw}
 * for LIGHTWELL_NOVEL builds, whose versions must look like {@code <v>.rhlw-NNNNN-n-NNNNN}: the starting version
 * gets {@code .rhlw-00000} before the DA lookup and the suffix is applied on top.
 */
class EnforceVersionPrefixIT {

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
    void injectedCoordinateIsLookedUpAndPublishedWithThePrefix() throws IOException {
        // Xalan-like: the build declares no coordinate, so it is injected with alignment.*.
        File build = undeclaredProject();
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-Dalignment.version=2.6.0");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00000"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000-n-00001\"");
    }

    @Test
    void versionAlreadyCarryingThePrefixIsNotPrefixedTwice() throws IOException {
        File build = undeclaredProject();
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-Dalignment.version=2.6.0.rhlw-00000");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("2.6.0.rhlw-00000"))));
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000-n-00001\"");
    }

    @Test
    void declaredVersionIsPrefixedAndIncrementedFromTheLatestDaBuild() throws IOException {
        File build = widgetProject();
        daServer = daServer(
                "[{\"groupId\":\"org.acme\",\"artifactId\":\"widget\",\"version\":\"1.0.rhlw-00000\","
                        + "\"latestVersion\":\"1.0.0.rhlw-00000-n-00003\"}]");

        int exitCode = novelRun(build);

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("1.0.rhlw-00000"))));
        // The declared 1.0 definition site is what gets rewritten; the report keeps 1.0 as the original.
        assertThat(readFile(build)).contains("value=\"1.0.0.rhlw-00000-n-00004\"");
        assertThat(report()).contains("\"originalGAV\" : \"org.acme:widget:1.0\"")
                .contains("\"version\" : \"1.0.0.rhlw-00000-n-00004\"");
    }

    @Test
    void versionOverrideIsNotPrefixed() throws IOException {
        // PME applies enforceVersionPrefix only when versionOverride is not set.
        File build = widgetProject();
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-DversionOverride=3.0");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("3.0"))));
        assertThat(readFile(build)).contains("value=\"3.0.0.n-00001\"");
    }

    @Test
    void prefixAloneRewritesWithoutAnyDaLookup() throws IOException {
        // As in PME, enforceVersionPrefix on its own enables version modification; with no suffix there is nothing
        // to look up, so no restURL is needed.
        File build = widgetProject();

        int exitCode = new Cli().run(new String[] { "-f", build.getAbsolutePath(), "-DenforceVersionPrefix=rhlw" });

        assertThat(exitCode).isEqualTo(0);
        assertThat(readFile(build)).contains("value=\"1.0.0.rhlw-00000\"");
    }

    @Test
    void prefixIsIgnoredWhenVersionModificationIsFalse() throws IOException {
        File build = widgetProject();
        String before = readFile(build);
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-DversionModification=false");

        assertThat(exitCode).isEqualTo(0);
        assertThat(readFile(build)).isEqualTo(before);
        daServer.verify(0, postRequestedFor(urlEqualTo(LOOKUP)));
    }

    @Test
    void devMarkersAreStrippedBeforeThePrefix() throws IOException {
        // Without stripping first, "dev" would no longer be trailing once the prefix is appended, and would survive.
        File build = widgetProject("1.0-dev");
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-DversionSuffixStrip=dev");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("1.0.0.rhlw-00000"))));
        assertThat(readFile(build)).contains("value=\"1.0.0.rhlw-00000-n-00001\"").doesNotContain("dev");
    }

    @Test
    void snapshotLiteralIsPrefixedAndStillRewritten() throws IOException {
        File build = widgetProject("1.0-SNAPSHOT");
        daServer = daServer("[]");

        int exitCode = novelRun(build);

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[0].version", equalTo("1.0.0.rhlw-00000"))));
        assertThat(readFile(build)).contains("value=\"1.0.0.rhlw-00000-n-00001\"");
        assertThat(report()).contains("\"originalGAV\" : \"org.acme:widget:1.0-SNAPSHOT\"");
    }

    @Test
    void literalsSharingABaseAfterPrefixingArePublishedTogether() throws IOException {
        // widget declares 1.0 and gadget 1.0-SNAPSHOT: one publish group, from the highest DA build (gadget's).
        File build = widgetAndGadgetProject();
        daServer = daServer(
                "[{\"groupId\":\"org.acme\",\"artifactId\":\"gadget\",\"version\":\"1.0.0.rhlw-00000\","
                        + "\"latestVersion\":\"1.0.0.rhlw-00000-n-00002\"}]");

        int exitCode = novelRun(build);

        assertThat(exitCode).isEqualTo(0);
        assertThat(readFile(build)).contains("name=\"widget.version\" value=\"1.0.0.rhlw-00000-n-00003\"")
                .contains("name=\"gadget.version\" value=\"1.0.0.rhlw-00000-n-00003\"");
    }

    @Test
    void alignmentVersionIsPrefixedEvenWhenVersionOverrideIsSet() throws IOException {
        // alignment.version wins over versionOverride for the injected coordinate, so that coordinate is not an
        // override and gets the prefix; the declared widget takes the override and does not.
        File build = widgetProject();
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-Dalignment.version=2.6.0", "-DversionOverride=3.0");

        assertThat(exitCode).isEqualTo(0);
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[?(@.version == '2.6.0.rhlw-00000')]")));
        daServer.verify(
                postRequestedFor(urlEqualTo(LOOKUP))
                        .withRequestBody(matchingJsonPath("$.artifacts[?(@.version == '3.0')]")));
        assertThat(readFile(build)).contains("value=\"3.0.0.n-00001\"");
        assertThat(report()).contains("\"version\" : \"2.6.0.rhlw-00000-n-00001\"");
    }

    @Test
    void versionOverrideWithPrefixAloneIsNotPrefixed() throws IOException {
        File build = widgetProject();

        int exitCode = new Cli().run(
                new String[] {
                        "-f",
                        build.getAbsolutePath(),
                        "-DenforceVersionPrefix=rhlw",
                        "-DversionOverride=3.0" });

        assertThat(exitCode).isEqualTo(0);
        assertThat(readFile(build)).contains("value=\"3.0\"");
    }

    @Test
    void blankPrefixIsIgnoredAndDoesNotEnableVersioning() throws IOException {
        File build = widgetProject();
        String before = readFile(build);

        int exitCode = new Cli().run(new String[] { "-f", build.getAbsolutePath(), "-DenforceVersionPrefix=" });

        assertThat(exitCode).isEqualTo(0);
        assertThat(readFile(build)).isEqualTo(before);
    }

    @Test
    void nonNumericPaddingFailsBeforeAnyLookup() throws IOException {
        File build = widgetProject();
        String before = readFile(build);
        daServer = daServer("[]");

        int exitCode = novelRun(build, "-DversionIncrementalSuffixPadding=abc");

        assertThat(exitCode).isEqualTo(10);
        assertThat(readFile(build)).isEqualTo(before);
        daServer.verify(0, postRequestedFor(urlEqualTo(LOOKUP)));
    }

    // ---- helpers ----

    /** Runs the CLI with the parameters PNC passes for a persistent LIGHTWELL_NOVEL build, plus {@code extra}. */
    private int novelRun(File build, String... extra) {
        String[] base = {
                "-f",
                build.getAbsolutePath(),
                "-Dalignment.groupId=xalan",
                "-Dalignment.artifactId=xalan",
                "-DrestURL=" + daBaseUrl(),
                "-DrestMode=PERSISTENT_LIGHTWELL_NOVEL",
                "-DversionIncrementalSuffix=n",
                "-DversionIncrementalSuffixPadding=5",
                "-DenforceVersionPrefix=rhlw" };
        String[] args = new String[base.length + extra.length];
        System.arraycopy(base, 0, args, 0, base.length);
        System.arraycopy(extra, 0, args, base.length, extra.length);
        return new Cli().run(args);
    }

    /** A build that declares no coordinate (its only version property is not a usable version). */
    private File undeclaredProject() throws IOException {
        return write(
                projectDir.resolve("build.xml"),
                "<project name=\"Xalan\" default=\"all\">\n"
                        + "  <property name=\"version\" value=\"2_6_0\" />\n"
                        + "  <target name=\"all\" />\n"
                        + "</project>\n");
    }

    /** A project whose pom template declares {@code org.acme:widget}, versioned through a build property. */
    private File widgetProject() throws IOException {
        return widgetProject("1.0");
    }

    private File widgetProject(String version) throws IOException {
        pomTemplate("widget");
        return write(
                projectDir.resolve("build.xml"),
                "<project name=\"widget\" default=\"all\">\n"
                        + "  <property name=\"widget.version\" value=\"" + version + "\" />\n"
                        + "  <target name=\"all\" />\n"
                        + "</project>\n");
    }

    /** {@code org.acme:widget} at {@code 1.0} and {@code org.acme:gadget} at {@code 1.0-SNAPSHOT}. */
    private File widgetAndGadgetProject() throws IOException {
        pomTemplate("widget");
        pomTemplate("gadget");
        return write(
                projectDir.resolve("build.xml"),
                "<project name=\"widget\" default=\"all\">\n"
                        + "  <property name=\"widget.version\" value=\"1.0\" />\n"
                        + "  <property name=\"gadget.version\" value=\"1.0-SNAPSHOT\" />\n"
                        + "  <target name=\"all\" />\n"
                        + "</project>\n");
    }

    private void pomTemplate(String artifactId) throws IOException {
        Files.createDirectories(projectDir.resolve("src/maven"));
        write(
                projectDir.resolve("src/maven/" + artifactId + ".pom"),
                "<project>\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>org.acme</groupId>\n"
                        + "  <artifactId>" + artifactId + "</artifactId>\n"
                        + "  <version>${" + artifactId + ".version}</version>\n"
                        + "</project>\n");
    }

    private static File write(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
        return path.toFile();
    }

    private WireMockServer daServer(String body) {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        server.stubFor(
                post(urlEqualTo(LOOKUP)).willReturn(
                        aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body)));
        return server;
    }

    private String daBaseUrl() {
        return "http://localhost:" + daServer.port();
    }

    private String report() throws IOException {
        return readFile(projectDir.resolve("alignmentReport.json").toFile());
    }

    private static String readFile(File file) throws IOException {
        return Files.readString(file.toPath());
    }
}
