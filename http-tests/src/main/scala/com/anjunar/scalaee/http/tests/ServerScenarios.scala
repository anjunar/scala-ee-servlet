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
      def peer(trusted: SocketAddress => Boolean) = server(new ProxyPeerAddressHandler(
        x => x.responseSender.send(s"source=${x.sourceAddress.host}:${x.sourceAddress.port} scheme=${x.requestScheme} secure=${x.isSecure} host=${x.requestHeaders.get(Headers.Host).getOrElse("-")}"),
        trusted))
      val trusted   = peer(trusting)
      val untrusted = peer(ProxyPeerAddressHandler.trusting("10.0.0.1"))
      def ask(label: String, e: InMemoryEngine, headers: (String, String)*): Unit =
        say(s"$label: ${e.send(get("/", headers*)).text}")
      ask("nothing forwarded", trusted)
      ask("untrusted peer", untrusted, "Forwarded" -> "for=203.0.113.5;proto=https", "X-Forwarded-For" -> "203.0.113.5")
      ask("Forwarded", trusted, "Forwarded" -> "for=203.0.113.5;proto=https;host=example.com")
      ask("Forwarded, the last element counts", trusted, "Forwarded" -> "for=1.1.1.1;proto=http", "Forwarded" -> "for=198.51.100.7, for=\"[2001:db8::1]:4711\";proto=https")
      ask("Forwarded, unknown", trusted, "Forwarded" -> "for=unknown;proto=https")
      ask("Forwarded, obfuscated", trusted, "Forwarded" -> "for=_hidden")
      ask("Forwarded wins over X-Forwarded", trusted, "Forwarded" -> "for=203.0.113.5", "X-Forwarded-For" -> "198.51.100.7")
      ask("X-Forwarded-*", trusted, "X-Forwarded-For" -> "1.1.1.1, 203.0.113.9", "X-Forwarded-Proto" -> "https", "X-Forwarded-Host" -> "example.org", "X-Forwarded-Port" -> "8443")
      ask("X-Forwarded-For IPv6", trusted, "X-Forwarded-For" -> "2001:db8::2")
      ask("X-Forwarded-Proto not a scheme", trusted, "X-Forwarded-Proto" -> "gopher")
      ask("a bad port", trusted, "Forwarded" -> "for=\"203.0.113.5:99999\"")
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
