package com.anjunar.scalaee.http.bench

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import io.undertow.{Undertow, UndertowOptions}
import io.undertow.io.{IoCallback, Sender}
import io.undertow.server.{HttpHandler, HttpServerExchange}
import io.undertow.server.handlers.PathHandler
import io.undertow.server.handlers.resource.{PathResourceManager, ResourceHandler}
import io.undertow.server.session.{InMemorySessionManager, SessionAttachmentHandler, SessionCookieConfig, SessionManager}
import io.undertow.util.{Headers, SameThreadExecutor}

/** The wire server of `http-tests` (WireServer) on Undertow 2.4's core, for the comparison of S6
  * (docs/differences-from-undertow.md): the same routes written with Undertow's API, so that the wire client's cases can
  * be sent to both and every difference recorded. Undertow's defaults, with the limits and timeouts that have an
  * equivalent set as the wire server sets them. Prints `listening <port>` and stops on `GET /shutdown`.
  */
object UndertowWireServer:
  /** How the last /flood ended (A-S2). */
  @volatile var floodResult: String = "none"

  def main(args: Array[String]): Unit =
    var server: Undertow = null
    val root = Files.createTempDirectory("undertow-wire")
    Files.write(root.resolve("index.html"), "<h1>home</h1>".getBytes(UTF_8))
    Files.write(root.resolve("data.bin"), Array.tabulate[Byte](1000)(i => (i % 256).toByte))
    // The wire server's resources are dated 2026-12-06 00:00:00 GMT; the files here too.
    Seq("index.html", "data.bin").foreach(n => Files.setLastModifiedTime(root.resolve(n), java.nio.file.attribute.FileTime.fromMillis(1796515200000L)))
    val ids      = new AtomicInteger
    val sessions = new InMemorySessionManager(() => s"wire-${ids.incrementAndGet()}", "wire", -1, false, false)
    val config   = new SessionCookieConfig()

    def send(x: HttpServerExchange, s: String): Unit = x.getResponseSender.send(s)
    val echo: HttpHandler = x =>
      x.getRequestReceiver.receiveFullBytes((e, b) =>
        send(e, s"${e.getRequestMethod} ${e.getRequestURI} path=${e.getRequestPath} query=${e.getQueryString} body=${b.length}"))
    val handler = new PathHandler(echo)
      .addExactPath("/shutdown", x => { send(x, "bye"); new Thread(() => { Thread.sleep(100); server.stop(); System.exit(0) }).start() })
      .addExactPath("/scheme", x => send(x, s"scheme=${x.getRequestScheme} secure=${x.isSecure}"))
      .addExactPath("/hello", x => { x.getResponseHeaders.put(Headers.CONTENT_TYPE, "text/plain"); send(x, "Hello, World!") })
      .addExactPath("/count", x => x.getRequestReceiver.receiveFullBytes((e, b) => send(e, b.length.toString)))
      .addExactPath("/chunks", { x =>
        def part(i: Int, s: Sender): Unit =
          if i > 3 then s.close()
          else s.send(s"part $i;", new IoCallback:
            def onComplete(e: HttpServerExchange, s: Sender): Unit = part(i + 1, s)
            def onException(e: HttpServerExchange, s: Sender, t: java.io.IOException): Unit = IoCallback.END_EXCHANGE.onException(e, s, t)
          )
        part(1, x.getResponseSender)
      })
      .addExactPath("/big", { x =>
        val n = Option(x.getQueryParameters.get("n")).flatMap(d => Option(d.peekFirst)).fold(100000)(_.toInt)
        x.getResponseSender.send(java.nio.ByteBuffer.wrap(Array.tabulate[Byte](n)(i => ('a' + i % 26).toByte)))
      })
      .addExactPath("/later", x => x.dispatch(SameThreadExecutor.INSTANCE, (() =>
        x.getIoThread.executeAfter(() => send(x, "answered later"), 20, TimeUnit.MILLISECONDS)): Runnable))
      .addExactPath("/slow", x => x.dispatch(SameThreadExecutor.INSTANCE, (() =>
        x.getIoThread.executeAfter(() => send(x, "answered after 500 ms"), 500, TimeUnit.MILLISECONDS)): Runnable))
      .addExactPath("/never", x => x.dispatch(SameThreadExecutor.INSTANCE, (() => ()): Runnable))
      // A-S2: XNIO's write time-out (Options.WRITE_TIMEOUT below) against a client that reads nothing.
      .addExactPath("/flood", { x =>
        val piece = Array.fill[Byte](64 * 1024)('f'.toByte)
        floodResult = "running"
        def more(s: Sender): Unit = s.send(java.nio.ByteBuffer.wrap(piece), new IoCallback:
          def onComplete(e: HttpServerExchange, s: Sender): Unit = more(s)
          def onException(e: HttpServerExchange, s: Sender, t: java.io.IOException): Unit =
            floodResult = s"${t.getClass.getSimpleName}: ${t.getMessage}"
            IoCallback.END_EXCHANGE.onException(e, s, t)
        )
        more(x.getResponseSender)
      })
      .addExactPath("/flood-result", x => send(x, floodResult))
      // The wire server's probe of XR-RS1 point 4: a worker thread waits for a completion that comes later.
      .addExactPath("/block-later", new HttpHandler:
        def handleRequest(x: HttpServerExchange): Unit =
          if x.isInIoThread then x.dispatch(this)
          else
            val latch   = new java.util.concurrent.CountDownLatch(1)
            val started = System.currentTimeMillis()
            x.getIoThread.executeAfter(() => latch.countDown(), 30, TimeUnit.MILLISECONDS)
            latch.await()
            send(x, s"block waited for a later completion: ${System.currentTimeMillis() - started >= 30}")
      )
      // Undertow has no request timeout: a worker that waits for a completion that never comes waits for ever; the route
      // leaves the exchange open instead, as /never does, so that the check does not hold a worker.
      .addExactPath("/block-never", x => x.dispatch(SameThreadExecutor.INSTANCE, (() => ()): Runnable))
      // The parser review's F-1: the body read through the blocking stream on a worker, the failure caught or not.
      .addExactPath("/read-catch", new HttpHandler:
        def handleRequest(x: HttpServerExchange): Unit =
          if x.isInIoThread then x.dispatch(this)
          else
            x.startBlocking()
            val text =
              try s"read ${x.getInputStream.readAllBytes().length} bytes"
              catch case scala.util.control.NonFatal(t) => s"read failed: ${t.getMessage}"
            send(x, text)
      )
      .addExactPath("/read-escape", new HttpHandler:
        def handleRequest(x: HttpServerExchange): Unit =
          if x.isInIoThread then x.dispatch(this)
          else
            x.startBlocking()
            send(x, s"read ${x.getInputStream.readAllBytes().length} bytes")
      )
      .addExactPath("/fail", _ => throw new IllegalStateException("handler failed"))
      .addExactPath("/fail-late", { x =>
        x.getResponseSender.send("partial", IoCallback.END_EXCHANGE)
        throw new IllegalStateException("handler failed after the start")
      })
      .addExactPath("/close", x => { x.getResponseHeaders.put(Headers.CONNECTION, "close"); send(x, "closing") })
      .addExactPath("/session", new SessionAttachmentHandler({ x =>
        val manager = x.getAttachment(SessionManager.ATTACHMENT_KEY)
        val s       = Option(manager.getSession(x, config)).getOrElse(manager.createSession(x, config))
        val n       = Option(s.getAttribute("n")).fold(0)(_.asInstanceOf[Int]) + 1
        s.setAttribute("n", n)
        send(x, s"${s.getId} n=$n")
      }, sessions, config))
      .addExactPath("/upgrade", { x =>
        x.upgradeChannel("echo", (connection, _) =>
          new Thread(() => {
            val in  = new org.xnio.streams.ChannelInputStream(connection.getSourceChannel)
            val out = new org.xnio.streams.ChannelOutputStream(connection.getSinkChannel)
            val buf = new Array[Byte](1024)
            var n   = in.read(buf)
            while n > 0 do
              out.write(("echo:" + new String(buf, 0, n, UTF_8)).getBytes(UTF_8))
              out.flush()
              n = in.read(buf)
            connection.close()
          }).start())
        x.endExchange()
      })
      .addExactPath("/expect", x => { x.setStatusCode(417); x.endExchange() })
      .addPrefixPath("/static", new ResourceHandler(new PathResourceManager(root)))
    server = Undertow.builder()
      .addHttpListener(0, "127.0.0.1")
      .setServerOption(UndertowOptions.MAX_ENTITY_SIZE, java.lang.Long.valueOf(100000L))
      .setServerOption(UndertowOptions.IDLE_TIMEOUT, Integer.valueOf(5000))
      .setServerOption(UndertowOptions.NO_REQUEST_TIMEOUT, Integer.valueOf(5000))
      .setServerOption(UndertowOptions.REQUEST_PARSE_TIMEOUT, Integer.valueOf(2000))
      .setSocketOption(org.xnio.Options.WRITE_TIMEOUT, Integer.valueOf(1000))
      .setHandler(handler)
      .build()
    server.start()
    println(s"listening ${server.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}")
    System.out.flush()
