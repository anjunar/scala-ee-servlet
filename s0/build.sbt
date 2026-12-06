// Scala EE Servlet, S0: the survey's proof of concept of docs/ARCHITECTURE.md 18.1. Throwaway code: its results revise
// the architecture document; nothing here is published or kept as product code.
//
// Layout
//   core        S0's HTTP core (5), its in-memory engine (6.4) and a container reduced to what the experiments use (8 to
//               10). JVM and Scala.js; the JVM engine (6.2) in scalajvm, Node's engine (6.3) in scalajs.
//   exp1        experiment 1: one conformance program on the in-memory engine; HotSpot, native image, Node.js linked
//               to JavaScript, and exp1-wasm, the same program linked to WebAssembly (exp1Check).
//
// Consumes Scala EE Reflection 1.0.0 and Scala EE CDI 1.0.0-SNAPSHOT from the local Ivy repository.

import org.scalajs.linker.interface.{ESVersion, ModuleKind, OutputPatterns}

lazy val scalaV = "3.9.0"

ThisBuild / organization := "com.anjunar"
ThisBuild / version      := "0.0.0-S0"
ThisBuild / scalaVersion := scalaV
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")

lazy val notPublished = Seq(publish / skip := true)

/** Node.js on the JavaScript backend: CommonJS, so that `@JSImport("node:http")` and its siblings link. */
lazy val nodeLinking = Seq(scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)))

/** Scala.js on WebAssembly: an ES module, a single module, `.mjs` so that Node reads it as one; JSPI for js.await. */
lazy val wasmLinking = Seq(
  scalaJSUseMainModuleInitializer := true,
  scalaJSLinkerConfig ~= (_.withExperimentalUseWebAssembly(true)
    .withModuleKind(ModuleKind.ESModule)
    .withESFeatures(_.withESVersion(ESVersion.ES2022))
    .withOutputPatterns(OutputPatterns.fromJSFile("%s.mjs"))
    .withWasmFeatures(_.withUseJSPI(true)))
)

lazy val core = projectMatrix
  .in(file("core"))
  .withId("core")
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name := "s0-core",
    notPublished,
    // Only the classes that carry @reflect: the annotation classes of 11.2.
    reflectionScope := ReflectionScope.Annotated
  )
  .jvmPlatform(scalaVersions = Seq(scalaV))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

lazy val exp1 = projectMatrix
  .in(file("exp1"))
  .withId("exp1")
  .dependsOn(core)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp1",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp1.Main")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true, run / javaOptions += "-Dstdout.encoding=UTF-8"))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking :+ (scalaJSUseMainModuleInitializer := true))

lazy val exp1Wasm = project
  .in(file("exp1-wasm"))
  .dependsOn(exp1.js(scalaV))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp1-wasm",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp1.Main"),
    wasmLinking
  )

/** Experiment 2 on HotSpot and as a native image: the JVM engine on sockets, plain and TLS, on virtual threads. */
lazy val exp2 = project
  .in(file("exp2"))
  .dependsOn(core.jvm(scalaV))
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp2",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp2.Main"),
    run / fork          := true
  )

/** Experiment 2 on HotSpot only: the malformed-request corpus and B-S1 against Undertow and the JDK's server. */
lazy val exp2Bench = project
  .in(file("exp2-bench"))
  .dependsOn(exp2)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp2-bench",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "io.undertow"     % "undertow-core"        % "2.4.3.Final",
      "io.undertow.ee"  % "undertow-servlet"     % "2.0.2.Final",
      "jakarta.servlet" % "jakarta.servlet-api"  % "6.1.0"
    ),
    run / fork        := true,
    run / javaOptions ++= Seq("-Xms1g", "-Xmx1g")
  )

/** Experiment 3 on Node.js linked to JavaScript: Node's engine on `node:http`. */
lazy val exp3 = project
  .in(file("exp3"))
  .dependsOn(core.js(scalaV))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp3",
    notPublished,
    reflectionScope                 := ReflectionScope.Annotated,
    scalaJSUseMainModuleInitializer := true,
    nodeLinking
  )

/** The same program linked to WebAssembly. */
lazy val exp3Wasm = project
  .in(file("exp3-wasm"))
  .dependsOn(exp3)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name := "s0-exp3-wasm",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp3.Main"),
    wasmLinking
  )

/** Experiment 4: direct style on Node.js, linked to WebAssembly only (an orphan js.await does not link to JavaScript). */
lazy val exp4 = project
  .in(file("exp4"))
  .dependsOn(exp3)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name                := "s0-exp4",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp4.Main"),
    wasmLinking
  )

// Experiment 4, part two: the siblings' own programs on WebAssembly with JSPI (A-S3), compiled here from their sources
// in the sibling repositories (read only) against their published artifacts, linked to JavaScript as the control and to
// WebAssembly. Not aggregated: exp4Siblings builds them.

/** Source directories of a sibling repository next to scala-ee-servlet. */
def siblingSources(repo: String, dirs: String*): Setting[?] =
  Compile / unmanagedSourceDirectories := dirs.map(d => (ThisBuild / baseDirectory).value.getParentFile.getParentFile / repo / d)

lazy val reflectionDomain = project
  .in(file("exp4-siblings/reflection-domain"))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(name := "s0-reflection-domain", notPublished, siblingSources("scala-ee-reflection", "ap0/domain/src/main/scala"))

lazy val reflectionDump = project
  .in(file("exp4-siblings/reflection-dump"))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "s0-reflection-dump",
    notPublished,
    siblingSources("scala-ee-reflection", "ap0/registry-dump/src/main/scala", "ap0/registry-dump/src/main/scalajs"),
    libraryDependencies += "com.anjunar" %% "scala-ee-reflection-api" % "1.0.0"
  )

/** Reflection's link check of its phase 3 (registry, dispatchers, proxies, the whole registry dump). */
lazy val reflectionLinkCheck = project
  .in(file("exp4-siblings/reflection-link-check"))
  .dependsOn(reflectionDomain, reflectionDump)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name := "s0-reflection-link-check",
    notPublished,
    siblingSources("scala-ee-reflection", "ap0/link-check/src/main/scala"),
    scalaJSUseMainModuleInitializer := true,
    Compile / mainClass             := Some("link.Main")
  )

lazy val reflectionLinkCheckWasm = project
  .in(file("exp4-siblings/reflection-link-check-wasm"))
  .dependsOn(reflectionLinkCheck)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(name := "s0-reflection-link-check-wasm", notPublished, Compile / mainClass := Some("link.Main"), wasmLinking)

/** CDI's test program (conformance, negative and test-kit suites), whose expected output on Node.js is expected-js.txt. */
lazy val cdiTests = project
  .in(file("exp4-siblings/cdi-tests"))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(ScalaEeCdiPlugin.signatureSkeletons)
  .settings(
    name := "s0-cdi-tests",
    notPublished,
    siblingSources("scala-ee-cdi", "scala-ee-cdi-tests/src/main/scala", "scala-ee-cdi-tests/src/main/scalajs"),
    libraryDependencies ++= Seq("api", "runtime", "testkit").map(m => "com.anjunar" %% s"scala-ee-cdi-$m" % "1.0.0-SNAPSHOT"),
    scalaJSUseMainModuleInitializer := true,
    Compile / mainClass             := Some("com.anjunar.scalaee.cdi.tests.Suite")
  )

lazy val cdiTestsWasm = project
  .in(file("exp4-siblings/cdi-tests-wasm"))
  .dependsOn(cdiTests)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(ScalaEeCdiPlugin.signatureSkeletons)
  .settings(name := "s0-cdi-tests-wasm", notPublished, Compile / mainClass := Some("com.anjunar.scalaee.cdi.tests.Suite"), wasmLinking)

lazy val exp4Siblings = taskKey[Unit]("Experiment 4: Reflection's link check and CDI's test program on Node.js, JavaScript and WebAssembly.")

/** Experiments 5 and 6: request-bound state and CDI, the web module's integration of 12.2 written against scala-ee-cdi
  * 1.0.0-SNAPSHOT as built. One program on HotSpot, as a native image and on Node.js linked to JavaScript; exp5-6-wasm
  * links it to WebAssembly with JSPI and adds the direct-style scenarios.
  */
lazy val exp56 = projectMatrix
  .in(file("exp5-6"))
  .withId("exp56")
  .dependsOn(core)
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name                := "s0-exp56",
    notPublished,
    reflectionScope     := ReflectionScope.All,
    cdiApplication      := true,
    // The container on the compile class path, as CDI's own Scala.js rows have it (they depend on its runtime module):
    // Scala.js links Compile's class path, which lacks a Runtime dependency.
    libraryDependencies ~= (_.map(m => if (m.name == "scala-ee-cdi-runtime") m.withConfigurations(None) else m)),
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp56.Main")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking :+ (scalaJSUseMainModuleInitializer := true))

lazy val exp56Wasm = project
  .in(file("exp5-6-wasm"))
  .dependsOn(exp56.js(scalaV), exp4)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(ScalaEeCdiPlugin.signatureSkeletons)
  .settings(
    name                := "s0-exp56-wasm",
    notPublished,
    reflectionScope     := ReflectionScope.Annotated,
    Compile / mainClass := Some("com.anjunar.scalaee.servlet.s0.exp56.WasmMain"),
    wasmLinking
  )

lazy val exp56Check = taskKey[Unit]("Experiments 5 and 6 on HotSpot, Node.js (JavaScript, WebAssembly with JSPI) and as a native image, compared with exp5-6/golden/.")

// ---------------------------------------------------------------------------------------------------------------------
// Checks

lazy val exp3Check = taskKey[Unit]("Experiment 3 on Node.js, JavaScript and WebAssembly, compared with exp3/golden/.")
lazy val exp4Check = taskKey[Unit]("Experiment 4 on Node.js, WebAssembly with JSPI, compared with exp4/golden/.")

lazy val exp1Check = taskKey[Unit]("Experiment 1 on HotSpot, Node.js (JavaScript, WebAssembly) and as a native image, compared with exp1/golden/.")
lazy val exp2Check = taskKey[Unit]("Experiment 2's engine program on HotSpot and as a native image, compared with exp2/golden/.")

lazy val root = project
  .in(file("."))
  .aggregate((core.projectRefs ++ exp1.projectRefs ++ exp56.projectRefs ++ Seq[ProjectReference](exp1Wasm, exp2, exp2Bench, exp3, exp3Wasm, exp4, exp56Wasm))*)
  .settings(
    exp56Check := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (exp56.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (exp56.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (exp56.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (exp56Wasm / Compile / fastLinkJS).value
      val wasmDir = (exp56Wasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.s0.exp56.Main",
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        base / "exp5-6" / "golden",
        base / "target" / "s0" / "exp5-6",
        streams.value.log,
        title = "S0 experiments 5 and 6 (docs/ARCHITECTURE.md 18.1): request-bound state and CDI on four targets, compared with exp5-6/golden/"
      )
    },
    exp4Siblings := Def.uncached {
      val log  = streams.value.log
      val base = (ThisBuild / baseDirectory).value
      val out  = base / "target" / "s0" / "exp4"
      val _    = (cdiTests / Compile / fastLinkJS).value
      val cdiJs = (cdiTests / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _    = (cdiTestsWasm / Compile / fastLinkJS).value
      val cdiWasm = (cdiTestsWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _    = (reflectionLinkCheck / Compile / fastLinkJS).value
      val reflJs = (reflectionLinkCheck / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _    = (reflectionLinkCheckWasm / Compile / fastLinkJS).value
      val reflWasm = (reflectionLinkCheckWasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val cdiRepo = base.getParentFile.getParentFile / "scala-ee-cdi"
      val results = Seq(
        scala.util.Try(Conformance.runSibling("cdi-tests", Seq("js-javascript" -> cdiJs / "main.js", "js-wasm" -> cdiWasm / "main.mjs"),
          l => l.matches("^(S|N|K|T) .*"), Some(cdiRepo / "scala-ee-cdi-tests" / "expected-js.txt"), out, log)),
        scala.util.Try(Conformance.runSibling("reflection-link-check", Seq("js-javascript" -> reflJs / "main.js", "js-wasm" -> reflWasm / "main.mjs"),
          _ => true, None, out, log))
      )
      val lines = results.flatMap(_.fold(e => Seq(s"FAILED: ${e.getMessage}"), identity))
      IO.write(out / "siblings-summary.txt", (Seq("S0 experiment 4, part two: the siblings' programs on Node.js, JavaScript and WebAssembly with JSPI") ++ lines).mkString("", "\n", "\n"))
      results.foreach(_.get)
    },
    exp4Check := Def.uncached {
      val _       = (exp4 / Compile / fastLinkJS).value
      val wasmDir = (exp4 / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.runNode(
        Seq("js-wasm" -> wasmDir / "main.mjs"),
        base / "exp4" / "golden",
        base / "target" / "s0" / "exp4",
        streams.value.log,
        title = "S0 experiment 4 (docs/ARCHITECTURE.md 18.1): direct style on Node.js, WebAssembly with JSPI, compared with exp4/golden/"
      )
    },
    exp3Check := Def.uncached {
      val _       = (exp3 / Compile / fastLinkJS).value
      val jsDir   = (exp3 / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (exp3Wasm / Compile / fastLinkJS).value
      val wasmDir = (exp3Wasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val base    = (ThisBuild / baseDirectory).value
      Conformance.runNode(
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        base / "exp3" / "golden",
        base / "target" / "s0" / "exp3",
        streams.value.log,
        title = "S0 experiment 3 (docs/ARCHITECTURE.md 18.1): Node's engine, linked to JavaScript and to WebAssembly, compared with exp3/golden/"
      )
    },
    exp2Check := Def.uncached {
      val conv  = fileConverter.value
      val jvmCp = (exp2 / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val base  = (ThisBuild / baseDirectory).value
      val out   = base / "target" / "s0" / "exp2"
      val ks    = out / "keystore.p12"
      IO.createDirectory(out)
      if (!ks.exists) {
        // A self-signed certificate for the TLS scenario; test material only, regenerated when missing.
        val keytool = file(sys.props("java.home")) / "bin" / "keytool"
        val code = scala.sys.process.Process(Seq(keytool.getAbsolutePath, "-genkeypair", "-alias", "s0", "-keyalg", "EC",
          "-groupname", "secp256r1", "-dname", "CN=localhost", "-validity", "3650", "-storetype", "PKCS12",
          "-keystore", ks.getAbsolutePath, "-storepass", "s0-test-only", "-keypass", "s0-test-only",
          "-ext", "SAN=dns:localhost,ip:127.0.0.1")).!
        if (code != 0) sys.error("keytool failed")
      }
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.s0.exp2.Main",
        Nil,
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        base / "exp2" / "golden",
        out,
        streams.value.log,
        title = "S0 experiment 2 (docs/ARCHITECTURE.md 18.1): the JVM engine on HotSpot and as a native image, compared with exp2/golden/"
      )
    },
    name := "s0",
    notPublished,
    exp1Check := Def.uncached {
      val conv    = fileConverter.value
      val jvmCp   = (exp1.jvm(scalaV) / Runtime / fullClasspath).value.map(e => conv.toPath(e.data).toFile)
      val _       = (exp1.js(scalaV) / Compile / fastLinkJS).value
      val jsDir   = (exp1.js(scalaV) / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      val _       = (exp1Wasm / Compile / fastLinkJS).value
      val wasmDir = (exp1Wasm / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      Conformance.run(
        jvmCp,
        "com.anjunar.scalaee.servlet.s0.exp1.Main",
        Seq("js-javascript" -> jsDir / "main.js", "js-wasm" -> wasmDir / "main.mjs"),
        sys.env.get("SCALA_EE_SKIP_NATIVE_IMAGE").isEmpty,
        (ThisBuild / baseDirectory).value / "exp1" / "golden",
        (ThisBuild / baseDirectory).value / "target" / "s0" / "exp1",
        streams.value.log,
        title = "S0 experiment 1 (docs/ARCHITECTURE.md 18.1): one program on four targets, its log per scenario compared with exp1/golden/"
      )
    }
  )
