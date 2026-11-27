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
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.jboss.pnc.antmanipulator.cli.Cli;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;

/**
 * The divergent-candidates scenarios of issue #67, run end to end against the Jackson 1.9.11 fixture. Every
 * artifact's {@code @VERSION@} reconciles to {@code {1.9.11, 1.9.11-SNAPSHOT}}, so the DA answers decide whether
 * those two candidates can diverge. Each scenario checks the lookups DA was asked, and the build file and report
 * that were written.
 */
class JacksonDivergentCandidatesIT {

    private static final String FIXTURE = "jackson-1-1.9.11";
    private static final String GROUP_ID = "org.codehaus.jackson";
    private static final String[] ARTIFACT_IDS = {
            "jackson-core-asl",
            "jackson-core-lgpl",
            "jackson-jaxrs",
            "jackson-mapper-asl",
            "jackson-mapper-lgpl",
            "jackson-mrbean",
            "jackson-smile",
            "jackson-xc" };

    @TempDir
    Path projectDir;

    private File buildFile;
    private WireMockServer daServer;

    @BeforeEach
    void copyFixture() throws IOException, URISyntaxException {
        FixtureCopier.copyResourceDir(FIXTURE, projectDir);
        buildFile = projectDir.resolve("build.xml").toFile();
    }

    @AfterEach
    void stopDaServer() {
        if (daServer != null) {
            daServer.stop();
        }
    }

    /**
     * Scenario A: DA has no build for any coordinate. PME parity: DA is asked about {@code 1.9.11} only, never the
     * {@code -SNAPSHOT} variant, and every artifact becomes a first build.
     */
    @Test
    void daIsNeverAskedAboutTheSnapshotVariant() throws IOException {
        daServer = startDa(Map.of());

        assertThat(run()).isEqualTo(0);

        daServer.verify(lookupWithVersion("1.9.11"));
        daServer.verify(0, lookupWithVersion("1.9.11-SNAPSHOT"));
        assertThat(readFile(buildFile)).contains("value=\"1.9.11.redhat-00001\"");
    }

    /**
     * Scenario B: DA knows only the release variant. Before #67 the {@code -SNAPSHOT} variant was asked about raw and
     * came back as a first build, so the two variants diverged and the report was dropped. Both must now publish as
     * {@code 00003}.
     */
    @Test
    void releaseVariantOnlyInDaStillSynchronisesBothVariants() throws IOException {
        daServer = startDa(Map.of("org.codehaus.jackson:jackson-core-asl:1.9.11", "1.9.11.redhat-00002"));

        assertThat(run()).isEqualTo(0);

        assertThat(readFile(buildFile)).contains("value=\"1.9.11.redhat-00003\"");
        assertThat(readFile(projectDir.resolve("alignmentReport.json").toFile()))
                .contains("\"version\" : \"1.9.11.redhat-00003\"");
    }

    /**
     * Scenario D: different GAs have different latest builds. PME's reactor sync gives every GA of the base the highest
     * build + 1, so the single build-file literal is {@code 00008}, not an arbitrary first-wins value.
     */
    @Test
    void differentLatestPerArtifactUsesTheHighest() throws IOException {
        daServer = startDa(
                Map.of(
                        "org.codehaus.jackson:jackson-core-asl:1.9.11",
                        "1.9.11.redhat-00002",
                        "org.codehaus.jackson:jackson-mapper-asl:1.9.11",
                        "1.9.11.redhat-00007"));

        assertThat(run()).isEqualTo(0);

        assertThat(readFile(buildFile)).contains("value=\"1.9.11.redhat-00008\"");
        assertThat(readFile(projectDir.resolve("alignmentReport.json").toFile()))
                .contains("\"version\" : \"1.9.11.redhat-00008\"");
    }

    private int run() {
        return new Cli().run(
                new String[] {
                        "-f",
                        buildFile.getAbsolutePath(),
                        "-DrestURL=" + daBaseUrl(),
                        "-DversionIncrementalSuffix=redhat" });
    }

    /**
     * A DA stub. {@code latestByCoordinate} maps {@code groupId:artifactId:version} to DA's {@code latestVersion};
     * any lookup not listed gets no build (an empty response), so DA reports it as never built.
     */
    private WireMockServer startDa(Map<String, String> latestByCoordinate) {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        server.stubFor(
                post(urlEqualTo("/lookup/maven/latest"))
                        .willReturn(
                                aResponse().withStatus(200)
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(batchResponse(latestByCoordinate))));
        return server;
    }

    /**
     * One DA response for the whole batch: an entry per fixture artifact, carrying its {@code latestVersion} from
     * {@code latestByCoordinate} (keyed {@code groupId:artifactId:version}) when mapped, and no entry otherwise.
     */
    private static String batchResponse(Map<String, String> latestByCoordinate) {
        StringBuilder body = new StringBuilder("[");
        for (String artifactId : ARTIFACT_IDS) {
            String key = GROUP_ID + ":" + artifactId + ":1.9.11";
            if (!latestByCoordinate.containsKey(key)) {
                continue;
            }
            if (body.length() > 1) {
                body.append(',');
            }
            body.append("{\"groupId\":\"")
                    .append(GROUP_ID)
                    .append("\",\"artifactId\":\"")
                    .append(artifactId)
                    .append("\",\"version\":\"1.9.11\",\"latestVersion\":\"")
                    .append(latestByCoordinate.get(key))
                    .append("\"}");
        }
        return body.append(']').toString();
    }

    private static RequestPatternBuilder lookupWithVersion(String version) {
        return postRequestedFor(urlEqualTo("/lookup/maven/latest"))
                .withRequestBody(matchingJsonPath("$.artifacts[*].version", equalTo(version)));
    }

    private String daBaseUrl() {
        return "http://localhost:" + daServer.port();
    }

    private static String readFile(File file) throws IOException {
        return Files.readString(file.toPath());
    }
}
