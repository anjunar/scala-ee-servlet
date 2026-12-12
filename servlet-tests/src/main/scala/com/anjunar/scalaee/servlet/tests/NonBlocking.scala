package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.http.ServerOptions
import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Non-blocking I/O of Servlet 6.1 (docs/ARCHITECTURE.md 10.3): `ReadListener` over a buffered body (contract B) and
  * over the core's receiver in parts, on an engine that cannot block and on one that can; `WriteListener` with a client
  * that reads slowly (the in-memory engine's `holdWrites`). Every listener call is a turn of the request.
  */
object NonBlocking:
  final class Idle extends WriteListener:
    def onWritePossible(): Unit         = ()
    def onError(t: Throwable): Unit     = ()

  /** Reads in pieces of four bytes while `isReady`, echoes the body when all of it was read. */
  final class Echo(label: String, ctx: AsyncContext, in: ServletInputStream, rs: HttpServletResponse) extends ReadListener:
    private val got     = new java.io.ByteArrayOutputStream
    private var checked = false
    def onDataAvailable(): Unit =
      say(s"$label: onDataAvailable")
      val buf = new Array[Byte](4)
      while in.isReady && !in.isFinished do
        val n = in.read(buf, 0, buf.length)
        if n > 0 then
          got.write(buf, 0, n)
          say(s"$label: read $n '${new String(buf, 0, n, UTF_8)}'")
        else say(s"$label: read $n; finished ${in.isFinished}")
      if !in.isFinished && !checked then
        checked = true
        say(s"$label: isReady false")
        throws(s"$label: read while isReady is false")(in.read())
    def onAllDataRead(): Unit =
      say(s"$label: onAllDataRead; finished ${in.isFinished}; read ${in.read()}")
      rs.writer.write(s"echo '${new String(got.toByteArray, UTF_8)}'")
      ctx.complete()
    override def onError(t: Throwable): Unit =
      say(s"$label: onError ${t.getClass.getSimpleName}: ${t.getMessage}")
      ctx.complete()

  private def echo(label: String, pattern: String, buffered: Option[Boolean]): ServletInfo =
    val info = Servlets.servlet(label, fn { (rq, rs) =>
      val ctx = rq.startAsync()
      val in  = rq.inputStream
      in.setReadListener(new Echo(label, ctx, in, rs))
      say(s"$label: listener set")
    }).addMapping(pattern).setAsyncSupported(true)
    buffered.foreach(info.setBufferRequestBody)
    info

  private def post(target: String, body: String, chunk: Int): TestRequest =
    TestRequest.post(target, body).copy(chunkSize = chunk)

  def register(): Unit =
    scenario("nio-read-listener") {
      def deployment(blocking: Boolean): Deployed =
        deploy(Servlets.deployment
          .addRequestSetupAction(new Asynchronous.Turns)
          .addServlet(echo("buffered", "/buffered", Some(true)))
          .addServlet(echo("parts", "/parts", Some(false)))
          .addServlet(Servlets.servlet("misuse", fn { (rq, rs) =>
            val in = rq.inputStream
            throws("setReadListener before startAsync")(in.setReadListener(new Echo("x", null, in, rs)))
            val ctx = rq.startAsync()
            in.setReadListener(new ReadListener:
              def onDataAvailable(): Unit = throw new IllegalStateException("onDataAvailable failed")
              def onAllDataRead(): Unit   = say("misuse: onAllDataRead")
              override def onError(t: Throwable): Unit =
                say(s"misuse: onError ${t.getMessage}")
                rs.writer.write("misuse answered")
                ctx.complete()
            )
            throws("setReadListener twice")(in.setReadListener(new Echo("y", ctx, in, rs)))
          }).addMapping("/misuse").setAsyncSupported(true)), blocking = blocking)
      for blocking <- Seq(false, true) do
        say(s"-- an engine that ${if blocking then "can" else "cannot"} block")
        val d = deployment(blocking)
        say("-- the buffered body: one part")
        show(d.send(post("/buffered", "hello world!", 5)))
        say("-- in parts of five bytes, through the receiver")
        show(d.send(post("/parts", "hello world!", 5)))
        say("-- an empty body in parts")
        show(d.send(post("/parts", "", 5)))
        say("-- misuse, and a listener that throws")
        show(d.send(post("/misuse", "abc", 5)))
    }

    scenario("nio-write-listener") {
      def deployment(blocking: Boolean): Deployed =
        deploy(Servlets.deployment
          .addRequestSetupAction(new Asynchronous.Turns)
          .addServlet(Servlets.servlet("slow", fn { (rq, rs) =>
            val out = rs.outputStream
            throws("setWriteListener before startAsync")(out.setWriteListener(new Idle))
            val ctx  = rq.startAsync()
            var next = 1
            out.setWriteListener(new WriteListener:
              def onWritePossible(): Unit =
                say(s"slow: onWritePossible at part $next")
                while next <= 3 && out.isReady do
                  out.write(s"part $next; ".getBytes(UTF_8))
                  out.flush()
                  next += 1
                if next > 3 && out.isReady then
                  say("slow: all written")
                  ctx.complete()
                else if next <= 3 || !out.isReady then say("slow: isReady false")
              override def onError(t: Throwable): Unit = say(s"slow: onError ${t.getMessage}")
            )
            throws("setWriteListener twice")(out.setWriteListener(new Idle))
            say("slow: listener set")
          }).addMapping("/slow").setAsyncSupported(true))
          .addServlet(Servlets.servlet("fails", fn { (rq, rs) =>
            val ctx = rq.startAsync()
            rs.outputStream.setWriteListener(new WriteListener:
              def onWritePossible(): Unit = throw new java.io.IOException("onWritePossible failed")
              override def onError(t: Throwable): Unit =
                say(s"fails: onError ${t.getMessage}")
                rs.sendError(503)
                ctx.complete()
            )
          }).addMapping("/fails").setAsyncSupported(true)), blocking = blocking)
      for blocking <- Seq(false, true) do
        say(s"-- an engine that ${if blocking then "can" else "cannot"} block")
        val d = deployment(blocking)
        d.engine.holdWrites = true
        val r = d.get("/slow")
        show(r)
        var round = 1
        while d.engine.releaseWrites() > 0 do
          say(s"released, round $round")
          show(r)
          round += 1
        d.engine.holdWrites = false
        say("-- onWritePossible throws")
        d.show("/fails")
    }

    scenario("ch2-upgrade") {
      // Spec 2.3.3.5 (docs/ARCHITECTURE.md 10.5): the 101 after the servlet returned, the request ended before the
      // handler's init, what the client sends afterwards through a ReadListener, destroy when the connection closes.
      val d = deploy(Servlets.deployment
        .addListener(Servlets.listener(new Asynchronous.RequestEnds))
        .addServlet(Servlets.servlet("switch", fn { (rq, rs) =>
          val handler = rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo])
          say(s"switch: created ${handler.getClass.getSimpleName}")
          throws("upgrade twice")(rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo]))
          rs.setHeader("X-Switched", "yes")
          rs.writer.write("dropped: a 101 has no body")
        }).addMapping("/switch"))
        // The parser review's F-9: the application names a protocol the client did not list.
        .addServlet(Servlets.servlet("other", fn { (rq, rs) =>
          rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo])
          rs.setHeader("Upgrade", "other")
        }).addMapping("/other"))
        .addServlet(Servlets.servlet("unmakeable", fn { (rq, _) =>
          throws("a handler that cannot be created")(rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Unmakeable]))
        }).addMapping("/unmakeable"))
        .addServlet(Servlets.servlet("async", fn { (rq, _) =>
          rq.startAsync().complete()
          throws("upgrade of an asynchronous request")(rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo]))
        }).addMapping("/async").setAsyncSupported(true)))
      val asking = Seq("Host" -> "localhost", "Connection" -> "Upgrade", "Upgrade" -> "echo")
      say("-- the client asks; it sends 'hello' after the 101 and ends")
      show(d.send(TestRequest("GET", "/switch", asking, "hello".getBytes(UTF_8))))
      say("-- the client did not ask: 500, the handler released")
      d.show("/switch")
      say("-- the application names a protocol the client did not list: 400, the handler released")
      show(d.send(TestRequest("GET", "/other", asking)))
      say("-- an HTTP/1.0 request, one without the connection option, one with content: 400 (RFC 9110 7.8)")
      show(d.send(TestRequest("GET", "/switch", Seq("Connection" -> "Upgrade", "Upgrade" -> "echo"), protocol = "HTTP/1.0")))
      show(d.send(TestRequest("GET", "/switch", Seq("Host" -> "localhost", "Upgrade" -> "echo"))))
      show(d.send(TestRequest("POST", "/switch", asking :+ ("Content-Length" -> "5"), "hello".getBytes(UTF_8))))
      say("-- misuse")
      d.show("/unmakeable")
      d.show("/async")
    }

    scenario("protocol-upgrade") {
      // A-S5 (1.1, F-AS10): the seam for a protocol on top of the container, scala-ee-websocket's. A filter answers the
      // handshake with what the deployment knows, a header and the session, and switches with ProtocolUpgrade; its
      // listener gets the core's connection once the request has ended.
      val d = deploy(Servlets.deployment
        .addListener(Servlets.listener(new Asynchronous.RequestEnds))
        .addFilter(Servlets.filter("proto", filterOf { (rq, rs, chain) =>
          if rq.getHeader("Upgrade").isEmpty then chain.doFilter(rq, rs)
          else
            val user = rq.getSession(false).flatMap(_.getAttribute("user")).getOrElse("nobody")
            say(s"handshake: user $user, Origin ${rq.getHeader("Origin").getOrElse("none")}, exchange found: ${ProtocolUpgrade.exchange(rq).isDefined}")
            rs.setHeader("X-Proto", "yes")
            // Through a wrapper, as a filter in front may have wrapped the request.
            ProtocolUpgrade.upgrade(new HttpServletRequestWrapper(rq), "proto") { c =>
              say("listener: after the request ended")
              c.onData(b => c.write(("proto:" + new String(b, UTF_8)).getBytes(UTF_8)), () => { say("end"); c.close() },
                t => say(s"error ${t.getMessage}"))
            }
            throws("upgrade twice")(ProtocolUpgrade.upgrade(rq, "proto")(_ => ()))
            throws("then the servlet's upgrade")(rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo]))
        })).addFilterUrlMapping("proto", "/*")
        .addServlet(Servlets.servlet("login", fn { (rq, rs) => rq.getSession().setAttribute("user", "ada"); rs.writer.write("in") }).addMapping("/login"))
        .addServlet(Servlets.servlet("async", fn { (rq, _) =>
          rq.startAsync().complete()
          throws("a raw upgrade of an asynchronous request")(ProtocolUpgrade.upgrade(rq, "proto")(_ => ()))
        }).addMapping("/async").setAsyncSupported(true)))
      val asking = Seq("Host" -> "localhost", "Connection" -> "Upgrade", "Upgrade" -> "proto", "Origin" -> "https://example.org")
      say("-- signed in: the handshake sees the session; the 101 has the filter's header")
      val login  = d.get("/login")
      val cookie = login.header("Set-Cookie").map(_.takeWhile(_ != ';')).getOrElse("")
      show(d.send(TestRequest("GET", "/ws", asking :+ ("Cookie" -> cookie), "hi".getBytes(UTF_8))))
      say("-- no session")
      show(d.send(TestRequest("GET", "/ws", asking, "ho".getBytes(UTF_8))))
      say("-- the client asked for another protocol: the core refuses to switch, 400")
      show(d.send(TestRequest("GET", "/ws", Seq("Host" -> "localhost", "Connection" -> "Upgrade", "Upgrade" -> "other"))))
      say("-- misuse")
      d.show("/async")

      say("-- the servlet's upgrade in 1.1: a failed read reaches the ReadListener's onError, then destroy")
      val echo = deploy(Servlets.deployment
        .addServlet(Servlets.servlet("switch", fn { (rq, _) => rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Echo]) }).addMapping("/switch")),
        configure = _.setOption(ServerOptions.UpgradeIdleTimeout, 1000))
      echo.engine.keepUpgradedOpen = true
      val switching = Seq("Host" -> "localhost", "Connection" -> "Upgrade", "Upgrade" -> "echo")
      val r = echo.send(TestRequest("GET", "/switch", switching, "hello".getBytes(UTF_8)))
      echo.engine.clientFails(r, new java.io.IOException("connection reset"))
      show(r)
      say("-- a handler that does not read holds the client back (the security review's SV-6)")
      val slow = deploy(Servlets.deployment
        .addServlet(Servlets.servlet("slow", fn { (rq, _) => rq.upgrade(com.anjunar.scalaee.reflection.Reflection.of[upgraded.Slow]) }).addMapping("/slow")))
      slow.engine.keepUpgradedOpen = true
      val s = slow.send(TestRequest("GET", "/slow", switching))
      def flow = s.events.filter(e => e == "paused" || e == "resumed").mkString("[", ", ", "]")
      slow.engine.clientSends(s, new Array[Byte](60000))
      say(s"60,000 bytes unread: $flow")
      slow.engine.clientSends(s, new Array[Byte](60000))
      say(s"120,000 bytes unread: $flow")
      upgraded.Slow.read()
      say(s"read: $flow")
      say("-- and so does ServerOptions.UpgradeIdleTimeout")
      val idle = echo.send(TestRequest("GET", "/switch", switching))
      echo.engine.scheduler.advance(1000)
      show(idle)
    }
