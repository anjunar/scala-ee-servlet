import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

import sbt.*
import sbt.util.Logger

/** The wire checks of S1 and S3 (docs/ARCHITECTURE.md 18.2, 18.3; the core's and the container's): the wire server on each engine (the JVM's; Node's, linked to
  * JavaScript and to WebAssembly), the same JVM client against each, every case one line. Each engine's lines are
  * compared with its golden file (`jvm.log`; `node.log` for both Node rows), and every case where the JVM's engine and
  * Node's answer differently must be listed with its reason in `expected-differences.txt`: a difference is recorded,
  * not hidden (6.3, G-S6, R-S4). `SCALA_EE_UPDATE_GOLDEN=1` writes missing golden files.
  */
object WireCheck {
  private def javaExe: String = (file(sys.props("java.home")) / "bin" / "java").getAbsolutePath

  private def argFile(out: File, name: String, cp: Seq[File], mainClass: String, args: Seq[String]): File = {
    val f = out / name
    IO.write(f, (Seq("-cp", cp.map(_.getAbsolutePath).mkString(java.io.File.pathSeparator), "-Dstdout.encoding=UTF-8", mainClass) ++ args)
      .map(a => "\"" + a.replace("\\", "\\\\") + "\"").mkString("\n"))
    f
  }

  /** Starts the server, waits for `listening <port>`, runs the client, waits for the server to stop. */
  def one(label: String, server: Seq[String], client: Int => Seq[String], out: File, log: Logger): Seq[String] = {
    val t0    = System.nanoTime()
    val p     = new ProcessBuilder(server.asJava).redirectErrorStream(true).start()
    val lines = new LinkedBlockingQueue[String]()
    val serverLog = new StringBuilder
    val reader = new Thread(() => {
      val in = new BufferedReader(new InputStreamReader(p.getInputStream, UTF_8))
      var l  = in.readLine()
      while (l != null) { lines.put(l); serverLog.synchronized(serverLog ++= l ++= "\n"); l = in.readLine() }
    })
    reader.setDaemon(true)
    reader.start()
    try {
      var port = -1
      val until = System.nanoTime() + 60L * 1000000000L
      while (port < 0 && System.nanoTime() < until) {
        val l = lines.poll(1, TimeUnit.SECONDS)
        if (l != null && l.startsWith("listening ")) port = l.drop(10).trim.toInt
        else if (l != null && l.startsWith("failed")) sys.error(s"wire check: $label: $l")
        else if (l == null && !p.isAlive) sys.error(s"wire check: $label: the server exited with ${p.exitValue}")
      }
      if (port < 0) sys.error(s"wire check: $label: the server did not announce a port")
      val result = client(port)
      val stopped = p.waitFor(15, TimeUnit.SECONDS)
      val ms = (System.nanoTime() - t0) / 1000000
      IO.write(out / s"$label.log", result.mkString("", "\n", "\n"), UTF_8)
      IO.write(out / s"$label-server.txt", serverLog.synchronized(serverLog.toString), UTF_8)
      log.info(s"[wire] $label: port $port, ${result.size} lines, $ms ms, server ${if (stopped) s"stopped (exit ${p.exitValue})" else "did not stop on /shutdown"}")
      if (!stopped) sys.error(s"wire check: $label: the server did not stop on GET /shutdown")
      result
    } finally if (p.isAlive) p.destroyForcibly()
  }

  private def key(line: String): String = line.takeWhile(_ != ':')

  def run(jvmCp: Seq[File], mainClass: String, nodes: Seq[(String, File)], dir: File, out: File, log: Logger,
          direct: Seq[(String, File)] = Nil,
          title: String = "S1 wire check (docs/ARCHITECTURE.md 18.2, 18.3): the wire tests and the malformed-request corpus against both engines",
          serverMode: Seq[String] = Seq("wire-server"),
          clientMode: Int => Seq[String] = port => Seq("wire-client", port.toString)): Unit = {
    IO.createDirectory(out)
    val update = sys.env.get("SCALA_EE_UPDATE_GOLDEN").exists(_.nonEmpty)
    val serverArgs = argFile(out, "jvm-server.args", jvmCp, mainClass, serverMode)
    val client = (port: Int) => {
      val c = argFile(out, s"client-$port.args", jvmCp, mainClass, clientMode(port))
      val buf = new StringBuilder
      val code = scala.sys.process.Process(Seq(javaExe, "@" + c.getAbsolutePath)).!(scala.sys.process.ProcessLogger(l => buf ++= l ++= "\n", l => buf ++= "stderr: " ++= l ++= "\n"))
      if (code != 0) sys.error(s"wire check: the client exited with $code:\n$buf")
      buf.toString.linesIterator.toVector
    }
    val runs = mutable.ArrayBuffer.empty[(String, Seq[String])]
    runs += "jvm" -> one("jvm", Seq(javaExe, "@" + serverArgs.getAbsolutePath), client, out, log)
    for ((label, main) <- nodes) runs += label -> one(label, Seq("node", main.getAbsolutePath) ++ serverMode, client, out, log)
    // Rows with direct style (S4, 7.1): a golden file each, outside the comparison of the engines below.
    val directRuns   = direct.map { case (label, main) => label -> one(label, Seq("node", main.getAbsolutePath) ++ serverMode :+ "direct", client, out, log) }
    val directLabels = directRuns.map(_._1).toSet

    val summary  = mutable.ArrayBuffer.empty[String]
    var failures = 0
    summary += title
    for ((label, lines) <- runs ++ directRuns) {
      val golden = dir / s"${if (label == "jvm") "jvm" else if (directLabels(label)) label else "node"}.log"
      val cases  = lines.count(l => !l.startsWith("==="))
      if (!golden.exists) {
        if (update) { IO.write(golden, lines.mkString("", "\n", "\n"), UTF_8); summary += s"$label: $cases cases; golden file written (${golden.getName})" }
        else { failures += 1; summary += s"$label: no golden file ${golden.getName}" }
      } else {
        val expected = IO.readLines(golden, UTF_8)
        if (expected == lines) summary += s"$label: $cases cases, identical to ${golden.getName}"
        else {
          failures += 1
          summary += s"$label: differs from ${golden.getName}"
          (0 until math.max(expected.size, lines.size)).filter(i => expected.lift(i) != lines.lift(i)).take(15).foreach { i =>
            summary += s"    golden ${expected.lift(i).getOrElse("<none>")}"
            summary += s"    $label ${lines.lift(i).getOrElse("<none>")}"
          }
        }
      }
    }
    // The engines compared with each other: every case that differs must be an expected difference.
    val jvm  = runs.head._2.filterNot(_.startsWith("===")).map(l => key(l) -> l).toMap
    val node = runs.find(_._1 != "jvm").map(_._2.filterNot(_.startsWith("===")).map(l => key(l) -> l).toMap).getOrElse(Map.empty)
    val expectedFile = dir / "expected-differences.txt"
    val expectedDiffs = if (expectedFile.exists) IO.readLines(expectedFile, UTF_8).filter(l => l.nonEmpty && !l.startsWith("#")).map(l => key(l) -> l).toMap else Map.empty[String, String]
    val differing = jvm.keySet.filter(k => node.get(k) != jvm.get(k)).toSeq.sorted
    summary += s"JVM and Node differ in ${differing.size} of ${jvm.size} cases; ${expectedDiffs.size} expected differences listed"
    for (k <- differing) {
      if (expectedDiffs.contains(k)) summary += s"  expected: $k"
      else {
        failures += 1
        summary += s"  UNEXPECTED: $k"
        summary += s"    jvm  ${jvm(k).drop(k.length + 2)}"
        summary += s"    node ${node.get(k).fold("<none>")(_.drop(k.length + 2))}"
      }
    }
    for (k <- expectedDiffs.keySet.toSeq.sorted if !differing.contains(k)) {
      failures += 1
      summary += s"  STALE: $k is listed as a difference but both engines agree"
    }
    for ((label, lines) <- directRuns) {
      val same = lines.filterNot(_.startsWith("===")).count(l => jvm.get(key(l)).contains(l))
      summary += s"$label: $same of ${jvm.size} cases answered as on the JVM"
    }
    if (nodesAgree(runs.toSeq)) summary += "node-javascript and node-wasm: identical" else { failures += 1; summary += "node-javascript and node-wasm differ" }
    summary += (if (failures == 0) "result: PASS" else s"result: FAIL ($failures problems)")
    IO.write(out / "summary.txt", summary.mkString("", "\n", "\n"), UTF_8)
    summary.foreach(l => log.info("[wire] " + l))
    if (failures > 0) sys.error(s"wire check failed; see ${out / "summary.txt"}")
  }

  /** The comparison with Undertow of S6 (docs/differences-from-undertow.md): the same wire client against Undertow 2.4's
    * core serving the same routes (`UndertowWireServer`), every case compared with the JVM engine's golden line. A case
    * that differs must be listed in `differences.txt` with its reason; a listed case that no longer differs is stale.
    */
  def undertow(serverCp: Seq[File], serverMain: String, clientCp: Seq[File], clientMain: String, golden: File,
               differencesFile: File, out: File, log: Logger): Unit = {
    IO.createDirectory(out)
    val serverArgs = argFile(out, "undertow-server.args", serverCp, serverMain, Nil)
    val client = (port: Int) => {
      val c   = argFile(out, s"client-$port.args", clientCp, clientMain, Seq("wire-client", port.toString))
      val buf = new StringBuilder
      val code = scala.sys.process.Process(Seq(javaExe, "@" + c.getAbsolutePath)).!(scala.sys.process.ProcessLogger(l => buf ++= l ++= "\n", l => buf ++= "stderr: " ++= l ++= "\n"))
      if (code != 0) sys.error(s"undertow check: the client exited with $code:\n$buf")
      buf.toString.linesIterator.toVector
    }
    val lines    = one("undertow", Seq(javaExe, "@" + serverArgs.getAbsolutePath), client, out, log)
    // The order of the header fields is not compared: Undertow writes `Connection` first, the engine last.
    def norm(l: String): String = """\[([^\]]*)\]""".r.replaceAllIn(l, m => java.util.regex.Matcher.quoteReplacement("[" + m.group(1).split("; ").sorted.mkString("; ") + "]"))
    val ours     = IO.readLines(golden, UTF_8).filterNot(_.startsWith("===")).map(l => key(l) -> norm(l)).toMap
    val theirs   = lines.filterNot(_.startsWith("===")).map(l => key(l) -> norm(l)).toMap
    val listed   = if (differencesFile.exists) IO.readLines(differencesFile, UTF_8).filter(l => l.nonEmpty && !l.startsWith("#")).map(l => key(l) -> l).toMap else Map.empty[String, String]
    val differing = ours.keySet.filter(k => theirs.get(k) != ours.get(k)).toSeq.sorted
    val summary  = mutable.ArrayBuffer.empty[String]
    var failures = 0
    summary += "S6 comparison with Undertow 2.4.3's core (docs/differences-from-undertow.md): the wire tests and the corpus against the same routes on Undertow"
    summary += s"Undertow and the JVM's engine differ in ${differing.size} of ${ours.size} cases; ${listed.size} differences listed"
    for (k <- differing) {
      val line = listed.get(k)
      if (line.isDefined) summary += s"  listed: ${line.get}"
      else { failures += 1; summary += s"  UNLISTED: $k" }
      summary += s"    ours     ${ours(k).drop(k.length + 2)}"
      summary += s"    undertow ${theirs.get(k).fold("<none>")(_.drop(k.length + 2))}"
    }
    for (k <- listed.keySet.toSeq.sorted if !differing.contains(k)) { failures += 1; summary += s"  STALE: $k is listed but both answer alike" }
    summary += (if (failures == 0) "result: PASS" else s"result: FAIL ($failures problems)")
    IO.write(out / "summary.txt", summary.mkString("", "\n", "\n"), UTF_8)
    summary.foreach(l => log.info("[undertow] " + l))
    if (failures > 0) sys.error(s"undertow check failed; see ${out / "summary.txt"}")
  }

  private def nodesAgree(runs: Seq[(String, Seq[String])]): Boolean = {
    val nodes = runs.filter(_._1 != "jvm").map(_._2)
    nodes.forall(_ == nodes.head)
  }
}
