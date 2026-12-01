package org.jboss.pnc.antmanipulator.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jboss.pnc.antmanipulator.gav.GavCorrelator;
import org.jboss.pnc.antmanipulator.gav.ResolvedGav;
import org.jboss.pnc.antmanipulator.gav.ResolvedGav.Confidence;
import org.jboss.pnc.antmanipulator.gav.ResolvedGav.SourceKind;
import org.jboss.pnc.antmanipulator.gav.VersionReconciler;
import org.jboss.pnc.mavenmanipulator.common.json.GAV;
import org.jboss.pnc.mavenmanipulator.common.json.PME;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link PmeAlignmentReport}: verifies it produces PME's own {@link PME} JSON shape (a diff
 * of groupId:artifactId:version changes), not a rediscovery of every candidate.
 */
class PmeAlignmentReportTest {

    @TempDir
    File tempDir;

    private final GavCorrelator correlator = new GavCorrelator();

    private VersionReconciler reconciler() {
        File buildFile = new File(tempDir, "build.xml");
        return VersionReconciler.forTree(tempDir, buildFile);
    }

    @Test
    void reportsOnlyRealignedArtifacts() {
        File buildFile = new File(tempDir, "build.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH),
                        new ResolvedGav(
                                "org.acme",
                                "gadget",
                                "2.0",
                                null,
                                "detail",
                                SourceKind.IVY,
                                Confidence.HIGH)));

        Map<String, String> versionRewrites = new LinkedHashMap<>();
        versionRewrites.put("1.0", "1.0.redhat-00001");
        // gadget's 2.0 is intentionally absent from versionRewrites: it was not realigned.

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), versionRewrites);

        assertThat(report.getModules()).hasSize(1);
        assertThat(report.getModules().get(0).getGav().getOriginalGAV()).isEqualTo("org.acme:widget:1.0");
        assertThat(report.getModules().get(0).getGav().getGroupId()).isEqualTo("org.acme");
        assertThat(report.getModules().get(0).getGav().getArtifactId()).isEqualTo("widget");
        assertThat(report.getModules().get(0).getGav().getVersion()).isEqualTo("1.0.redhat-00001");
    }

    @Test
    void executionRootPrefersArtifactDeclaredInRootBuildFile() {
        File buildFile = new File(tempDir, "build.xml");
        File otherFile = new File(tempDir, "ivy.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "gadget",
                                "2.0",
                                otherFile,
                                "detail",
                                SourceKind.IVY,
                                Confidence.HIGH),
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        Map<String, String> versionRewrites = new LinkedHashMap<>();
        versionRewrites.put("1.0", "1.0.redhat-00001");
        versionRewrites.put("2.0", "2.0.redhat-00001");

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), versionRewrites);

        assertThat(report.getModules()).hasSize(2);
        assertThat(report.getGav().getArtifactId()).isEqualTo("widget");
        assertThat(report.getGav().getOriginalGAV()).isEqualTo("org.acme:widget:1.0");
        assertThat(report.getGav().getVersion()).isEqualTo("1.0.redhat-00001");
    }

    @Test
    void executionRootPrefersSiblingInRootDirectoryOverSubdirectoryArtifact() {
        File buildFile = new File(tempDir, "build.xml");
        File rootProjectXml = new File(tempDir, "project.xml");
        File subDir = new File(tempDir, "sub");
        File subBuild = new File(subDir, "build.xml");

        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "a-child",
                                "1.0",
                                subBuild,
                                "detail",
                                SourceKind.MAVEN1_POM,
                                Confidence.HIGH),
                        new ResolvedGav(
                                "org.acme",
                                "z-root",
                                "2.0",
                                rootProjectXml,
                                "detail",
                                SourceKind.MAVEN1_POM,
                                Confidence.HIGH)));

        Map<String, String> versionRewrites = new LinkedHashMap<>();
        versionRewrites.put("1.0", "1.0.redhat-00001");
        versionRewrites.put("2.0", "2.0.redhat-00001");

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), versionRewrites);

        assertThat(report.getModules()).hasSize(2);
        assertThat(report.getGav().getArtifactId()).isEqualTo("z-root");
        assertThat(report.getGav().getOriginalGAV()).isEqualTo("org.acme:z-root:2.0");
        assertThat(report.getGav().getVersion()).isEqualTo("2.0.redhat-00001");
    }

    @Test
    void buildUnchangedPrefersSiblingInRootDirectoryOverSubdirectoryArtifact() {
        File buildFile = new File(tempDir, "build.xml");
        File rootProjectXml = new File(tempDir, "project.xml");
        File subDir = new File(tempDir, "sub");
        File subBuild = new File(subDir, "build.xml");

        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "a-child",
                                "1.0",
                                subBuild,
                                "detail",
                                SourceKind.MAVEN1_POM,
                                Confidence.HIGH),
                        new ResolvedGav(
                                "org.acme",
                                "z-root",
                                "2.0",
                                rootProjectXml,
                                "detail",
                                SourceKind.MAVEN1_POM,
                                Confidence.HIGH)));

        PME report = PmeAlignmentReport.buildUnchanged(buildFile, correlated, reconciler());

        assertThat(report.getGav().getArtifactId()).isEqualTo("z-root");
        assertThat(report.getGav().getOriginalGAV()).isEqualTo("org.acme:z-root:2.0");
        assertThat(report.getGav().getVersion()).isEqualTo("2.0");
    }

    @Test
    void emptyWhenNothingRealigned() {
        File buildFile = new File(tempDir, "build.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), Map.of());

        assertThat(report.getModules()).isEmpty();
        assertThat(report.getGav().getGroupId()).isNull();
    }

    @Test
    void fillsUnchangedModulesWhenForced() {
        File buildFile = new File(tempDir, "build.xml");
        File otherFile = new File(tempDir, "ivy.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                Arrays.asList(
                        new ResolvedGav(
                                "org.acme",
                                "gadget",
                                "2.0",
                                otherFile,
                                "detail",
                                SourceKind.IVY,
                                Confidence.HIGH),
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        // Nothing realigned (empty rewrites), but reportJsonUnchanged -> includeUnchanged == true.
        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), Collections.emptyMap(), true);

        assertThat(report.getModules()).hasSize(2);
        assertThat(report.getModules())
                .allSatisfy(
                        m -> assertThat(m.getGav().getVersion())
                                .isEqualTo(
                                        m.getGav()
                                                .getOriginalGAV()
                                                .substring(m.getGav().getOriginalGAV().lastIndexOf(':') + 1)));
        assertThat(report.getModules())
                .extracting(m -> m.getGav().getOriginalGAV())
                .containsExactlyInAnyOrder("org.acme:gadget:2.0", "org.acme:widget:1.0");

        // executionRoot still prefers the artifact declared in the root build file.
        assertThat(report.getGav().getArtifactId()).isEqualTo("widget");
        assertThat(report.getGav().getOriginalGAV()).isEqualTo("org.acme:widget:1.0");
        assertThat(report.getGav().getVersion()).isEqualTo("1.0");
    }

    @Test
    void skipsDivergentCandidatesEvenWhenForced() throws Exception {
        // A single @VERSION@ filter token defined with two different values, so the artifact's tokenised
        // primary version reconciles ambiguously to {1.0, 1.0-SNAPSHOT}.
        File buildFile = new File(tempDir, "build.xml");
        Files.writeString(
                buildFile.toPath(),
                "<project name=\"x\">\n"
                        + "  <filter token=\"VERSION\" value=\"1.0\"/>\n"
                        + "  <filter token=\"VERSION\" value=\"1.0-SNAPSHOT\"/>\n"
                        + "</project>\n");

        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "@VERSION@",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        // DA realigns the two candidates to *different* new versions: there's no single before-value to
        // report, so the artifact must be skipped entirely — even under includeUnchanged == true.
        Map<String, String> versionRewrites = new LinkedHashMap<>();
        versionRewrites.put("1.0", "1.0.redhat-00006");
        versionRewrites.put("1.0-SNAPSHOT", "1.0-SNAPSHOT.redhat-00004");

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), versionRewrites, true);

        assertThat(report.getModules()).isEmpty();
        assertThat(report.getGav().getGroupId()).isNull();
    }

    @Test
    void skipsPartiallyRewrittenCandidates() throws Exception {
        // @VERSION@ reconciles ambiguously to {1.0, 1.0-SNAPSHOT}, but the rewrite map only covers one of them.
        // Reporting it would pair an un-rewritten "original" with the other candidate's new version, so the
        // artifact must be skipped — for either subset, with or without includeUnchanged.
        File buildFile = new File(tempDir, "build.xml");
        Files.writeString(
                buildFile.toPath(),
                "<project name=\"x\">\n"
                        + "  <filter token=\"VERSION\" value=\"1.0\"/>\n"
                        + "  <filter token=\"VERSION\" value=\"1.0-SNAPSHOT\"/>\n"
                        + "</project>\n");

        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "@VERSION@",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        for (boolean includeUnchanged : new boolean[] { false, true }) {
            PME snapshotOnly = PmeAlignmentReport.build(
                    buildFile,
                    correlated,
                    reconciler(),
                    Map.of("1.0-SNAPSHOT", "1.0-SNAPSHOT.redhat-4"),
                    includeUnchanged);
            assertThat(snapshotOnly.getModules()).isEmpty();
            assertThat(snapshotOnly.getGav().getGroupId()).isNull();

            PME releaseOnly = PmeAlignmentReport.build(
                    buildFile,
                    correlated,
                    reconciler(),
                    Map.of("1.0", "1.0.redhat-4"),
                    includeUnchanged);
            assertThat(releaseOnly.getModules()).isEmpty();
            assertThat(releaseOnly.getGav().getGroupId()).isNull();
        }
    }

    @Test
    void reportsCandidatesRewrittenToTheSameVersion() throws Exception {
        // Counterpart of skipsPartiallyRewrittenCandidates: when every candidate has the same rewrite the artifact
        // is reported once, with the release-preferring original version.
        File buildFile = new File(tempDir, "build.xml");
        Files.writeString(
                buildFile.toPath(),
                "<project name=\"x\">\n"
                        + "  <filter token=\"VERSION\" value=\"1.0\"/>\n"
                        + "  <filter token=\"VERSION\" value=\"1.0-SNAPSHOT\"/>\n"
                        + "</project>\n");

        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "@VERSION@",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        PME report = PmeAlignmentReport.build(
                buildFile,
                correlated,
                reconciler(),
                Map.of("1.0", "1.0.redhat-00001", "1.0-SNAPSHOT", "1.0.redhat-00001"),
                false);

        assertThat(report.getModules()).hasSize(1);
        assertThat(report.getModules().get(0).getGav().getOriginalGAV()).isEqualTo("org.acme:widget:1.0");
        assertThat(report.getModules().get(0).getGav().getVersion()).isEqualTo("1.0.redhat-00001");
    }

    @Test
    void buildUnchangedReportsExecutionRootAtDeclaredVersion() {
        File buildFile = new File(tempDir, "build.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));

        PME report = PmeAlignmentReport.buildUnchanged(buildFile, correlated, reconciler());

        // Nothing is realigned, so there are no module entries...
        assertThat(report.getModules()).isEmpty();
        // ...but the execution root still carries the project's *unchanged* coordinate, so PNC/Repour can
        // record and tag the build under its declared version (original == new, no suffix).
        assertThat(report.getGav().getArtifactId()).isEqualTo("widget");
        assertThat(report.getGav().getOriginalGAV()).isEqualTo("org.acme:widget:1.0");
        assertThat(report.getGav().getVersion()).isEqualTo("1.0");
    }

    @Test
    void writeToProducesPmeShapedJson() throws Exception {
        File buildFile = new File(tempDir, "build.xml");
        GavCorrelator.Result correlated = correlator.correlate(
                List.of(
                        new ResolvedGav(
                                "org.acme",
                                "widget",
                                "1.0",
                                buildFile,
                                "detail",
                                SourceKind.POM_TEMPLATE,
                                Confidence.HIGH)));
        Map<String, String> versionRewrites = Map.of("1.0", "1.0.redhat-00001");

        PME report = PmeAlignmentReport.build(buildFile, correlated, reconciler(), versionRewrites);
        File out = new File(tempDir, "alignmentReport.json");
        PmeAlignmentReport.writeTo(report, out);

        String json = Files.readString(out.toPath());
        assertThat(json).contains("\"executionRoot\"").contains("\"modules\"").contains("org.acme");
    }

    @Test
    void readVersionsListsExecutionRootAndModules() throws Exception {
        File file = writeReport(
                "{ \"executionRoot\" : { \"groupId\" : \"xalan\", \"artifactId\" : \"xalan\","
                        + " \"version\" : \"2.6.0.rhlw-00001\", \"originalGAV\" : \"xalan:xalan:2.6.0\" },"
                        + " \"modules\" : [ { \"gav\" : { \"groupId\" : \"xalan\", \"artifactId\" : \"xalan\","
                        + " \"version\" : \"2.6.0.rhlw-00001\" } },"
                        + " { \"gav\" : { \"groupId\" : \"xalan\", \"artifactId\" : \"serializer\","
                        + " \"version\" : \"2.6.0.rhlw-00002\" } } ] }");

        assertThat(PmeAlignmentReport.readVersions(file)).containsExactly(
                Map.entry("xalan:xalan", "2.6.0.rhlw-00001"),
                Map.entry("xalan:serializer", "2.6.0.rhlw-00002"));
    }

    @Test
    void readVersionsOfMissingFileIsEmpty() throws Exception {
        assertThat(PmeAlignmentReport.readVersions(new File(tempDir, "alignmentReport.json"))).isEmpty();
    }

    @Test
    void readVersionsRoundTripsAWrittenReport() throws Exception {
        PME report = new PME();
        GAV gav = new GAV();
        gav.setGroupId("org.acme");
        gav.setArtifactId("widget");
        gav.setVersion("1.0.rhlw-00003");
        report.setGav(gav);
        File file = PmeAlignmentReport.writeTo(report, new File(tempDir, "alignmentReport.json"));

        assertThat(PmeAlignmentReport.readVersions(file))
                .containsExactly(Map.entry("org.acme:widget", "1.0.rhlw-00003"));
    }

    @Test
    void readVersionsMapsABlankVersionToEmpty() throws Exception {
        File file = writeReport(
                "{ \"executionRoot\" : { \"groupId\" : \"xalan\", \"artifactId\" : \"xalan\", \"version\" : \"\" } }");

        assertThat(PmeAlignmentReport.readVersions(file)).containsExactly(Map.entry("xalan:xalan", ""));
    }

    @Test
    void readVersionsSkipsAModuleWithoutGav() throws Exception {
        File file = writeReport(
                "{ \"modules\" : [ { \"properties\" : { } },"
                        + " { \"gav\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\", \"version\" : \"1.0\" } } ] }");

        assertThat(PmeAlignmentReport.readVersions(file)).containsExactly(Map.entry("org.acme:widget", "1.0"));
    }

    @Test
    void readVersionsKeepsTheExecutionRootWhenAModuleRepeatsIt() throws Exception {
        File file = writeReport(
                "{ \"executionRoot\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\", \"version\" : \"1.0.rhlw-00002\" },"
                        + " \"modules\" : [ { \"gav\" : { \"groupId\" : \"org.acme\", \"artifactId\" : \"widget\","
                        + " \"version\" : \"1.0.rhlw-00001\" } } ] }");

        assertThat(PmeAlignmentReport.readVersions(file))
                .containsExactly(Map.entry("org.acme:widget", "1.0.rhlw-00002"));
    }

    @Test
    void readVersionsTrimsCoordinatesAndVersions() throws Exception {
        File file = writeReport(
                "{ \"executionRoot\" : { \"groupId\" : \" org.acme \", \"artifactId\" : \" widget \","
                        + " \"version\" : \" 1.0.rhlw-00001 \" } }");

        assertThat(PmeAlignmentReport.readVersions(file))
                .containsExactly(Map.entry("org.acme:widget", "1.0.rhlw-00001"));
    }

    private File writeReport(String json) throws Exception {
        File file = new File(tempDir, "alignmentReport.json");
        Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}
