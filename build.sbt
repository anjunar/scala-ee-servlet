// Scala EE Servlet (docs/ARCHITECTURE.md 4.4). Phase S1 (18.2): the HTTP core `scala-ee-http`.
//
// Layout
//   http         scala-ee-http (4.1): the exchange, headers, cookies, receiver and sender, sessions, handlers, the
//                in-memory engine (shared), the JVM's engine (scalajvm) and Node's engine (scalajs). Depends on the Scala
//                library only.
//   http-tests   the core's test programs, not published: the conformance program on the in-memory engine (identical
//                on HotSpot, a native image, Node.js linked to JavaScript and to WebAssembly), the wire server the wire
//                check talks to over sockets, and the wire client with the malformed-request corpus (JVM).
//   http-bench   B-S1 against Undertow 2.4.3 and B-S3 on Node.js (15.2), HotSpot only.
//   s0/          the survey's proof of concept, a build of its own; untouched.
//
// Checks (all uncached, so that each run runs):
//   conformanceCheck   the conformance program on four targets against http-tests/golden/ (SCALA_EE_SKIP_NATIVE_IMAGE=1
//                      skips the native image; SCALA_EE_UPDATE_GOLDEN=1 writes missing golden files)
//   wireCheck          the wire tests and the corpus against both engines, compared with http-tests/wire/
//   forbiddenApiCheck  the class files of the shared code (4.2, 13)
//   sourceScan         the sources of the shared code and the dependencies (4.1)

import org.scalajs.linker.interface.{ESVersion, ModuleKind, OutputPatterns}

lazy val scalaV = "3.9.0"

ThisBuild / organization := "com.anjunar"
ThisBuild / version      := "1.0.0-SNAPSHOT"
ThisBuild / scalaVersion := scalaV
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")
ThisBuild / licenses     := Seq("MIT" -> url("https://opensource.org/licenses/MIT"))

lazy val notPublished = Seq(publish / skip := true)

/** Node.js on the JavaScript backend: CommonJS, so that `@JSImport("node:http")` and its siblings link. */
lazy val nodeLinking = Seq(scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)))

/** Scala.js on WebAssembly: an ES module, a single module, `.mjs` so that Node reads it as one. */
lazy val wasmLinking = Seq(
  scalaJSUseMainModuleInitializer := true,
  scalaJSLinkerConfig ~= (_.withExperimentalUseWebAssembly(true)
    .withModuleKind(ModuleKind.ESModule)
    .withESFeatures(_.withESVersion(ESVersion.ES2022))
    .withOutputPatterns(OutputPatterns.fromJSFile("%s.mjs")))
)

lazy val http = projectMatrix
  .in(file("http"))
  .withId("http")
  .settings(name := "scala-ee-http")
  .jvmPlatform(scalaVersions = Seq(scalaV))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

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

lazy val conformanceCheck  = taskKey[Unit]("The core's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with http-tests/golden/.")
lazy val wireCheck         = taskKey[Unit]("The wire tests and the malformed-request corpus against the JVM's and Node's engines, compared with http-tests/wire/.")
lazy val forbiddenApiCheck = taskKey[Unit]("The forbidden-API scan of the shared code's class files (docs/ARCHITECTURE.md 4.2, 13).")
lazy val sourceScan        = taskKey[Unit]("The source and dependency scan of scala-ee-http (docs/ARCHITECTURE.md 4.1).")
@transient
lazy val benchCheck        = taskKey[Unit]("B-S1 and B-S3 (docs/ARCHITECTURE.md 15.2).")

lazy val root = project
  .in(file("."))
  .aggregate((http.projectRefs ++ httpTests.projectRefs ++ Seq[ProjectReference](httpTestsWasm, httpBench))*)
  .settings(
    name := "scala-ee-servlet",
    notPublished,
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
    forbiddenApiCheck := Def.uncached {
      val _    = (http.jvm(scalaV) / Compile / compile).value
      val dir  = (http.jvm(scalaV) / Compile / classDirectory).value
      val base = (ThisBuild / baseDirectory).value
      val platform = (n: String) =>
        n.startsWith("com/anjunar/scalaee/http/internal/jvm/") || n.startsWith("com/anjunar/scalaee/http/internal/Platform")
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
    }.value
  )
