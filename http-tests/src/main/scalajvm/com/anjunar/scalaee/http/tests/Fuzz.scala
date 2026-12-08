package com.anjunar.scalaee.http.tests

import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.{Files, Path}
import java.util.concurrent.atomic.{AtomicInteger, AtomicLong}
import java.util.concurrent.{ConcurrentHashMap, Executors, TimeUnit}

import scala.concurrent.Await
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Random
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.jvm.JvmEngine

/** The hardening of S6 (docs/ARCHITECTURE.md 14, 18.2): requests mutated from a corpus of valid ones, sent over loopback
  * sockets to the JVM's engine in this process. The client writes a case, half-closes and reads until the server closes.
  * A case fails when the engine answers 500 or a status no rule of the parser gives, writes what is no HTTP response,
  * keeps the connection open five seconds after the client's end, or reports an exception other than the client's
  * own. At the end the engine must still answer a plain request and have closed every connection. Seeded: the same
  * seed gives the same cases. Failing inputs are written to `<out>/failures/`.
  */
object Fuzz:
  private def b(s: String): Array[Byte] = s.getBytes(ISO_8859_1)

  private val seeds: Vector[Array[Byte]] = Vector(
    "GET / HTTP/1.1\r\nHost: a\r\n\r\n",
    "GET /path/to/x?q=1&r=%20s HTTP/1.1\r\nHost: example.com:8080\r\nAccept: */*\r\nUser-Agent: fuzz\r\n\r\n",
    "POST /p HTTP/1.1\r\nHost: a\r\nContent-Length: 11\r\nContent-Type: text/plain\r\n\r\nhello world",
    "POST /p HTTP/1.1\r\nHost: a\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nX-Trailer: t\r\n\r\n",
    "PUT /p HTTP/1.1\r\nHost: a\r\nExpect: 100-continue\r\nContent-Length: 4\r\n\r\nbody",
    "GET / HTTP/1.0\r\n\r\n",
    "GET / HTTP/1.0\r\nConnection: keep-alive\r\n\r\nGET /2 HTTP/1.0\r\n\r\n",
    "GET /a HTTP/1.1\r\nHost: a\r\n\r\nGET /b HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n",
    "OPTIONS * HTTP/1.1\r\nHost: a\r\n\r\n",
    "GET http://a/abs HTTP/1.1\r\nHost: a\r\n\r\n",
    "CONNECT a:443 HTTP/1.1\r\nHost: a:443\r\n\r\n",
    "GET /u HTTP/1.1\r\nHost: a\r\nConnection: Upgrade\r\nUpgrade: echo\r\n\r\nping",
    "DELETE /d HTTP/1.1\r\nHost: a\r\nCookie: a=1; b=2\r\nX-Multi: 1\r\nX-Multi: 2\r\n\r\n",
    "POST /p HTTP/1.1\r\nHost: a\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
    // The parser review's F-1: bodies read through the blocking stream (the handler below), chunked and of fixed length,
    // each followed by a request.
    "POST /blocking HTTP/1.1\r\nHost: a\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\n\r\nGET /after HTTP/1.1\r\nHost: a\r\n\r\n",
    "PUT /blocking HTTP/1.1\r\nHost: a\r\nContent-Length: 11\r\n\r\nhello worldGET /after HTTP/1.1\r\nHost: a\r\n\r\n"
  ).map(b)

  private val tokens = Vector("\r\n", "\n", "\r", "\u0000", " ", "\t", ":", ";", ",", "\"", "0", "-1", "99999999999999999999",
    "0x10", "chunked", "Content-Length: 5\r\n", "Transfer-Encoding: chunked\r\n", "Transfer-Encoding: gzip, chunked\r\n",
    "Host: b\r\n", "\r\n\r\n", "HTTP/1.1", "HTTP/2.0", "HTTP/1.1 ", "%00", "%", "..", "/../", "ÿ", "\u0080", " HTTP/1.1\r\n",
    "Expect: 100-continue\r\n", "Connection: close\r\n", "fffffffffffffffff\r\n", "\r\n0\r\n\r\n")

  def mutate(r: Random, input: Array[Byte]): Array[Byte] =
    var a = input
    def at = if a.isEmpty then 0 else r.nextInt(a.length + 1)
    for _ <- 0 until 1 + r.nextInt(4) do
      a = r.nextInt(10) match
        case 0 if a.nonEmpty => // flip a bit
          val c = a.clone(); val i = r.nextInt(c.length); c(i) = (c(i) ^ (1 << r.nextInt(8))).toByte; c
        case 1 => // a random byte
          val i = at; a.take(i) ++ Array(r.nextInt(256).toByte) ++ a.drop(i)
        case 2 if a.nonEmpty => // delete a range
          val i = r.nextInt(a.length); a.take(i) ++ a.drop(i + 1 + r.nextInt(math.min(16, a.length - i)))
        case 3 if a.nonEmpty => // duplicate a range
          val i = r.nextInt(a.length); val n = 1 + r.nextInt(math.min(64, a.length - i)); a.take(i + n) ++ a.slice(i, i + n) ++ a.drop(i + n)
        case 4 => // truncate
          a.take(at)
        case 5 => // splice another seed
          val o = seeds(r.nextInt(seeds.length)); a.take(at) ++ o.drop(r.nextInt(o.length))
        case 6 => // a long run
          val i = at; a.take(i) ++ Array.fill(Seq(100, 5000, 20000, 70000)(r.nextInt(4)))(Seq('a', ' ', '\n', '0', 'X')(r.nextInt(5)).toByte) ++ a.drop(i)
        case 7 => // a header many times
          val i = at; a.take(i) ++ b("X-R: v\r\n" * Seq(50, 101, 500)(r.nextInt(3))) ++ a.drop(i)
        case _ => // a token
          val i = at; a.take(i) ++ b(tokens(r.nextInt(tokens.length))) ++ a.drop(i)
    a

  /** What the parser, the limits and the core may answer (14): everything else is a finding. */
  private val allowed = Set(100, 101, 200, 400, 404, 405, 408, 411, 413, 414, 417, 431, 501, 505)

  final case class Outcome(statuses: Seq[Int], closed: Boolean, issue: Option[String])

  /** One case. With `halfClose` the client ends its side after the request, so that the server sees the end of the
    * stream wherever the request stops; without it the client waits for the server to close, by a response with
    * `Connection: close`, a refusal or a timeout (all two seconds or less here).
    */
  def one(port: Int, bytes: Array[Byte], halfClose: Boolean = true): Outcome =
    val s = connect(port)
    try
      try
        s.getOutputStream.write(bytes)
        s.getOutputStream.flush()
        if halfClose then s.shutdownOutput()
      catch case _: java.io.IOException => () // the server closed early: what it wrote is still read
      val raw          = WireClient.readAll(s, if halfClose then 5000 else 8000)
      val head         = new String(bytes, ISO_8859_1).contains("HEAD")
      val (rs, rest)   = WireClient.parseAll(raw.bytes, headRequest = false)
      Outcome(rs.map(_.status), raw.closed, if head then None else rest)
    finally
      s.close()

  /** Connects that found no free ephemeral port and waited for one: the machine's port pool, not the engine. */
  val portWaits = new AtomicInteger

  /** A connection to the server. A `BindException` comes from the client's own port pool (16,384 ports on Windows,
    * shared with every other program and test on the machine, each closed loopback connection in TIME_WAIT for 120 s)
    * before a byte reaches the server, so the case waits a second and connects again, up to a minute.
    */
  private def connect(port: Int): Socket =
    var attempt = 0
    var socket: Socket = null
    while socket == null do
      val s = new Socket()
      try
        s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
        socket = s
      catch
        case e: java.net.BindException =>
          s.close()
          attempt += 1
          if attempt > 60 then throw e
          if attempt == 1 then portWaits.incrementAndGet()
          Thread.sleep(1000)
    socket

  def run(cases: Int, seed: Long, out: String): Unit =
    val ok = try fuzz(cases, seed, out) catch case NonFatal(t) => { t.printStackTrace(); false }
    System.exit(if ok then 0 else 1)

  private def fuzz(cases: Int, seed: Long, out: String): Boolean =
    val errors = new ConcurrentHashMap[String, AtomicInteger]()
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.MaxEntitySize, 100000L)
      .setOption(ServerOptions.HeadTimeout, 2000)
      .setOption(ServerOptions.BodyTimeout, 2000)
      // Above the second after which an idle connection gives up its buffers, so that cases pass that path too.
      .setOption(ServerOptions.IdleTimeout, 2000)
      .setOption(ServerOptions.RequestTimeout, 3000)
      // Bodies of paths under /blocking are read through the blocking stream, failures caught (F-1); the rest by the
      // receiver.
      .setHandler { x =>
        if x.requestPath.startsWith("/blocking") then
          val text = try x.startBlocking().inputStream.readAllBytes().length.toString catch case NonFatal(t) => "failed"
          x.responseSender.send(text)
        else x.requestReceiver.receiveFullBytes((a: Array[Byte]) => x.responseSender.send(a.length.toString), (_: Throwable) => ())
      }
      .onError((_, t) => if !t.isInstanceOf[HttpStatusException] then errors.computeIfAbsent(t.getClass.getName, _ => new AtomicInteger).incrementAndGet())
      .build()
    val port   = Await.result(server.start(), 10.seconds).head.address.port
    val engine = server.engine.asInstanceOf[JvmEngine]
    val dir    = Path.of(out)
    Files.createDirectories(dir.resolve("failures"))
    val statuses = new ConcurrentHashMap[Int, AtomicInteger]()
    val failures = new ConcurrentHashMap[Int, String]()
    val noAnswer = new AtomicInteger
    val bytes    = new AtomicLong
    val pool     = Executors.newVirtualThreadPerTaskExecutor()
    val clients  = new java.util.concurrent.Semaphore(128)
    val t0       = System.nanoTime()
    for i <- 0 until cases do
      // At most 110 connections a second: Windows keeps a closed loopback connection in TIME_WAIT for 120 s on either
      // side, and 16,384 ephemeral ports run out at about 135 a second.
      val wait = t0 + i * 9000000L - System.nanoTime()
      if wait > 0 then Thread.sleep(wait / 1000000L)
      clients.acquire()
      pool.execute { () =>
       try
        val r     = new Random(seed * 1000003L + i)
        val input = mutate(r, seeds(r.nextInt(seeds.length)))
        bytes.addAndGet(input.length)
        val finding =
          try
            val o = one(port, input, halfClose = i % 2 == 0)
            o.statuses.foreach(st => statuses.computeIfAbsent(st, _ => new AtomicInteger).incrementAndGet())
            if o.statuses.isEmpty then noAnswer.incrementAndGet()
            val bad = o.statuses.filterNot(allowed)
            if bad.nonEmpty then Some(s"status ${bad.mkString(",")}")
            else if !o.closed then Some(if i % 2 == 0 then "the connection stayed open 5 s after the client's end" else "the connection stayed open 8 s")
            else o.issue.map(p => s"no HTTP response: $p")
          catch case NonFatal(t) => Some(s"client failed: $t")
        finding.foreach { f =>
          failures.put(i, f)
          Files.write(dir.resolve("failures").resolve(s"case-$i.bin"), input)
        }
       finally clients.release()
      }
    pool.shutdown()
    pool.awaitTermination(1, TimeUnit.HOURS)
    val ms = (System.nanoTime() - t0) / 1000000
    val after = one(port, b("GET / HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n"))
    var open  = engine.openConnections
    val until = System.currentTimeMillis() + 10000
    while open > 0 && System.currentTimeMillis() < until do { Thread.sleep(50); open = engine.openConnections }
    Await.result(server.stop(), 30.seconds)
    val sane = after.statuses == Seq(200) && after.closed
    val lines = Seq(
      s"S6 hardening: $cases mutated requests (seed $seed, ${bytes.get / 1024} KiB) against the JVM's engine, at most 128 at a time and 110 a second, half of them half-closing, $ms ms",
      s"statuses: ${statuses.asScala.toSeq.sortBy(_._1).map((k, v) => s"$k=${v.get}").mkString(" ")}",
      s"cases without any response (closed at once): ${noAnswer.get}",
      s"exceptions reported to the error listener (other than the refusals, HttpStatusException): ${if errors.isEmpty then "none" else errors.asScala.map((k, v) => s"$k=${v.get}").mkString(" ")}",
      s"a plain request afterwards: ${if sane then "200, closed" else after.toString}",
      s"open connections afterwards: $open",
      s"connects that waited for a free ephemeral port of the client: ${portWaits.get}",
      s"findings: ${failures.size}"
    ) ++ failures.asScala.toSeq.sortBy(_._1).take(50).map((i, f) => s"  case $i: $f") ++
      Seq(s"result: ${if failures.isEmpty && sane && open == 0 && errors.isEmpty then "PASS" else "FAIL"}")
    Files.writeString(dir.resolve("summary.txt"), lines.mkString("", "\n", "\n"))
    lines.foreach(println)
    failures.isEmpty && sane && open == 0 && errors.isEmpty
