---
title: "Version Manipulation"
---

# Version Manipulation

* Contents
{:toc}

## Overview

When a project is rebuilt in a cleanroom environment, each artifact must be published under a new
version that identifies it as a rebuild. When version modification is requested (see
[Automatic Version Increment](#automatic-version-increment)), ant-manipulator computes this version by
appending a **rebuild suffix** and a zero-padded serial number to the original version, matching the
convention used by PME and GME:

```
<original>.<suffix>-<serial>
# e.g. 1.2.3  →  1.2.3.redhat-00001
```

The suffix and serial are assigned by the DA service in response to the coordinate lookup; the tool
does not choose a serial unilaterally.

## Disabling Version Modification

`versionModification` is the master switch for the whole process described on this page. It mirrors
PME's property of the same name.

| Property | Description | Default |
| --- | --- | --- |
| `versionModification` | Whether to modify the project version at all | `true` |

When set to `false`, ant-manipulator leaves the project's own version **completely untouched**: it
skips the DA lookup, skips computing any rebuild suffix, and skips the rewrite step entirely. The
build files are left byte-for-byte as they were, and the build publishes under its **declared**
(upstream) version:

```bash
-DversionModification=false
# 1.2.3  →  1.2.3   (no lookup, no suffix, no rewrite)
```

PNC sets `versionModification=false` for build categories meant to publish
under the upstream version, pairing it with a sentinel `versionIncrementalSuffix` that must never be
applied. Because PME honours the flag and short-circuits before touching the version, ant-manipulator
must too — otherwise that sentinel suffix would be used as a versioning part in the published artifacts.

Even with modification disabled, the [PME alignment report](report.html#pme-alignment-report) still
records the execution root's coordinate (at its unchanged version, so `originalGAV` equals the new
version) so PNC/Repour can record and tag the build. The report has no `modules` entries, since
nothing was realigned; combine with `-DreportJsonUnchanged=true` to force it to be written.

## Automatic Version Increment

The rebuild suffix is controlled by the `versionIncrementalSuffix` property.

| Property | Description | Default |
| --- | --- | --- |
| `versionIncrementalSuffix` | Text inserted before the serial number | — (none) |

There is **no default suffix**. As in PME, versioning is opt-in: the suffix must be supplied explicitly,
for example:

```bash
-DversionIncrementalSuffix=redhat
# 2.0.0  →  2.0.0.redhat-00001
```

If no versioning option (`versionIncrementalSuffix` or [`versionOverride`](#version-override)) is
set, ant-manipulator behaves exactly as if
[`versionModification=false`](#disabling-version-modification) had been given: it skips the DA lookup,
the version computation and the rewrite, and leaves the build files untouched. With
`-DreportJsonUnchanged=true` it also writes the
[PME alignment report](report.html#pme-alignment-report) with the execution root at its unchanged
version, exactly as for `versionModification=false`.

An **empty** value (`-DversionIncrementalSuffix=`) is rejected with exit code `10` and an error message,
before any file is read or modified. This deliberately differs from PME, which accepts an empty suffix and
appends a bare build counter (for example `1.2.0` → `1.2.0.3`); ant-manipulator cannot produce or
recognise that form. When `versionModification=false`, an empty suffix is ignored.

### Coordinates sharing a base

The DA lookup version is OSGi-normalised and has `-SNAPSHOT` removed, in the order PME's `RESTCollector` applies
them, so `1.9.11` and `1.9.11-SNAPSHOT` are both looked up as `1.9.11`. Starting versions that share a calculation
base (for example `4.9` and `4.9-SNAPSHOT`) are published under **one** version: the highest existing DA build for
any of them, plus one, as PME's reactor sync does. Previously each literal was computed on its own, so a
`-SNAPSHOT` variant could be published with a different serial than its release, and the report was dropped.

If candidates of one artifact would still be realigned to different versions, the run exits with code `10` before
any build file is modified, and logs the artifact and the conflicting versions.

## Version Override

The version can be forcibly overridden with the property `versionOverride`, as in PME. The value you
give replaces the version found in the build files as the **starting version** for every discovered
coordinate (including each module of a multi-module project).

| Property | Description | Default |
| --- | --- | --- |
| `versionOverride` | Starting version used instead of the declared one | — (none) |

```bash
-DversionOverride=6.1.0.Final
# if the declared version is 6.2.0, the new version is 6.1.0.Final
```

Like any versioning option, `versionOverride` is opt-in and does nothing when
[`versionModification=false`](#disabling-version-modification).

### How the override is processed

As in PME, `-SNAPSHOT` is removed from the override and the result is made OSGi-compliant, so
`1.2.0-SNAPSHOT` becomes `1.2.0` and `1.2-beta1` becomes `1.2.0.beta1`. A plain `1.2` is left as is.
Dev markers (`versionSuffixStrip`) are not stripped, because you typed the version explicitly.

What happens next depends on whether a rebuild suffix is configured:

| Options | Result | `restURL` needed |
| --- | --- | --- |
| `versionOverride` only | The processed override is the final version | No (no DA lookup) |
| `versionOverride` + `versionIncrementalSuffix` | DA is asked about the override and the suffix is applied on top: `6.1.0.Final` → `6.1.0.Final-redhat-00001` | Yes |

If `versionIncrementalSuffix` is set but `restURL` is not, the run fails with exit code `10` rather than
silently publishing without the suffix.

### Overriding the suffix

`versionOverride` is meant to override the **version only**, not the suffix. As in PME, an override that
already carries the rebuild suffix does not pin the serial. With `-DversionIncrementalSuffix=redhat`,

```bash
-DversionOverride=6.1.0.Final-redhat-1
```

does not publish `6.1.0.Final-redhat-1`: the serial is recomputed from DA, giving `6.1.0.Final-redhat-00001`
for a first build or the next serial after DA's latest build (for example `6.1.0.Final-redhat-00002`).
ant-manipulator has no equivalent of PME's `versionSuffix`, so there is currently no way to force an exact serial.

### Multi-module projects

The override applies to every module. Modules that declare different versions, or take them from different
properties, are all moved to the same version, and every definition site is rewritten to the result. The
[alignment report](report.html#pme-alignment-report) still lists each module with its declared version as
`originalGAV`. Only versions the build **declares** are rewritten: an unrelated property that merely has the
same value as the override is left alone.

### Empty values and missing coordinates

* An **empty** value (`-DversionOverride=`) is rejected with exit code `10` before any file is read or
  modified, and is ignored when `versionModification=false`. This is the same deliberate deviation from
  PME as for an empty `versionIncrementalSuffix`.
* The override only applies to coordinates that exist: ones the build declares, or ones injected with
  `alignment.groupId`/`alignment.artifactId`. If there are none, nothing is aligned and a warning is
  logged.

### Relation to `alignment.version`

| | `versionOverride` | `alignment.version` |
| --- | --- | --- |
| Scope | Every discovered coordinate | The one coordinate named by `alignment.groupId`/`alignment.artifactId` |
| Needs a coordinate to be injected | No | Yes (ignored with a warning otherwise) |
| Precedence | Lower | Higher: wins for its coordinate when both are set |

## Reusing an existing alignment report

When the tree already contains an `alignmentReport.json` beside the build file (written by an earlier alignment
the tree is built on, e.g. a LIGHTWELL_NOVEL build on a LIGHTWELL base), each coordinate it lists is looked up in
DA from its reported version instead of the version the build declares. DA then computes the next increment from
the already-aligned base. This mirrors GME, which does the same with an existing `manipulation.json` (NCL-9971).

```bash
# alignmentReport.json in the tree: xalan:xalan 2.6.0.rhlw-00001
-DenforceVersionPrefix=rhlw -DversionIncrementalSuffix=n
# DA is asked about 2.6.0.rhlw-00001  →  2.6.0.rhlw-00001-n-00001 (not 2.6.0.rhlw-00000-n-00001)
```

* It needs no option: the file being there is enough.
* It is only used with a DA lookup (`versionIncrementalSuffix` and `restURL`). Without one it is not read at
  all. When it is used, a file that cannot be parsed fails the run with exit code `10` before any file is
  modified.
* `versionOverride` wins: a coordinate that starts from the override ignores the report, for the lookup and the
  calculation, and the reported version is not a rewrite key for it. GME publishes from the override too.
* The report wins over `alignment.version`: Ant configs use `alignment.version` to inject a coordinate's
  version, and an earlier alignment supersedes it.
* `enforceVersionPrefix` still applies (a version that already carries the reference is unchanged).
* A coordinate the report does not list, or lists with a blank version, keeps its own starting version and a
  warning is logged.
* Definition sites holding the reported version (written there by the earlier alignment) are rewritten to the
  new version, as well as the declared ones. The report's `originalGAV` keeps the declared version.

## Enforce Version Prefix

`enforceVersionPrefix` mirrors PME's property of the same name. It names a reference (for example `rhlw`)
that every starting version must carry. When a version does not already contain it, `<reference>-00000`
is appended (zero-padded to `versionIncrementalSuffixPadding`) before the DA lookup and before the
suffix is computed.

| Property | Description | Default |
| --- | --- | --- |
| `enforceVersionPrefix` | Reference a starting version must carry | — (none) |

```bash
-DenforceVersionPrefix=rhlw -DversionIncrementalSuffix=n
# 2.6.0             →  2.6.0.rhlw-00000-n-00001   (DA is asked about 2.6.0.rhlw-00000)
# 2.6.0.rhlw-00000  →  2.6.0.rhlw-00000-n-00001   (already carries the reference)
```

PNC passes `-DenforceVersionPrefix=rhlw` for LIGHTWELL_NOVEL builds, whose promotion requires versions
like `<v>.rhlw-NNNNN-n-NNNNN`.

* The reference counts as present when it appears anywhere in the version, preceded by `.` or `-` and
  followed by `-` and digits (`1.0.rhlw-00003`, `1.0-rhlw-1`).
* It applies to versions declared by the build and to `alignment.version`, but **not** to
  `versionOverride`, as in PME. When `alignment.version` and `versionOverride` are both set, the injected
  coordinate uses `alignment.version` and is prefixed; the other coordinates use the override and are not.
* `-SNAPSHOT` and [dev markers](#suffix-stripping) are removed **before** the reference is appended, so
  with `-DversionSuffixStrip=dev` a declared `1.0-dev` becomes `1.0.0.rhlw-00000-n-00001`, not
  `1.0.0.dev-rhlw-00000-n-00001`.
* The declared definition sites are still the ones rewritten, and the
  [alignment report](report.html#pme-alignment-report) keeps the declared version as `originalGAV`.
* On its own (no `versionIncrementalSuffix`) it enables version modification, as in PME: the result is
  the prefixed, normalised version (`1.0` → `1.0.0.rhlw-00000`) and no DA lookup happens.
* A blank value (`-DenforceVersionPrefix=`) is ignored with a warning and does not enable version
  modification. This deliberately differs from PME, which enables versioning for any value and then does
  nothing. The property is also ignored when `versionModification=false`.

## Version Increment Padding

The serial number is zero-padded to a fixed width.

| Property | Description | Default |
| --- | --- | --- |
| `versionIncrementalSuffixPadding` | Zero-padding width of the serial number | `5` |

With the default padding of `5`, the first rebuild of `1.0.0` is `1.0.0.redhat-00001`. If a project
has been rebuilt more than 99 999 times (extremely rare), increase the padding accordingly.

## SNAPSHOT Detection

Before the rebuild suffix is applied, ant-manipulator strips any `-SNAPSHOT` qualifier from the
version, matching PME/GME behaviour:

```
1.0.0-SNAPSHOT  →  1.0.0.redhat-00001
```

This is automatic and requires no configuration.

## Suffix Stripping

Some upstream projects append their own dev/pre-release marker directly to the version string in a
way that is not the standard Maven `-SNAPSHOT` qualifier. For example, Apache Tomcat uses
`10.1.0-dev`. Without further configuration, the tool would produce `10.1.0-dev.redhat-00001`,
which is not the correct rebuild version for `10.1.0`.

`versionSuffixStrip` lets you declare such markers so that they are stripped like `-SNAPSHOT`:

| Property | Description | Default |
| --- | --- | --- |
| `versionSuffixStrip` | Comma-separated list of suffixes to strip before applying the rebuild suffix | _(none)_ |

Example — Tomcat:

```bash
-DversionSuffixStrip=dev
# 10.1.0-dev  →  10.1.0.redhat-00001
```

Multiple markers:

```bash
-DversionSuffixStrip=dev,beta,alpha
```

> **Note:** `versionSuffixStrip` is specific to ant-manipulator. It has no equivalent in PME or GME
> because those tools operate on a canonical project model that does not expose this problem.
