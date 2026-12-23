package com.anjunar.scalaee.http.tests

import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.ExecutionContext.Implicits.global
import scala.util.{Failure, Success}
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.*
import com.anjunar.scalaee.http.session.*

/** The server the wire check talks to over sockets, on the platform's engine (the JVM's or Node's). One program for
  * both, so that what differs between them is the engine. It prints `listening <port>` once bound and stops on
  * `GET /shutdown`.
  */
object WireServer:
  /** The port of the second server, with `MaxConnections` 1 (the parser review's F-11); -1 where there is none. */
  @volatile var limitedPort: Int = -1
  /** How the last /flood ended (A-S2): the failure its write heard. */
  @volatile var floodResult: String = "none"
  /** How the last connection of /seam ended: open, end or error (F-AS10). */
  @volatile var seamLast: String = "none"

  /** The wire server's write time-out (A-S2): short, so that the check waits little for it, and shorter than its
    * request time-out (1500 ms), which would otherwise end /flood first on Node.js.
    */
  val WriteTimeoutMillis = 1000

  /** More than the sockets of a loopback connection hold, so that a write waits for the client. */
  val Much = 2000000
  private lazy val much = Array.tabulate[Byte](Much)(i => ('a' + i % 26).toByte)

  def handler(stop: () => Unit, maxEntity: Long): HttpHandler =
    val resources = ResourceManager.inMemory(
      Map("/index.html" -> "<h1>home</h1>".getBytes(UTF_8), "/data.bin" -> Array.tabulate[Byte](1000)(i => (i % 256).toByte)),
      ConformanceProgram.Start
    )
    val sessions = new InMemorySessionManager("wire", HttpTestsScheduler.get, idGenerator = {
      var n = 0
      () => { n += 1; s"wire-$n" }
    })
    new PathHandler(x => x.requestReceiver.receiveFullBytes(
      (b: Array[Byte]) => x.responseSender.send(s"${x.requestMethod} ${x.requestURI} path=${x.requestPath} query=${x.queryString} body=${b.length}"),
      (_: Throwable) => ()
    ))
      .addExactPath("/shutdown", x => { x.responseSender.send("bye"); stop() })
      .addExactPath("/limited-port", x => x.responseSender.send(limitedPort.toString))
      .addExactPath("/scheme", x => x.responseSender.send(s"scheme=${x.requestScheme} secure=${x.isSecure}"))
      .addExactPath("/hello", x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send("Hello, World!") })
      .addExactPath("/count", x => x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(b.length.toString), (_: Throwable) => ()))
      .addExactPath("/chunks", { x =>
        val s = x.responseSender
        def part(i: Int): Unit =
          if i > 3 then s.close() else s.send(s"part $i;".getBytes(UTF_8), () => part(i + 1), (_: Throwable) => ())
        part(1)
      })
      .addExactPath("/big", x => x.responseSender.send(Array.tabulate[Byte](x.queryParameters.get("n").flatMap(_.headOption).fold(100000)(_.toInt))(i => ('a' + i % 26).toByte)))
      .addExactPath("/later", { x =>
        x.dispatch()
        x.scheduler.schedule(20)(() => x.execute(x.responseSender.send("answered later")))
      })
      // 1.0.1: an exchange that runs while the server stops (wire/shutdown-waits-for-a-running-exchange).
      .addExactPath("/slow", { x =>
        x.dispatch()
        x.scheduler.schedule(500)(() => x.execute(x.responseSender.send("answered after 500 ms")))
      })
      .addExactPath("/never", x => x.dispatch())
      // A-S2: a response the client does not read, written until a write fails; /flood-result tells how it failed.
      .addExactPath("/flood", { x =>
        val piece = Array.fill[Byte](64 * 1024)('f'.toByte)
        floodResult = "running"
        def more(): Unit = x.responseSender.send(piece, () => more(), (t: Throwable) => floodResult = s"${t.getClass.getSimpleName}: ${t.getMessage}")
        more()
      })
      .addExactPath("/flood-result", x => x.responseSender.send(floodResult))
      // XR-RS1 point 4 (docs/s7/report.md): where the exchange can block, `block` waits for an operation whose completion
      // comes later, from the engine's timer here; Node.js without direct style cannot block.
      .addExactPath("/block-later", { x =>
        if !x.canBlock then x.responseSender.send("cannot block")
        else
          val started = x.scheduler.now()
          x.connection.block((done, _) => { val _ = x.scheduler.schedule(30)(() => done()) })
          x.responseSender.send(s"block waited for a later completion: ${x.scheduler.now() - started >= 30}")
      })
      // ... and a completion that never comes ends with the request timeout's 503, not with a request held for ever.
      .addExactPath("/block-never", { x =>
        if !x.canBlock then x.responseSender.send("cannot block") else x.connection.block((_, _) => ())
      })
      // The parser review's F-1: the body read through the blocking stream where the exchange can block (the JVM),
      // by a handler that catches the failure and answers, and by one that lets it escape. A failed body closes the
      // connection either way. Where the exchange cannot block, the receiver reads it.
      .addExactPath("/read-catch", { x =>
        if !x.canBlock then x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(s"read ${b.length} bytes"), (_: Throwable) => ())
        else
          val in   = x.startBlocking().inputStream
          val text = try s"read ${in.readAllBytes().length} bytes" catch case NonFatal(t) => s"read failed: ${t.getMessage}"
          x.responseSender.send(text)
      })
      .addExactPath("/read-escape", { x =>
        if !x.canBlock then x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(s"read ${b.length} bytes"), (_: Throwable) => ())
        else x.responseSender.send(s"read ${x.startBlocking().inputStream.readAllBytes().length} bytes")
      })
      .addExactPath("/fail", _ => throw new IllegalStateException("handler failed"))
      .addExactPath("/fail-late", { x =>
        x.responseSender.send("partial".getBytes(UTF_8), () => (), (_: Throwable) => ())
        throw new IllegalStateException("handler failed after the start")
      })
      .addExactPath("/gzip", new EncodingHandler(x => {
        x.responseHeaders.put(Headers.ContentType, "text/plain")
        x.responseSender.send(Array.tabulate[Byte](100000)(i => ('a' + i % 26).toByte))
      }))
      .addExactPath("/close", x => { x.responseHeaders.put(Headers.Connection, "close"); x.responseSender.send("closing") })
      .addExactPath("/session", new SessionHandler(sessions, CookieSessionConfig(), { x =>
        val s = Sessions.getOrCreate(x)
        val n = s.getAttribute("n").map(_.asInstanceOf[Int]).getOrElse(0) + 1
        s.setAttribute("n", n)
        x.responseSender.send(s"${s.id} n=$n")
      }))
      .addExactPath("/upgrade", x => x.upgrade("echo")(c => c.onData(b => c.write(("echo:" + new String(b, UTF_8)).getBytes(UTF_8)), () => c.close())))
      // F-AS10 (1.1): the upgrade seam on the platform's engine. The client sends a command per write; what the
      // connection reports comes back as text, and how the last one ended is asked for with /seam-last.
      .addExactPath("/seam", x => x.upgrade("seam") { c =>
        def tell(s: String): Unit = c.write(s.getBytes(UTF_8), () => (), (_: Throwable) => ())
        seamLast = "open"
        c.onData(
          { b =>
            new String(b, UTF_8) match
              case "pause" =>
                c.pause()
                tell("paused;")
                val _ = x.scheduler.schedule(300)(() => { tell("resumed;"); c.resume() })
              case "done?" => c.write("x;".getBytes(UTF_8), () => tell("done;"), (_: Throwable) => ())
              case "idle"  => c.setIdleTimeout(300)
              // The same from elsewhere, while the connection waits for the client without a time-out (E-S27).
              case "idle-later" =>
                val _ = x.scheduler.schedule(200)(() => c.setIdleTimeout(300))
              case "scheme" => tell(s"scheme=${x.requestScheme} secure=${x.isSecure};")
              case "boom"  => throw new IllegalStateException("broken")
              case "hook"  => c.onShutdown(() => { tell("bye;"); c.close() }); tell("hooked;")
              case "flood" =>
                c.write(Array.fill[Byte](65536)('y'.toByte))
                c.close()
              // XR-W2 (1.1): writes until one fails, as /flood does for a response; /flood-result tells how.
              case "stuck" =>
                floodResult = "running"
                val piece = Array.fill[Byte](65536)('z'.toByte)
                def more(): Unit = c.write(piece, () => more(), (t: Throwable) => floodResult = s"${t.getClass.getSimpleName}: ${t.getMessage}")
                more()

              case other   => tell(s"echo:$other;")
          },
          () => { seamLast = "end"; tell("end;") },
          t => { seamLast = "error"; tell(s"error:${t.getClass.getSimpleName};") }
        )
      })
      // 1.1.2: one thread writes to a connection while another one reads from it, the engine's that waits for the client's
      // end or the one that reads the body. On Windows the write was not always woken again (JDK-8334574).
      .addExactPath("/both-ways", { x =>
        x.dispatch()
        PlatformTests.elsewhere(() => x.responseSender.send(much))
      })
      .addExactPath("/both-ways-body", { x =>
        x.dispatch()
        PlatformTests.elsewhere(() => x.responseSender.send(much))
        x.requestReceiver.receiveFullBytes((_: Array[Byte]) => (), (_: Throwable) => ())
      })
      .addExactPath("/both-ways-upgraded", x => x.upgrade("much") { c =>
        c.onData(_ => (), () => c.close())
        PlatformTests.elsewhere(() => c.write(much))
      })
      .addExactPath("/seam-last", x => x.responseSender.send(seamLast))
      .addExactPath("/expect", x => { x.statusCode = 417; x.endExchange() })
      .addPrefixPath("/static", new ResourceHandler(resources))

  def run(bench: Boolean, tls: Option[TlsConfiguration] = None): Unit =
    var server: HttpServer = null
    val listening = tls match
      case None    => HttpServer.builder.addHttpListener(0, "127.0.0.1")
      case Some(t) => HttpServer.builder.addHttpsListener(0, "127.0.0.1", t)
    val builder = listening
      .setOption(ServerOptions.MaxEntitySize, if bench then 64L * 1024 * 1024 else 100000L)
      .setOption(ServerOptions.RequestTimeout, if bench then 300000 else 1500)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .setOption(ServerOptions.HeadTimeout, 2000)
      .setOption(ServerOptions.ShutdownTimeout, 2000)
      .setOption(ServerOptions.WriteTimeout, if bench then 0 else WriteTimeoutMillis)
      .onError((_, _) => ())
    // F-11: a second server that serves one connection at a time; `GET /limited-port` names it.
    val limited =
      if bench then None
      else
        Some(HttpServer.builder.addHttpListener(0, "127.0.0.1").setOption(ServerOptions.MaxConnections, 1)
          .setOption(ServerOptions.IdleTimeout, 5000).onError((_, _) => ()).setHandler(x => x.responseSender.send("limited")).build())
    server = builder.setHandler(handler(() => { limited.foreach(_.stop()); server.stop() }, 0)).build()
    HttpTestsScheduler.set(server.engine.scheduler)
    limited.fold(server.start())(l => l.start().flatMap { ls => limitedPort = ls.head.address.port; server.start() }).onComplete {
      case Success(listeners) => PlatformTests.announce(s"listening ${listeners.head.address.port}")
      case Failure(t)         => PlatformTests.announce(s"failed ${t.getMessage}")
    }

/** The engine's scheduler, for the session manager of the wire server, which is built with the handler. */
object HttpTestsScheduler:
  private var scheduler: spi.Scheduler = null
  def set(s: spi.Scheduler): Unit = scheduler = s
  /** A scheduler that forwards to the engine's once it is known. */
  val get: spi.Scheduler = new spi.Scheduler:
    def now(): Long = scheduler.now()
    def schedule(delayMillis: Long)(task: () => Unit): spi.Cancellable = scheduler.schedule(delayMillis)(task)
