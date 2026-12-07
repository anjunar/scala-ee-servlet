package com.anjunar.scalaee.http.bench

import java.io.{BufferedInputStream, BufferedReader, InputStream, InputStreamReader}
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

import scala.collection.mutable

/** S1's benchmarks (docs/ARCHITECTURE.md 15.2, 18.2): B-S1, the JVM's engine against Undertow's core, and B-S3, Node's
  * engine against a bare `node:http` handler with uploads read whole. The servers are the wire server of http-tests in
  * its bench mode (`Main bench-server`) on each engine, Undertow's core in a JVM of its own (`serve undertow-core`), and
  * S0's bare handler. The load comes from this JVM, as in S0, so that it does not share Node's one thread.
  *
  * `all <dir> <main.js> <main.mjs> <bare.mjs>` runs both and writes `b-s1.md`, `b-s3.md` and `budgets.txt`; it exits
  * with 1 when a budget is missed. `S1_BENCH_WARMUP` and `S1_BENCH_SECONDS` set the periods (8 s and 12 s).
  */
object BenchMain:
  def main(args: Array[String]): Unit =
    args.toList match
      case "serve" :: "undertow-core" :: Nil => serveUndertow()
      case "serve" :: "idle-ours" :: Nil     => IdleBench.serveOurs()
      case "serve" :: "idle-undertow" :: Nil => IdleBench.serveUndertow()
      // B-S6 (S6): idle connections, memory.
      case "idle" :: dir :: connections :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        System.exit(if IdleBench.run(out.resolve("b-s6.md"), connections.toInt) then 0 else 1)
      // For profiling a server started by hand: the load alone, against a port.
      case "load" :: port :: connections :: seconds :: Nil =>
        println(Load.run(port.toInt, "/hello", connections.toInt, 2, seconds.toInt).show)
        System.exit(0)
      case "all" :: dir :: js :: wasm :: bare :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        val budgets = mutable.ArrayBuffer.empty[String]
        val ok1     = benchJvm(out.resolve("b-s1.md"), budgets)
        val ok3     = benchNode(out.resolve("b-s3.md"), js, wasm, bare, budgets)
        budgets += (if ok1 && ok3 then "result: PASS" else "result: FAIL")
        Files.writeString(out.resolve("budgets.txt"), budgets.mkString("", "\n", "\n"), UTF_8)
        budgets.foreach(println)
        System.exit(if ok1 && ok3 then 0 else 1)
      case _ =>
        System.err.println("usage: serve undertow-core | all <dir> <main.js> <main.mjs> <bare.mjs>")
        System.exit(2)

  // -- servers ----------------------------------------------------------------------------------------------------------

  /** A server process that prints `READY <port>` or `listening <port>`; stopped by `GET /shutdown`, then stdin closed. */
  final class Child(command: Seq[String]):
    private val pb = new ProcessBuilder(command*)
    pb.redirectErrorStream(true)
    val process = pb.start()
    val port: Int =
      val reader = new BufferedReader(new InputStreamReader(process.getInputStream, UTF_8))
      var line   = reader.readLine()
      while line != null && !line.startsWith("READY ") && !line.startsWith("listening ") do line = reader.readLine()
      if line == null then throw new IllegalStateException(s"${command.mkString(" ")} did not start")
      val drain = new Thread(() => while reader.readLine() != null do ())
      drain.setDaemon(true)
      drain.start()
      line.substring(line.indexOf(' ') + 1).trim.toInt
    def stop(): Unit =
      try
        val s = new Socket("127.0.0.1", port)
        try
          s.setSoTimeout(5000)
          s.getOutputStream.write("GET /shutdown HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1))
          s.getInputStream.readAllBytes()
        finally s.close()
      catch case _: Exception => ()
      try process.getOutputStream.close() catch case _: Exception => ()
      if !process.waitFor(10, TimeUnit.SECONDS) then process.destroyForcibly()

  /** Undertow's core with the wire server's `/hello`, and its body counted for any other path. */
  private def serveUndertow(): Unit =
    val hello: io.undertow.server.HttpHandler = x =>
      x.getResponseHeaders.put(io.undertow.util.Headers.CONTENT_TYPE, "text/plain")
      x.getResponseSender.send("Hello, World!")
    val echo: io.undertow.server.HttpHandler = x =>
      x.getRequestReceiver.receiveFullBytes((e, b) => e.getResponseSender.send(s"len=${b.length}"))
    val handler = new io.undertow.server.handlers.PathHandler(echo).addExactPath("/hello", hello)
    val u = io.undertow.Undertow.builder()
      .addHttpListener(0, "127.0.0.1")
      .setServerOption(io.undertow.UndertowOptions.MAX_ENTITY_SIZE, java.lang.Long.valueOf(64L * 1024 * 1024))
      .setHandler(handler)
      .build()
    u.start()
    println(s"READY ${u.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}")
    System.out.flush()
    while System.in.read() >= 0 do ()
    u.stop()
    System.exit(0)

  // -- B-S1 -------------------------------------------------------------------------------------------------------------

  private def settings: (Int, Int) =
    (sys.env.get("S1_BENCH_WARMUP").map(_.toInt).getOrElse(8), sys.env.get("S1_BENCH_SECONDS").map(_.toInt).getOrElse(12))

  private def version(tool: String): String =
    val p = new ProcessBuilder(tool, "--version").redirectErrorStream(true).start()
    new String(p.getInputStream.readAllBytes(), UTF_8).trim

  private def benchJvm(out: Path, budgets: mutable.ArrayBuffer[String]): Boolean =
    val javaExe           = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val cp                = System.getProperty("java.class.path")
    val jvm               = Seq(javaExe, "-Xms1g", "-Xmx1g", "-cp", cp)
    val (warmup, seconds) = settings
    val kinds = Seq(
      "scala-ee-http" -> (jvm ++ Seq("com.anjunar.scalaee.http.tests.Main", "bench-server")),
      "undertow-core" -> (jvm ++ Seq("com.anjunar.scalaee.http.bench.BenchMain", "serve", "undertow-core"))
    )
    val rounds  = Seq(64, 64, 4)
    val lines   = mutable.ArrayBuffer.empty[String]
    val results = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    log("# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core")
    log("")
    log(s"Java ${System.getProperty("java.version")}, Undertow ${io.undertow.Version.getVersionString}, " +
      s"${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; server and load generator are " +
      s"separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up $warmup s, measured $seconds s; rounds with " +
      s"${rounds.mkString(", ")} connections; the load generator's threads are platform threads. The budget is judged on " +
      "the first round, as in S0 (15.2).")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; (kind, command) <- kinds do
      val child = new Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-14s ${r.show}")
      finally child.stop()
    log("```")
    val ours   = results((0, "scala-ee-http"))
    val theirs = results((0, "undertow-core"))
    val ratio  = ours.rps / theirs.rps
    val tput   = ratio >= 0.7
    val tail   = ours.p99 <= theirs.p99
    val errors = results.values.forall(_.errors == 0)
    log("")
    log(f"Round 1: $ratio%.2f of Undertow's core throughput; p99 ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs.")
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    budgets += f"B-S1 core throughput: $ratio%.2f of Undertow's core (budget 0.70): ${if tput then "within" else "MISSED"}"
    budgets += f"B-S1 core p99: ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs (budget: no worse): ${if tail then "within" else "MISSED"}"
    budgets += s"B-S1 errors: ${if errors then "none" else "SOME"}"
    tput && tail && errors

  // -- B-S3 -------------------------------------------------------------------------------------------------------------

  private def benchNode(out: Path, js: String, wasm: String, bare: String, budgets: mutable.ArrayBuffer[String]): Boolean =
    val (warmup, seconds) = settings
    val lines             = mutable.ArrayBuffer.empty[String]
    val results           = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    val servers = Seq(
      "node-http"          -> Seq("node", bare, "hello"),
      "scala-ee-http-js"   -> Seq("node", js, "bench-server"),
      "scala-ee-http-wasm" -> Seq("node", wasm, "bench-server")
    )
    log("# S1: B-S3, Node's engine against a bare node:http handler")
    log("")
    log(s"Node.js ${version("node")}, ${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; " +
      s"load from a JVM on the same machine; warm-up $warmup s, measured $seconds s. The Scala.js programs are linked with " +
      "fullLinkJS. The ratios are judged on the first round.")
    log("")
    log("A 13-byte text/plain response over kept-alive connections:")
    log("")
    log("```")
    for (connections, round) <- Seq(64, 64, 4).zipWithIndex; (kind, command) <- servers do
      val child = new Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-18s ${r.show}")
      finally child.stop()
    log("```")
    log("")
    log("Uploads on one kept-alive connection, the body read whole by the handler (`receiveFullBytes`):")
    log("")
    log("```")
    val echo = Seq(
      "node-http"          -> Seq("node", bare, "echo"),
      "scala-ee-http-js"   -> Seq("node", js, "bench-server"),
      "scala-ee-http-wasm" -> Seq("node", wasm, "bench-server")
    )
    val uploads = mutable.Map.empty[(Int, String), Double]
    for (size, count) <- Seq(1024 -> 4000, 100 * 1024 -> 1000, 10 * 1024 * 1024 -> 30); (kind, command) <- echo do
      val child = new Child(command)
      try
        val ms = upload(child.port, size, count)
        uploads((size, kind)) = ms
        log(f"$kind%-18s ${size}%9d bytes x $count%5d: ${ms * 1000}%10.1f µs per request, ${size / 1048576.0 / (ms / 1000)}%8.1f MB/s")
      finally child.stop()
    log("```")
    val bareRps = results((0, "node-http")).rps
    val jsRatio   = results((0, "scala-ee-http-js")).rps / bareRps
    val wasmRatio = results((0, "scala-ee-http-wasm")).rps / bareRps
    val big       = uploads((10 * 1024 * 1024, "scala-ee-http-js"))
    val bigWasm   = uploads((10 * 1024 * 1024, "scala-ee-http-wasm"))
    val bigBare   = uploads((10 * 1024 * 1024, "node-http"))
    log("")
    log(f"Round 1: the core $jsRatio%.2f of node:http on JavaScript, $wasmRatio%.2f on WebAssembly. " +
      f"A 10 MB upload read whole: $big%.1f ms on JavaScript, $bigWasm%.1f ms on WebAssembly, $bigBare%.1f ms in the bare handler.")
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    // The budget of 0.65 is the servlet path's (S2); S1 has only the core, which is held to the same floor here.
    val coreOk = jsRatio >= 0.65 && wasmRatio >= 0.65
    // Q-S16 (decided): the cost above the bare handler on the same run, 15 ms on JavaScript and 60 ms on WebAssembly.
    val bigOk  = big - bigBare <= 15.0 && bigWasm - bigBare <= 60.0
    val errors = results.values.forall(_.errors == 0)
    budgets += f"B-S3 core throughput: $jsRatio%.2f (JavaScript), $wasmRatio%.2f (WebAssembly) of node:http (budget 0.65, the servlet path's): ${if coreOk then "within" else "MISSED"}"
    budgets += f"B-S3 10 MB read whole, above the bare handler ($bigBare%.1f ms): ${big - bigBare}%.1f ms on JavaScript (budget 15), ${bigWasm - bigBare}%.1f ms on WebAssembly (budget 60): ${if bigOk then "within" else "MISSED"}"
    budgets += s"B-S3 errors: ${if errors then "none" else "SOME"}"
    coreOk && bigOk && errors

  /** Milliseconds per POST of `size` bytes on one connection, after a tenth of `count` as warm-up. */
  private def upload(port: Int, size: Int, count: Int): Double =
    val body = Array.fill[Byte](size)('u'.toByte)
    val head = s"POST /upload HTTP/1.1\r\nHost: localhost\r\nContent-Length: $size\r\n\r\n".getBytes(ISO_8859_1)
    val s    = new Socket()
    s.connect(new InetSocketAddress("127.0.0.1", port))
    s.setTcpNoDelay(true)
    try
      s.setSoTimeout(60000)
      val out = s.getOutputStream
      val in  = new BufferedInputStream(s.getInputStream, 65536)
      def one(): Unit =
        out.write(head)
        out.write(body)
        out.flush()
        val (status, text) = response(in)
        if status != 200 || !(text.endsWith(s"=$size")) then throw new IllegalStateException(s"unexpected $status $text")
      for _ <- 1 to math.max(1, count / 10) do one()
      val t0 = System.nanoTime()
      for _ <- 1 to count do one()
      (System.nanoTime() - t0) / 1e6 / count
    finally s.close()

  /** One response with a Content-Length: its status and its body as text. */
  private def response(in: InputStream): (Int, String) =
    def line(): String =
      val sb = new java.lang.StringBuilder
      var c  = in.read()
      while c != '\n' && c >= 0 do
        if c != '\r' then sb.append(c.toChar)
        c = in.read()
      sb.toString
    val status = line().split(' ')(1).toInt
    var length = 0
    var l      = line()
    while l.nonEmpty do
      val i = l.indexOf(':')
      if l.substring(0, i).equalsIgnoreCase("Content-Length") then length = l.substring(i + 1).trim.toInt
      l = line()
    (status, new String(in.readNBytes(length), UTF_8))
