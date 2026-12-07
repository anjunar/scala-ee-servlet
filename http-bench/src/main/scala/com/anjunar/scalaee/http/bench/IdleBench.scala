package com.anjunar.scalaee.http.bench

import java.io.InputStream
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path}
import java.util.concurrent.{Executors, TimeUnit}

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.*

/** B-S6 (docs/ARCHITECTURE.md 15.2): memory of 10,000 idle kept-alive connections on the JVM, the JVM's engine and
  * Undertow's core side by side. Each server runs in a JVM of its own (`-Xms1g -Xmx1g`); the client opens the
  * connections, sends one `GET /hello` on each, reads the answer and leaves the connection open. The server reports its
  * heap after two collections (`GET /memory`) before and after; Windows reports its working set.
  */
object IdleBench:
  private def memory(): String =
    val rt = Runtime.getRuntime
    System.gc(); Thread.sleep(200); System.gc(); Thread.sleep(200)
    s"heap=${rt.totalMemory - rt.freeMemory} threads=${Thread.activeCount}"

  def serveOurs(): Unit =
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.IdleTimeout, 600000)
      .setHandler(x => x.requestPath match
        case "/memory"   => x.responseSender.send(memory())
        case "/shutdown" => { x.responseSender.send("bye"); new Thread(() => { Thread.sleep(100); System.exit(0) }).start() }
        case _           => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send("Hello, World!") })
      .build()
    val port = Await.result(server.start(), 10.seconds).head.address.port
    println(s"listening $port")
    System.out.flush()

  def serveUndertow(): Unit =
    val handler: io.undertow.server.HttpHandler = x =>
      x.getRequestPath match
        case "/memory" => x.dispatch((() => x.getResponseSender.send(memory())): Runnable)
        case "/shutdown" => { x.getResponseSender.send("bye"); new Thread(() => { Thread.sleep(100); System.exit(0) }).start() }
        case _ =>
          x.getResponseHeaders.put(io.undertow.util.Headers.CONTENT_TYPE, "text/plain")
          x.getResponseSender.send("Hello, World!")
    val u = io.undertow.Undertow.builder()
      .addHttpListener(0, "127.0.0.1")
      .setServerOption(io.undertow.UndertowOptions.IDLE_TIMEOUT, Integer.valueOf(600000))
      .setServerOption(io.undertow.UndertowOptions.NO_REQUEST_TIMEOUT, Integer.valueOf(600000))
      .setHandler(handler)
      .build()
    u.start()
    println(s"listening ${u.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}")
    System.out.flush()

  private def readResponse(in: InputStream): String =
    val head = new StringBuilder
    while !head.endsWith("\r\n\r\n") do
      val c = in.read()
      if c < 0 then throw new java.io.EOFException("closed")
      head += c.toChar
    val length = head.toString.linesIterator.collectFirst { case l if l.toLowerCase.startsWith("content-length:") => l.drop(15).trim.toInt }.getOrElse(0)
    new String(in.readNBytes(length), UTF_8)

  private def ask(port: Int, path: String): String =
    val s = new Socket("127.0.0.1", port)
    try
      s.setSoTimeout(30000)
      s.getOutputStream.write(s"GET $path HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1))
      readResponse(s.getInputStream)
    finally s.close()

  private def workingSet(pid: Long): Long =
    val p = new ProcessBuilder("powershell", "-NoProfile", "-Command", s"(Get-Process -Id $pid).WorkingSet64").redirectErrorStream(true).start()
    val out = new String(p.getInputStream.readAllBytes(), UTF_8).trim
    p.waitFor()
    out.toLongOption.getOrElse(-1L)

  private def heap(report: String): Long = report.split(' ').collectFirst { case s"heap=$n" => n.toLong }.getOrElse(-1L)

  def run(out: Path, connections: Int): Boolean =
    val javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val cp      = System.getProperty("java.class.path")
    val jvm     = Seq(javaExe, "-Xms1g", "-Xmx1g", "-cp", cp, "com.anjunar.scalaee.http.bench.BenchMain", "serve")
    val lines   = mutable.ArrayBuffer.empty[String]
    def log(s: String): Unit = { println(s); lines += s }
    log(s"# S6: B-S6, $connections idle kept-alive connections on the JVM")
    log("")
    log(s"Java ${System.getProperty("java.version")}, Undertow ${io.undertow.Version.getVersionString}, ${System.getProperty("os.name")}; " +
      "each server in a JVM of its own (-Xms1g -Xmx1g), the client in a third. Each connection sends one `GET /hello`, reads its " +
      "answer and stays open. Heap: used after two collections, reported by the server; working set: Windows'.")
    log("")
    log("```")
    var ok = true
    for (kind, mode) <- Seq("scala-ee-http" -> "idle-ours", "undertow-core" -> "idle-undertow") do
      val child = new BenchMain.Child(jvm :+ mode)
      try
        Thread.sleep(2000)
        val before   = ask(child.port, "/memory")
        val wsBefore = workingSet(child.process.pid)
        val sockets  = new java.util.concurrent.ConcurrentLinkedQueue[Socket]()
        val failures = new java.util.concurrent.atomic.AtomicInteger
        val t0       = System.nanoTime()
        val pool     = Executors.newFixedThreadPool(64)
        for _ <- 0 until connections do
          pool.execute { () =>
            try
              val s = new Socket()
              s.connect(new InetSocketAddress("127.0.0.1", child.port), 10000)
              s.setSoTimeout(30000)
              s.getOutputStream.write("GET /hello HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(ISO_8859_1))
              if readResponse(s.getInputStream) != "Hello, World!" then failures.incrementAndGet()
              sockets.add(s)
            catch case _: Exception => failures.incrementAndGet()
          }
        pool.shutdown()
        pool.awaitTermination(10, TimeUnit.MINUTES)
        val openMs = (System.nanoTime() - t0) / 1000000
        Thread.sleep(5000)
        val after   = ask(child.port, "/memory")
        val wsAfter = workingSet(child.process.pid)
        // Still open and answering: one more request on every tenth connection.
        var alive = 0
        sockets.forEach { s =>
          if alive < connections / 10 then
            try
              s.getOutputStream.write("GET /hello HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(ISO_8859_1))
              if readResponse(s.getInputStream) == "Hello, World!" then alive += 1
            catch case _: Exception => ()
        }
        sockets.forEach(s => try s.close() catch case _: Exception => ())
        val perHeap = (heap(after) - heap(before)).toDouble / sockets.size
        val perWs   = (wsAfter - wsBefore).toDouble / sockets.size
        log(f"$kind%-14s opened ${sockets.size} of $connections in $openMs ms, ${failures.get} failed; before: $before ws=${wsBefore / 1024} KiB; after: $after ws=${wsAfter / 1024} KiB")
        log(f"$kind%-14s per connection: heap ${perHeap / 1024}%.1f KiB, working set ${perWs / 1024}%.1f KiB; ${alive} of ${connections / 10} probed connections answered again")
        if failures.get > 0 || alive < connections / 10 then ok = false
      finally child.stop()
    log("```")
    Files.writeString(out, lines.mkString("", "\n", "\n"), UTF_8)
    ok
