package com.anjunar.scalaee.http.tests

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.*
import com.anjunar.scalaee.http.testing.*

/** The server's handlers of S6 (docs/ARCHITECTURE.md 5.4): compression, the proxy's addresses, graceful shutdown. */
object ServerScenarios:
  import ConformanceProgram.*

  /** A compressed response differs in its bytes from platform to platform (`java.util.zip` against `node:zlib`): what
    * is shown is its head without the sizes and its body decompressed on the platform.
    */
  private def showDecoded(r: TestResponse): Unit =
    val encoded = r.header(Headers.ContentEncoding).contains("gzip")
    say(s"status ${r.status}; ${if r.contentLength.isEmpty then "chunked" else s"length=${r.contentLength.get}"}; ended ${r.complete}")
    say(s"headers ${r.headers.filter(_._1 != Headers.Date).map((n, v) => s"$n: $v").mkString("; ")}")
    val body = if encoded then PlatformTests.gunzip(r.bytes) else r.bytes
    val text = new String(body, UTF_8)
    say(s"${if encoded then "decoded " else ""}body ${if text.length > 60 then s"${body.length} bytes, ${text.take(20)}…" else s"'${esc(text)}'"}")

  private val text1000 = ("The quick brown fox jumps over the lazy dog. " * 23).take(1000)

  def register(): Unit =
    scenario("encoding-handler") {
      def gz(h: HttpHandler) = server(new EncodingHandler(h))
      val plain = gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain; charset=UTF-8"); x.responseSender.send(text1000) })
      say("accepted: compressed, chunked")
      val r = plain.send(get("/", "Accept-Encoding" -> "gzip, deflate"))
      showDecoded(r)
      check("smaller than the text", r.bytes.length < 1000)
      check("decodes to the text", new String(PlatformTests.gunzip(r.bytes), UTF_8) == text1000)
      say("not accepted: as it is, with Vary")
      showDecoded(plain.send(get("/")))
      say("gzip;q=0")
      showDecoded(plain.send(get("/", "Accept-Encoding" -> "gzip;q=0, br")))
      say("*;q=0.5")
      showDecoded(plain.send(get("/", "Accept-Encoding" -> "*;q=0.5")))
      say("HEAD")
      showDecoded(plain.send(TestRequest(Methods.Head, "/", Seq("Host" -> "a", "Accept-Encoding" -> "gzip"))))
      say("below the minimum size")
      showDecoded(gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send("short") })
        .send(get("/", "Accept-Encoding" -> "gzip")))
      say("not a compressible type")
      showDecoded(gz(x => { x.responseHeaders.put(Headers.ContentType, "image/png"); x.responseSender.send(text1000) })
        .send(get("/", "Accept-Encoding" -> "gzip")))
      say("encoded already")
      showDecoded(gz(x => {
        x.responseHeaders.put(Headers.ContentType, "text/plain").put(Headers.ContentEncoding, "br")
        x.responseSender.send(text1000)
      }).send(get("/", "Accept-Encoding" -> "gzip")))
      say("304 and 204")
      showDecoded(gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.statusCode = 304; x.endExchange() })
        .send(get("/", "Accept-Encoding" -> "gzip")))
      showDecoded(gz(x => { x.statusCode = 204; x.endExchange() }).send(get("/", "Accept-Encoding" -> "gzip")))
      say("a strong ETag becomes weak, a weak one stays; an existing Vary is extended")
      showDecoded(gz(x => {
        x.responseHeaders.put(Headers.ContentType, "application/json").put(Headers.ETag, "\"v1\"").put(Headers.Vary, "Origin")
        x.responseSender.send("[" + Seq.fill(100)("\"item\"").mkString(",") + "]")
      }).send(get("/", "Accept-Encoding" -> "gzip")))
      showDecoded(gz(x => {
        x.responseHeaders.put(Headers.ContentType, "text/html").put(Headers.ETag, "W/\"v2\"").put(Headers.Vary, "accept-encoding")
        x.responseSender.send(text1000)
      }).send(get("/", "Accept-Encoding" -> "gzip")))
      say("streamed in parts with no length")
      showDecoded(gz { x =>
        x.responseHeaders.put(Headers.ContentType, "text/plain")
        val s = x.responseSender
        s.send(("one," * 100).getBytes(UTF_8), () => s.send(("two," * 100).getBytes(UTF_8), () => s.send("three"), (_: Throwable) => ()), (_: Throwable) => ())
      }.send(get("/", "Accept-Encoding" -> "gzip")))
      say("an empty body")
      showDecoded(gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.endExchange() }).send(get("/", "Accept-Encoding" -> "gzip")))
      say("a large resource is read and compressed in pieces (the security review's SV-4)")
      val large = (text1000 * 300).getBytes(UTF_8)
      val reads = scala.collection.mutable.ArrayBuffer.empty[String]
      def piecewise(short: Boolean) = new Resource:
        def path: String               = "/large.txt"
        def isDirectory: Boolean       = false
        def contentLength: Long        = large.length.toLong
        def lastModified: Option[Long] = None
        def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
          reads += s"$offset+$length"
          val end = math.min(offset + length, if short then 100000L else large.length.toLong)
          onData(if offset >= end then Array.emptyByteArray else java.util.Arrays.copyOfRange(large, offset.toInt, end.toInt))
      val whole = gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send(piecewise(short = false)) }).send(get("/", "Accept-Encoding" -> "gzip"))
      showDecoded(whole)
      check("decodes to the resource", java.util.Arrays.equals(PlatformTests.gunzip(whole.bytes), large))
      check("one gzip member, whose trailer counts the whole body: Chromium reads no second one",
        whole.bytes.takeRight(4).zipWithIndex.map((b, i) => (b & 0xff) << (8 * i)).sum == large.length)
      say(s"reads ${reads.mkString(" ")}")
      reads.clear()
      say("a resource that became shorter: the response is aborted, not ended as if it were whole")
      val cut = gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send(piecewise(short = true)) }).send(get("/", "Accept-Encoding" -> "gzip"))
      say(s"ended ${cut.complete}; reads ${reads.mkString(" ")}")
      say("a resource")
      val resources = ResourceManager.inMemory(Map("/r.txt" -> text1000.getBytes(UTF_8)), Start)
      showDecoded(gz(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send(resources.getResource("/r.txt").get) })
        .send(get("/", "Accept-Encoding" -> "gzip")))
      gz(x => { x.responseSender.send("x"); throws("a transform after the response started")(x.setResponseTransform(null)) }).send(get("/"))
      Seq(Seq("gzip"), Seq("GZIP;Q=1.0"), Seq("deflate", "gzip;q=0.1"), Seq("*"), Seq("*;q=0"), Seq("gzip;q=0", "*"), Seq("identity"), Nil)
        .foreach(v => say(s"acceptsGzip ${v.mkString("[", " | ", "]")} = ${EncodingHandler.acceptsGzip(v)}"))
    }

    scenario("proxy-peer-address") {
      val trusting = ProxyPeerAddressHandler.trusting("192.0.2.1")
      val told: HttpHandler = x =>
        val rest = x.requestHeaders.names.filter(n => n.startsWith("X-Forwarded") || n == Headers.Forwarded)
        x.responseSender.send(s"source=${x.sourceAddress.host}:${x.sourceAddress.port} scheme=${x.requestScheme} secure=${x.isSecure} host=${x.requestHeaders.get(Headers.Host).getOrElse("-")}" +
          (if rest.isEmpty then "" else rest.mkString(" left=", ",", "")))
      def peer(trusted: SocketAddress => Boolean, fields: ProxyFields) = server(new ProxyPeerAddressHandler(told, trusted, fields))
      val trusted   = peer(trusting, ProxyFields.Forwarded)
      val withHost  = peer(trusting, ProxyFields.XForwardedWithHost)
      val usual     = server(new ProxyPeerAddressHandler(told, trusting))
      val untrusted = peer(ProxyPeerAddressHandler.trusting("10.0.0.1"), ProxyFields.Forwarded)
      def ask(label: String, e: InMemoryEngine, headers: (String, String)*): Unit =
        say(s"$label: ${e.send(get("/", headers*)).text}")
      ask("nothing forwarded", trusted)
      ask("untrusted peer", untrusted, "Forwarded" -> "for=203.0.113.5;proto=https", "X-Forwarded-For" -> "203.0.113.5")
      ask("Forwarded", trusted, "Forwarded" -> "for=203.0.113.5;proto=https;host=example.com")
      ask("Forwarded, the last element counts", trusted, "Forwarded" -> "for=1.1.1.1;proto=http", "Forwarded" -> "for=198.51.100.7, for=\"[2001:db8::1]:4711\";proto=https")
      ask("Forwarded, unknown", trusted, "Forwarded" -> "for=unknown;proto=https")
      ask("Forwarded, obfuscated", trusted, "Forwarded" -> "for=_hidden")
      ask("X-Forwarded-*", withHost, "X-Forwarded-For" -> "1.1.1.1, 203.0.113.9", "X-Forwarded-Proto" -> "https", "X-Forwarded-Host" -> "example.org", "X-Forwarded-Port" -> "8443")
      ask("X-Forwarded-For IPv6", usual, "X-Forwarded-For" -> "2001:db8::2")
      ask("X-Forwarded-Proto not a scheme", usual, "X-Forwarded-Proto" -> "gopher")
      ask("a bad port", trusted, "Forwarded" -> "for=\"203.0.113.5:99999\"")
      say("-- the security review's SV-1: the fields the proxy does not write are the client's")
      ask("by default, a client's Forwarded", usual, "Forwarded" -> "for=6.6.6.6;proto=https;host=evil.example", "X-Forwarded-For" -> "203.0.113.7", "X-Forwarded-Proto" -> "http")
      ask("by default, a client's X-Forwarded-Host", usual, "X-Forwarded-For" -> "203.0.113.7", "X-Forwarded-Host" -> "evil.example", "X-Forwarded-Port" -> "1")
      ask("behind a proxy that writes Forwarded, a client's X-Forwarded-*", trusted, "Forwarded" -> "for=203.0.113.7;proto=http", "X-Forwarded-For" -> "6.6.6.6", "X-Forwarded-Proto" -> "https", "X-Forwarded-Host" -> "evil.example")
      ask("a host with characters no Host field has", withHost, "X-Forwarded-Host" -> "example.org/evil")
    }

    scenario("allowed-origins") {
      // The security review's WS-1 and SE-1: whose pages may make a browser send a request the server acts on.
      val own   = AllowedOrigins.own
      val named = own.and("https://app.example.org", "http://LOCALHOST:5173")
      say(s"$own; $named; ${AllowedOrigins.any}")
      def o(origins: AllowedOrigins, origin: String, host: String): Unit =
        say(s"Origin ${if origin == null then "absent" else origin}, Host $host: ${origins.allows(Option(origin), Option(host))}")
      for (origin, host) <- Seq(
          (null, "shop.example"), ("https://shop.example", "shop.example"), ("http://shop.example", "shop.example"),
          ("https://SHOP.example", "shop.Example"), ("https://shop.example", "shop.example:443"), ("https://shop.example:8443", "shop.example:8443"),
          ("https://[2001:db8::1]:8443", "[2001:DB8::1]:8443"), ("https://[2001:db8::1]", "[2001:db8::1]"),
          ("https://shop.example", "shop.example:80"), ("https://shop.example:8443", "shop.example"), ("https://evil.example", "shop.example"),
          ("https://shop.example.evil.example", "shop.example"), ("https://blog.shop.example", "shop.example"), ("null", "shop.example"),
          ("", "shop.example"), ("https://", "shop.example"), ("https://shop.example/", "shop.example"), ("https://shop.example https://evil.example", "shop.example"),
          ("https://evil.example@shop.example", "shop.example"), ("https://shop.example", null))
      do o(own, origin, host)
      say("-- named origins")
      for origin <- Seq("https://app.example.org", "https://app.example.org:443", "http://app.example.org", "http://localhost:5173", "http://localhost:5174") do
        o(named, origin, "shop.example")
      o(AllowedOrigins.any, "https://evil.example", "shop.example")
      throws("a path is no origin")(own.and("https://app.example.org/x"))
      throws("a wildcard is no origin")(own.and("https://*.example.org"))
      say("-- requests that change something")
      def r(origins: AllowedOrigins, method: String, fields: (String, String)*): Unit =
        val all = fields.toMap + ("Host" -> "shop.example")
        say(s"$method ${fields.map((n, v) => s"$n: $v").mkString(", ")}: ${origins.allowsRequest(method, all.get)}")
      r(own, "GET", "Sec-Fetch-Site" -> "cross-site", "Origin" -> "https://evil.example")
      r(own, "POST")
      r(own, "POST", "Sec-Fetch-Site" -> "same-origin")
      r(own, "POST", "Sec-Fetch-Site" -> "none")
      r(own, "POST", "Sec-Fetch-Site" -> "same-site", "Origin" -> "https://blog.shop.example")
      r(own, "POST", "Sec-Fetch-Site" -> "cross-site", "Origin" -> "https://evil.example")
      r(own, "POST", "Sec-Fetch-Site" -> "cross-site")
      r(named, "POST", "Sec-Fetch-Site" -> "cross-site", "Origin" -> "https://app.example.org")
      r(own, "DELETE", "Origin" -> "https://shop.example")
      r(own, "DELETE", "Origin" -> "https://evil.example")
      r(AllowedOrigins.any, "DELETE", "Origin" -> "https://evil.example")
    }

    scenario("graceful-shutdown") {
      val graceful = new GracefulShutdownHandler(x => {
        x.dispatch()
        x.scheduler.schedule(100)(() => x.execute(x.responseSender.send(s"slow ${x.requestPath}")))
      })
      val e = server(graceful, autoRun = false)
      throws("awaitShutdown before shutdown")(graceful.awaitShutdown.value.get.get)
      val r1 = e.send(get("/one"))
      val r2 = e.send(get("/two"))
      e.scheduler.runAll()
      say(s"running ${graceful.activeExchanges}")
      graceful.shutdown()
      val done = graceful.awaitShutdown
      val r3 = e.send(get("/three"))
      e.scheduler.runAll()
      say("a new exchange while shutting down")
      show(r3)
      say(s"after shutdown: running ${graceful.activeExchanges}, completed ${done.isCompleted}")
      e.scheduler.advance(100)
      show(r1)
      show(r2)
      say(s"after the running ones ended: running ${graceful.activeExchanges}, completed ${done.value.map(_.isSuccess)}")
      graceful.start()
      val r4 = e.send(get("/four"))
      e.scheduler.advance(100)
      say("started again")
      show(r4)
      val idle = new GracefulShutdownHandler(x => x.endExchange())
      idle.shutdown()
      say(s"shut down with nothing running: completed ${idle.awaitShutdown.value.map(_.isSuccess)}")
    }

    scenario("access-log") {
      val lines = scala.collection.mutable.ArrayBuffer.empty[String]
      def logged(pattern: String = AccessLogHandler.Combined)(h: HttpHandler): InMemoryEngine =
        server(new AccessLogHandler(h, line => lines += line, pattern, x => x.requestHeaders.get("X-User")))
      def show(label: String): Unit =
        say(s"$label:")
        lines.foreach(l => say(s"  $l"))
        lines.clear()
      val hello = logged()(x => x.responseSender.send("hello"))
      hello.send(get("/a/b%20c?x=1&y=2", "Referer" -> "http://example.com/start", "User-Agent" -> "agent/1.0", "X-User" -> "alice"))
      show("combined, a GET with a query, a referrer, an agent and a user")
      hello.send(TestRequest(Methods.Head, "/a", Seq("Host" -> "localhost")))
      hello.send(TestRequest(Methods.Post, "/form", Seq("Host" -> "localhost", "Content-Length" -> "0"), protocol = "HTTP/1.0"))
      show("combined, HEAD (no body on the wire), and POST over HTTP/1.0")
      logged("common")(x => { x.statusCode = 404; x.endExchange() }).send(get("/missing"))
      logged(AccessLogHandler.Common)(x => { x.statusCode = 304; x.endExchange() }).send(get("/cached"))
      logged("common")(_ => throw new IllegalStateException("broken")).send(get("/broken"))
      show("common: 404 without a body, 304, a handler that throws")
      val all = logged("%a|%h|%A|%p|%v|%m|%U|%q|%H|%r|%s|%b|%B|%D|%T|%t|%u|%l|%{i,Accept}|%{o,X-Out}|%{c,theme}|%{c,none}|100%%") { x =>
        x.responseHeaders.put("X-Out", "out")
        x.responseSender.send("12345")
      }
      all.send(TestRequest(Methods.Get, "/all?q", Seq("Host" -> "example.org:8080", "Accept" -> "text/plain", "Cookie" -> "session=abc; theme=dark", "X-User" -> "bob")))
      show("every token")
      // A request the engine refuses before any handler is not logged, as with Undertow.
      say(s"two Host fields: ${all.send(get("/all", "Host" -> "example.org")).status} from the engine, ${lines.size} line(s)")
      val slow = logged("%s %D %T %t")(x => { x.dispatch(); x.scheduler.schedule(2500)(() => x.execute(x.responseSender.send("late"))) })
      slow.send(get("/slow"))
      say(s"before the answer: ${lines.size} line(s)")
      slow.scheduler.advance(2500)
      show("an answer 2.5 s later: %D, %T and %t of the request's start")
      logged("\"%{i,User-Agent}\" %U")(x => x.endExchange())
        .send(get("/quote", "User-Agent" -> "a\"b\\c\tdé \"forged\" 200"))
      show("escaped: a quote, a backslash, a tab, a byte above 127")
      val text = "The quick brown fox jumps over the lazy dog. " * 40
      logged("%B")(new EncodingHandler(x => { x.responseHeaders.put(Headers.ContentType, "text/plain"); x.responseSender.send(text) }))
        .send(get("/gz", "Accept-Encoding" -> "gzip"))
      val compressed = lines.headOption.flatMap(_.toLongOption).getOrElse(-1L)
      lines.clear()
      check(s"gzip: %B counts the compressed bytes (fewer than the ${text.length} of the text)", compressed > 0 && compressed < text.length)
      val resources = ResourceManager.inMemory(Map("/r.txt" -> text1000.getBytes(UTF_8)), Start)
      logged("%s %b")(x => x.responseSender.send(resources.getResource("/r.txt").get)).send(get("/r.txt"))
      logged("%s %b")(x => {
        val s = x.responseSender
        s.send("one,".getBytes(UTF_8), () => s.send("two,".getBytes(UTF_8), () => s.send("three"), (_: Throwable) => ()), (_: Throwable) => ())
      }).send(get("/parts"))
      show("a resource of 1000 bytes; a body in three parts")
      Seq("%", "%z", "%{x,Foo}", "%{i,Foo", "%{i}").foreach(p => throws(s"the pattern '$p'")(new AccessLogHandler(x => x.endExchange(), _ => (), p)))
    }
