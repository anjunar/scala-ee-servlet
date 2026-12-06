package com.anjunar.scalaee.servlet.s0.exp3

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.typedarray.Uint8Array
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.exp3.NodeClient.*
import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.node.{Bytes, NodeOptions, NodeServer}
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiment 3 (docs/ARCHITECTURE.md 18.1): Node's engine on `node:http`, linked to JavaScript and to WebAssembly.
  * Without arguments, the conformance log (exp3/golden/); `serve <kind>` for the benchmarks run from exp2-bench;
  * `copy-bench` for the cost of copying bodies between JavaScript buffers and Scala arrays (B-S3).
  */
object Main:
  private def argv: List[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toList.drop(2)

  private def exit(code: Int): Unit = js.Dynamic.global.process.exit(code)

  def main(args: Array[String]): Unit =
    argv match
      case Nil                    => conformance()
      case "serve" :: kind :: Nil => serve(kind)
      case "copy-bench" :: Nil    => copyBench()
      case other =>
        println(s"usage: [serve <kind> | copy-bench], not ${other.mkString(" ")}")
        exit(2)

  // -- handlers -----------------------------------------------------------------------------------------------------------

  def text(x: HttpServerExchange, s: String): Unit =
    x.responseHeaders.put("Content-Type", "text/plain")
    x.responseSender.send(s)

  var drains = 0

  val root: HttpHandler = new PathHandler(Handlers.notFound)
    .addExactPath("/hello", HttpHandler(x => text(x, "hello")))
    .addExactPath("/echo", HttpHandler(x =>
      x.requestReceiver.receiveFullBytes(b => text(x, s"${b.length}:${new String(b, UTF_8)}"), t => x.fail(t))))
    .addExactPath("/stream", HttpHandler(x =>
      x.responseSender.send("one ".getBytes(UTF_8), () => (), t => x.fail(t))
      x.responseSender.send("two".getBytes(UTF_8), () => (), t => x.fail(t))
      x.endExchange()))
    .addExactPath("/no-content", HttpHandler(x =>
      x.statusCode = 204
      x.endExchange()))
    .addExactPath("/blocking", HttpHandler(x =>
      try x.startBlocking()
      catch case e: IllegalStateException => text(x, s"startBlocking: ${e.getMessage}")))
    .addExactPath("/later", HttpHandler(x =>
      x.dispatch()
      setTimeout(50)(text(x, "completed in a later turn"))))
    .addExactPath("/execute", HttpHandler(x =>
      x.dispatch()
      setTimeout(10)(x.execute(text(x, "ran through execute")))))
    .addExactPath("/upgrade", HttpHandler(x =>
      x.upgrade("echo") { raw =>
        raw.onData(b => raw.write(("echo:" + new String(b, UTF_8)).getBytes(UTF_8)), () => ())
      }))
    .addExactPath("/fail-late", HttpHandler(x =>
      x.responseSender.send("partial".getBytes(UTF_8), () => (), _ => ())
      throw new IllegalStateException("after the start")))
    .addExactPath("/slow-reader", HttpHandler(x =>
      // Request backpressure (A-S7): pause after every chunk, resume a millisecond later.
      var received = 0L
      var pauses   = 0
      val receiver = x.requestReceiver
      receiver.receivePartialBytes(
        (chunk, last) =>
          if last then text(x, s"received=$received paused=${pauses > 0}")
          else
            received += chunk.length
            pauses += 1
            receiver.pause()
            setTimeout(1)(receiver.resume())
        ,
        t => x.fail(t))))
    .addExactPath("/big", HttpHandler(x =>
      // Response backpressure (A-S7): the next 64 kB only when the last has left.
      val chunk  = Array.fill[Byte](64 * 1024)('b'.toByte)
      val total  = x.queryParameters.find(_._1 == "mb").map(_._2.toInt).getOrElse(1) * 16
      drains = 0
      x.responseHeaders.put("Content-Length", (total.toLong * chunk.length).toString)
      def next(i: Int): Unit =
        if i == total then x.endExchange()
        else
          var synchronous = true
          x.responseSender.send(chunk, () => { if !synchronous then drains += 1; next(i + 1) }, t => x.fail(t))
          synchronous = false
      next(0)))
    .handler

  val echo: HttpHandler = HttpHandler(x =>
    x.requestReceiver.receiveFullBytes(b => x.responseSender.send(s"len=${b.length}"), t => x.fail(t)))

  def helloServlet(): HttpHandler =
    val info = new DeploymentInfo
    info.addServlet(ServletInfo("hello", InstanceFactory.immediate(new HttpServlet:
      override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
        response.contentType = "text/plain"
        response.writer.write("Hello, World!")
    ), Seq("/hello")))
    val m = new DeploymentManager(info)
    m.deploy()
    m.start()

  val hello: HttpHandler = new PathHandler(Handlers.notFound)
    .addExactPath("/hello", HttpHandler { x =>
      x.responseHeaders.put("Content-Type", "text/plain")
      x.responseSender.send("Hello, World!")
    })
    .handler

  // -- serve, for the benchmarks ------------------------------------------------------------------------------------------

  private def serve(kind: String): Unit =
    val handler = kind match
      case "s0-core"    => hello
      case "s0-servlet" => helloServlet()
      case "s0-echo"    => echo
      case other        => throw new IllegalArgumentException(other)
    val server = new NodeServer(handler, NodeOptions(maxEntitySize = 64L * 1024 * 1024))
    server.start().foreach { port =>
      println(s"READY $port")
      val stdin = js.Dynamic.global.process.stdin
      stdin.on("end", (() => exit(0)): js.Function0[Unit])
      stdin.resume()
    }

  // -- B-S3: copies ------------------------------------------------------------------------------------------------------

  private def now(): Double = js.Dynamic.global.performance.now().asInstanceOf[Double]

  private def copyBench(): Unit =
    for size <- Seq(1024, 100 * 1024, 10 * 1024 * 1024) do
      val u     = new Uint8Array(size)
      val iters = math.max(5, 200 * 1024 * 1024 / size)
      var keep  = 0L
      for _ <- 1 to math.max(2, iters / 10) do keep += Bytes.toScala(u).length // warm-up
      val t0 = now()
      for _ <- 1 to iters do keep += Bytes.toScala(u).length
      val toScala = (now() - t0) / iters
      val a  = new Array[Byte](size)
      for _ <- 1 to math.max(2, iters / 10) do keep += Bytes.toJS(a).length
      val t1 = now()
      for _ <- 1 to iters do keep += Bytes.toJS(a).length
      val toJS = (now() - t1) / iters
      def mbps(ms: Double) = size / 1048576.0 / (ms / 1000)
      println(f"copy ${size}%9d bytes: JavaScript to Scala ${toScala * 1000}%10.1f µs (${mbps(toScala)}%8.0f MB/s), Scala to JavaScript ${toJS * 1000}%10.1f µs (${mbps(toJS)}%8.0f MB/s) [$keep]")
    exit(0)

  // -- the conformance log -----------------------------------------------------------------------------------------------

  private def conformance(): Unit =
    val all: Seq[(String, () => Future[Unit])] = Seq(
      "node-basics"               -> basics,
      "node-keep-alive"           -> keepAlive,
      "node-request-backpressure" -> requestBackpressure,
      "node-response-backpressure" -> responseBackpressure,
      "node-upgrade"              -> upgrade,
      "node-limits"               -> limits,
      "node-container"            -> container
    )
    all.foldLeft(Future.unit) { case (acc, (name, body)) =>
      acc.flatMap { _ =>
        println(s"=== $name")
        (try body() catch case NonFatal(t) => Future.failed(t))
          .recover { case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}") }
      }
    }.onComplete(_ => exit(0))

  def withServer(handler: HttpHandler, options: NodeOptions = NodeOptions())(body: Int => Future[Unit]): Future[Unit] =
    val server = new NodeServer(handler, options)
    val errors = scala.collection.mutable.ArrayBuffer.empty[String]
    server.errorListener = (_, t) => errors += s"${t.getClass.getSimpleName}: ${t.getMessage}"
    server.start().flatMap { port =>
      body(port).transformWith { r =>
        server.stop().map { _ =>
          if errors.nonEmpty then println(s"  reported: ${errors.mkString(" | ")}")
          r.get
        }
      }
    }

  def exchange(port: Int, label: String, request: Array[Byte], head: Boolean = false, idle: Int = 400, halfClose: Boolean = false): Future[Unit] =
    talk(port, request, idle, halfClose).map { raw =>
      val (rs, problem) = parseAll(raw.bytes, head)
      println(s"$label -> ${if rs.isEmpty then "no response" else rs.map(show).mkString(" | ")}${problem.fold("")(p => s" | unparsed: $p")}${if raw.closed then " (closed)" else ""}")
    }

  /** Runs the steps one after the other. */
  def steps(fs: (() => Future[Unit])*): Future[Unit] = fs.foldLeft(Future.unit)((acc, f) => acc.flatMap(_ => f()))

  private def basics(): Future[Unit] = withServer(root) { port =>
    steps(
      () => exchange(port, "GET /hello", crlf("GET /hello HTTP/1.1", "Host: localhost")),
      () => exchange(port, "HEAD /hello", crlf("HEAD /hello HTTP/1.1", "Host: localhost"), head = true),
      () => exchange(port, "POST /echo", crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 5") ++ "hello".getBytes(UTF_8)),
      () => exchange(port, "POST /echo chunked, extension, trailer",
        crlf("POST /echo HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
          "\r\n5;name=value\r\nhello\r\n6\r\n world\r\n0\r\nX-Trailer: t\r\n\r\n".getBytes(ISO_8859_1)),
      () => exchange(port, "GET /stream", crlf("GET /stream HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET /no-content", crlf("GET /no-content HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET /blocking", crlf("GET /blocking HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET /later", crlf("GET /later HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET /execute", crlf("GET /execute HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET /nothing", crlf("GET /nothing HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET dot segments", crlf("GET /x/../hello HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET path leaving its root", crlf("GET /../hello HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET encoded slash", crlf("GET /a%2Fb HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET HTTP/1.0", crlf("GET /hello HTTP/1.0")),
      () => exchange(port, "GET Connection: close", crlf("GET /hello HTTP/1.1", "Host: localhost", "Connection: close")),
      () => exchange(port, "GET /fail-late", crlf("GET /fail-late HTTP/1.1", "Host: localhost")),
      () => exchange(port, "GET bare LF", "GET /hello HTTP/1.1\nHost: localhost\n\n".getBytes(ISO_8859_1)),
      () => exchange(port, "POST Content-Length and chunked", crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 5", "Transfer-Encoding: chunked") ++ "0\r\n\r\n".getBytes(ISO_8859_1)),
      () => expectContinue(port)
    )
  }

  /** `Expect: 100-continue`: the head alone, the interim response, then the body (A-S7). */
  private def expectContinue(port: Int): Future[Unit] =
    val c = new Conversation(port)
    for
      _       <- c.ready
      _        = c.send(crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 4", "Expect: 100-continue"))
      interim <- c.next()
      _        = c.send("body".getBytes(UTF_8))
      last    <- c.next()
    yield
      println(s"POST /echo with Expect: 100-continue -> ${show(interim)} | ${show(last)}")
      c.close()

  private def keepAlive(): Future[Unit] = withServer(root) { port =>
    steps(
      () => exchange(port, "pipelined: GET /hello, POST /echo, GET /hello",
        crlf("GET /hello HTTP/1.1", "Host: localhost") ++
          crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 3") ++ "abc".getBytes(UTF_8) ++
          crlf("GET /hello HTTP/1.1", "Host: localhost")),
      () => exchange(port, "an unread body: POST /hello (10 bytes), GET /hello",
        crlf("POST /hello HTTP/1.1", "Host: localhost", "Content-Length: 10") ++ "0123456789".getBytes(UTF_8) ++
          crlf("GET /hello HTTP/1.1", "Host: localhost")),
      () =>
        val c = new Conversation(port)
        for
          _ <- c.ready
          _  = c.send(crlf("GET /later HTTP/1.1", "Host: localhost"))
          a <- c.next()
          _  = c.send(crlf("GET /hello HTTP/1.1", "Host: localhost"))
          b <- c.next()
        yield
          println(s"GET /later, then GET /hello on one connection -> ${show(a)} | ${show(b)}")
          c.close()
    )
  }

  private def requestBackpressure(): Future[Unit] = withServer(root, NodeOptions(maxEntitySize = 64L * 1024 * 1024)) { port =>
    val size   = 8 * 1024 * 1024
    val chunk  = Array.fill[Byte](64 * 1024)('a'.toByte)
    val c      = new Conversation(port)
    var falses = 0
    def write(i: Int): Future[Unit] =
      if i == size / chunk.length then Future.unit
      else if c.send(chunk) then write(i + 1)
      else
        falses += 1
        val p = Promise[Unit]()
        c.socket.once("drain", () => p.success(()))
        p.future.flatMap(_ => write(i + 1))
    for
      _ <- c.ready
      _  = c.send(crlf("POST /slow-reader HTTP/1.1", "Host: localhost", s"Content-Length: $size"))
      _ <- write(0)
      r <- c.next()
    yield
      println(s"POST /slow-reader, 8 MB -> ${show(r)}")
      println(s"  the client's writes were held back by the server: ${falses > 0}")
      c.close()
  }

  private def responseBackpressure(): Future[Unit] = withServer(root) { port =>
    val c = new Conversation(port)
    for
      _ <- c.ready
      _  = c.socket.pause()
      _  = c.send(crlf("GET /big?mb=32 HTTP/1.1", "Host: localhost"))
      _ <- sleep(300)
      _  = c.socket.resume()
      r <- c.next()
    yield
      println(s"GET /big?mb=32, the client reading only after 300 ms -> ${r.status}, ${r.body.length} bytes, all 'b': ${r.body.forall(_ == 'b'.toByte)}")
      println(s"  the handler waited for drain: ${drains > 0}")
      c.close()
  }

  private def upgrade(): Future[Unit] = withServer(root) { port =>
    val c = new Conversation(port)
    for
      _ <- c.ready
      _  = c.send(crlf("GET /upgrade HTTP/1.1", "Host: localhost", "Connection: Upgrade", "Upgrade: echo"))
      r <- c.next(head = true)
      _  = c.send("ping".getBytes(UTF_8))
      _ <- sleep(100)
    yield
      println(s"GET /upgrade -> ${show(r)}")
      println(s"  raw bytes after the 101: sent 'ping', received '${new String(c.rest(), UTF_8)}'")
      c.close()
  }

  private def limits(): Future[Unit] =
    val options = NodeOptions(maxHeaderSize = 400, maxEntitySize = 100, headersTimeoutMillis = 500, requestTimeoutMillis = 1000,
      keepAliveTimeoutMillis = 500, checkIntervalMillis = 100)
    withServer(root, options) { port =>
      steps(
        () => exchange(port, "header section over 400 bytes", crlf("GET /hello HTTP/1.1", "Host: localhost", s"X-Big: ${"b" * 500}")),
        () => exchange(port, "Content-Length 200 over a limit of 100", crlf("POST /echo HTTP/1.1", "Host: localhost", "Content-Length: 200") ++ Array.fill[Byte](200)(65)),
        () => exchange(port, "chunked 150 bytes over a limit of 100",
          crlf("POST /echo HTTP/1.1", "Host: localhost", "Transfer-Encoding: chunked").dropRight(2) ++
            s"\r\n96\r\n${"c" * 150}\r\n0\r\n\r\n".getBytes(ISO_8859_1)),
        () =>
          val t0 = now()
          exchange(port, "slow head: no blank line within 500 ms", "GET /hello HTTP/1.1\r\nHost: localhost\r\n".getBytes(ISO_8859_1), idle = 3000).map { _ =>
            val ms = now() - t0
            println(s"  answered after 500 ms and before 3000 ms: ${ms >= 400 && ms < 3000}")
          },
        () =>
          val t0 = now()
          talk(port, crlf("GET /hello HTTP/1.1", "Host: localhost"), idleMillis = 3000).map { raw =>
            val ms = now() - t0
            println(s"a kept-alive connection left idle -> ${parseAll(raw.bytes)._1.map(_.status).mkString(",")}${if raw.closed then " (closed)" else ""}, closed after 500 ms and before 3000 ms: ${raw.closed && ms >= 400 && ms < 3000}")
          }
      )
    }

  private def container(): Future[Unit] =
    val info = new DeploymentInfo
    var counter = 0
    info.sessionIds = () => { counter += 1; s"sid-$counter" }
    def servlet(name: String, mapping: String, async: Boolean = false)(f: (HttpServletRequest, HttpServletResponse) => Unit) =
      ServletInfo(name, InstanceFactory.immediate(new HttpServlet:
        override def service(request: HttpServletRequest, response: HttpServletResponse): Unit = f(request, response)
      ), Seq(mapping), asyncSupported = async)
    info.addServlet(servlet("form", "/form")((req, res) =>
      res.contentType = "text/plain"
      res.writer.write(s"buffered=${req.isBodyBuffered} name=${req.getParameter("name").getOrElse("-")}")))
    info.addServlet(servlet("count", "/count")((req, res) =>
      val session = req.getSession()
      val n = session.getAttribute("n").map(_.asInstanceOf[Int]).getOrElse(0) + 1
      session.setAttribute("n", n)
      res.writer.write(s"session=${session.id} n=$n")))
    info.addServlet(servlet("async", "/async", async = true)((req, res) =>
      val ctx = req.startAsync()
      ctx.completeWith(sleep(30).map(_ => res.writer.write("completed in a later turn")))))
    info.addServlet(servlet("big", "/big")((_, res) => res.writer.write("x" * 20000)))
    val manager = new DeploymentManager(info)
    manager.deploy()
    withServer(manager.start()) { port =>
      steps(
        () => exchange(port, "POST /form", crlf("POST /form HTTP/1.1", "Host: localhost", "Content-Type: application/x-www-form-urlencoded", "Content-Length: 16") ++ "name=J%C3%BCrgen".getBytes(ISO_8859_1)),
        () => exchange(port, "GET /count", crlf("GET /count HTTP/1.1", "Host: localhost")),
        () => exchange(port, "GET /count (cookie)", crlf("GET /count HTTP/1.1", "Host: localhost", "Cookie: JSESSIONID=sid-1")),
        () => exchange(port, "GET /async", crlf("GET /async HTTP/1.1", "Host: localhost"), idle = 1000),
        () => exchange(port, "GET /big", crlf("GET /big HTTP/1.1", "Host: localhost"))
      )
    }
