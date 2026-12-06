package com.anjunar.scalaee.servlet.s0.exp2

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.{SSLSocket, SSLSocketFactory}

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.exp2.Client.*
import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.jvm.{EngineOptions, JvmServer}
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiment 2 (docs/ARCHITECTURE.md 18.1), the part that runs on HotSpot and as a native image: the JVM engine on
  * real sockets, plain and TLS, on virtual threads (A-S2). Prints one section per scenario, compared with exp2/golden/.
  * The malformed-request corpus and the benchmark against Undertow are in exp2-bench (JVM only).
  */
object Main:
  val keyStorePath     = "target/s0/exp2/keystore.p12"
  val keyStorePassword = "s0-test-only"

  def main(args: Array[String]): Unit =
    val all: Seq[(String, () => Unit)] = Seq(
      "engine-basics"      -> basics,
      "engine-keep-alive"  -> keepAlive,
      "engine-concurrency" -> concurrency,
      "engine-dispatch"    -> dispatch,
      "engine-container"   -> container,
      "engine-upgrade"     -> upgrade,
      "engine-limits"      -> limits,
      "engine-tls"         -> tls
    )
    for (name, body) <- all do
      println(s"=== $name")
      try body()
      catch case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}")
    System.exit(0)

  // -- the handlers -----------------------------------------------------------------------------------------------------

  def text(x: HttpServerExchange, s: String): Unit =
    x.responseHeaders.put("Content-Type", "text/plain")
    x.responseSender.send(s)

  val root: HttpHandler = new PathHandler(Handlers.notFound)
    .addExactPath("/hello", HttpHandler(x => text(x, "hello")))
    .addExactPath("/echo", HttpHandler(x =>
      x.requestReceiver.receiveFullBytes(b => text(x, s"${b.length}:${new String(b, UTF_8)}"), t => x.fail(t))))
    .addExactPath("/blocking-echo", HttpHandler(x =>
      val b = x.startBlocking().inputStream.readAllBytes()
      text(x, s"${b.length}:${new String(b, UTF_8)}")))
    .addExactPath("/stream", HttpHandler(x =>
      x.responseSender.send("one ".getBytes(UTF_8), () => (), t => x.fail(t))
      x.responseSender.send("two".getBytes(UTF_8), () => (), t => x.fail(t))
      x.endExchange()))
    .addExactPath("/thread", HttpHandler(x => text(x, s"virtual=${Thread.currentThread().isVirtual}")))
    .addExactPath("/later", HttpHandler(x =>
      x.dispatch()
      Thread.ofVirtual().start(() =>
        Thread.sleep(50)
        text(x, "completed by another thread"))))
    .addExactPath("/execute", HttpHandler(x =>
      x.dispatch()
      val handlerThread = Thread.currentThread()
      Thread.ofVirtual().start(() =>
        Thread.sleep(20)
        x.execute(text(x, s"ran on the handler's thread: ${Thread.currentThread() eq handlerThread}")))))
    .addExactPath("/upgrade", HttpHandler(x =>
      x.upgrade("echo") { raw =>
        raw.onData(b => raw.write(("echo:" + new String(b, UTF_8)).getBytes(UTF_8)), () => ())
      }))
    .addExactPath("/fail-late", HttpHandler(x =>
      x.responseSender.send("partial".getBytes(UTF_8), () => (), _ => ())
      throw new IllegalStateException("after the start")))
    .addExactPath("/no-content", HttpHandler(x =>
      x.statusCode = 204
      x.endExchange()))
    .handler

  def withServer[T](handler: HttpHandler, options: EngineOptions = EngineOptions(), context: Option[javax.net.ssl.SSLContext] = None)(body: (JvmServer, Int) => T): T =
    val server = new JvmServer(handler, options, context)
    val errors = new ConcurrentLinkedQueue[String]()
    server.errorListener = (_, t) => errors.add(s"${t.getClass.getSimpleName}: ${t.getMessage}")
    val port = server.start()
    try body(server, port)
    finally
      server.stop()
      if !errors.isEmpty then println(s"  reported: ${errors.toArray.mkString(" | ")}")

  def exchange(port: Int, label: String, request: Array[Byte], head: Boolean = false, idle: Int = 400, halfClose: Boolean = false): Unit =
    val raw            = talk(port, request, idle, halfClose)
    val (rs, problem)  = parseAll(raw.bytes, head)
    println(s"$label -> ${if rs.isEmpty then "no response" else rs.map(show).mkString(" | ")}${problem.fold("")(p => s" | unparsed: $p")}${if raw.closed then " (closed)" else ""}")

  // -- scenarios --------------------------------------------------------------------------------------------------------

  private def basics(): Unit = withServer(root) { (_, port) =>
    exchange(port, "GET /hello", crlf("GET /hello HTTP/1.1", "Host: localhost"))
    exchange(port, "HEAD /hello", crlf("HEAD /hello HTTP/1.1", "Host: localhost"), head = true)
    exchange(port, "POST /echo", crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 5") ++ "hello".getBytes(UTF_8))
    exchange(port, "POST /blocking-echo chunked, extension, trailer",
      crlf("POST /blocking-echo HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
        "\r\n5;name=value\r\nhello\r\n6\r\n world\r\n0\r\nX-Trailer: t\r\n\r\n".getBytes(ISO_8859_1))
    exchange(port, "GET /stream", crlf("GET /stream HTTP/1.1", "Host: localhost"))
    exchange(port, "GET /no-content", crlf("GET /no-content HTTP/1.1", "Host: localhost"))
    exchange(port, "GET /thread", crlf("GET /thread HTTP/1.1", "Host: localhost"))
    exchange(port, "GET /nothing", crlf("GET /nothing HTTP/1.1", "Host: localhost"))
    exchange(port, "GET absolute form", crlf("GET http://localhost/hello HTTP/1.1", "Host: localhost"))
    exchange(port, "GET dot segments", crlf("GET /x/../hello HTTP/1.1", "Host: localhost"))
    exchange(port, "GET HTTP/1.0", crlf("GET /hello HTTP/1.0"))
    exchange(port, "GET Connection: close", crlf("GET /hello HTTP/1.1", "Host: localhost", "Connection: close"))
    exchange(port, "GET /fail-late", crlf("GET /fail-late HTTP/1.1", "Host: localhost"))
    exchange(port, "GET bare LF", "GET /hello HTTP/1.1\nHost: localhost\n\n".getBytes(ISO_8859_1))
    expectContinue(port)
  }

  /** `Expect: 100-continue`: the head alone, the interim response, then the body. */
  private def expectContinue(port: Int): Unit =
    val s = connect(port)
    try
      val out = s.getOutputStream
      out.write(crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 4", "Expect: 100-continue"))
      out.flush()
      s.setSoTimeout(2000)
      val in      = s.getInputStream
      val interim = read(in, headRequest = false)
      out.write("body".getBytes(UTF_8))
      out.flush()
      val last = read(in, headRequest = false)
      println(s"POST /echo with Expect: 100-continue -> ${show(interim)} | ${show(last)}")
    finally s.close()

  private def keepAlive(): Unit = withServer(root) { (server, port) =>
    exchange(port, "pipelined: GET /hello, POST /echo, GET /thread",
      crlf("GET /hello HTTP/1.1", "Host: localhost") ++
        crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 3") ++ "abc".getBytes(UTF_8) ++
        crlf("GET /thread HTTP/1.1", "Host: localhost"))
    exchange(port, "an unread body is drained: POST /hello (10 bytes), GET /thread",
      crlf("POST /hello HTTP/1.1", "Host: localhost", "Content-Length: 10") ++ "0123456789".getBytes(UTF_8) ++
        crlf("GET /thread HTTP/1.1", "Host: localhost"))
    exchange(port, "an unread chunked body is drained: POST /hello, GET /thread",
      crlf("POST /hello HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
        "\r\n3\r\nabc\r\n0\r\n\r\n".getBytes(ISO_8859_1) ++ crlf("GET /thread HTTP/1.1", "Host: localhost"))
    println(s"  connections accepted: ${server.acceptedConnections}")
  }

  private def concurrency(): Unit = withServer(root) { (server, port) =>
    val connections = 200
    val requests    = 25
    val ok          = new AtomicInteger
    val virtual     = new AtomicInteger
    val failures    = new ConcurrentLinkedQueue[String]()
    val done        = new CountDownLatch(connections)
    for _ <- 1 to connections do
      Thread.ofVirtual().start(() =>
        try
          val s = connect(port)
          try
            s.setSoTimeout(10000)
            val out = s.getOutputStream
            val in  = new java.io.BufferedInputStream(s.getInputStream)
            for _ <- 1 to requests do
              out.write(crlf("GET /thread HTTP/1.1", "Host: localhost"))
              out.flush()
              val r = read(in, headRequest = false)
              if r.status == 200 then ok.incrementAndGet()
              if r.text == "virtual=true" then virtual.incrementAndGet()
          finally s.close()
        catch case NonFatal(t) => failures.add(s"${t.getClass.getSimpleName}: ${t.getMessage}")
        finally done.countDown())
    val finished = done.await(60, TimeUnit.SECONDS)
    println(s"  $connections kept-alive connections x $requests requests: ${ok.get} answered 200, ${virtual.get} on a virtual thread, finished=$finished")
    println(s"  connections accepted: ${server.acceptedConnections}")
    if !failures.isEmpty then println(s"  FAIL client errors: ${failures.size}: ${failures.peek()}")
  }

  private def dispatch(): Unit = withServer(root) { (_, port) =>
    val s = connect(port)
    try
      s.setSoTimeout(5000)
      val out = s.getOutputStream
      val in  = new java.io.BufferedInputStream(s.getInputStream)
      for path <- Seq("/later", "/execute", "/hello") do
        out.write(crlf(s"GET $path HTTP/1.1", "Host: localhost"))
        out.flush()
        println(s"GET $path on one connection -> ${show(read(in, headRequest = false))}")
    finally s.close()
  }

  private def container(): Unit =
    val info = new DeploymentInfo
    var counter = 0
    info.sessionIds = () => { counter += 1; s"sid-$counter" }
    def servlet(name: String, mapping: String, async: Boolean = false)(f: (HttpServletRequest, HttpServletResponse) => Unit) =
      ServletInfo(name, InstanceFactory.immediate(new HttpServlet:
        override def service(request: HttpServletRequest, response: HttpServletResponse): Unit = f(request, response)
      ), Seq(mapping), asyncSupported = async)
    info.addServlet(servlet("form", "/form")((req, res) =>
      res.contentType = "text/plain"
      res.writer.write(s"buffered=${req.isBodyBuffered} name=${req.getParameter("name").getOrElse("-")} thread=${if Thread.currentThread().isVirtual then "virtual" else "platform"}")))
    info.addServlet(servlet("count", "/count")((req, res) =>
      val session = req.getSession()
      val n = session.getAttribute("n").map(_.asInstanceOf[Int]).getOrElse(0) + 1
      session.setAttribute("n", n)
      res.writer.write(s"session=${session.id} n=$n")))
    val executor = Executors.newVirtualThreadPerTaskExecutor()
    info.addServlet(servlet("async", "/async", async = true)((req, res) =>
      val ctx = req.startAsync()
      ctx.completeWith(Future {
        Thread.sleep(30)
        res.writer.write("completed on another virtual thread")
      }(using ExecutionContext.fromExecutor(executor)))))
    info.addServlet(servlet("big", "/big")((_, res) => res.writer.write("x" * 20000)))
    val manager = new DeploymentManager(info)
    manager.deploy()
    withServer(manager.start()) { (_, port) =>
      exchange(port, "POST /form", crlf("POST /form HTTP/1.1", "Host: localhost", "Content-Type: application/x-www-form-urlencoded", "Content-Length: 16") ++ "name=J%C3%BCrgen".getBytes(ISO_8859_1))
      val first = talk(port, crlf("GET /count HTTP/1.1", "Host: localhost"))
      val r1    = parseAll(first.bytes)._1.head
      println(s"GET /count -> ${show(r1)}")
      exchange(port, "GET /count (cookie)", crlf("GET /count HTTP/1.1", "Host: localhost", "Cookie: JSESSIONID=sid-1"))
      exchange(port, "GET /async", crlf("GET /async HTTP/1.1", "Host: localhost"), idle = 1000)
      exchange(port, "GET /big", crlf("GET /big HTTP/1.1", "Host: localhost"))
    }
    executor.shutdown()

  private def upgrade(): Unit = withServer(root) { (_, port) =>
    val s = connect(port)
    try
      s.setSoTimeout(2000)
      val out = s.getOutputStream
      val in  = new java.io.BufferedInputStream(s.getInputStream)
      out.write(crlf("GET /upgrade HTTP/1.1", "Host: localhost", "Connection: Upgrade", "Upgrade: echo"))
      out.flush()
      println(s"GET /upgrade -> ${show(read(in, headRequest = true))}")
      out.write("ping".getBytes(UTF_8))
      out.flush()
      val buf = new Array[Byte](64)
      val n   = in.read(buf)
      println(s"  raw bytes after the 101: sent 'ping', received '${new String(buf, 0, n, UTF_8)}'")
    finally s.close()
  }

  private def limits(): Unit =
    val options = EngineOptions(maxRequestLine = 100, maxHeaderSection = 400, maxHeaders = 10, maxEntitySize = 100,
      headTimeoutMillis = 300, idleTimeoutMillis = 500)
    withServer(root, options) { (_, port) =>
      exchange(port, "request line over 100 bytes", crlf(s"GET /${"a" * 120} HTTP/1.1", "Host: localhost"))
      exchange(port, "header section over 400 bytes", crlf("GET /hello HTTP/1.1", "Host: localhost", s"X-Big: ${"b" * 500}"))
      exchange(port, "11 headers", crlf(Seq("GET /hello HTTP/1.1", "Host: localhost") ++ (1 to 10).map(i => s"X-$i: v")*))
      exchange(port, "Content-Length 200 over a limit of 100", crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 200") ++ Array.fill[Byte](200)(65))
      exchange(port, "chunked 150 bytes over a limit of 100",
        crlf("POST /echo HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
          s"\r\n96\r\n${"c" * 150}\r\n0\r\n\r\n".getBytes(ISO_8859_1))
      exchange(port, "malformed chunk size read by the handler",
        crlf("POST /blocking-echo HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
          "\r\nzz\r\nhello\r\n0\r\n\r\n".getBytes(ISO_8859_1))
      val t0 = System.nanoTime()
      exchange(port, "slow head: no blank line within 300 ms", "GET /hello HTTP/1.1\r\nHost: localhost\r\n".getBytes(ISO_8859_1), idle = 1500)
      val slow = (System.nanoTime() - t0) / 1000000
      println(s"  answered after 300 ms and before 1500 ms: ${slow >= 250 && slow < 1500}")
      val t1 = System.nanoTime()
      val idle = talk(port, Array.emptyByteArray, idleMillis = 2000)
      val idleMs = (System.nanoTime() - t1) / 1000000
      println(s"idle connection -> ${if idle.bytes.isEmpty then "no response" else "a response"}${if idle.closed then " (closed)" else ""}, after 500 ms and before 2000 ms: ${idleMs >= 400 && idleMs < 2000}")
    }

  private def tls(): Unit =
    val ks      = keyStore(keyStorePath, keyStorePassword)
    val context = serverContext(ks, keyStorePassword)
    val factory = clientFactory(ks)
    withServer(root, EngineOptions(), Some(context)) { (_, port) =>
      val s = connect(port, factory).asInstanceOf[SSLSocket]
      try
        s.startHandshake()
        val session = s.getSession
        println(s"  handshake: protocol ${session.getProtocol}, ALPN '${s.getApplicationProtocol}', peer ${session.getPeerPrincipal.getName}")
        s.setSoTimeout(5000)
        val out = s.getOutputStream
        val in  = new java.io.BufferedInputStream(s.getInputStream)
        for path <- Seq("/hello", "/thread", "/later") do
          out.write(crlf(s"GET $path HTTP/1.1", "Host: localhost"))
          out.flush()
          println(s"GET $path over TLS, one connection -> ${show(read(in, headRequest = false))}")
      finally s.close()
      val ok   = new AtomicInteger
      val done = new CountDownLatch(20)
      for _ <- 1 to 20 do
        Thread.ofVirtual().start(() =>
          try
            val r = talk(port, crlf("GET /hello HTTP/1.1", "Host: localhost", "Connection: close"), 2000, factory = factory)
            if parseAll(r.bytes)._1.headOption.exists(_.status == 200) then ok.incrementAndGet()
          catch case NonFatal(_) => ()
          finally done.countDown())
      done.await(30, TimeUnit.SECONDS)
      println(s"  20 concurrent TLS connections: ${ok.get} answered 200")
    }
