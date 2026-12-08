// Scala EE Servlet (docs/ARCHITECTURE.md 4.4). Phase S1 (18.2): the HTTP core `scala-ee-http`; phase S2: the Servlet API
// and the container.
//
// Layout
//   http         scala-ee-http (4.1): the exchange, headers, cookies, receiver and sender, sessions, handlers, the
//                in-memory engine (shared), the JVM's engine (scalajvm) and Node's engine (scalajs). Depends on the Scala
//                library only.
//   http-tests   the core's test programs, not published: the conformance program on the in-memory engine (identical
//                on HotSpot, a native image, Node.js linked to JavaScript and to WebAssembly), the wire server the wire
//                check talks to over sockets, and the wire client with the malformed-request corpus (JVM).
//   http-bench   B-S1 against Undertow 2.4.3 and B-S3 on Node.js (15.2), HotSpot only.
//   servlet-api  scala-ee-servlet-api (4.1, 11): the Servlet API in Scala types; its annotations carry @reflect.
//   servlet      scala-ee-servlet (8): deployment and discovery, mapping, filters, listeners, the servlet context,
//                request and response, error pages, dispatch; contracts A and B (7.3).
//   servlet-tests the container's test programs, not published: the conformance program by chapter of Servlet 6.1 on the
//                in-memory engine (four targets), the deployment problems as negative tests, the probes of B-S2 and B-S4,
//                the wire server and client of S3, the bench server of B-S3's servlet path.
//   servlet-bench B-S1's servlet path against Undertow's servlet module (15.2), HotSpot only; B-S3's servlet path on
//                Node.js against a bare node:http handler; B-S5 on WebAssembly (S4).
//   servlet-cdi-wasm S4: request-scoped beans of CDI across two suspended requests under direct style (way 2, 7.4).
//   mJson .. mTests  S4: the JSON mapper's conformance programs on WebAssembly, from a read-only snapshot of the mapper in
//                target/mapper-suite (mapperSnapshot).
//   s0/          the survey's proof of concept, a build of its own; untouched.
//
// Checks (all uncached, so that each run runs):
//   conformanceCheck   the conformance program on four targets against http-tests/golden/ (SCALA_EE_SKIP_NATIVE_IMAGE=1
//                      skips the native image; SCALA_EE_UPDATE_GOLDEN=1 writes missing golden files)
//   wireCheck          the wire tests and the corpus against both engines, compared with http-tests/wire/
//   forbiddenApiCheck  the class files of the shared code (4.2, 13): the core, and since S2 the API and the container
//   servletConformanceCheck  the container's conformance program on four targets against servlet-tests/golden/ (same
//                      variables)
//   servletWireCheck   the container's wire tests (S3: uploads within and beyond the limits, forms, sessions, the
//                      default servlet) against both engines, compared with servlet-tests/wire/
//   sourceScan        the sources of the shared code and the dependencies (4.1)
//   benchCheck, servletBenchCheck, servletNodeBenchCheck  B-S1 and B-S3 (S1); B-S1's servlet path (S2); B-S3's (S3)
//   servletDirectBenchCheck  B-S5 (S4): direct style against contract B on WebAssembly
//   servletCdiCheck    servlet-cdi-wasm against its golden file (S4)
//   tlsCheck           S6: the wire server over TLS on both engines, the JVM's TLS client, compared with http-tests/tls/
//   fuzzCheck          S6: 20,000 mutated requests against the JVM's engine (target/s6/fuzz/summary.txt)
//   undertowCheck      S6: the wire client against Undertow's core with the same routes; differences in http-tests/undertow/
//   idleBenchCheck     S6: B-S6, memory of 10,000 idle kept-alive connections, ours and Undertow's (target/s6/bench)
//   mapperSnapshot, mapperSuiteCheck  the mapper's suite on WebAssembly (S4, R-S2)
//   apiCheck           S7: MiMa and TASTy-MiMa on the published modules (project/ApiCheck.scala, api-check/exclusions.txt)
//   pilotCheck         S7: the pilot, the application's handlers and MCP servlets with their specs (pilot/, A-S8)
//
// Release (docs/release.md): the version is in version.sbt; `publishAllLocal` publishes the twelve published rows to
// the local Ivy repository, `publishAllSigned` stages them signed for Maven Central, which only the owner runs.

import com.jsuereth.sbtpgp.PgpKeys.gpgCommand
import org.scalajs.linker.interface.{ESVersion, ModuleKind, OutputPatterns}

lazy val scalaV = "3.9.0"

ThisBuild / organization         := "com.anjunar"
ThisBuild / organizationName     := "Anjunar"
ThisBuild / organizationHomepage := Some(uri("https://github.com/anjunar"))
// The metadata of the published POMs, as in the siblings: the repository's address on GitHub, its author, and the
// licence of the file LICENSE, MIT, the owner's choice for every member of the family (2026-12-05). No e-mail address is
// published. The version is in version.sbt.
ThisBuild / description   := "Scala EE Servlet: an HTTP core and a servlet container for Scala 3 on the JVM, in a native image and on Node.js."
ThisBuild / homepage      := Some(uri("https://github.com/anjunar/scala-ee-servlet"))
ThisBuild / scmInfo       := Some(ScmInfo(uri("https://github.com/anjunar/scala-ee-servlet"), "scm:git:https://github.com/anjunar/scala-ee-servlet.git"))
ThisBuild / developers    := List(Developer("anjunar", "Patrick Bittner", "", uri("https://github.com/anjunar")))
ThisBuild / licenses      := List(License.MIT)
// Maven Central as in the siblings: a release's `publishSigned` stages into target/sona-staging; the owner uploads the
// bundle. Nothing here runs without the owner.
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / publishMavenStyle    := true
ThisBuild / publishTo := {
  if (isSnapshot.value) Some("central-snapshots" at "https://central.sonatype.com/repository/maven-snapshots/")
  else localStaging.value
}
// Signing with the owner's GnuPG: GPG_COMMAND, else the Windows default installation, else gpg on the PATH.
Global / gpgCommand := {
  val windowsDefault = file("C:/Program Files/GnuPG/bin/gpg.exe")
  sys.env.get("GPG_COMMAND")
    .orElse(if (windowsDefault.exists()) Some(windowsDefault.getAbsolutePath) else None)
    .getOrElse("gpg")
}
ThisBuild / versionScheme := Some("early-semver")
ThisBuild / scalaVersion  := scalaV
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")

lazy val notPublished = Seq(publish / skip := true)

// S7 (18.2): the published modules' JVM rows are compared with the release SCALA_EE_API_BASELINE names (MiMa's plug-in
// resolves it; `apiCheck` runs MiMa and TASTy-MiMa on it), as in Scala EE JSON Mapper and Property. No release exists
// before 1.0. Only on the Scala version releases are built with: another compiler writes other generic signatures.
ThisBuild / mimaFailOnNoPrevious := false
lazy val apiBaselineSettings = Seq(
  mimaPreviousArtifacts := ApiCheck.releaseFor(scalaVersion.value).map(v => organization.value %% moduleName.value % v).toSet
)

/** Node.js on the JavaScript backend: CommonJS, so that `@JSImport("node:http")` and its siblings link. */
lazy val nodeLinking = Seq(scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)))

/** Scala.js on WebAssembly: an ES module, a single module, `.mjs` so that Node reads it as one. */
lazy val wasmLinking = Seq(
  scalaJSUseMainModuleInitializer := true,
  scalaJSLinkerConfig ~= (_.withExperimentalUseWebAssembly(true)
    .withModuleKind(ModuleKind.ESModule)
    .withESFeatures(_.withESVersion(ESVersion.ES2022))
    .withOutputPatterns(OutputPatterns.fromJSFile("%s.mjs"))
    // JSPI for direct style (docs/ARCHITECTURE.md 7.1): scala-ee-http's Node engine contains js.async and js.await on
    // WebAssembly, so a program that links it there needs it, whether or not its server turns direct style on.
    .withWasmFeatures(_.withUseJSPI(true)))
)

lazy val http = projectMatrix
  .in(file("http"))
  .withId("http")
  .settings(name := "scala-ee-http")
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

/** The Servlet API in Scala types (11). Its annotation classes carry `@reflect`, so that Reflection describes them and
  * the classes that carry them (`Annotated` scope, 11.2).
  */
lazy val servletApi = projectMatrix
  .in(file("servlet-api"))
  .withId("servletApi")
  .dependsOn(http)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-servlet-api",
    reflectionScope := ReflectionScope.Annotated
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

/** The container (8): deployment, discovery, mapping, filters, listeners, dispatch, request and response. */
lazy val servlet = projectMatrix
  .in(file("servlet"))
  .withId("servlet")
  .dependsOn(servletApi, http)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-servlet",
    reflectionScope := ReflectionScope.Annotated
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

// S5 (18.2): the test kit (4.1, 6.4) and the JSON helpers (12.3). Shared code on both platforms.
lazy val servletTestkit = projectMatrix
  .in(file("servlet-testkit"))
  .withId("servletTestkit")
  .dependsOn(servlet)
  .settings(name := "scala-ee-servlet-testkit")
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

// scala-ee-json 1.0.0-SNAPSHOT from the local Ivy repository until the family is on Maven Central (4.4).
lazy val jsonV = "1.0.0-SNAPSHOT"

lazy val servletJson = projectMatrix
  .in(file("servlet-json"))
  .withId("servletJson")
  .dependsOn(servletApi, http)
  .settings(name := "scala-ee-servlet-json", libraryDependencies += "com.anjunar" %% "scala-ee-json" % jsonV)
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)


// S5 (12.2): the CDI integration on CDI's API, 1.0.0-SNAPSHOT from the local Ivy repository until the family is on
// Maven Central (4.4).
lazy val cdiV = "1.0.0-SNAPSHOT"

lazy val servletCdi = projectMatrix
  .in(file("servlet-cdi"))
  .withId("servletCdi")
  .dependsOn(servlet)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                  := "scala-ee-servlet-cdi",
    libraryDependencies   += "com.anjunar" %% "scala-ee-cdi-api" % cdiV,
    // The extension is described (Extension carries @reflect); the client proxies of the built-in beans (12.2) are
    // generated here, so that an application registers no shapes of its own.
    reflectionScope       := ReflectionScope.Annotated,
    reflectionProxyShapes := Seq(
      "com.anjunar.scalaee.servlet.cdi.CurrentRequest",
      "com.anjunar.scalaee.servlet.http.HttpServletRequest",
      "com.anjunar.scalaee.servlet.http.HttpSession",
      "com.anjunar.scalaee.servlet.ServletContext"
    ).map(Seq(_))
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

// The CDI integration's conformance program (S5): an application of CDI's, its scenarios on HotSpot, in a native image
// and on Node.js linked to JavaScript and to WebAssembly, compared with servlet-cdi-tests/golden/. Not published.
lazy val servletCdiTests = projectMatrix
  .in(file("servlet-cdi-tests"))
  .withId("servletCdiTests")
  .dependsOn(servletCdi, servletTestkit)
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name                := "scala-ee-servlet-cdi-tests",
    notPublished,
    reflectionScope     := ReflectionScope.All,
    cdiApplication      := true,
    // The container on the compile class path, as CDI's own Scala.js rows have it: Scala.js links Compile's class path.
    libraryDependencies ~= (_.map(m => if (m.name == "scala-ee-cdi-runtime") m.withConfigurations(None) else m)),
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.cdi.tests.Main")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true, run / javaOptions += "-Dstdout.encoding=UTF-8"))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking :+ (scalaJSUseMainModuleInitializer := true))

lazy val servletCdiTestsWasm = project
  .in(file("servlet-cdi-tests-wasm"))
  .dependsOn(servletCdiTests.js(scalaV))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(ScalaEeCdiPlugin.signatureSkeletons)
  .settings(
    name                := "scala-ee-servlet-cdi-tests-wasm",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.cdi.tests.Main"),
    wasmLinking
  )

lazy val servletCdiConformanceCheck = taskKey[Unit]("S5: the CDI integration's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with servlet-cdi-tests/golden/.")

// S5 (12.2): a deployment that is wrong on purpose, an application of CDI's on the JVM. Its `cdiValidate` must fail with the
// deployment's problems as CDI deployment problems: a duplicate mapping (W101) and a servlet whose dependency CDI cannot
// satisfy (W104). Not in the root aggregate, which would fail with it; `servletCdiValidateCheck` runs it.
lazy val servletCdiBroken = project
  .in(file("servlet-cdi-broken"))
  .dependsOn(servletCdi.jvm(scalaV))
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-servlet-cdi-broken",
    scalaVersion    := scalaV,
    notPublished,
    reflectionScope := ReflectionScope.All,
    cdiApplication  := true
  )

lazy val servletCdiValidateCheck = taskKey[Unit]("S5: cdiValidate of servlet-cdi-broken fails with W101 and W104 as CDI deployment problems (12.2).")

lazy val httpTests = projectMatrix
  .in(file("http-tests"))
  .withId("httpTests")
  .dependsOn(http)
  .settings(
    name                := "scala-ee-http-tests",
    notPublished,
    Compile / mainClass := Some("com.anjunar.scalaee.http.tests.Main")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true, run / javaOptions += "-Dstdout.encoding=UTF-8"))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking :+ (scalaJSUseMainModuleInitializer := true))

lazy val httpTestsWasm = project
  .in(file("http-tests-wasm"))
  .dependsOn(httpTests.js(scalaV))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name                := "scala-ee-http-tests-wasm",
    notPublished,
    Compile / mainClass := Some("com.anjunar.scalaee.http.tests.Main"),
    wasmLinking
  )

/** The container's test programs (18.2 S2), not published: the conformance program by chapter of the specification on
  * the in-memory engine, the deployment problems as negative tests, the start probe of B-S2 and the allocation probe of
  * B-S4. Its discovered classes carry the annotations of 11.2, so it enables Reflection's plugin as an application does.
  */
lazy val servletTests = projectMatrix
  .in(file("servlet-tests"))
  .withId("servletTests")
  .dependsOn(servlet, servletTestkit, servletJson)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-servlet-tests",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.tests.Main")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true, run / javaOptions += "-Dstdout.encoding=UTF-8"))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking :+ (scalaJSUseMainModuleInitializer := true))

// The linked program needs Reflection's module list, which the plugin generates for the project that links (9.3).
lazy val servletTestsWasm = project
  .in(file("servlet-tests-wasm"))
  .dependsOn(servletTests.js(scalaV))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-servlet-tests-wasm",
    notPublished,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.tests.Main"),
    wasmLinking
  )

/** S4's acceptance for request-bound state under direct style (docs/ARCHITECTURE.md 7.4, 18.2): two requests suspended
  * in their blocking reads on Node.js linked to WebAssembly, each with a request-scoped bean of scala-ee-cdi as built.
  * Not aggregated: servletCdiCheck builds and runs it.
  */
lazy val servletCdiWasm = project
  .in(file("servlet-cdi-wasm"))
  .dependsOn(servlet.js(scalaV))
  .enablePlugins(ScalaJSPlugin, ScalaEeCdiPlugin)
  .settings(
    name                := "scala-ee-servlet-cdi-wasm",
    notPublished,
    reflectionScope     := ReflectionScope.All,
    cdiApplication      := true,
    // The container on the compile class path, as CDI's own Scala.js rows have it: Scala.js links Compile's class path.
    libraryDependencies ~= (_.map(m => if (m.name == "scala-ee-cdi-runtime") m.withConfigurations(None) else m)),
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.cditests.Main"),
    wasmLinking
  )

lazy val servletCdiCheck = taskKey[Unit]("S4: request-scoped beans of CDI across two suspended requests on Node.js linked to WebAssembly with direct style, compared with servlet-cdi-wasm/golden.log.")

// The mapper's suite on WebAssembly (S4; R-S2, 18.2): Scala EE JSON Mapper's conformance programs, the JSON layer's and
// the mapper's, linked to WebAssembly with JSPI as a servlet program under direct style is. The sources are a read-only
// snapshot of the mapper's last commit, taken by `mapperSnapshot` into target/mapper-suite (git archive; nothing is
// written to the sibling's repository); the projects mirror the mapper's build for Scala.js. Not aggregated.
lazy val mapperSnapshot   = taskKey[Unit]("S4: a read-only snapshot of Scala EE JSON Mapper's last commit into target/mapper-suite.")
lazy val mapperSuiteCheck = taskKey[Unit]("S4 (R-S2): the JSON mapper's conformance programs on Node.js linked to WebAssembly with JSPI, compared with the mapper's golden files.")

def mapperModule(id: String, dir: String) = Project(id, file("target") / "mapper-suite" / "projects" / id)
  .enablePlugins(ScalaJSPlugin)
  .settings(
    notPublished,
    Compile / unmanagedSourceDirectories := Seq("scala", "scalajs").map(d => (ThisBuild / baseDirectory).value / "target" / "mapper-suite" / "src" / dir / "src" / "main" / d),
    Test / unmanagedSourceDirectories    := Nil
  )

// The family's Reflection 1.0.1 since 2026-12-08 (docs/release.md section 3), its snapshot until Reflection's release
// commit; the same version as the plug-in in project/plugins.sbt.
lazy val mapperReflectionV = "1.0.1-SNAPSHOT"
lazy val mapperPropertyV   = "1.0.0-SNAPSHOT"
lazy val mapperValidationV = "1.0.0-SNAPSHOT"

lazy val mJson = mapperModule("mJson", "json").settings(name := "scala-ee-json")
lazy val mJsonTests = mapperModule("mJsonTests", "json-tests")
  .dependsOn(mJson)
  .settings(name := "scala-ee-json-tests", Compile / mainClass := Some("com.anjunar.scalaee.json.conformance.Main"), wasmLinking)
lazy val mMapper = mapperModule("mMapper", "mapper")
  .dependsOn(mJson)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-json-mapper",
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-reflection-api"      % mapperReflectionV,
      "com.anjunar" %% "scala-ee-property"            % mapperPropertyV,
      "com.anjunar" %% "scala-ee-property-path"       % mapperPropertyV,
      "com.anjunar" %% "scala-ee-property-resolution" % mapperPropertyV
    )
  )
lazy val mValidation = mapperModule("mValidation", "mapper-validation")
  .dependsOn(mMapper)
  .settings(
    name := "scala-ee-json-mapper-validation",
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-validation"          % mapperValidationV,
      "com.anjunar" %% "scala-ee-validation-property" % mapperValidationV
    )
  )
lazy val mTime = mapperModule("mTime", "mapper-time")
  .dependsOn(mMapper)
  .settings(name := "scala-ee-json-mapper-time", libraryDependencies += "io.github.cquiroz" %% "scala-java-time" % "2.6.0")
lazy val mTests = mapperModule("mTests", "mapper-tests")
  .dependsOn(mMapper, mValidation, mTime)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-json-mapper-tests",
    reflectionInclude   := Seq("com.anjunar.scalaee.json.mapper.conformance.model.**"),
    Compile / mainClass := Some("com.anjunar.scalaee.json.mapper.conformance.Main"),
    libraryDependencies += "io.github.cquiroz" %% "scala-java-time-tzdb" % "2.6.0",
    wasmLinking
  )

lazy val httpBench = project
  .in(file("http-bench"))
  .dependsOn(httpTests.jvm(scalaV))
  .settings(
    name := "scala-ee-http-bench",
    notPublished,
    libraryDependencies += "io.undertow" % "undertow-core" % "2.4.3.Final",
    Compile / mainClass := Some("com.anjunar.scalaee.http.bench.BenchMain"),
    run / fork          := true,
    run / javaOptions ++= Seq("-Xms1g", "-Xmx1g", "-Dstdout.encoding=UTF-8")
  )

/** S2's half of B-S1 (15.2): the container on the JVM's engine against Undertow's servlet module, HotSpot only. Reuses
  * S1's load generator and child processes from http-bench.
  */
lazy val servletBench = project
  .in(file("servlet-bench"))
  .dependsOn(servlet.jvm(scalaV), httpBench)
  .settings(
    name := "scala-ee-servlet-bench",
    notPublished,
    libraryDependencies ++= Seq(
      "io.undertow.ee"  % "undertow-servlet"    % "2.0.2.Final",
      "jakarta.servlet" % "jakarta.servlet-api" % "6.1.0"
    ),
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.bench.ServletBench"),
    run / fork          := true,
    run / javaOptions ++= Seq("-Xms1g", "-Xmx1g", "-Dstdout.encoding=UTF-8")
  )

// S7 (18.2): the program that runs MiMa and TASTy-MiMa for `apiCheck` (project/ApiCheck.scala), in its own JVM, copied
// from Scala EE JSON Mapper, which copied Scala EE Property's phase 5. TASTy-MiMa reads the TASTy of Scala 3.9 and 3.10
// only with tasty-query 1.10.0, whose own TASTy needs Scala 3.10 to compile against, so the tool is built with 3.10.1.
// Not aggregated.
lazy val apiCheckTool = project
  .in(file("api-check/tool"))
  .settings(
    name         := "scala-ee-servlet-api-check",
    scalaVersion := "3.10.1",
    notPublished,
    libraryDependencies ++= Seq(
      "com.typesafe"  %% "mima-core"   % "1.2.1",
      "ch.epfl.scala" %% "tasty-mima"  % "1.4.1",
      "ch.epfl.scala" %% "tasty-query" % "1.10.0"
    )
  )

// The API check's self-test: two versions of one fixture, incompatible in both the class files and the TASTy.
lazy val apiFixtureV1 = project.in(file("api-check/fixtures/v1")).settings(name := "api-fixture-v1", notPublished)
lazy val apiFixtureV2 = project.in(file("api-check/fixtures/v2")).settings(name := "api-fixture-v2", notPublished)

/** S7's pilot (18.2, A-S8, docs/s7/report.md): the application's nine handlers and three MCP servlets (anjunar-stack
  * 52314401) moved from Undertow and its servlet module onto this repository's modules, with the application's own
  * specs of them, ported the same way. What they use of the rest of the application is a stand-in under
  * pilot/program/src/main/scala/stubs/. Evidence, not product: not aggregated, not published; `pilotCheck` runs it.
  * The copy itself stays out of the repository (.gitignore, the owner's decision of 2026-12-08); its result is
  * docs/s7/evidence/pilot.patch, and without the copy this project has no sources.
  */
lazy val servletPilot = project
  .in(file("pilot/program"))
  .dependsOn(http.jvm(scalaV), servlet.jvm(scalaV), servletTestkit.jvm(scalaV))
  .settings(
    name         := "scala-ee-servlet-pilot",
    scalaVersion := scalaV,
    notPublished,
    libraryDependencies ++= Seq(
      "org.scalatest" %% "scalatest"    % "3.2.19" % Test,
      "org.mockito"    % "mockito-core" % "5.23.0" % Test
    ),
    Test / fork := true,
    Test / javaOptions ++= Seq("-XX:+EnableDynamicAgentLoading", "-Dstdout.encoding=UTF-8")
  )

// The published artifacts (docs/release.md): the core, the API, the container, the test kit, the JSON helpers and the
// CDI integration, for the JVM and Scala.js.
lazy val publishedProjects = Seq(
  "http", "httpJS", "servletApi", "servletApiJS", "servlet", "servletJS",
  "servletTestkit", "servletTestkitJS", "servletJson", "servletJsonJS", "servletCdi", "servletCdiJS"
)

lazy val conformanceCheck  = taskKey[Unit]("The core's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with http-tests/golden/.")
lazy val servletConformanceCheck = taskKey[Unit]("The container's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with servlet-tests/golden/.")
lazy val servletWireCheck  = taskKey[Unit]("The container's wire tests (uploads, forms, sessions, the default servlet) against the JVM's and Node's engines, compared with servlet-tests/wire/.")
lazy val wireCheck         = taskKey[Unit]("The wire tests and the malformed-request corpus against the JVM's and Node's engines, compared with http-tests/wire/.")
lazy val tlsCheck = taskKey[Unit]("S6: the wire server over TLS on the JVM's engine and Node's (JavaScript, WebAssembly), the JVM's TLS client against each, compared with http-tests/tls/.")
lazy val undertowCheck = taskKey[Unit]("S6: the wire tests and the corpus against Undertow 2.4.3's core serving the same routes, every difference from the JVM's engine listed in http-tests/undertow/differences.txt.")
lazy val fuzzCheck = taskKey[Unit]("S6: 20,000 requests mutated from a corpus of valid ones against the JVM's engine (seed 1), into target/s6/fuzz.")
lazy val idleBenchCheck = taskKey[Unit]("S6: B-S6, 10,000 idle kept-alive connections on the JVM, memory, the JVM's engine and Undertow's core (docs/ARCHITECTURE.md 15.2).")
lazy val forbiddenApiCheck = taskKey[Unit]("The forbidden-API scan of the shared code's class files (docs/ARCHITECTURE.md 4.2, 13).")
lazy val sourceScan        = taskKey[Unit]("The source and dependency scan of scala-ee-http (docs/ARCHITECTURE.md 4.1).")
@transient
lazy val benchCheck        = taskKey[Unit]("B-S1 and B-S3 (docs/ARCHITECTURE.md 15.2).")
@transient
lazy val servletBenchCheck = taskKey[Unit]("B-S1's servlet path against Undertow's servlet module (docs/ARCHITECTURE.md 15.2).")
@transient
lazy val servletNodeBenchCheck = taskKey[Unit]("B-S3's servlet path on Node.js against a bare node:http handler (docs/ARCHITECTURE.md 15.2).")
@transient
lazy val servletDirectBenchCheck = taskKey[Unit]("B-S5: direct style on Node.js linked to WebAssembly against contract B (docs/ARCHITECTURE.md 15.2).")

lazy val root = project
  .in(file("."))
  .aggregate((http.projectRefs ++ httpTests.projectRefs ++ servletApi.projectRefs ++ servlet.projectRefs ++
    servletTests.projectRefs ++ servletTestkit.projectRefs ++ servletJson.projectRefs ++ servletCdi.projectRefs ++ servletCdiTests.projectRefs ++ Seq[ProjectReference](httpTestsWasm, servletTestsWasm, servletCdiTestsWasm, httpBench, servletBench))*)
  .settings(
    name := "scala-ee-servlet-root",
    notPublished,
    addCommandAlias("publishAllLocal", publishedProjects.map(_ + "/publishLocal").mkString(";", ";", "")),
    addCommandAlias("publishAllSigned", publishedProjects.map(_ + "/publishSigned").mkString(";", ";", "")),
    addCommandAlias("pilotCheck", "servletPilot/testFull"),
    // S7 (18.2): MiMa and TASTy-MiMa: the self-test, each published module against itself, against SCALA_EE_API_BASELINE.
    ApiCheck.apiCheck := Def.uncached {
      val conv = fileConverter.value
      val log  = streams.value.log
      def files(cp: Classpath): Seq[File] = cp.map(e => conv.toPath(e.data).toFile)
      val tool = files((apiCheckTool / Runtime / fullClasspath).value)
      val _    = (apiFixtureV1 / Compile / compile).value
      val __   = (apiFixtureV2 / Compile / compile).value
      val out  = (ThisBuild / baseDirectory).value / "target" / "s7" / "api"
      // What is not API (the internal packages, the engine's seam, private[http] and the like): api-check/exclusions.txt.
      // The fixture is compared without it, so that the self-test sees every difference.
      val notApi   = ApiCheck.exclusions((ThisBuild / baseDirectory).value / "api-check" / "exclusions.txt")
      val selfTest = ApiCheck.compare(tool, "fixture", (apiFixtureV1 / Compile / classDirectory).value,
        (apiFixtureV2 / Compile / classDirectory).value, files((apiFixtureV1 / Compile / dependencyClasspath).value), Nil, out, log)
      val modules = Seq(
        ("http", (http.jvm(scalaV) / Compile / compile).value, (http.jvm(scalaV) / Compile / classDirectory).value,
          files((http.jvm(scalaV) / Compile / dependencyClasspath).value), (http.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("servlet-api", (servletApi.jvm(scalaV) / Compile / compile).value, (servletApi.jvm(scalaV) / Compile / classDirectory).value,
          files((servletApi.jvm(scalaV) / Compile / dependencyClasspath).value), (servletApi.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("servlet", (servlet.jvm(scalaV) / Compile / compile).value, (servlet.jvm(scalaV) / Compile / classDirectory).value,
          files((servlet.jvm(scalaV) / Compile / dependencyClasspath).value), (servlet.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("servlet-testkit", (servletTestkit.jvm(scalaV) / Compile / compile).value, (servletTestkit.jvm(scalaV) / Compile / classDirectory).value,
          files((servletTestkit.jvm(scalaV) / Compile / dependencyClasspath).value), (servletTestkit.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("servlet-json", (servletJson.jvm(scalaV) / Compile / compile).value, (servletJson.jvm(scalaV) / Compile / classDirectory).value,
          files((servletJson.jvm(scalaV) / Compile / dependencyClasspath).value), (servletJson.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("servlet-cdi", (servletCdi.jvm(scalaV) / Compile / compile).value, (servletCdi.jvm(scalaV) / Compile / classDirectory).value,
          files((servletCdi.jvm(scalaV) / Compile / dependencyClasspath).value), (servletCdi.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq)
      )
      val same     = modules.map { case (n, _, dir, cp, _) => ApiCheck.compare(tool, s"$n-itself", dir, dir, cp, notApi, out, log) }
      // A released JAR without what Reflection's plug-in generates (ApiCheck.withoutGenerated).
      val released = modules.flatMap { case (n, _, dir, cp, prev) =>
        prev.map(f => ApiCheck.compare(tool, s"$n-release", ApiCheck.withoutGenerated(f, out / "baseline" / n), dir, cp, notApi, out, log))
      }
      ApiCheck.report(selfTest, same, released, notApi, scalaVersion.value, out, log)
    },
    conformanceCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (httpTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (httpTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (httpTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (httpTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (httpTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.http.tests.Main",
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        base / "http-tests" / "golden",
        base / "target" / "s1" / "conformance",
        streams.value.log,
        title = "S1 conformance check (docs/ARCHITECTURE.md 18.2, 18.3): the core's program on the in-memory engine, compared with http-tests/golden/"
      )
    },
    servletConformanceCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (servletTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (servletTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (servletTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (servletTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (servletTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.tests.Main",
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        base / "servlet-tests" / "golden",
        base / "target" / "servlet" / "conformance",
        streams.value.log,
        title = "Servlet conformance check (docs/ARCHITECTURE.md 18.2, 18.3): the container's program by chapter of Servlet 6.1 on the in-memory engine, compared with servlet-tests/golden/"
      )
    },
    servletCdiConformanceCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (servletCdiTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (servletCdiTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (servletCdiTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (servletCdiTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (servletCdiTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.cdi.tests.Main",
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        base / "servlet-cdi-tests" / "golden",
        base / "target" / "servlet" / "cdi-conformance",
        streams.value.log,
        title = "Servlet CDI conformance check (docs/ARCHITECTURE.md 12.2, 18.2 S5): the CDI integration's program, compared with servlet-cdi-tests/golden/"
      )
    },
    servletCdiValidateCheck := Def.uncached {
      val log    = streams.value.log
      val result = (servletCdiBroken / cdiValidate).result.value
      val out    = (ThisBuild / baseDirectory).value / "target" / "servlet" / "cdi-validate" / "result.txt"
      result match {
        case Result.Value(problems) => sys.error("servletCdiValidateCheck: cdiValidate of servlet-cdi-broken passed: " + problems.mkString("; "))
        case Result.Inc(inc) =>
          val text     = Incomplete.allExceptions(inc).map(_.getMessage).mkString("\n")
          val expected = Seq("W101 URL pattern '/same' is mapped to servlets", "W104 com.anjunar.scalaee.servlet.cdi.broken.Needs cannot be created")
          IO.write(out, text + "\n")
          val missing = expected.filterNot(text.contains)
          if (missing.nonEmpty) sys.error("servletCdiValidateCheck: cdiValidate failed, but without " + missing.mkString(", ") + "; see " + out)
          log.info(s"[servlet-cdi] cdiValidate of servlet-cdi-broken fails as expected, with W101 and W104 ($out)")
      }
    },
    mapperSnapshot := Def.uncached {
      val base    = (ThisBuild / baseDirectory).value
      val sibling = base.getParentFile / "scala-ee-json-mapper"
      val out     = base / "target" / "mapper-suite"
      val rev     = scala.sys.process.Process(Seq("git", "-C", sibling.getAbsolutePath, "rev-parse", "--short", "HEAD")).!!.trim
      val zip     = out / "snapshot.zip"
      val modules = Seq("json", "json-tests", "mapper", "mapper-validation", "mapper-time", "mapper-tests")
      IO.delete(out / "src")
      IO.createDirectory(out / "src")
      val code = scala.sys.process.Process(Seq("git", "-C", sibling.getAbsolutePath, "archive", "--format=zip", "-o", zip.getAbsolutePath, "HEAD") ++ modules).!
      if (code != 0) sys.error(s"mapperSnapshot: git archive exited with $code")
      IO.unzip(zip, out / "src")
      IO.write(out / "revision.txt", rev + "\n")
      streams.value.log.info(s"[mapper] snapshot of scala-ee-json-mapper $rev in ${out / "src"}")
    },
    mapperSuiteCheck := Def.uncached {
      val _        = (mJsonTests / Compile / fastLinkJS).value
      val jsonDir  = (mJsonTests / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _        = (mTests / Compile / fastLinkJS).value
      val testsDir = (mTests / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base     = (ThisBuild / baseDirectory).value
      val src      = base / "target" / "mapper-suite" / "src"
      val rev      = IO.read(base / "target" / "mapper-suite" / "revision.txt").trim
      val log      = streams.value.log
      Conformance.runNode(Seq("js-wasm" -> jsonDir / "main.mjs"), src / "json-tests" / "golden", base / "target" / "servlet" / "mapper-suite" / "json", log,
        s"S4 (R-S2): Scala EE JSON Mapper $rev, the JSON layer's conformance program on Node.js linked to WebAssembly with JSPI, compared with its golden files")
      Conformance.runNode(Seq("js-wasm" -> testsDir / "main.mjs"), src / "mapper-tests" / "golden", base / "target" / "servlet" / "mapper-suite" / "mapper", log,
        s"S4 (R-S2): Scala EE JSON Mapper $rev, the mapper's conformance program on Node.js linked to WebAssembly with JSPI, compared with its golden files")
    },
    servletCdiCheck := Def.uncached {
      val _      = (servletCdiWasm / Compile / fastLinkJS).value
      val dir    = (servletCdiWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base   = (ThisBuild / baseDirectory).value
      val log    = streams.value.log
      val out    = new StringBuilder
      val code   = scala.sys.process.Process(Seq("node", (dir / "main.mjs").getAbsolutePath))
        .!(scala.sys.process.ProcessLogger(l => out ++= l ++= "\n", l => out ++= "stderr: " ++= l ++= "\n"))
      val lines  = out.toString.linesIterator.toVector
      val golden = base / "servlet-cdi-wasm" / "golden.log"
      IO.write(base / "target" / "servlet" / "cdi-wasm.log", lines.mkString("", "\n", "\n"))
      lines.foreach(l => log.info(s"[cdi] $l"))
      if (code != 0) sys.error(s"servletCdiCheck: node exited with $code")
      if (!golden.exists) {
        if (sys.env.get("SCALA_EE_UPDATE_GOLDEN").exists(_.nonEmpty)) { IO.write(golden, lines.mkString("", "\n", "\n")); log.info("[cdi] golden file written") }
        else sys.error("servletCdiCheck: no golden file servlet-cdi-wasm/golden.log")
      } else if (IO.readLines(golden) != lines) sys.error("servletCdiCheck: the output differs from servlet-cdi-wasm/golden.log (target/servlet/cdi-wasm.log)")
      else log.info("[cdi] result: PASS (identical to servlet-cdi-wasm/golden.log)")
    },
    servletWireCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (servletTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (servletTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (servletTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (servletTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (servletTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      WireCheck.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.tests.Main",
        Seq("node-javascript" -> jsDir / "main.js", "node-wasm" -> wasmDir / "main.mjs"),
        base / "servlet-tests" / "wire",
        base / "target" / "servlet" / "wire",
        streams.value.log,
        direct = Seq("node-wasm-direct" -> wasmDir / "main.mjs"),
        title = "Servlet wire check (docs/ARCHITECTURE.md 18.2 S3, 18.3): uploads within and beyond the limits, forms, sessions and the default servlet over sockets against both engines, compared with servlet-tests/wire/"
      )
    },
    wireCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (httpTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (httpTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (httpTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (httpTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (httpTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      WireCheck.run(
        jvmCp,
        "com.anjunar.scalaee.http.tests.Main",
        Seq("node-javascript" -> jsDir / "main.js", "node-wasm" -> wasmDir / "main.mjs"),
        base / "http-tests" / "wire",
        base / "target" / "s1" / "wire",
        streams.value.log
      )
    },
    fuzzCheck := Def.uncached(Def.taskDyn {
      val out = (ThisBuild / baseDirectory).value / "target" / "s6" / "fuzz"
      IO.delete(out)
      (httpTests.jvm(scalaV) / Compile / runMain).toTask(s" com.anjunar.scalaee.http.tests.Main fuzz 20000 1 ${out.getAbsolutePath}")
    }.value),
    undertowCheck := Def.uncached {
      val conv     = fileConverter.value
      val benchCp  = (httpBench / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val testsCp  = (httpTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val base     = (ThisBuild / baseDirectory).value
      WireCheck.undertow(benchCp, "com.anjunar.scalaee.http.bench.UndertowWireServer", testsCp, "com.anjunar.scalaee.http.tests.Main",
        base / "http-tests" / "wire" / "jvm.log", base / "http-tests" / "undertow" / "differences.txt", base / "target" / "s6" / "undertow", streams.value.log)
    },
    tlsCheck := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (httpTests.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (httpTests.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (httpTests.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (httpTestsWasm / Compile / fastLinkJS).value
      val wasmDir = (httpTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      val dir     = base / "http-tests" / "tls"
      WireCheck.run(
        jvmCp,
        "com.anjunar.scalaee.http.tests.Main",
        Seq("node-javascript" -> jsDir / "main.js", "node-wasm" -> wasmDir / "main.mjs"),
        dir,
        base / "target" / "s6" / "tls",
        streams.value.log,
        title = "S6 TLS check (docs/ARCHITECTURE.md 5.5, 6.2, 6.3): the wire server over TLS on both engines, the JVM's TLS client against each",
        serverMode = Seq("wire-server", "tls", dir.getAbsolutePath),
        clientMode = port => Seq("tls-client", port.toString, dir.getAbsolutePath)
      )
    },
    forbiddenApiCheck := Def.uncached {
      val _    = (http.jvm(scalaV) / Compile / compile).value
      val dir  = (http.jvm(scalaV) / Compile / classDirectory).value
      val base = (ThisBuild / baseDirectory).value
      val platform = (n: String) =>
        n.startsWith("com/anjunar/scalaee/http/internal/jvm/") || n.startsWith("com/anjunar/scalaee/http/internal/Platform") ||
          // S6: the JVM's gzip and its TLS material, both in src/main/scalajvm.
          n.startsWith("com/anjunar/scalaee/http/internal/JvmGzip") || n.startsWith("com/anjunar/scalaee/http/JvmTls")
      ForbiddenApiScan.run(
        dir,
        base / "target" / "s1" / "forbidden-api-scan.txt",
        streams.value.log,
        subject = "scala-ee-http's shared code (JVM row; the JVM's engine and Platform in internal/jvm are platform code, 13)",
        own = "com/anjunar/scalaee/http/",
        // The core's shared code may use the atomics and the concurrent map Scala.js provides (5.6) and java.io's
        // streams and exceptions (7.2); everything else of the list stands.
        exempt = Set("java/util/concurrent/atomic/"),
        allowedPrefixes = Seq("java/io/"),
        skip = platform
      )
      // S2: the Servlet API and the container. They may use the core and Reflection's API (4.1), the atomics and the
      // concurrent map (5.6) and java.io (7.2); everything else of the list stands.
      val _       = (servletApi.jvm(scalaV) / Compile / compile).value
      val apiDir  = (servletApi.jvm(scalaV) / Compile / classDirectory).value
      val _       = (servlet.jvm(scalaV) / Compile / compile).value
      val contDir = (servlet.jvm(scalaV) / Compile / classDirectory).value
      // S5: the test kit, the JSON helpers and the CDI integration, under the same rules; they may also use scala-ee-json
      // and CDI's API (4.1).
      val _       = (servletTestkit.jvm(scalaV) / Compile / compile).value
      val kitDir  = (servletTestkit.jvm(scalaV) / Compile / classDirectory).value
      val _       = (servletJson.jvm(scalaV) / Compile / compile).value
      val jsonDir = (servletJson.jvm(scalaV) / Compile / classDirectory).value
      val _       = (servletCdi.jvm(scalaV) / Compile / compile).value
      val cdiDir  = (servletCdi.jvm(scalaV) / Compile / classDirectory).value
      val log     = streams.value.log
      for ((label, d) <- Seq("servlet-api" -> apiDir, "servlet" -> contDir, "servlet-testkit" -> kitDir, "servlet-json" -> jsonDir, "servlet-cdi" -> cdiDir))
        ForbiddenApiScan.run(
          d,
          base / "target" / "s2" / s"forbidden-api-scan-$label.txt",
          log,
          subject = s"scala-ee-$label (JVM row)",
          own = "com/anjunar/scalaee/servlet/",
          exempt = Set("java/util/concurrent/atomic/"),
          allowedPrefixes = Seq("java/io/", "com/anjunar/scalaee/http/", "com/anjunar/scalaee/reflection/", "com/anjunar/scalaee/json/", "com/anjunar/scalaee/cdi/"),
          // S3: the container's one piece of platform code, the temporary files of multipart and `Part.write` (8.8, 13).
          // XR-RS1: the CDI module's one piece of platform code, the image builder's property (12.2).
          skip = n => n.startsWith("com/anjunar/scalaee/servlet/container/internal/MultipartPlatform") ||
            n.startsWith("com/anjunar/scalaee/servlet/cdi/internal/StartupPlatform")
        )
    },
    sourceScan := Def.uncached {
      val base = (ThisBuild / baseDirectory).value
      val fc   = fileConverter.value
      SourceScan.run(
        Seq(base / "http" / "src" / "main" / "scala"),
        (http.jvm(scalaV) / Compile / dependencyClasspath).value.map(e => fc.toPath(e.data).toFile),
        (http.js(scalaV) / Compile / dependencyClasspath).value.map(e => fc.toPath(e.data).toFile),
        base / "target" / "s1" / "source-scan.txt",
        streams.value.log
      )
    },
    // B-S1 and B-S3 (15.2): http-bench's BenchMain against the optimised Scala.js programs. About 7 minutes; the
    // results go to target/s1/bench, and the task fails when a budget is missed.
    benchCheck := Def.taskDyn {
      val _       = (httpTests.js(scalaV) / Compile / fullLinkJS).value
      val jsDir   = (httpTests.js(scalaV) / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (httpTestsWasm / Compile / fullLinkJS).value
      val wasmDir = (httpTestsWasm / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      val args    = Seq(base / "target" / "s1" / "bench", jsDir / "main.js", wasmDir / "main.mjs", base / "http-bench" / "src" / "main" / "node" / "bare.mjs")
      (httpBench / Compile / run).toTask(" all " + args.map(_.getAbsolutePath).mkString(" "))
    }.value,
    // B-S6 (S6): about a minute; the results go to target/s6/bench.
    idleBenchCheck := Def.uncached(Def.taskDyn {
      val base = (ThisBuild / baseDirectory).value
      (httpBench / Compile / run).toTask(" idle " + (base / "target" / "s6" / "bench").getAbsolutePath + " 10000")
    }.value),
    // S2's half of B-S1 (15.2): about 2 minutes; the results go to target/s2/bench.
    servletBenchCheck := Def.taskDyn {
      val base = (ThisBuild / baseDirectory).value
      (servletBench / Compile / run).toTask(" all " + (base / "target" / "s2" / "bench").getAbsolutePath)
    }.value,
    // S3's half of B-S3 (15.2): the servlet path on Node.js against a bare node:http handler, the core alone beside it.
    // About 5 minutes; the results go to target/servlet/bench.
    servletNodeBenchCheck := Def.taskDyn {
      val _        = (servletTests.js(scalaV) / Compile / fullLinkJS).value
      val jsDir    = (servletTests.js(scalaV) / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val _        = (servletTestsWasm / Compile / fullLinkJS).value
      val wasmDir  = (servletTestsWasm / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val _        = (httpTests.js(scalaV) / Compile / fullLinkJS).value
      val coreJs   = (httpTests.js(scalaV) / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val _        = (httpTestsWasm / Compile / fullLinkJS).value
      val coreWasm = (httpTestsWasm / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val base     = (ThisBuild / baseDirectory).value
      val args     = Seq(base / "target" / "servlet" / "bench", jsDir / "main.js", wasmDir / "main.mjs",
        base / "http-bench" / "src" / "main" / "node" / "bare.mjs", coreJs / "main.js", coreWasm / "main.mjs")
      (servletBench / Compile / run).toTask(" node " + args.map(_.getAbsolutePath).mkString(" "))
    }.value,
    // S4's B-S5 (15.2): the servlet path on Node.js linked to WebAssembly, contract B against direct style with a turn
    // and with one suspension per request. About 4 minutes; the results go to target/servlet/bench.
    servletDirectBenchCheck := Def.taskDyn {
      val _       = (servletTestsWasm / Compile / fullLinkJS).value
      val wasmDir = (servletTestsWasm / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      val args    = Seq(base / "target" / "servlet" / "bench", wasmDir / "main.mjs")
      (servletBench / Compile / run).toTask(" direct " + args.map(_.getAbsolutePath).mkString(" "))
    }.value
  )
