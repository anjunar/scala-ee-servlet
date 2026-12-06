package com.anjunar.scalaee.servlet.s0.bench

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path}

import com.anjunar.scalaee.servlet.s0.exp2.Client

/** S0 on HotSpot: the corpus (`corpus`), B-S1 (`bench`), and B-S3 driven from here (`bench-node`), because a load
  * generator on the JVM's threads does not share Node's one thread with the server it measures. `serve <kind>` is the
  * child process a JVM benchmark measures.
  */
object BenchMain:
  def main(args: Array[String]): Unit =
    args.toList match
      case "corpus" :: out :: node            => corpus(Path.of(out), node)
      case "serve" :: kind :: Nil             => serve(kind)
      case "bench" :: out :: rest             => bench(Path.of(out), rest)
      case "bench-node" :: out :: js :: wasm :: bare :: Nil => benchNode(Path.of(out), js, wasm, bare)
      case "bench-direct" :: out :: wasm :: direct :: Nil  => benchDirect(Path.of(out), wasm, direct)
      case _ =>
        System.err.println("usage: corpus <report.md> [main.js bare.mjs] | serve <kind> | bench <report.md> [kinds...] | bench-node <report.md> <main.js> <main.mjs> <bare.mjs> | bench-direct <report.md> <exp3 main.mjs> <exp4 main.mjs>")
        System.exit(2)

  /** A child process that prints `READY <port>`; its stdin closed ends it. */
  final class Child(command: Seq[String]):
    private val pb = new ProcessBuilder(command*)
    pb.redirectError(ProcessBuilder.Redirect.DISCARD)
    val process    = pb.start()
    val port: Int =
      val reader = new BufferedReader(new InputStreamReader(process.getInputStream, UTF_8))
      var line   = reader.readLine()
      while line != null && !line.startsWith("READY ") do line = reader.readLine()
      if line == null then throw new IllegalStateException(s"${command.mkString(" ")} did not start")
      line.drop(6).trim.toInt
    def stop(): Unit =
      process.getOutputStream.close()
      if !process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) then process.destroyForcibly()

  private def corpus(out: Path, node: List[String]): Unit =
    val servers  = Seq("s0-core", "undertow-core", "jdk-httpserver").map(Servers.start(_, corpus = true))
    val children = node match
      case js :: bare :: Nil =>
        val ours = new Child(Seq("node", js, "serve", "s0-echo"))
        val raw  = new Child(Seq("node", bare, "echo"))
        Seq(Servers.Running("s0-node", ours.port, () => ours.stop()), Servers.Running("node-http", raw.port, () => raw.stop()))
      case _ => Nil
    val all = servers ++ children
    try
      val (table, problems) = Corpus.run(all)
      val text = s"# S0 experiments 2 and 3: the malformed-request corpus\n\n" +
        s"Java ${System.getProperty("java.version")}; Undertow ${io.undertow.Version.getVersionString}; " +
        s"${if children.nonEmpty then s"Node.js ${version("node")}; " else ""}${Corpus.entries.size} requests, each on a new connection.\n" +
        "A cell is the statuses answered in order, then `close` if the server closed the connection, `reset` if it reset it, " +
        "`none` if nothing was answered. `accepted` means a final status of 2xx for every request on the connection. " +
        "The verdict compares `s0-core` (the JVM engine) with `undertow-core`; `s0-node` is Node's engine of experiment 3, " +
        "`node-http` a bare `node:http` handler.\n\n" +
        table + s"\nProblems (a valid request refused, or a malformed one accepted by the JVM engine): $problems\n"
      Files.createDirectories(out.getParent)
      Files.writeString(out, text, UTF_8)
      println(text)
    finally all.foreach(_.stop())
    System.exit(0)

  private def version(tool: String): String =
    val p = new ProcessBuilder(tool, "--version").redirectErrorStream(true).start()
    new String(p.getInputStream.readAllBytes(), UTF_8).trim

  private def serve(kind: String): Unit =
    val running = Servers.start(kind)
    println(s"READY ${running.port}")
    System.out.flush()
    while System.in.read() >= 0 do ()
    running.stop()
    System.exit(0)

  private def settings: (Int, Int) =
    (sys.env.get("S0_BENCH_WARMUP").map(_.toInt).getOrElse(8), sys.env.get("S0_BENCH_SECONDS").map(_.toInt).getOrElse(12))

  private def bench(out: Path, only: List[String]): Unit =
    val kinds             = if only.isEmpty then Servers.kinds else only
    val javaExe           = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val cp                = System.getProperty("java.class.path")
    val (warmup, seconds) = settings
    val rounds            = Seq(64, 64, 4)
    val lines             = scala.collection.mutable.ArrayBuffer.empty[String]
    def log(s: String): Unit = { println(s); lines += s }
    log(s"# S0 experiment 2: B-S1, a 13-byte text/plain response over kept-alive connections")
    log("")
    log(s"Java ${System.getProperty("java.version")}, ${Runtime.getRuntime.availableProcessors} processors, Windows; " +
      s"server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up ${warmup} s, measured ${seconds} s; " +
      s"rounds with ${rounds.mkString(", ")} connections; the load generator's threads are platform threads.")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; kind <- kinds do
      val child = new Child(Seq(javaExe, "-Xms1g", "-Xmx1g", "-cp", cp, "com.anjunar.scalaee.servlet.s0.bench.BenchMain", "serve", kind))
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        log(f"round ${round + 1} $kind%-30s ${r.show}")
      finally child.stop()
    log("```")
    Files.createDirectories(out.getParent)
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    System.exit(0)

  /** B-S3: Node's engine against a bare `node:http` handler, and the cost of bodies through it. */
  private def benchNode(out: Path, js: String, wasm: String, bare: String): Unit =
    val (warmup, seconds) = settings
    val lines             = scala.collection.mutable.ArrayBuffer.empty[String]
    def log(s: String): Unit = { println(s); lines += s }
    val hello = Seq(
      "node-http"       -> Seq("node", bare, "hello"),
      "s0-core-js"      -> Seq("node", js, "serve", "s0-core"),
      "s0-servlet-js"   -> Seq("node", js, "serve", "s0-servlet"),
      "s0-core-wasm"    -> Seq("node", wasm, "serve", "s0-core"),
      "s0-servlet-wasm" -> Seq("node", wasm, "serve", "s0-servlet")
    )
    log("# S0 experiment 3: B-S3, Node's engine against a bare node:http handler")
    log("")
    log(s"${version("node")}, ${Runtime.getRuntime.availableProcessors} processors, Windows; load from a JVM on the same machine; " +
      s"warm-up ${warmup} s, measured ${seconds} s.")
    log("")
    log("A 13-byte text/plain response over kept-alive connections:")
    log("")
    log("```")
    for connections <- Seq(64, 64, 4); (kind, command) <- hello do
      val child = new Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        log(f"$kind%-16s ${r.show}")
      finally child.stop()
    log("```")
    log("")
    log("Uploads on one kept-alive connection, the body read whole by the handler (the receiver's `receiveFullBytes`, one copy per chunk into a Scala array):")
    log("")
    log("```")
    val echo = Seq(
      "node-http"    -> Seq("node", bare, "echo"),
      "s0-echo-js"   -> Seq("node", js, "serve", "s0-echo"),
      "s0-echo-wasm" -> Seq("node", wasm, "serve", "s0-echo")
    )
    for (size, count) <- Seq(1024 -> 4000, 100 * 1024 -> 1000, 10 * 1024 * 1024 -> 30); (kind, command) <- echo do
      val child = new Child(command)
      try
        val ms = upload(child.port, size, count)
        log(f"$kind%-14s ${size}%9d bytes x $count%5d: ${ms * 1000}%10.1f µs per request, ${size / 1048576.0 / (ms / 1000)}%8.1f MB/s")
      finally child.stop()
    log("```")
    Files.createDirectories(out.getParent)
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    System.exit(0)

  /** B-S5: the hello servlet on WebAssembly under contract B (experiment 3), under contract A in a turn of its own
    * without and with one suspension per request (experiment 4); uploads read by the receiver against blocking reads.
    */
  private def benchDirect(out: Path, wasm: String, direct: String): Unit =
    val (warmup, seconds) = settings
    val lines             = scala.collection.mutable.ArrayBuffer.empty[String]
    def log(s: String): Unit = { println(s); lines += s }
    val hello = Seq(
      "s0-servlet-wasm"   -> Seq("node", wasm, "serve", "s0-servlet"),
      "s0-servlet-turn"   -> Seq("node", direct, "serve", "s0-servlet-turn"),
      "s0-servlet-direct" -> Seq("node", direct, "serve", "s0-servlet-direct")
    )
    log("# S0 experiment 4: B-S5, direct style on WebAssembly with JSPI")
    log("")
    log(s"${version("node")}, ${Runtime.getRuntime.availableProcessors} processors, Windows; load from a JVM on the same machine; " +
      s"warm-up ${warmup} s, measured ${seconds} s. `s0-servlet-wasm` is experiment 3's hello servlet (contract B, no turn of its own); " +
      "`s0-servlet-turn` the same servlet under contract A in a `js.async` turn per request, never suspending; " +
      "`s0-servlet-direct` the same with one suspension per request (an orphan `js.await` on a resolved promise).")
    log("")
    log("A 13-byte text/plain response over kept-alive connections:")
    log("")
    log("```")
    for connections <- Seq(64, 64, 4); (kind, command) <- hello do
      val child = new Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        log(f"$kind%-18s ${r.show}")
      finally child.stop()
    log("```")
    log("")
    log("Uploads on one kept-alive connection: experiment 3's receiver (`s0-echo-wasm`) against a servlet reading in blocking style (`s0-echo-direct`, a suspension per chunk not yet arrived):")
    log("")
    log("```")
    val echo = Seq("s0-echo-wasm" -> Seq("node", wasm, "serve", "s0-echo"), "s0-echo-direct" -> Seq("node", direct, "serve", "s0-echo-direct"))
    for (size, count) <- Seq(1024 -> 4000, 100 * 1024 -> 1000, 10 * 1024 * 1024 -> 30); (kind, command) <- echo do
      val child = new Child(command)
      try
        val ms = upload(child.port, size, count)
        log(f"$kind%-14s ${size}%9d bytes x $count%5d: ${ms * 1000}%10.1f µs per request, ${size / 1048576.0 / (ms / 1000)}%8.1f MB/s")
      finally child.stop()
    log("```")
    Files.createDirectories(out.getParent)
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    System.exit(0)

  /** Milliseconds per POST of `size` bytes, after a tenth of `count` as warm-up. */
  private def upload(port: Int, size: Int, count: Int): Double =
    val body = Array.fill[Byte](size)('u'.toByte)
    val head = s"POST /upload HTTP/1.1\r\nHost: localhost\r\nContent-Length: $size\r\n\r\n".getBytes(ISO_8859_1)
    val s    = Client.connect(port)
    try
      s.setSoTimeout(60000)
      val out = s.getOutputStream
      val in  = new java.io.BufferedInputStream(s.getInputStream, 65536)
      def one(): Unit =
        out.write(head)
        out.write(body)
        out.flush()
        val r = Client.read(in, headRequest = false)
        if r.status != 200 || r.text != s"len=$size" then throw new IllegalStateException(s"unexpected ${Client.show(r)}")
      for _ <- 1 to math.max(1, count / 10) do one()
      val t0 = System.nanoTime()
      for _ <- 1 to count do one()
      (System.nanoTime() - t0) / 1e6 / count
    finally s.close()
