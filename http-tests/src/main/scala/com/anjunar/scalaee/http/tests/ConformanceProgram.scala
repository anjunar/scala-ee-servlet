package com.anjunar.scalaee.http.tests

import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.control.NonFatal
import scala.util.{Failure, Success}

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.*
import com.anjunar.scalaee.http.internal.RequestTarget
import com.anjunar.scalaee.http.session.*
import com.anjunar.scalaee.http.testing.*

/** The core's conformance program (docs/ARCHITECTURE.md 18.2, 18.3): scenarios on the in-memory engine, each printing
  * one section (`=== name`) that `conformanceCheck` compares with `http-tests/golden/` on HotSpot, a native image and
  * Node.js linked to JavaScript and to WebAssembly. A line with `FAIL` is an expectation of the scenario not met.
  */
object ConformanceProgram:
  /** 2026-12-06 00:00:00 GMT: the manual clock of every scenario starts here. */
  val Start = 1796515200000L

  def esc(s: String): String =
    s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  /** Non-ASCII is written as <hex>, so that the output does not depend on a console encoding. */
  def say(s: String): Unit =
    println("  " + s.flatMap(c => if c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">"))
  def check(label: String, ok: Boolean): Unit = say(s"$label: ${if ok then "ok" else "FAIL"}")

  def throws(label: String)(body: => Any): Unit =
    try
      body
      say(s"$label: FAIL (no exception)")
    catch
      case e: HttpStatusException => say(s"$label: throws ${e.getClass.getSimpleName} ${e.status} (${e.getMessage})")
      case e: IllegalStateException => say(s"$label: throws IllegalStateException (${e.getMessage})")
      case e: IllegalArgumentException => say(s"$label: throws IllegalArgumentException (${e.getMessage})")
      case NonFatal(e) => say(s"$label: throws ${e.getClass.getSimpleName}")

  def show(r: TestResponse): Unit =
    say(s"status ${r.status}; events ${r.events.mkString(" | ")}")
    if r.headers.nonEmpty then say(s"headers ${r.headers.map((n, v) => s"$n: $v").mkString("; ")}")
    if r.body.size > 0 then
      val t = r.text
      say(if t.length > 100 then s"body ${r.body.size} bytes" else s"body '${esc(t)}'")
    if !r.complete && r.aborted.isEmpty then say("open")

  def server(
      handler: HttpHandler,
      blocking: Boolean = false,
      autoRun: Boolean = true,
      configure: HttpServer.Builder => HttpServer.Builder = identity
  ): InMemoryEngine =
    val e = new InMemoryEngine(new ManualScheduler(Start), blocking, autoRun)
    configure(
      HttpServer.builder
        .engine(e)
        .setHandler(handler)
        .onError((_, t) => say(s"error listener: ${t.getClass.getSimpleName}: ${t.getMessage}"))
    ).build().start()
    e

  private val scenarios = scala.collection.mutable.ArrayBuffer.empty[(String, () => Unit)]
  def scenario(name: String)(body: => Unit): Unit = scenarios += name -> (() => body)

  def run(): Unit =
    Core.register()
    Bodies.register()
    HandlerScenarios.register()
    ServerScenarios.register()
    SessionScenarios.register()
    Application.register()
    for (name, body) <- scenarios do
      println(s"=== $name")
      try body()
      catch case NonFatal(t) => say(s"FAIL: unexpected ${t.getClass.getSimpleName}: ${t.getMessage}")

  def get(target: String, headers: (String, String)*): TestRequest = TestRequest.get(target, headers*)

/** Headers, dates, cookies, the request target, the exchange's rules (5.1, 5.2). */
object Core:
  import ConformanceProgram.*

  def register(): Unit =
    scenario("header-map") {
      val h = new HeaderMap
      h.add("Content-Type", "text/plain").add("x-a", "1").add("X-A", "2")
      say(s"toSeq ${h.toSeq}")
      check("names compare without case", h.get("content-type").contains("text/plain") && h.getAll("x-A") == Seq("1", "2"))
      check("the first spelling is kept", h.names == Seq("Content-Type", "x-a"))
      h.put("X-a", "3")
      say(s"after put ${h.toSeq}")
      say(s"remove returns ${h.remove("CONTENT-TYPE")}; size ${h.size}")
      throws("CR in a value")(h.put("X-B", "a\r\nSet-Cookie: evil=1"))
      throws("LF in a name")(h.put("X\nB", "a"))
      throws("NUL in a value")(h.add("X-B", "a\u0000"))
      throws("another control character in a value")(h.put("X-B", "a\u001bb"))
      throws("DEL in a value")(h.put("X-B", "a\u007f"))
      check("a tab in a value stays", h.put("X-T", "a\tb").get("X-T").contains("a\tb"))
      throws("a name that is not a token")(h.put("X B", "a"))
    }

    scenario("http-date") {
      say(HttpDate.format(0L))
      say(HttpDate.format(784111777000L))
      say(HttpDate.format(Start))
      say(HttpDate.format(951782400000L)) // 2000-02-29
      say(HttpDate.format(4107542399000L)) // 2100-02-28 23:59:59
      say(HttpDate.format(-1000L))
      val forms = Seq("Sun, 06 Nov 1994 08:49:37 GMT", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994")
      forms.foreach(f => say(s"parse '$f' = ${HttpDate.parse(f)}"))
      Seq("Sun, 06 Nov 1994 08:49:37 CET", "06 Nov 1994", "Sun, 32 Nov 1994 08:49:37 GMT", "Sun, 06 Nov 1994 25:00:00 GMT", "")
        .foreach(f => say(s"parse '$f' = ${HttpDate.parse(f)}"))
      var ok = true
      var t  = -2208988800000L // 1900-01-01
      while t < 7258118400000L do // 2200-01-01
        if !HttpDate.parse(HttpDate.format(t)).contains(t) then ok = false
        t += 86400000L * 37 + 3661000L
      check("round trip 1900 to 2200", ok)
    }

    scenario("cookies") {
      say(Cookie("a", "b").render)
      say(Cookie("JSESSIONID", "abc", path = Some("/"), httpOnly = true, secure = true, sameSite = Some(SameSite.Lax)).render)
      say(Cookie("p", "\"q\"", domain = Some("example.com"), maxAge = Some(3600), expires = Some(Start), partitioned = true)
        .withSameSite(SameSite.None).withAttribute("Priority", "High").render)
      throws("space in a value")(Cookie("a", "b c").render)
      throws("semicolon in a value")(Cookie("a", "b;c").render)
      throws("illegal name")(Cookie("a=b", "c").render)
      throws("semicolon in the path")(Cookie("a", "b", path = Some("/;x")).render)
      say(s"parse ${Cookie.parseHeader("a=1; b=\"2\"; c; =d; e f=3;  g = 4 ")}")
      val e = server(x => {
        say(s"requestCookies ${x.requestCookies.toSeq.sorted}")
        x.setResponseCookie(Cookie("seen", "1"))
        x.setResponseCookie(Cookie("other", "2"))
        x.setResponseCookie(Cookie("seen", "3"))
        x.removeResponseCookie("other")
      })
      show(e.send(get("/", "Cookie" -> "a=1; b=2", "Cookie" -> "a=9; c=3")))
    }

    scenario("request-target") {
      def t(method: String, target: String, host: Option[String] = Some("h"), slash: Boolean = false): Unit =
        val label = (if host == Some("h") then "" else s" (Host ${host.getOrElse("absent")})") +
          (if slash then " (encoded slash allowed)" else "")
        try
          val r = RequestTarget.parse(method, target, host, slash)
          say(s"$method $target$label -> raw '${r.rawPath}' query '${r.query}' path '${esc(r.path)}'")
        catch case e: HttpStatusException => say(s"$method $target$label -> ${e.status} ${e.getMessage}")
      Seq("/", "/a/b?x=1&y", "/a/./b/../c", "/a/..", "/a%20b/%C3%A4", "/%41", "http://h/x?q", "https://h", "http://h?q",
          "/a/b/.", "/a/b/..").foreach(t("GET", _))
      t("OPTIONS", "*")
      Seq("*", "a", "/a#b", "/..", "/a/../..", "/%2e%2e/x", "/a%2Fb", "/a%5cb", "/a%00", "/a%zz", "/a?%z", "/a\\b", "/ä", "/a b")
        .foreach(t("GET", _))
      // The parser review (docs/parser-review/report.md): path parameters and empty segments (F-2, F-4, F-7).
      Seq("/a;p=1/b;q", "/a;p/..", "//WEB-INF/web.xml", "/a//b//", "/a/./", "/a/;p/b", "/a/..;x/b", "/a/.;x", "/a//../b",
          "//../a", "/a/%2E/b").foreach(t("GET", _))
      // Control characters and malformed UTF-8 (F-7).
      Seq("/a%01", "/a%1F", "/a%7F", "/a%C2%85", "/%C0%AF", "/%E0%80%AF", "/%ED%A0%80", "/%F4%90%80%80", "/%E2%82", "/%FF",
          "/%F0%9F%98%80", "/%C2%A0").foreach(t("GET", _))
      // The absolute form against Host (F-6).
      t("GET", "http://H/x")
      t("GET", "http://other/x")
      t("GET", "http://u@h/x")
      t("GET", "http:///x")
      t("GET", "http://h:80/x")
      t("GET", "http://h:80/x", host = Some("h:80"))
      t("GET", "http://h/x", host = None)
      t("GET", "http://h%2F/x")
      // An allowed encoded slash keeps it, and its `%`, encoded (XR-RS1 point 5).
      Seq("/a%2Fb/c;p=1", "/a%25b%2F", "/a%2F..%2Fb").foreach(t("GET", _, slash = true))
    }

    scenario("directory-resources") {
      // The parser review's F-3: a file of a directory is found under its name as stored only, so that on a file system
      // that matches names without case, or knows other names for a file (an 8.3 name, a trailing dot, a stream on
      // Windows), no other spelling reaches it. The same answers on every file system. Relative to the repository, where
      // the checks run.
      val rm = ResourceManager.directory("http-tests/fixtures/resources")
      Seq("/", "/public", "/public/", "/public/a.txt", "/longdirectoryname/x.txt", "/public/../public/a.txt",
          "/PUBLIC/a.txt", "/Public/a.txt", "/public/A.TXT", "/public./a.txt", "/public/a.txt.", "/public/a.txt ",
          "/public/a.txt::$DATA", "/LONGDI~1/x.txt", "/longdi~1/x.txt", "/public//a.txt", "/../../golden/upgrade.log",
          "/nothing")
        .foreach { p =>
          say(s"'$p' -> ${rm.getResource(p).fold("none")(r => if r.isDirectory then "a directory" else s"a file of ${r.contentLength} bytes")}")
        }
    }

    scenario("exchange-request") {
      val e = server { x =>
        say(s"method ${x.requestMethod}; uri '${x.requestURI}'; path '${esc(x.requestPath)}'; relative '${x.relativePath}'")
        say(s"query '${x.queryString}'; parameters ${x.queryParameters.toSeq.sortBy(_._1)}")
        say(s"protocol ${x.protocol}; scheme ${x.requestScheme}; host ${x.hostName}; length ${x.requestContentLength}")
        say(s"source ${x.sourceAddress}; destination ${x.destinationAddress}; canBlock ${x.canBlock}")
        x.responseHeaders.put(Headers.ContentType, "text/plain")
        x.responseSender.send("hello ä")
      }
      show(e.send(TestRequest(Methods.Get, "/a/%C3%A4/../b?x=1&y=a+b&x=%C3%A4&z", Seq("Host" -> "example.com:8080"))))
      show(e.send(TestRequest(Methods.Get, "http://[::1]:80/p?q=1", Seq("Host" -> "[::1]:80"), secure = true)))
      // The parser review's F-6: an absolute-form authority that is not Host's is refused.
      show(e.send(TestRequest(Methods.Get, "http://other/p?q=1", Seq("Host" -> "[::1]:80"), secure = true)))
    }

    scenario("exchange-ends-when-handler-returns") {
      val e = server(x => x.statusCode = 204)
      show(e.send(get("/")))
      val e2 = server(_ => ())
      show(e2.send(get("/")))
    }

    scenario("headers-final-after-start") {
      val e = server { x =>
        x.responseSender.send("part".getBytes(UTF_8), () => (), _ => ())
        say(s"started ${x.isResponseStarted}")
        throws("header after start")(x.responseHeaders.put("X-Late", "1"))
        throws("status after start")(x.statusCode = 500)
        throws("cookie after start")(x.setResponseCookie(Cookie("late", "1")))
        x.endExchange()
      }
      show(e.send(get("/")))
      val e2 = server(x => throws("status out of range")(x.statusCode = 42))
      show(e2.send(get("/")))
      // The parser review's F-10: a final status is 200 to 599; 101 is `upgrade`'s.
      val e3 = server { x =>
        Seq(100, 101, 102, 199, 600, 999).foreach(c => throws(s"status $c")(x.statusCode = c))
        x.statusCode = 599
      }
      show(e3.send(get("/")))
      // A response Content-Length that is not 1 to 18 digits fails the exchange before its head: 500. (`send` of a whole
      // body writes its own length.)
      Seq("-1", "+5", " 5", "5, 5", "0x10", "1234567890123456789", "").foreach { v =>
        say(s"-- Content-Length '$v'")
        show(server { x => x.responseHeaders.put("Content-Length", v); x.responseSender.send("hello".getBytes(UTF_8), () => x.endExchange(), _ => ()) }.send(get("/")))
      }
      say("-- Content-Length '000000000000000005' is 5")
      show(server { x => x.responseHeaders.put("Content-Length", "000000000000000005"); x.responseSender.send("hello".getBytes(UTF_8), () => x.endExchange(), _ => ()) }.send(get("/")))
    }

    scenario("commit-and-complete-listeners") {
      val e = server { x =>
        x.addResponseCommitListener(c => { say("commit 1"); c.responseHeaders.put("X-Order", "1") })
        x.addResponseCommitListener(c => { say("commit 2"); c.responseHeaders.put("X-Order", "2"); c.statusCode = 202 })
        x.addResponseCommitListener(_ => throw new IllegalStateException("a failing commit listener"))
        x.addExchangeCompleteListener(c => say(s"complete 1, complete ${c.isComplete}"))
        x.addExchangeCompleteListener(_ => say("complete 2"))
        x.responseSender.send("x")
      }
      show(e.send(get("/")))
    }

    scenario("exceptions") {
      show(server(_ => throw new IllegalStateException("boom")).send(get("/")))
      show(server(x => { x.responseHeaders.put("X-Gone", "1"); x.setResponseCookie(Cookie("gone", "1")); throw new RuntimeException("after headers") }).send(get("/")))
      show(server(_ => throw new RequestTooBigException(10)).send(get("/")))
      show(server(_ => throw new HttpStatusException(409, "conflict")).send(get("/")))
      show(server { x =>
        x.responseSender.send("part".getBytes(UTF_8), () => (), _ => ())
        throw new IllegalStateException("after the start")
      }.send(get("/")))
    }

    scenario("dispatch-and-execute") {
      val e = server(
        { x =>
          x.dispatch()
          x.scheduler.schedule(50) { () =>
            say("timer fired on the engine's execution; continuing with execute")
            x.execute(x.responseSender.send("later"))
          }
        },
        autoRun = false
      )
      val r = e.send(get("/"))
      say(s"after the handler returned: complete ${r.complete}, pending timers ${e.scheduler.pendingTimers}")
      e.scheduler.advance(50)
      show(r)

      val e2 = server(x => {
        x.dispatch(y => { say(s"dispatched handler runs after the first returned; dispatched ${y.isDispatched}"); y.responseSender.send("second") })
        say("first handler returns")
      })
      show(e2.send(get("/")))

      val e3 = server { x =>
        x.dispatch()
        val p = Promise[String]()
        x.scheduler.schedule(10)(() => p.success("from a future"))
        given ExecutionContext = x.executionContext
        p.future.map(s => x.responseSender.send(s))
      }
      val r3 = e3.send(get("/"))
      e3.scheduler.advance(10)
      show(r3)

      val e4 = server(x => { x.dispatch(); x.execute(throw new IllegalStateException("in execute")) })
      show(e4.send(get("/")))
    }

    scenario("request-timeout") {
      val opts = (b: HttpServer.Builder) => b.setOption(ServerOptions.RequestTimeout, 1000)
      val e = server(x => x.dispatch(), configure = opts)
      val r = e.send(get("/"))
      say(s"open before: ${!r.complete}")
      e.scheduler.advance(999)
      say(s"open at 999 ms: ${!r.complete}")
      e.scheduler.advance(1)
      show(r)
      val e2 = server(x => { x.dispatch(); x.responseSender.send("part".getBytes(UTF_8), () => (), _ => ()) }, configure = opts)
      val r2 = e2.send(get("/"))
      e2.scheduler.advance(1000)
      show(r2)
      val e3 = server(x => x.responseSender.send("quick"), configure = opts)
      e3.send(get("/"))
      say(s"timer cancelled when the exchange ended: ${e3.scheduler.pendingTimers == 0}")
    }

    scenario("upgrade") {
      val e = server { x =>
        x.upgrade("echo") { c =>
          c.onData(bytes => c.write(("echo:" + new String(bytes, UTF_8)).getBytes(UTF_8)), () => c.close())
        }
      }
      show(e.send(TestRequest(Methods.Get, "/ws", Seq("Host" -> "a", "Upgrade" -> "echo", "Connection" -> "Upgrade"), "hi".getBytes(UTF_8))))
      // The parser review's F-9 (RFC 9110 7.8): not switched, 400.
      def refused(why: String, headers: Seq[(String, String)], protocol: String = "HTTP/1.1"): Unit =
        say(s"-- $why")
        show(e.send(TestRequest(Methods.Get, "/ws", headers, protocol = protocol)))
      refused("HTTP/1.0", Seq("Upgrade" -> "echo", "Connection" -> "Upgrade"), protocol = "HTTP/1.0")
      refused("no upgrade option in Connection", Seq("Host" -> "a", "Upgrade" -> "echo"))
      refused("another protocol listed", Seq("Host" -> "a", "Upgrade" -> "websocket, h2c", "Connection" -> "keep-alive, Upgrade"))
      refused("a declared length", Seq("Host" -> "a", "Upgrade" -> "echo", "Connection" -> "Upgrade", "Content-Length" -> "5"))
      refused("chunked", Seq("Host" -> "a", "Upgrade" -> "echo", "Connection" -> "Upgrade", "Transfer-Encoding" -> "chunked"))
      refused("100-continue expected", Seq("Host" -> "a", "Upgrade" -> "echo", "Connection" -> "Upgrade", "Expect" -> "100-continue"))
      say("-- listed among others, any case, Content-Length 0")
      show(e.send(TestRequest(Methods.Get, "/ws", Seq("Host" -> "a", "Upgrade" -> "h2c, ECHO", "Connection" -> "keep-alive, upgrade", "Content-Length" -> "0"))))
    }

    // F-AS10 (1.1): what a protocol on top needs from the upgraded connection (scala-ee-websocket).
    scenario("upgrade-seam") {
      val upgrade = Seq("Host" -> "a", "Upgrade" -> "seam", "Connection" -> "Upgrade")
      def ask(body: String = ""): TestRequest = TestRequest(Methods.Get, "/seam", upgrade, body.getBytes(UTF_8))
      var current: UpgradedConnection = null
      def text(b: Array[Byte]): String = new String(b, UTF_8)
      def listen(c: UpgradedConnection): Unit =
        current = c
        c.onData(b => say(s"data '${text(b)}'"), () => say("end"), t => say(s"error ${t.getClass.getSimpleName}: ${t.getMessage}"))

      say("-- write reports its completion; the client sends twice, then ends; end once, then closed")
      val e = server(x => x.upgrade("seam") { c =>
        listen(c)
        c.write("hello".getBytes(UTF_8), () => say("write done"), t => say(s"write failed: $t"))
      })
      e.keepUpgradedOpen = true
      val r = e.send(ask("one"))
      e.clientSends(r, "two".getBytes(UTF_8))
      e.clientEnds(r)
      show(r)
      current.write("late".getBytes(UTF_8), () => say("late write: FAIL (done)"), t => say(s"late write: ${t.getClass.getSimpleName}"))

      say("-- pause holds what the client sends until resume")
      val p = server(x => x.upgrade("seam") { c =>
        current = c
        c.onData(b => { say(s"data '${text(b)}'"); if text(b) == "first" then c.pause() }, () => say("end"), t => say(s"error $t"))
      })
      p.keepUpgradedOpen = true
      val rp = p.send(ask("first"))
      p.clientSends(rp, "second".getBytes(UTF_8))
      say("paused: 'second' waits")
      current.resume()
      p.scheduler.runAll()
      p.clientEnds(rp)
      show(rp)

      say("-- the idle time-out: reading and writing count; error, a goodbye, closed")
      val i = server(x => x.upgrade("seam") { c =>
        current = c
        c.onData(b => say(s"data '${text(b)}'"), () => say("end: FAIL"), t =>
          say(s"error ${t.getClass.getSimpleName}: ${t.getMessage}")
          c.write("bye".getBytes(UTF_8)))
        c.setIdleTimeout(500)
      })
      i.keepUpgradedOpen = true
      val ri = i.send(ask())
      i.scheduler.advance(400)
      i.clientSends(ri, "ping".getBytes(UTF_8))
      i.scheduler.advance(400)
      current.write("pong".getBytes(UTF_8))
      i.scheduler.advance(499)
      say(s"open at 499 ms after the last write: ${!ri.events.contains("closed")}")
      i.scheduler.advance(1)
      show(ri)

      say("-- ServerOptions.UpgradeIdleTimeout is where it starts")
      val o = server(x => x.upgrade("seam")(listen), configure = _.setOption(ServerOptions.UpgradeIdleTimeout, 1000))
      o.keepUpgradedOpen = true
      val ro = o.send(ask())
      o.scheduler.advance(1000)
      show(ro)

      say("-- a failed read: error, not end; closed")
      val f = server(x => x.upgrade("seam")(listen))
      f.keepUpgradedOpen = true
      val rf = f.send(ask("x"))
      f.clientFails(rf, new java.io.IOException("connection reset"))
      f.clientEnds(rf)
      show(rf)

      say("-- a callback that throws ends the reading with error")
      val t = server(x => x.upgrade("seam") { c =>
        c.onData(_ => throw new IllegalStateException("broken listener"), () => say("end: FAIL"), err => say(s"error ${err.getMessage}"))
      })
      show(t.send(ask("x")))

      say("-- the shutdown hook: the server stops, the connection says goodbye and closes")
      val s = server(x => x.upgrade("seam") { c =>
        listen(c)
        c.onShutdown(() => { say("shutdown hook"); c.write("going away".getBytes(UTF_8)); c.close() })
      })
      s.keepUpgradedOpen = true
      val rs = s.send(ask())
      s.stop()
      show(rs)

      say("-- nobody reads: closed when the listener returns")
      show(server(x => x.upgrade("seam")(_ => ())).send(ask("x")))

      say("-- the two-argument onData of 1.0: a failed read is the end")
      val two = server(x => x.upgrade("seam") { c => c.onData(b => say(s"data '${text(b)}'"), () => say("end")) })
      two.keepUpgradedOpen = true
      val rt = two.send(ask("x"))
      two.clientFails(rt, new java.io.IOException("connection reset"))
      show(rt)
    }

    scenario("head-checks") {
      val e = server(x => x.responseSender.send("ok"))
      def h(name: String, r: TestRequest): Unit = { say(name); show(e.send(r)) }
      h("no Host in HTTP/1.1", TestRequest("GET", "/", Nil))
      h("HTTP/1.0 without Host", TestRequest("GET", "/", Nil, protocol = "HTTP/1.0"))
      h("two Host", TestRequest("GET", "/", Seq("Host" -> "a", "Host" -> "b")))
      h("Host with userinfo", TestRequest("GET", "/", Seq("Host" -> "u@a")))
      h("version 2.0", TestRequest("GET", "/", Seq("Host" -> "a"), protocol = "HTTP/2.0"))
      h("version 1.2", TestRequest("GET", "/", Seq("Host" -> "a"), protocol = "HTTP/1.2"))
      h("gzip, chunked", TestRequest("POST", "/", Seq("Host" -> "a", "Transfer-Encoding" -> "gzip, chunked")))
      h("chunked, gzip", TestRequest("POST", "/", Seq("Host" -> "a", "Transfer-Encoding" -> "chunked, gzip")))
      h("Content-Length and chunked", TestRequest("POST", "/", Seq("Host" -> "a", "Content-Length" -> "1", "Transfer-Encoding" -> "chunked")))
      h("Content-Length twice", TestRequest("POST", "/", Seq("Host" -> "a", "Content-Length" -> "1", "Content-Length" -> "1")))
      h("Content-Length +1", TestRequest("POST", "/", Seq("Host" -> "a", "Content-Length" -> "+1")))
      h("Transfer-Encoding in HTTP/1.0", TestRequest("POST", "/", Seq("Transfer-Encoding" -> "chunked"), protocol = "HTTP/1.0"))
      h("Expect: foo", TestRequest("GET", "/", Seq("Host" -> "a", "Expect" -> "foo")))
      h("method not a token", TestRequest("G(T", "/", Seq("Host" -> "a")))
      h("101 headers", TestRequest("GET", "/", ("Host" -> "a") +: (1 to 100).map(i => s"X-$i" -> "v")))
    }
