package org.jboss.pnc.antmanipulator.report;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import org.commonjava.atlas.maven.ident.ref.SimpleProjectVersionRef;
import org.jboss.pnc.antmanipulator.gav.CorrelatedGav;
import org.jboss.pnc.antmanipulator.gav.GavCorrelator;
import org.jboss.pnc.antmanipulator.gav.ResolvedGav;
import org.jboss.pnc.antmanipulator.gav.VersionReconciler;
import org.jboss.pnc.mavenmanipulator.common.json.GAV;
import org.jboss.pnc.mavenmanipulator.common.json.ModulesItem;
import org.jboss.pnc.mavenmanipulator.common.json.PME;
import org.jboss.pnc.mavenmanipulator.common.util.JSONUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds {@code alignmentReport.json} in PME's own JSON shape — the {@code org.jboss.pnc.mavenmanipulator.common.json}
 * POJOs, reused verbatim from {@code pom-manipulation-common-lite} — so PNC/Repour can consume Ant Manipulator's
 * output exactly like PME's and GME's: a diff of the groupId:artifactId:version changes actually computed, not
 * our own richer pre-alignment discovery report (see {@link AlignmentReport} for that).
 *
 * <p>
 * Unlike a Maven reactor, an Ant build has no single canonical root GAV. {@code executionRoot} — which PME/Repour
 * use to compute "the project's" GAV change — is taken from whichever changed artifact has a finding sourced
 * directly from the root build file, falling back to the first changed artifact (by groupId:artifactId order) if
 * none is declared there.
 */
public final class PmeAlignmentReport {

    private enum DeclarationScope {
        ROOT_FILE,
        ROOT_DIR,
        OTHER
    }

    private static final Logger logger = LoggerFactory.getLogger(PmeAlignmentReport.class);

    private PmeAlignmentReport() {
    }

    /**
     * @param rootBuildFile the build file passed to {@code -f}, used to pick the {@code executionRoot} artifact
     * @param correlated every artifact this run discovered, correlated by groupId:artifactId
     * @param reconciler resolves a tokenised version to its concrete value(s)
     * @param versionRewrites base version literal -&gt; computed publish version, as applied by the rewrite step
     * @return the populated report; {@code getModules()} is empty when nothing was realigned
     */
    public static PME build(
            File rootBuildFile,
            GavCorrelator.Result correlated,
            VersionReconciler reconciler,
            Map<String, String> versionRewrites) {
        return build(rootBuildFile, correlated, reconciler, versionRewrites, false);
    }

    /**
     * @param rootBuildFile the build file passed to {@code -f}, used to pick the {@code executionRoot} artifact
     * @param correlated every artifact this run discovered, correlated by groupId:artifactId
     * @param reconciler resolves a tokenised version to its concrete value(s)
     * @param versionRewrites base version literal -&gt; computed publish version, as applied by the rewrite step
     * @param includeUnchanged when {@code true}, also list artifacts whose version did not change — each as a
     *        module whose {@code originalGAV} equals its new GAV — so {@code reportJsonUnchanged=true} produces a
     *        useful report (executionRoot + every resolvable artifact) rather than an effectively empty one.
     *        Artifacts with no resolvable concrete version, with divergently-realigned candidates, or with a
     *        blank groupId/artifactId are still excluded.
     * @return the populated report; {@code getModules()} is empty when nothing was realigned and either
     *         {@code includeUnchanged} is {@code false} or no artifact qualified as an unchanged module
     */
    public static PME build(
            File rootBuildFile,
            GavCorrelator.Result correlated,
            VersionReconciler reconciler,
            Map<String, String> versionRewrites,
            boolean includeUnchanged) {

        PME report = new PME();
        ModulesItem rootFileModule = null;
        ModulesItem rootDirModule = null;

        for (CorrelatedGav artifact : correlated.getArtifacts()) {
            // A blank-but-non-null groupId/artifactId would serialise to a malformed GAV (e.g. a leading
            // colon, ":widget:1.0") that PNC/Repour may fail to parse. The DA-alignment path guards this
            // too (see Cli#isBlank); skip such artifacts here on every path, changed or unchanged.
            if (isBlank(artifact.getGroupId()) || isBlank(artifact.getArtifactId())) {
                logger.debug(
                        "Skipping artifact with blank groupId/artifactId from report: {}:{}",
                        artifact.getGroupId(),
                        artifact.getArtifactId());
                continue;
            }

            Realignment realignment = realignmentOf(artifact, reconciler, versionRewrites);
            if (realignment == null) {
                continue; // no resolvable concrete version, or candidates diverge on the realigned value
            }
            if (!realignment.realigned && !includeUnchanged) {
                continue; // version unchanged and we were not asked to list unchanged artifacts
            }
            String originalVersion = realignment.originalVersion;
            String newVersion = realignment.newVersion;

            ModulesItem module = new ModulesItem();
            module.getGav()
                    .setOriginalGAV(artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + originalVersion);
            module.getGav()
                    .setPVR(new SimpleProjectVersionRef(artifact.getGroupId(), artifact.getArtifactId(), newVersion));
            report.getModules().add(module);

            DeclarationScope scope = declarationScope(artifact, rootBuildFile);
            if (scope == DeclarationScope.ROOT_FILE && rootFileModule == null) {
                rootFileModule = module;
            } else if (scope == DeclarationScope.ROOT_DIR && rootDirModule == null) {
                rootDirModule = module;
            }
        }

        ModulesItem executionRootModule = rootFileModule != null
                ? rootFileModule
                : (rootDirModule != null
                        ? rootDirModule
                        : (report.getModules().isEmpty() ? null : report.getModules().get(0)));
        if (executionRootModule != null) {
            report.getGav().setOriginalGAV(executionRootModule.getGav().getOriginalGAV());
            report.getGav().setPVR(executionRootModule.getGav().getPVR());
        }

        return report;
    }

    /**
     * Builds a report for a run with version modification disabled ({@code -DversionModification=false}): nothing
     * was realigned, so there are no module entries, but PNC/Repour still needs the execution root's coordinate
     * to record and tag the build — under its <em>declared</em> (unchanged) version. The execution root is chosen
     * exactly as {@link #build} does (an artifact declared in the root build file or root directory, else the first
     * concrete one by groupId:artifactId order) and reported with its original version as both the before and after
     * value.
     *
     * @param rootBuildFile the build file passed to {@code -f}, used to pick the {@code executionRoot} artifact
     * @param correlated every artifact this run discovered, correlated by groupId:artifactId
     * @param reconciler resolves a tokenised version to its concrete value(s)
     * @return a report whose {@code executionRoot} is the unchanged project coordinate; empty if none is concrete
     */
    public static PME buildUnchanged(
            File rootBuildFile,
            GavCorrelator.Result correlated,
            VersionReconciler reconciler) {
        return buildUnchanged(rootBuildFile, correlated, reconciler, false);
    }

    /**
     * As {@link #buildUnchanged(File, GavCorrelator.Result, VersionReconciler)}, but when {@code includeUnchanged}
     * is {@code true} ({@code reportJsonUnchanged=true}) also lists every discovered artifact as an unchanged
     * module (its {@code originalGAV} equal to its new GAV), not just the execution root — so the flag is honoured
     * even with version modification disabled. Since nothing was realigned, that is exactly {@link #build} with no
     * version rewrites, which already picks the execution root and lists each resolvable artifact unchanged.
     *
     * @param includeUnchanged when {@code true}, list every artifact with a resolvable concrete version as an
     *        unchanged module; when {@code false}, report only the execution root's unchanged coordinate
     * @return a report whose {@code executionRoot} is the unchanged project coordinate (plus, when
     *         {@code includeUnchanged}, an unchanged module per resolvable artifact); empty if none is concrete
     */
    public static PME buildUnchanged(
            File rootBuildFile,
            GavCorrelator.Result correlated,
            VersionReconciler reconciler,
            boolean includeUnchanged) {

        if (includeUnchanged) {
            return build(rootBuildFile, correlated, reconciler, Collections.emptyMap(), true);
        }

        PME report = new PME();
        CorrelatedGav rootFileArtifact = null;
        String rootFileVersion = null;
        CorrelatedGav rootDirArtifact = null;
        String rootDirVersion = null;
        CorrelatedGav fallbackRoot = null;
        String fallbackRootVersion = null;

        for (CorrelatedGav artifact : correlated.getArtifacts()) {
            String version = concreteVersionOf(artifact, reconciler);
            if (version == null) {
                continue;
            }
            if (fallbackRoot == null) {
                fallbackRoot = artifact; // fallback: first concrete artifact, in groupId:artifactId order
                fallbackRootVersion = version;
            }
            DeclarationScope scope = declarationScope(artifact, rootBuildFile);
            if (scope == DeclarationScope.ROOT_FILE && rootFileArtifact == null) {
                rootFileArtifact = artifact;
                rootFileVersion = version;
            } else if (scope == DeclarationScope.ROOT_DIR && rootDirArtifact == null) {
                rootDirArtifact = artifact;
                rootDirVersion = version;
            }
        }

        CorrelatedGav executionRoot = rootFileArtifact != null
                ? rootFileArtifact
                : (rootDirArtifact != null ? rootDirArtifact : fallbackRoot);
        String executionRootVersion = rootFileArtifact != null
                ? rootFileVersion
                : (rootDirArtifact != null ? rootDirVersion : fallbackRootVersion);

        if (executionRoot != null) {
            report.getGav()
                    .setOriginalGAV(
                            executionRoot.getGroupId() + ":" + executionRoot.getArtifactId() + ":"
                                    + executionRootVersion);
            report.getGav()
                    .setPVR(
                            new SimpleProjectVersionRef(
                                    executionRoot.getGroupId(),
                                    executionRoot.getArtifactId(),
                                    executionRootVersion));
        }

        return report;
    }

    /**
     * The artifact's concrete version: its primary version if already concrete, else the (deterministically
     * chosen, release-preferring) first value a tokenised primary reconciles to, or {@code null} if it has no
     * usable groupId/artifactId or its version does not resolve.
     */
    private static String concreteVersionOf(CorrelatedGav artifact, VersionReconciler reconciler) {
        if (isBlank(artifact.getGroupId()) || isBlank(artifact.getArtifactId())) {
            return null;
        }
        return originalVersionOf(concreteCandidates(artifact, reconciler));
    }

    /**
     * The primary version's concrete candidates: every value a tokenised primary reconciles to, or the primary
     * itself (as a singleton) when it's already concrete. Empty when the artifact has no usable primary version,
     * or when a tokenised primary does not resolve. Shared by {@link #build} and {@link #buildUnchanged} so the
     * tokenised-candidate resolution lives in one place.
     */
    private static Set<String> concreteCandidates(CorrelatedGav artifact, VersionReconciler reconciler) {
        String primary = artifact.primaryVersion();
        if (primary == null) {
            return Collections.emptySet();
        }
        return artifact.tokenizedVersions().contains(primary)
                ? reconciler.reconcile(primary).getResolved()
                : Collections.singleton(primary);
    }

    /**
     * The deterministic, release-preferring "original version" for a set of concrete {@code candidates}: their
     * lexicographic minimum, or {@code null} when there are none. This prefers a release-looking candidate over
     * e.g. its {@code -SNAPSHOT} sibling, since a release version string is always a lexicographic prefix (and so
     * the minimum) of that sibling. Shared by {@link #build} and {@link #buildUnchanged} so the tie-break can't
     * silently diverge between the "changed" and "unchanged" report paths.
     */
    private static String originalVersionOf(Set<String> candidates) {
        return candidates.isEmpty() ? null : new TreeSet<>(candidates).first();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** Write {@code report} to {@code file} using PME's own serialisation (pretty-printed, nulls/empties omitted). */
    public static File writeTo(PME report, File file) throws IOException {
        // UTF-8 explicitly (not JVM default charset) so non-ASCII coordinates serialise to the same bytes on
        // every platform, matching the discovery report and keeping the output parseable by PNC/Repour.
        Files.write(file.toPath(), JSONUtils.jsonToString(report).getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /**
     * The version of every coordinate in an existing report (execution root, then modules), keyed by
     * {@code groupId:artifactId}. A blank version maps to {@code ""} so the caller can tell it from a missing entry.
     *
     * @return an empty map when {@code file} does not exist
     * @throws IOException if the file exists but cannot be parsed
     */
    public static Map<String, String> readVersions(File file) throws IOException {
        Map<String, String> versions = new LinkedHashMap<>();
        if (!file.isFile()) {
            return versions;
        }
        PME report = JSONUtils.fileToJSON(file);
        List<GAV> gavs = new ArrayList<>();
        if (report.getGav() != null) {
            gavs.add(report.getGav());
        }
        if (report.getModules() != null) {
            for (ModulesItem module : report.getModules()) {
                if (module != null && module.getGav() != null) {
                    gavs.add(module.getGav());
                }
            }
        }
        for (GAV gav : gavs) {
            if (isBlank(gav.getGroupId()) || isBlank(gav.getArtifactId())) {
                continue;
            }
            String version = gav.getVersion() == null ? "" : gav.getVersion().trim();
            versions.putIfAbsent(gav.getGroupId().trim() + ":" + gav.getArtifactId().trim(), version);
        }
        return versions;
    }

    private static final class Realignment {
        private final String originalVersion;
        private final String newVersion; // equals originalVersion when the version is unchanged
        private final boolean realigned;

        private Realignment(String originalVersion, String newVersion, boolean realigned) {
            this.originalVersion = originalVersion;
            this.newVersion = newVersion;
            this.realigned = realigned;
        }
    }

    /**
     * The distinct new versions the given {@code candidates} were realigned to. Shared by {@link #realignmentOf} and
     * {@link #divergentArtifacts} so the two cannot disagree about what counts as divergent.
     */
    private static Set<String> distinctNewVersions(Set<String> candidates, Map<String, String> versionRewrites) {
        Set<String> newVersions = new LinkedHashSet<>();
        for (String candidate : candidates) {
            String newVersion = versionRewrites.get(candidate);
            if (newVersion != null) {
                newVersions.add(newVersion);
            }
        }
        return newVersions;
    }

    /**
     * The artifacts whose concrete candidates would be realigned to more than one new version, keyed by
     * {@code groupId:artifactId} with the distinct new versions. Such an artifact cannot be reported (see
     * {@link #realignmentOf}), so the caller uses this to refuse the run before any file is modified rather than
     * silently dropping it from the report.
     *
     * @param correlated every artifact this run discovered
     * @param reconciler resolves a tokenised version to its concrete value(s)
     * @param versionRewrites base version literal -&gt; computed publish version
     * @return divergent artifacts in discovery order; empty when none diverge
     */
    public static Map<String, Set<String>> divergentArtifacts(
            GavCorrelator.Result correlated,
            VersionReconciler reconciler,
            Map<String, String> versionRewrites) {
        Map<String, Set<String>> divergent = new LinkedHashMap<>();
        for (CorrelatedGav artifact : correlated.getArtifacts()) {
            if (isBlank(artifact.getGroupId()) || isBlank(artifact.getArtifactId())) {
                continue;
            }
            Set<String> newVersions = distinctNewVersions(concreteCandidates(artifact, reconciler), versionRewrites);
            if (newVersions.size() > 1) {
                divergent.put(artifact.getGroupId() + ":" + artifact.getArtifactId(), newVersions);
            }
        }
        return divergent;
    }

    /**
     * Classify how this artifact should appear in the report, resolving its concrete candidates exactly once
     * (so the caller never reconciles the same tokenised version twice):
     *
     * <ul>
     * <li>{@code null} — <b>skip</b>: the artifact has no resolvable concrete version, or its candidates were
     * realigned to <em>different</em> new versions, or only <em>some</em> of them were realigned, so we can't
     * confidently report a single before-value and must not list it at all (mirroring PME's refusal to
     * guess).</li>
     * <li>{@link Realignment#realigned} {@code == false} — <b>unchanged</b>: no candidate was realigned, or the
     * single new version equals the original; {@code originalVersion == newVersion}.</li>
     * <li>{@link Realignment#realigned} {@code == true} — <b>realigned</b>: exactly one new version, differing
     * from the original.</li>
     * </ul>
     *
     * <p>
     * An artifact's primary version's concrete candidates are either itself (already concrete) or every value a
     * tokenised version reconciles to — a tokenised version can reconcile <em>ambiguously</em> (e.g. a release
     * vs. its {@code -SNAPSHOT} variant both matching the same filter token), which is fine as long as every
     * candidate was realigned to the <em>same</em> new version.
     */
    private static Realignment realignmentOf(
            CorrelatedGav artifact,
            VersionReconciler reconciler,
            Map<String, String> versionRewrites) {
        Set<String> candidates = concreteCandidates(artifact, reconciler);
        if (candidates.isEmpty()) {
            return null; // no usable primary version, or unresolved
        }
        String originalVersion = originalVersionOf(candidates);

        Set<String> newVersions = distinctNewVersions(candidates, versionRewrites);
        Set<String> unrewritten = new LinkedHashSet<>();
        for (String candidate : candidates) {
            if (!versionRewrites.containsKey(candidate)) {
                unrewritten.add(candidate);
            }
        }
        if (newVersions.size() > 1) {
            // Candidates diverge on the realigned value — refuse to guess.
            logger.warn(
                    "Skipping {}:{} from report: candidates were realigned to different versions: {}",
                    artifact.getGroupId(),
                    artifact.getArtifactId(),
                    newVersions);
            return null;
        }
        if (!newVersions.isEmpty() && !unrewritten.isEmpty()) {
            // Only some candidates have a rewrite entry: the lexicographic-minimum "original" may be one that was
            // never rewritten, which would pair it with another candidate's new version. Refuse to guess, as for
            // divergent candidates. Not reachable through the CLI (every reconciled candidate gets an entry).
            logger.warn(
                    "Skipping {}:{} from report: only some candidates were realigned; not rewritten: {}",
                    artifact.getGroupId(),
                    artifact.getArtifactId(),
                    unrewritten);
            return null;
        }
        if (newVersions.isEmpty()) {
            return new Realignment(originalVersion, originalVersion, false); // nothing realigned
        }

        String newVersion = newVersions.iterator().next();
        return newVersion.equals(originalVersion)
                ? new Realignment(originalVersion, originalVersion, false)
                : new Realignment(originalVersion, newVersion, true);
    }

    private static DeclarationScope declarationScope(CorrelatedGav artifact, File rootBuildFile) {
        File canonicalRoot = canonical(rootBuildFile);
        File canonicalRootDir = canonicalRoot.getParentFile();
        boolean inRootDir = false;
        for (ResolvedGav finding : artifact.getFindings()) {
            File sourceFile = finding.getSourceFile();
            if (sourceFile != null) {
                File canonicalSource = canonical(sourceFile);
                if (canonicalSource.equals(canonicalRoot)) {
                    return DeclarationScope.ROOT_FILE;
                }
                if (canonicalRootDir != null && Objects.equals(canonicalSource.getParentFile(), canonicalRootDir)) {
                    inRootDir = true;
                }
            }
        }
        return inRootDir ? DeclarationScope.ROOT_DIR : DeclarationScope.OTHER;
    }

    private static File canonical(File f) {
        try {
            return f.getCanonicalFile();
        } catch (IOException e) {
            // Falling back to the absolute (non-canonicalised) path may make declarationScope() miss the
            // root build file and so pick a different executionRoot, so leave a trace of why.
            logger.debug("Could not canonicalise {}; falling back to absolute path: {}", f, e.getMessage());
            return f.getAbsoluteFile();
        }
    }
}
