package com.anjunar.scalaee.servlet.bench

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.{HttpServer, ServerOptions}
import com.anjunar.scalaee.http.bench.{BenchMain, Load}
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

/** Our servlet for B-S1's servlet path: what the application's servlets do, in the smallest form (S0's `JakartaHello`). */
final class Hello extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write("Hello, World!")

/** The same servlet against the Jakarta API, for Undertow's servlet module. */
final class JakartaHello extends jakarta.servlet.http.HttpServlet:
  override def doGet(req: jakarta.servlet.http.HttpServletRequest, resp: jakarta.servlet.http.HttpServletResponse): Unit =
    resp.setContentType("text/plain")
    resp.getWriter.write("Hello, World!")

/** S2's half of B-S1 (docs/ARCHITECTURE.md 15.2): a 13-byte servlet response over kept-alive connections, the container
  * on the JVM's engine against Undertow's servlet module (`io.undertow.ee:undertow-servlet`, as in S0). Servers in JVMs of
  * their own, the load from this JVM, as S1's `BenchMain` does; the budget is judged on the first round.
  *
  * `all <dir>` writes `b-s1-servlet.md` and `budgets.txt` and exits with 1 when the budget is missed.
  */
object ServletBench:
  def main(args: Array[String]): Unit =
    args.toList match
      case "serve" :: "scala-ee-servlet" :: Nil => serveOurs()
      case "serve" :: "undertow-servlet" :: Nil => serveUndertow()
      case "all" :: dir :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        val ok = bench(out)
        System.exit(if ok then 0 else 1)
      case "node" :: dir :: js :: wasm :: bare :: coreJs :: coreWasm :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        val ok = benchNode(out, js, wasm, bare, coreJs, coreWasm)
        System.exit(if ok then 0 else 1)
      case "direct" :: dir :: wasm :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        val ok = benchDirect(out, wasm)
        System.exit(if ok then 0 else 1)
      case _ =>
        System.err.println("usage: serve scala-ee-servlet | serve undertow-servlet | all <dir> | node <dir> <servlet main.js> <servlet main.mjs> <bare.mjs> <core main.js> <core main.mjs> | direct <dir> <servlet main.mjs>")
        System.exit(2)

  /** S3's half of B-S3 (docs/ARCHITECTURE.md 15.2): the servlet path on Node.js, linked to JavaScript and to WebAssembly,
    * against a bare `node:http` handler; the core alone beside it, from the same run, to tell the container's share.
    * Writes `b-s3-servlet.md` and `budgets-node.txt`; the floor is 0.65 of the bare handler on the first round.
    */
  private def benchNode(dir: Path, js: String, wasm: String, bare: String, coreJs: String, coreWasm: String): Boolean =
    val warmup  = sys.env.get("S1_BENCH_WARMUP").map(_.toInt).getOrElse(8)
    val seconds = sys.env.get("S1_BENCH_SECONDS").map(_.toInt).getOrElse(12)
    val servers = Seq(
      "node-http"             -> Seq("node", bare, "hello"),
      "scala-ee-http-js"      -> Seq("node", coreJs, "bench-server"),
      "scala-ee-servlet-js"   -> Seq("node", js, "bench-server"),
      "scala-ee-http-wasm"    -> Seq("node", coreWasm, "bench-server"),
      "scala-ee-servlet-wasm" -> Seq("node", wasm, "bench-server")
    )
    val node    = new String(new ProcessBuilder("node", "--version").redirectErrorStream(true).start().getInputStream.readAllBytes(), UTF_8).trim
    val rounds  = Seq(64, 64, 4)
    val lines   = mutable.ArrayBuffer.empty[String]
    val results = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    log("# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler")
    log("")
    log(s"Node.js $node, ${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; load from a JVM on the " +
      s"same machine; warm-up $warmup s, measured $seconds s; rounds with ${rounds.mkString(", ")} connections. The Scala.js programs " +
      "are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios " +
      "are judged on the first round, as in S1 (15.2).")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; (kind, command) <- servers do
      val child = new BenchMain.Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-22s ${r.show}")
      finally child.stop()
    log("```")
    def ratio(round: Int, kind: String): Double = results((round, kind)).rps / results((round, "node-http")).rps
    val jsRatio   = ratio(0, "scala-ee-servlet-js")
    val wasmRatio = ratio(0, "scala-ee-servlet-wasm")
    val errors    = results.values.forall(_.errors == 0)
    val ok        = jsRatio >= 0.65 && wasmRatio >= 0.65
    log("")
    log(f"Round 1: the servlet path $jsRatio%.3f of node:http on JavaScript and $wasmRatio%.3f on WebAssembly; the core alone " +
      f"${ratio(0, "scala-ee-http-js")}%.3f and ${ratio(0, "scala-ee-http-wasm")}%.3f. The servlet path is " +
      f"${results((0, "scala-ee-servlet-js")).rps / results((0, "scala-ee-http-js")).rps}%.3f of its core on JavaScript and " +
      f"${results((0, "scala-ee-servlet-wasm")).rps / results((0, "scala-ee-http-wasm")).rps}%.3f on WebAssembly.")
    log(f"Round 2: ${ratio(1, "scala-ee-servlet-js")}%.3f and ${ratio(1, "scala-ee-servlet-wasm")}%.3f; round 3 (4 connections): " +
      f"${ratio(2, "scala-ee-servlet-js")}%.3f and ${ratio(2, "scala-ee-servlet-wasm")}%.3f.")
    Files.writeString(dir.resolve("b-s3-servlet.md"), lines.mkString("", "\n", "\n"), UTF_8)
    val budgets = Seq(
      f"B-S3 servlet path throughput: $jsRatio%.3f (JavaScript), $wasmRatio%.3f (WebAssembly) of node:http (floor 0.65): ${if ok then "within" else "MISSED"}",
      s"B-S3 servlet path errors: ${if errors then "none" else "SOME"}",
      if ok && errors then "result: PASS" else "result: FAIL"
    )
    Files.writeString(dir.resolve("budgets-node.txt"), budgets.mkString("", "\n", "\n"), UTF_8)
    budgets.foreach(println)
    ok && errors

  /** S4's B-S5 (docs/ARCHITECTURE.md 15.2): the servlet path on Node.js linked to WebAssembly with JSPI, under direct
    * style with a turn per request (`turn`) and with one suspension per request (`direct`), against the same servlet
    * under contract B without a turn (`b`). Writes `b-s5.md` and `budgets-direct.txt`; the budget, the turn and one
    * suspension at most 15 % below contract B, is judged on the first round.
    */
  private def benchDirect(dir: Path, wasm: String): Boolean =
    val warmup  = sys.env.get("S1_BENCH_WARMUP").map(_.toInt).getOrElse(8)
    val seconds = sys.env.get("S1_BENCH_SECONDS").map(_.toInt).getOrElse(12)
    val servers = Seq(
      "servlet-wasm-b"      -> Seq("node", wasm, "bench-server"),
      "servlet-wasm-turn"   -> Seq("node", wasm, "bench-server", "turn"),
      "servlet-wasm-direct" -> Seq("node", wasm, "bench-server", "direct")
    )
    val node    = new String(new ProcessBuilder("node", "--version").redirectErrorStream(true).start().getInputStream.readAllBytes(), UTF_8).trim
    val rounds  = Seq(64, 64, 4)
    val lines   = mutable.ArrayBuffer.empty[String]
    val results = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    log("# S4: B-S5, the servlet path on Node.js linked to WebAssembly with JSPI: contract B against direct style")
    log("")
    log(s"Node.js $node, ${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; load from a JVM on the " +
      s"same machine; warm-up $warmup s, measured $seconds s; rounds with ${rounds.mkString(", ")} connections; one program linked with " +
      "fullLinkJS. A 13-byte text/plain servlet response over kept-alive connections. `servlet-wasm-b` is contract B without a turn " +
      "of its own; `servlet-wasm-turn` is `ServerOptions.DirectStyle`, a `js.async` turn per request under contract A, never " +
      "suspending; `servlet-wasm-direct` the same with one suspension per request (an orphan `js.await` on a settled promise, as " +
      "in S0). The budget is judged on the first round.")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; (kind, command) <- servers do
      val child = new BenchMain.Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-20s ${r.show}")
      finally child.stop()
    log("```")
    def cost(round: Int, kind: String): Double = 1.0 - results((round, kind)).rps / results((round, "servlet-wasm-b")).rps
    val direct = cost(0, "servlet-wasm-direct")
    val ok     = direct <= 0.15
    val errors = results.values.forall(_.errors == 0)
    log("")
    log(f"Round 1: the turn costs ${cost(0, "servlet-wasm-turn") * 100}%.1f %% of contract B's throughput, the turn and one suspension " +
      f"${direct * 100}%.1f %%; p50 ${results((0, "servlet-wasm-b")).p50}%.0f, ${results((0, "servlet-wasm-turn")).p50}%.0f and " +
      f"${results((0, "servlet-wasm-direct")).p50}%.0f µs.")
    log(f"Round 2: ${cost(1, "servlet-wasm-turn") * 100}%.1f %% and ${cost(1, "servlet-wasm-direct") * 100}%.1f %%; round 3 (4 connections): " +
      f"${cost(2, "servlet-wasm-turn") * 100}%.1f %% and ${cost(2, "servlet-wasm-direct") * 100}%.1f %%.")
    Files.writeString(dir.resolve("b-s5.md"), lines.mkString("", "\n", "\n"), UTF_8)
    val budgets = Seq(
      f"B-S5 turn and one suspension: ${direct * 100}%.1f %% below contract B (budget 15 %%): ${if ok then "within" else "MISSED"}",
      s"B-S5 errors: ${if errors then "none" else "SOME"}",
      if ok && errors then "result: PASS" else "result: FAIL"
    )
    Files.writeString(dir.resolve("budgets-direct.txt"), budgets.mkString("", "\n", "\n"), UTF_8)
    budgets.foreach(println)
    ok && errors

  private def serveOurs(): Unit =
    val manager = Servlets.newContainer().addDeployment(Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello")))
    manager.deploy()
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.RequestTimeout, 300000)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .onError((_, _) => ())
      .setHandler(manager.start())
      .build()
    val port = Await.result(server.start(), 30.seconds).head.address.port
    println(s"READY $port")
    System.out.flush()
    while System.in.read() >= 0 do ()
    Await.result(server.stop(), 30.seconds)
    System.exit(0)

  private def serveUndertow(): Unit =
    import io.undertow.servlet.Servlets as U
    val info = U.deployment()
      .setClassLoader(getClass.getClassLoader)
      .setContextPath("/")
      .setDeploymentName("bench.war")
      .addServlets(U.servlet("hello", classOf[JakartaHello]).addMapping("/hello"))
    val manager = U.defaultContainer().addDeployment(info)
    manager.deploy()
    val u = io.undertow.Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(manager.start()).build()
    u.start()
    println(s"READY ${u.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}")
    System.out.flush()
    while System.in.read() >= 0 do ()
    u.stop()
    System.exit(0)

  private def bench(dir: Path): Boolean =
    val javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val jvm     = Seq(javaExe, "-Xms1g", "-Xmx1g", "-cp", System.getProperty("java.class.path"))
    val warmup  = sys.env.get("S1_BENCH_WARMUP").map(_.toInt).getOrElse(8)
    val seconds = sys.env.get("S1_BENCH_SECONDS").map(_.toInt).getOrElse(12)
    val kinds   = Seq("scala-ee-servlet", "undertow-servlet").map(k => k -> (jvm ++ Seq("com.anjunar.scalaee.servlet.bench.ServletBench", "serve", k)))
    val rounds  = Seq(64, 64, 4)
    val lines   = mutable.ArrayBuffer.empty[String]
    val results = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    log("# S2: B-S1's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on the JVM's engine against Undertow's servlet module")
    log("")
    log(s"Java ${System.getProperty("java.version")}, Undertow ${io.undertow.Version.getVersionString} with undertow-servlet " +
      s"(io.undertow.ee) ${Option(classOf[io.undertow.servlet.Servlets].getPackage.getImplementationVersion).getOrElse("2.0.2.Final")}, " +
      s"${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; servers and load generator are separate " +
      s"JVMs on the same machine (-Xms1g -Xmx1g each); warm-up $warmup s, measured $seconds s; rounds with ${rounds.mkString(", ")} " +
      "connections. The budget is judged on the first round, as in S0 and S1 (15.2).")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; (kind, command) <- kinds do
      val child = new BenchMain.Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-17s ${r.show}")
      finally child.stop()
    log("```")
    val ours   = results((0, "scala-ee-servlet"))
    val theirs = results((0, "undertow-servlet"))
    val ratio  = ours.rps / theirs.rps
    val tput   = ratio >= 0.9
    val tail   = ours.p99 <= theirs.p99
    val errors = results.values.forall(_.errors == 0)
    log("")
    log(f"Round 1: $ratio%.2f of Undertow's servlet path; p99 ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs.")
    Files.writeString(dir.resolve("b-s1-servlet.md"), lines.mkString("", "\n", "\n"), UTF_8)
    val budgets = Seq(
      f"B-S1 servlet path throughput: $ratio%.2f of Undertow's servlet path (budget 0.90): ${if tput then "within" else "MISSED"}",
      f"B-S1 servlet path p99: ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs (budget: no worse): ${if tail then "within" else "MISSED"}",
      s"B-S1 servlet path errors: ${if errors then "none" else "SOME"}",
      if tput && tail && errors then "result: PASS" else "result: FAIL"
    )
    Files.writeString(dir.resolve("budgets.txt"), budgets.mkString("", "\n", "\n"), UTF_8)
    budgets.foreach(println)
    tput && tail && errors
