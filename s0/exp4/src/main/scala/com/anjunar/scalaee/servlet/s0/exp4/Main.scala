package com.anjunar.scalaee.servlet.s0.exp4

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.collection.mutable
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.exp3.NodeClient.*
import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.node.{NodeOptions, NodeServer}
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiment 4 (docs/ARCHITECTURE.md 18.1): direct style on Node.js, Scala.js linked to WebAssembly with JSPI.
  * Servlets under contract A read and write in blocking style; each request is a turn of its own that suspends where it
  * waits, while other requests are served. Without arguments, the conformance log (exp4/golden/); `serve <kind>` for
  * B-S5, run from exp2-bench.
  */
object Main:
  private def argv: List[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toList.drop(2)

  private def exit(code: Int): Unit = js.Dynamic.global.process.exit(code)

  def main(args: Array[String]): Unit =
    argv match
      case Nil                    => conformance()
      case "serve" :: kind :: Nil => serve(kind)
      case other =>
        println(s"usage: [serve <kind>], not ${other.mkString(" ")}")
        exit(2)

  // -- the deployment -----------------------------------------------------------------------------------------------------

  val events = mutable.ArrayBuffer.empty[String]
  var flushSuspensions = 0L

  private def servlet(name: String, mapping: String)(f: (HttpServletRequest, HttpServletResponse) => Unit) =
    ServletInfo(name, InstanceFactory.immediate(new HttpServlet:
      override def service(request: HttpServletRequest, response: HttpServletResponse): Unit = f(request, response)
    ), Seq(mapping))

  /** With `bench`, B-S5's servlets: `/upload` answers `len=<bytes>` as experiment 3's echo handler does. */
  def deployment(bench: Boolean = false): HttpHandler =
    val info = new DeploymentInfo
    info.maxEntitySize = 64L * 1024 * 1024
    // Reads its body in blocking style, one read per chunk, and logs what each read returned.
    info.addServlet(servlet("upload", if bench then "/logged-upload" else "/upload")((req, res) =>
      val id  = req.getHeader("X-Id").getOrElse("?")
      val in  = req.inputStream
      val buf = new Array[Byte](65536)
      val sb  = new StringBuilder
      var n   = in.read(buf)
      while n >= 0 do
        val s = new String(buf, 0, n, UTF_8)
        events += s"upload $id read '$s'"
        sb.append(s).append('|')
        n = in.read(buf)
      res.contentType = "text/plain"
      res.writer.write(s"buffered=${req.isBodyBuffered} id=$id body=$sb")))
    info.addServlet(servlet("fast", "/fast")((_, res) =>
      events += "fast served"
      res.contentType = "text/plain"
      res.writer.write("fast")))
    // Reads 8 MB slowly: a blocking sleep of a millisecond every 16 reads of 64 kB.
    info.addServlet(servlet("slow-upload", "/slow-upload")((req, res) =>
      val in    = req.inputStream
      val buf   = new Array[Byte](65536)
      var total = 0L
      var reads = 0
      var n     = in.read(buf)
      while n >= 0 do
        total += n
        reads += 1
        if reads % 16 == 0 then Jspi.sleep(1)
        n = in.read(buf)
      res.writer.write(s"received=$total")))
    // Writes 32 MB through the output stream; each flush waits until the bytes have left (contract A).
    info.addServlet(servlet("big", "/big")((req, res) =>
      val mb    = req.getParameter("mb").map(_.toInt).getOrElse(1)
      val chunk = Array.fill[Byte](64 * 1024)('b'.toByte)
      val out   = res.outputStream
      val before = Jspi.suspensions
      for _ <- 1 to mb * 16 do
        out.write(chunk)
        out.flush()
      flushSuspensions = Jspi.suspensions - before))
    info.addServlet(servlet("fail-after-read", "/fail-after-read")((req, _) =>
      req.inputStream.readAllBytes()
      throw new IllegalStateException("after a suspension")))
    // B-S5: one suspension per request, else the hello servlet of experiment 3.
    info.addServlet(servlet("hello", "/hello")((req, res) =>
      if suspendPerRequest then Jspi.await(js.Promise.resolve[Unit](()))
      res.contentType = "text/plain"
      res.writer.write("Hello, World!")))
    info.addServlet(servlet("echo", if bench then "/upload" else "/echo")((req, res) =>
      val in    = req.inputStream
      val buf   = new Array[Byte](65536)
      var total = 0L
      var n     = in.read(buf)
      while n >= 0 do
        total += n
        n = in.read(buf)
      res.writer.write(s"len=$total")))
    val m = new DeploymentManager(info)
    m.deploy()
    m.start()

  var suspendPerRequest = false

  // -- serve, for B-S5 ----------------------------------------------------------------------------------------------------

  private def serve(kind: String): Unit =
    kind match
      case "s0-servlet-direct"  => suspendPerRequest = true
      case "s0-servlet-turn"    => suspendPerRequest = false
      case "s0-echo-direct"     => ()
      case other                => throw new IllegalArgumentException(other)
    val server = new NodeServer(deployment(bench = true), NodeOptions(maxEntitySize = 64L * 1024 * 1024), Some(Jspi))
    server.start().foreach { port =>
      println(s"READY $port")
      val stdin = js.Dynamic.global.process.stdin
      stdin.on("end", (() => exit(0)): js.Function0[Unit])
      stdin.resume()
    }

  // -- the conformance log -----------------------------------------------------------------------------------------------

  private def conformance(): Unit =
    val all: Seq[(String, () => Future[Unit])] = Seq(
      "direct-blocking-read"         -> blockingRead,
      "direct-interleaved"           -> interleaved,
      "direct-expect-continue"       -> expectContinue,
      "direct-request-backpressure"  -> requestBackpressure,
      "direct-response-backpressure" -> responseBackpressure,
      "direct-failures"              -> failures
    )
    all.foldLeft(Future.unit) { case (acc, (name, body)) =>
      acc.flatMap { _ =>
        println(s"=== $name")
        (try body() catch case NonFatal(t) => Future.failed(t))
          .recover { case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}") }
      }
    }.onComplete(_ => exit(0))

  def withServer(body: Int => Future[Unit]): Future[Unit] =
    val server = new NodeServer(deployment(), NodeOptions(maxEntitySize = 64L * 1024 * 1024), Some(Jspi))
    val errors = mutable.ArrayBuffer.empty[String]
    server.errorListener = (_, t) => errors += s"${t.getClass.getSimpleName}: ${t.getMessage}"
    Jspi.onFailure = e => errors += s"a turn failed: $e"
    server.start().flatMap { port =>
      body(port).transformWith { r =>
        server.stop().map { _ =>
          if errors.nonEmpty then println(s"  reported: ${errors.mkString(" | ")}")
          r.get
        }
      }
    }

  def exchange(port: Int, label: String, request: Array[Byte], idle: Int = 400): Future[Unit] =
    talk(port, request, idle).map { raw =>
      val (rs, problem) = parseAll(raw.bytes)
      println(s"$label -> ${if rs.isEmpty then "no response" else rs.map(show).mkString(" | ")}${problem.fold("")(p => s" | unparsed: $p")}${if raw.closed then " (closed)" else ""}")
    }

  /** A servlet blocks in `read` while a second request on another connection is served from start to end. */
  private def blockingRead(): Future[Unit] = withServer { port =>
    events.clear()
    val a      = new Conversation(port)
    val before = Jspi.suspensions
    for
      _ <- a.ready
      _  = a.send(crlf("POST /upload HTTP/1.1", "Host: localhost", "X-Id: A", "Content-Length: 10") ++ "hello".getBytes(UTF_8))
      _ <- sleep(100)
      _ <- exchange(port, "GET /fast while A waits for the rest of its body", crlf("GET /fast HTTP/1.1", "Host: localhost"))
      _  = a.send("world".getBytes(UTF_8))
      r <- a.next()
    yield
      println(s"POST /upload A, 5 bytes, then 5 more after GET /fast -> ${show(r)}")
      println(s"  events in order: ${events.mkString(", ")}")
      println(s"  A's turn suspended: ${Jspi.suspensions > before}")
      a.close()
  }

  /** 50 requests, each suspended in the middle of its body at the same time; each reads its own bytes. */
  private def interleaved(): Future[Unit] = withServer { port =>
    val n  = 50
    val cs = (1 to n).map(_ => new Conversation(port))
    Jspi.resetPeak()
    for
      _  <- Future.sequence(cs.map(_.ready))
      _   = cs.zipWithIndex.foreach((c, i) => c.send(crlf("POST /upload HTTP/1.1", "Host: localhost", s"X-Id: r$i", "Content-Length: 8") ++ f"a$i%03d".getBytes(UTF_8)))
      _  <- sleep(300)
      peak = Jspi.peakSuspended
      _   = cs.zipWithIndex.foreach((c, i) => c.send(f"b$i%03d".getBytes(UTF_8)))
      rs <- Future.sequence(cs.map(_.next()))
    yield
      val own = rs.zipWithIndex.forall((r, i) => new String(r.body, UTF_8) == f"buffered=false id=r$i body=a$i%03d|b$i%03d|")
      println(s"$n requests, each suspended inside its body -> statuses ${rs.map(_.status).distinct.mkString(",")}")
      println(s"  each read its own body: $own")
      println(s"  all $n suspended at the same time: ${peak == n}")
      cs.foreach(_.close())
  }

  /** 100 Continue goes out when the servlet first reads, not before; a servlet that does not read sends none. */
  private def expectContinue(): Future[Unit] = withServer { port =>
    val c = new Conversation(port)
    val d = new Conversation(port)
    for
      _       <- c.ready
      _        = c.send(crlf("POST /upload HTTP/1.1", "Host: localhost", "X-Id: E", "Content-Length: 4", "Expect: 100-continue"))
      interim <- c.next()
      _        = c.send("body".getBytes(UTF_8))
      last    <- c.next()
      _       <- d.ready
      _        = d.send(crlf("POST /fast HTTP/1.1", "Host: localhost", "Content-Length: 4", "Expect: 100-continue"))
      only    <- d.next()
    yield
      println(s"POST /upload with Expect: 100-continue -> ${show(interim)} | ${show(last)}")
      println(s"POST /fast with Expect: 100-continue, the body never read -> ${show(only)}")
      c.close()
      d.close()
  }

  private def requestBackpressure(): Future[Unit] = withServer { port =>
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
      _  = c.send(crlf("POST /slow-upload HTTP/1.1", "Host: localhost", s"Content-Length: $size"))
      _ <- write(0)
      r <- c.next()
    yield
      println(s"POST /slow-upload, 8 MB read in blocking style with sleeps -> ${show(r)}")
      println(s"  the client's writes were held back by the server: ${falses > 0}")
      c.close()
  }

  private def responseBackpressure(): Future[Unit] = withServer { port =>
    val c = new Conversation(port)
    flushSuspensions = 0
    for
      _ <- c.ready
      _  = c.socket.pause()
      _  = c.send(crlf("GET /big?mb=32 HTTP/1.1", "Host: localhost"))
      _ <- sleep(300)
      _  = c.socket.resume()
      r <- c.next()
    yield
      println(s"GET /big?mb=32 written with flushes, the client reading only after 300 ms -> ${r.status}, ${r.body.length} bytes, all 'b': ${r.body.forall(_ == 'b'.toByte)}")
      println(s"  the servlet's flushes suspended until drain: ${flushSuspensions > 0}")
      c.close()
  }

  private def failures(): Future[Unit] = withServer { port =>
    val c = new Conversation(port)
    for
      _ <- exchange(port, "POST /fail-after-read, the servlet throws after its read resumed",
             crlf("POST /fail-after-read HTTP/1.1", "Host: localhost", "Content-Length: 3") ++ "abc".getBytes(UTF_8))
      _ <- c.ready
      _  = c.send(crlf("POST /upload HTTP/1.1", "Host: localhost", "X-Id: X", "Content-Length: 10") ++ "half".getBytes(UTF_8))
      _ <- sleep(100)
      _  = c.close()
      _ <- sleep(100)
      _ <- exchange(port, "GET /fast after a client went away in the middle of a blocking read", crlf("GET /fast HTTP/1.1", "Host: localhost"))
    yield println(s"  turns still suspended: ${Jspi.suspendedNow}")
  }
