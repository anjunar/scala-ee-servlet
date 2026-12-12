# Releasing Scala EE Servlet

For the owner: the steps that publish a release to Maven Central. They follow Scala EE JSON Mapper's (`docs/release.md`
there), which follow Reflection's, Validation's and Property's and the owner's other repositories under `com.anjunar`.
Nothing in the build publishes by itself, and nothing here runs without the owner's credentials and key. No session
signs, uploads, tags or pushes.

The owner's plan (2026-12-05): the Scala EE family is published to Maven Central **together, once every member is at
1.0**. This repository, which was not a member then, is part of that release: the owner decided Q-S12 so on 2026-12-08
(`ARCHITECTURE.md` 17.3, E-S3), and its 1.0.0 is on Maven Central with the family's. 1.1.0 followed on 2026-12-13.

## 1. What 1.0 contains

Phases S1 to S7 (`docs/ARCHITECTURE.md` 18.2, the reports `docs/s1/report.md` to `docs/s7/report.md`) and Scala EE
JAX-RS's request XR-RS1 (`docs/xr-rs1/report.md`, `docs/s7/report.md`): the HTTP core with the JVM's engine and Node's,
the Servlet API and the container with asynchronous processing, sessions, multipart and direct style on WebAssembly,
TLS, compression, the proxy handler and graceful shutdown, the CDI integration, the JSON helpers and the test kit. S7
added no module: its pilot moved the application's handlers and MCP servlets onto this repository (a copy under
`pilot/` that Git ignores, its result `docs/s7/evidence/pilot.patch`; not published). The public API is frozen since
S7 (`apiCheck`).

The JVM's parser has had the independent review of 14, and its findings are fixed (`docs/parser-review/fixes.md`). The
release notes recommend a reverse proxy in front for rate limits and slow clients, no longer require one.

## 2. What the build has

| Item | Where |
|---|---|
| One version for every published artifact: a snapshot between releases; a release commit sets the release version and is tagged `v<version>`, the commit after it the next snapshot | `version.sbt` |
| The published artifacts, each for the JVM and Scala.js: `scala-ee-http`, `scala-ee-servlet-api`, `scala-ee-servlet`, `scala-ee-servlet-testkit`, `scala-ee-servlet-json` and `scala-ee-servlet-cdi`. The test programs, the benchmarks, the CDI programs, the mapper's suite on WebAssembly, the pilot and the API check's tool are not published | `publishedProjects` in `build.sbt` |
| One command for all of them | `publishAllLocal` (into the local Ivy repository) and `publishAllSigned` (signed, into `target/sona-staging`) |
| POM metadata: description, home page, SCM (`https://github.com/anjunar/scala-ee-servlet`), developer (`anjunar`, no e-mail address), licence MIT, `versionScheme := "early-semver"`, no repositories | `build.sbt`, `ThisBuild / ...` |
| The licence: MIT, the owner's choice for every member of the family (2026-12-05). No code of Undertow (Apache licence 2.0) is in the published modules: the core and the container follow its API and names, not its sources; Undertow is a dependency of the benchmarks and the comparison only | `LICENSE`, `ThisBuild / licenses` |
| Signing: `sbt-pgp` 2.4.0 with the GnuPG of `GPG_COMMAND`, else `C:/Program Files/GnuPG/bin/gpg.exe`, else `gpg` | `project/plugins.sbt`, `build.sbt` |
| Staging: `publishTo` is sbt's `localStaging` (`target/sona-staging`) for releases, Central's snapshot repository for snapshots | `build.sbt` |
| The upload: zips `target/sona-staging`, uploads it to the Central Portal API, waits for its state; refuses snapshots and a checkout other than the clean tag `v<version>` | `scripts/publish-central.ps1`, JSON Mapper's |
| The API check against a release: `SCALA_EE_API_BASELINE=<release>` makes `apiCheck` compare the six modules' JVM rows with it | `project/ApiCheck.scala`, `api-check/exclusions.txt` |

What the owner already has for Reflection serves here as well: the verified namespace `com.anjunar` in the Central
Portal, the Portal user token (`SONATYPE_CENTRAL_USERNAME` and `SONATYPE_CENTRAL_PASSWORD`, or
`~/.sbt/sonatype_central_credentials`; never committed, the repository is public) and the GPG key.

## 3. Before the release

1. Reflection 1.0.1 (the plug-in `sbt-scala-ee-reflection` and `scala-ee-reflection-api`), CDI 1.0.0 (its API, and the
   plug-in for the CDI programs) and JSON Mapper 1.0.0 (`scala-ee-json`) on Maven Central, published by the owner with
   the rest of the family. `jsonV` and `cdiV` in `build.sbt` and the CDI plug-in in `project/plugins.sbt` set to
   `1.0.0` instead of the snapshots. The mapper's suite on WebAssembly (`mapperSnapshot`, `mapperSuiteCheck`) reads the
   sibling's sources and needs no artifact.

   **Reflection 1.0.1** (decided by the owner for the family on 2026-12-08, passed on by the coordinator): Reflection's
   fix after its tag is released as 1.0.1 and published together with 1.0.0, and every member of the family moves to
   1.0.1 at once, so that no application mixes two Reflection releases: here `sbt-scala-ee-reflection` in
   `project/plugins.sbt` and `mapperReflectionV` in `build.sbt`, then the checks of step 2 again. **Done on 2026-12-08
   against the snapshot:** both name `1.0.1-SNAPSHOT` (Reflection `510ca35` in the local Ivy repository), the
   checks of step 2 passed on it with the siblings republished on it (`pilotCheck` with the pilot copy), and
   `publishAllLocal` published the snapshot again. Left for the release: once Reflection's release commit sets 1.0.1,
   both drop `-SNAPSHOT` (no other change).
2. The README's checks green: `conformanceCheck`, `servletConformanceCheck` and `servletCdiConformanceCheck` on HotSpot,
   as a native image and on Node.js; `wireCheck`, `servletWireCheck`, `tlsCheck`, `fuzzCheck`, `forbiddenApiCheck`,
   `sourceScan`, `servletCdiValidateCheck`, `servletCdiCheck`, `apiCheck`, and `pilotCheck` where the pilot copy is at hand.

## 4. Releasing 1.0.0

**The release commit**, on `master`, when the owner asks for it:

1. `version.sbt`: `ThisBuild / version := "1.0.0"`; `CHANGELOG.md`'s heading `1.0.0` with the date.
2. Commit as "Release 1.0.0" and tag that commit `v1.0.0` (annotated).
3. The next commit sets `version.sbt` to the next snapshot (`1.0.1-SNAPSHOT` or `1.1.0-SNAPSHOT`); from then on
   `apiCheck` runs with `SCALA_EE_API_BASELINE=1.0.0`.

**Publishing** (the owner), from PowerShell and a clean checkout of the tag:

```powershell
git checkout v1.0.0
```

```powershell
sbt --server -batch "clean; publishAllSigned"
```

Inspect `target/sona-staging` (every artifact with `.jar`, `-sources.jar`, `-javadoc.jar`, `.pom` and an `.asc` per
file; the POM with licence, SCM and developer; twelve artifacts, six modules for two platforms), then

```powershell
pwsh -File scripts/publish-central.ps1 -SkipPublishSigned -PublishingType USER_MANAGED
```

and publish the deployment in the Portal's web interface. Central may stay in PUBLISHING longer than the script polls;
a timeout is not a failed release, so check the deployment's state and never upload twice.

## 1.1.0, released on 2026-12-13

The twelve members of the family were published together, on the owner's word: in a release clone the branch `1.1.x`,
the release commit and the tag `v1.1.0`, the signed bundle from that tag, the upload as `USER_MANAGED`, and the Portal's
release of each member after the ones it depends on. Every sibling and plug-in is named at 1.1.0. `1.1.x` goes on as
1.1.1-SNAPSHOT and `master` as 1.2.0-SNAPSHOT, both on the siblings' releases from Maven Central; the API is compared with 1.1.0 from here on.
