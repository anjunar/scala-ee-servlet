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
//                Node.js against a bare node:http handler.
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
  .jvmPlatform(scalaVersions = Seq(scalaV))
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

/** The container's test programs (18.2 S2), not published: the conformance program by chapter of the specification on
  * the in-memory engine, the deployment problems as negative tests, the start probe of B-S2 and the allocation probe of
  * B-S4. Its discovered classes carry the annotations of 11.2, so it enables Reflection's plugin as an application does.
  */
lazy val servletTests = projectMatrix
  .in(file("servlet-tests"))
  .withId("servletTests")
  .dependsOn(servlet)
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

lazy val conformanceCheck  = taskKey[Unit]("The core's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with http-tests/golden/.")
lazy val servletConformanceCheck = taskKey[Unit]("The container's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly), compared with servlet-tests/golden/.")
lazy val servletWireCheck  = taskKey[Unit]("The container's wire tests (uploads, forms, sessions, the default servlet) against the JVM's and Node's engines, compared with servlet-tests/wire/.")
lazy val wireCheck         = taskKey[Unit]("The wire tests and the malformed-request corpus against the JVM's and Node's engines, compared with http-tests/wire/.")
lazy val forbiddenApiCheck = taskKey[Unit]("The forbidden-API scan of the shared code's class files (docs/ARCHITECTURE.md 4.2, 13).")
lazy val sourceScan        = taskKey[Unit]("The source and dependency scan of scala-ee-http (docs/ARCHITECTURE.md 4.1).")
@transient
lazy val benchCheck        = taskKey[Unit]("B-S1 and B-S3 (docs/ARCHITECTURE.md 15.2).")
@transient
lazy val servletBenchCheck = taskKey[Unit]("B-S1's servlet path against Undertow's servlet module (docs/ARCHITECTURE.md 15.2).")
@transient
lazy val servletNodeBenchCheck = taskKey[Unit]("B-S3's servlet path on Node.js against a bare node:http handler (docs/ARCHITECTURE.md 15.2).")

lazy val root = project
  .in(file("."))
  .aggregate((http.projectRefs ++ httpTests.projectRefs ++ servletApi.projectRefs ++ servlet.projectRefs ++
    servletTests.projectRefs ++ Seq[ProjectReference](httpTestsWasm, servletTestsWasm, httpBench, servletBench))*)
  .settings(
    name := "scala-ee-servlet-root",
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
      // S2: the Servlet API and the container. They may use the core and Reflection's API (4.1), the atomics and the
      // concurrent map (5.6) and java.io (7.2); everything else of the list stands.
      val _       = (servletApi.jvm(scalaV) / Compile / compile).value
      val apiDir  = (servletApi.jvm(scalaV) / Compile / classDirectory).value
      val _       = (servlet.jvm(scalaV) / Compile / compile).value
      val contDir = (servlet.jvm(scalaV) / Compile / classDirectory).value
      val log     = streams.value.log
      for ((label, d) <- Seq("servlet-api" -> apiDir, "servlet" -> contDir))
        ForbiddenApiScan.run(
          d,
          base / "target" / "s2" / s"forbidden-api-scan-$label.txt",
          log,
          subject = s"scala-ee-$label (JVM row)",
          own = "com/anjunar/scalaee/servlet/",
          exempt = Set("java/util/concurrent/atomic/"),
          allowedPrefixes = Seq("java/io/", "com/anjunar/scalaee/http/", "com/anjunar/scalaee/reflection/"),
          // S3: the container's one piece of platform code, the temporary files of multipart and `Part.write` (8.8, 13).
          skip = _.startsWith("com/anjunar/scalaee/servlet/container/internal/MultipartPlatform")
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
    }.value
  )
