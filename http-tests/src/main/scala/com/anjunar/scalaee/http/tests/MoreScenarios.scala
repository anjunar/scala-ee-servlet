package com.anjunar.scalaee.http.tests

import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.ExecutionContext
import scala.util.{Failure, Success}

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.*
import com.anjunar.scalaee.http.session.*
import com.anjunar.scalaee.http.testing.*

/** The receiver, the sender and the streams (5.3, 7.2), limits (14). */
object Bodies:
  import ConformanceProgram.*

  private def post(body: String, chunk: Int = Int.MaxValue, extra: Seq[(String, String)] = Nil): TestRequest =
    TestRequest(Methods.Post, "/", Seq("Host" -> "a", "Content-Length" -> body.getBytes(UTF_8).length.toString) ++ extra,
      body.getBytes(UTF_8), chunk)

  private def chunked(body: String, chunk: Int): TestRequest =
    TestRequest(Methods.Post, "/", Seq("Host" -> "a", "Transfer-Encoding" -> "chunked"), body.getBytes(UTF_8), chunk)

  def register(): Unit =
    scenario("receiver-full") {
      val echo = server(x => x.requestReceiver.receiveFullString((s: String) => x.responseSender.send(s"got '$s'"), (t: Throwable) => say(s"error $t")))
      show(echo.send(post("hello world", chunk = 3)))
      show(echo.send(chunked("chunked body without a length", 4)))
      show(echo.send(post("")))
      val future = server { x =>
        given ExecutionContext = x.executionContext
        x.requestReceiver.receiveFullString(UTF_8).map(s => x.responseSender.send(s"future '$s'"))
      }
      show(future.send(post("äöü", chunk = 1)))
      val twice = server { x =>
        x.requestReceiver.receiveFullBytes((_: Array[Byte]) => x.responseSender.send("read once"), (_: Throwable) => ())
        throws("reading twice")(x.requestReceiver.receiveFullBytes((_: Array[Byte]) => (), (_: Throwable) => ()))
      }
      show(twice.send(post("x")))
    }

    scenario("receiver-limit") {
      val opts = (b: HttpServer.Builder) => b.setOption(ServerOptions.MaxEntitySize, 10L)
      val e = server(x => x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(s"${b.length} bytes"),
        (t: Throwable) => say(s"error callback: ${t.getClass.getSimpleName}")), configure = opts)
      say("declared length beyond the limit")
      show(e.send(post("this is longer than ten")))
      say("chunked beyond the limit")
      show(e.send(chunked("this is longer than ten", 4)))
      say("exactly the limit")
      show(e.send(post("0123456789")))
      val own = server({ x =>
        x.maxEntitySize = 100
        x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(s"${b.length} bytes"), (_: Throwable) => ())
      }, configure = opts)
      say("a handler raises its exchange's limit")
      show(own.send(post("this is longer than ten")))
      val answered = server({ x =>
        x.requestReceiver.receiveFullBytes((_: Array[Byte]) => (), (t: Throwable) => { x.statusCode = 400; x.responseSender.send("my own answer") })
      }, configure = opts)
      say("the error callback answers itself")
      show(answered.send(post("this is longer than ten")))
    }

    scenario("receiver-partial") {
      val e = server(
        { x =>
          val r = x.requestReceiver
          val b = new StringBuilder
          r.receivePartialBytes(
            (bytes: Array[Byte], last: Boolean) =>
              say(s"part '${new String(bytes, UTF_8)}' last $last")
              b ++= new String(bytes, UTF_8)
              if !last && b.length == 4 then
                r.pause()
                say("paused")
                x.scheduler.schedule(5)(() => x.execute { say("resumed"); r.resume() })
              if last then x.responseSender.send(b.toString)
            ,
            (t: Throwable) => say(s"error $t")
          )
        },
        autoRun = false
      )
      val r = e.send(post("abcdefgh", chunk = 2))
      say(s"complete before the timer: ${r.complete}")
      e.scheduler.advance(5)
      show(r)
    }

    scenario("expect-continue") {
      val e = server(x => x.requestReceiver.receiveFullString((s: String) => x.responseSender.send(s), (_: Throwable) => ()))
      show(e.send(post("body", extra = Seq("Expect" -> "100-continue"))))
      val refuse = server(x => { x.statusCode = 417; x.endExchange() })
      say("answered without reading: no 100-continue")
      show(refuse.send(post("body", extra = Seq("Expect" -> "100-continue"))))
    }

    scenario("sender") {
      show(server(x => x.responseSender.send("text ä")).send(get("/")))
      show(server(x => x.responseSender.send(Array.emptyByteArray)).send(get("/")))
      show(server { x =>
        val s = x.responseSender
        s.send("one,".getBytes(UTF_8), () => s.send("two,".getBytes(UTF_8), () => s.send("three"), (_: Throwable) => ()), (_: Throwable) => ())
      }.send(get("/")))
      show(server { x =>
        x.responseHeaders.put(Headers.ContentLength, "6")
        val s = x.responseSender
        s.send("abc".getBytes(UTF_8), () => s.send("def".getBytes(UTF_8), () => s.close(), (_: Throwable) => ()), (_: Throwable) => ())
      }.send(get("/")))
      val resources = ResourceManager.inMemory(Map("/r.txt" -> "resource bytes".getBytes(UTF_8)), Start)
      show(server(x => x.responseSender.send(resources.getResource("/r.txt").get)).send(get("/")))
      say("HEAD")
      show(server(x => x.responseSender.send("a body nobody sees")).send(TestRequest(Methods.Head, "/", Seq("Host" -> "a"))))
    }

    scenario("blocking-streams") {
      val e = server(
        { x =>
          val b  = x.startBlocking()
          val in = b.inputStream
          val buf = new Array[Byte](3)
          var all = ""
          var n   = in.read(buf, 0, 3)
          while n >= 0 do
            all += new String(buf, 0, n, UTF_8)
            n = in.read(buf, 0, 3)
          b.outputStream.write(s"read '$all'".getBytes(UTF_8))
        },
        blocking = true
      )
      show(e.send(post("streamed body")))
      val big = server({ x =>
        val out = x.startBlocking().outputStream
        val row = ("0123456789" * 10 + "\n").getBytes(UTF_8)
        for _ <- 1 to 300 do out.write(row)
        out.flush()
        out.write("end".getBytes(UTF_8))
      }, blocking = true)
      show(big.send(get("/")))
      val limited = server({ x =>
        x.maxEntitySize = 4
        throws("read beyond the limit")(x.startBlocking().inputStream.read(new Array[Byte](10), 0, 10))
      }, blocking = true)
      show(limited.send(post("0123456789")))
      say("a platform that cannot block")
      show(server(x => throws("startBlocking")(x.startBlocking())).send(get("/")))
    }

/** The handlers of 5.4. */
object HandlerScenarios:
  import ConformanceProgram.*

  private val echo: HttpHandler = x => x.responseSender.send(s"path '${x.requestPath}' relative '${x.relativePath}'")

  def register(): Unit =
    scenario("path-handler") {
      val paths = new PathHandler()
        .addPrefixPath("/api", echo)
        .addPrefixPath("/api/v2/", echo)
        .addExactPath("/exact", echo)
        .addPrefixPath("/", x => x.responseSender.send(s"root: '${x.relativePath}'"))
      val e = server(paths)
      Seq("/api", "/api/", "/api/x/y", "/apix", "/api/v2/z", "/exact", "/exact/more", "/other").foreach { p =>
        say(p)
        show(e.send(get(p)))
      }
      val noRoot = server(new PathHandler().addPrefixPath("/a", echo))
      show(noRoot.send(get("/b")))
    }

    scenario("routing-handler") {
      val params: HttpHandler = x => x.responseSender.send(s"${x.requestMethod} ${x.getAttachment(RoutingHandler.Parameters).get.toSeq.sortBy(_._1)}")
      val r = new RoutingHandler()
        .get("/users/{id}", params)
        .put("/users/{id}", params)
        .get("/users/{id}/posts/{post}", params)
        .post("/files/*", params)
      val e = server(r)
      show(e.send(get("/users/42")))
      show(e.send(TestRequest(Methods.Put, "/users/7", Seq("Host" -> "a"))))
      show(e.send(TestRequest(Methods.Head, "/users/7", Seq("Host" -> "a"))))
      show(e.send(TestRequest(Methods.Delete, "/users/7", Seq("Host" -> "a"))))
      show(e.send(get("/users/1/posts/2")))
      show(e.send(TestRequest(Methods.Post, "/files/a/b/c.txt", Seq("Host" -> "a", "Content-Length" -> "0"))))
      show(e.send(get("/nothing")))
    }

    scenario("redirect-and-response-code") {
      show(server(new RedirectHandler("https://example.com${path}?${query}")).send(get("/a%20b/c?x=1")))
      show(server(new RedirectHandler("/new", StatusCodes.PermanentRedirect)).send(get("/old")))
      show(server(ResponseCodeHandler.Forbidden).send(get("/")))
      show(server(new ResponseCodeHandler(418)).send(get("/")))
    }

    scenario("resource-handler") {
      val modified = Start - 86400000L
      val m = ResourceManager.inMemory(
        Map(
          "/index.html"   -> "<h1>home</h1>".getBytes(UTF_8),
          "/css/site.css" -> "body{}".getBytes(UTF_8),
          "/data.bin"     -> Array.tabulate[Byte](100)(_.toByte),
          "/docs/a.txt"   -> "a".getBytes(UTF_8),
          "/empty.txt"    -> Array.emptyByteArray
        ),
        modified
      )
      val e    = server(new PathHandler().addPrefixPath("/static", new ResourceHandler(m, cacheSeconds = Some(60))))
      val etag = m.getResource("/css/site.css").get.eTag.get
      val lm   = HttpDate.format(modified)
      def s(label: String, r: TestRequest): Unit = { say(label); show(e.send(r)) }
      s("file", get("/static/css/site.css"))
      s("HEAD", TestRequest(Methods.Head, "/static/css/site.css", Seq("Host" -> "a")))
      s("If-None-Match", get("/static/css/site.css", "If-None-Match" -> etag))
      s("If-None-Match weak", get("/static/css/site.css", "If-None-Match" -> s"W/$etag"))
      s("If-None-Match other", get("/static/css/site.css", "If-None-Match" -> "\"other\""))
      s("If-Modified-Since", get("/static/css/site.css", "If-Modified-Since" -> lm))
      s("If-Modified-Since earlier", get("/static/css/site.css", "If-Modified-Since" -> HttpDate.format(modified - 1000)))
      s("If-Match other", get("/static/css/site.css", "If-Match" -> "\"other\""))
      s("If-Match *", get("/static/css/site.css", "If-Match" -> "*"))
      s("If-Unmodified-Since earlier", get("/static/css/site.css", "If-Unmodified-Since" -> HttpDate.format(modified - 1000)))
      s("Range", get("/static/data.bin", "Range" -> "bytes=10-19"))
      s("Range open", get("/static/data.bin", "Range" -> "bytes=95-"))
      s("Range suffix", get("/static/data.bin", "Range" -> "bytes=-3"))
      s("Range beyond", get("/static/data.bin", "Range" -> "bytes=100-"))
      s("Range several", get("/static/data.bin", "Range" -> "bytes=0-1,5-6"))
      s("Range malformed", get("/static/data.bin", "Range" -> "bytes=5-1"))
      s("If-Range matching", get("/static/data.bin", "Range" -> "bytes=0-1", "If-Range" -> m.getResource("/data.bin").get.eTag.get))
      s("If-Range not matching", get("/static/data.bin", "Range" -> "bytes=0-1", "If-Range" -> "\"old\""))
      s("empty file", get("/static/empty.txt"))
      s("directory without slash", get("/static/docs?x=1"))
      s("the same by a path that names another host: one slash in front (the security review's SV-2)", get("//evil.example/../static/docs?x=1"))
      s("directory with slash, no welcome file", get("/static/docs/"))
      s("root, welcome file", get("/static/"))
      s("missing", get("/static/missing.txt"))
      s("POST", TestRequest(Methods.Post, "/static/css/site.css", Seq("Host" -> "a", "Content-Length" -> "0")))
      say(s"content types: ${Seq("a.html", "b.JS", "c.woff2", "d", "e.unknown").map(MimeMappings.forName(_))}")
    }

    scenario("precompressed-resources") {
      val modified = Start - 86400000L
      def files(at: Long, entries: (String, String)*) = ResourceManager.inMemory(entries.map((p, t) => p -> t.getBytes(UTF_8)).toMap, at)
      val first = files(modified, "/app.js" -> "the program", "/app.js.br" -> "brotli", "/app.js.gz" -> "a gzip member",
        "/text.txt" -> "text", "/text.txt.gz" -> "gz text", "/alone.txt" -> "alone", "/index.html" -> "page", "/index.html.br" -> "br page",
        "/empty.txt" -> "not empty", "/empty.txt.gz" -> "")
      // Compressed files that are older than their file: by two seconds, which an archive may take from a time, and by more.
      val copied  = files(modified, "/copied.txt" -> "copied", "/old.txt" -> "new content")
      val rounded = files(modified - 2000, "/copied.txt.gz" -> "gz copied")
      val old     = files(modified - 2001, "/old.txt.gz" -> "gz of the old content")
      val all: ResourceManager = p => Seq(first, copied, rounded, old).iterator.map(_.getResource(p)).collectFirst { case Some(r) if p != "/" => r }.orElse(first.getResource(p))
      val e = server(new PathHandler().addPrefixPath("/static", new ResourceHandler(all.precompressed)).addPrefixPath("/plain", new ResourceHandler(all)))
      def s(label: String, r: TestRequest): Unit = { say(label); show(e.send(r)) }
      def js(accept: String)                     = get("/static/app.js", "Accept-Encoding" -> accept)
      s("what a browser accepts over TLS: Brotli, the type of the file", js("gzip, deflate, br, zstd"))
      s("without TLS: gzip", js("gzip, deflate"))
      s("no Accept-Encoding: the file, which a cache may not give to the others", get("/static/app.js"))
      s("neither of the two", js("zstd"))
      s("the client's weights before the server's order", js("br;q=0.5, gzip;q=0.8"))
      s("anything but Brotli", js("br;q=0, *;q=0.1"))
      s("rather as it is", js("identity, br;q=0.5"))
      s("HEAD", TestRequest(Methods.Head, "/static/app.js", Seq("Host" -> "a", "Accept-Encoding" -> "br")))
      val etag = all.getResource("/app.js.br").get.eTag.get
      s("each coding has its own validator", get("/static/app.js", "Accept-Encoding" -> "br", "If-None-Match" -> etag))
      s("which is not that of another", get("/static/app.js", "Accept-Encoding" -> "gzip", "If-None-Match" -> etag))
      s("a range is one of the bytes sent", get("/static/app.js", "Accept-Encoding" -> "br", "Range" -> "bytes=1-3"))
      s("and has their length for its limit", get("/static/app.js", "Accept-Encoding" -> "br", "Range" -> "bytes=6-"))
      s("only one coding is there", get("/static/text.txt", "Accept-Encoding" -> "br, gzip"))
      s("none is there", get("/static/alone.txt", "Accept-Encoding" -> "br, gzip"))
      s("a welcome file", get("/static/", "Accept-Encoding" -> "br"))
      s("an empty compressed file is none", get("/static/empty.txt", "Accept-Encoding" -> "gzip"))
      s("two seconds older than its file", get("/static/copied.txt", "Accept-Encoding" -> "gzip"))
      s("older than that: of an earlier version", get("/static/old.txt", "Accept-Encoding" -> "gzip"))
      s("a compressed file by its own name", get("/static/app.js.gz", "Accept-Encoding" -> "gzip"))
      s("not asked for by the deployment", get("/plain/app.js", "Accept-Encoding" -> "br, gzip"))
      say("inside EncodingHandler: what is prepared goes out as it is, the rest is compressed on the way")
      val both = server(new EncodingHandler(new ResourceHandler(all.precompressed), minimumSize = 1))
      show(both.send(get("/app.js", "Accept-Encoding" -> "br, gzip")))
      show(both.send(get("/text.txt", "Accept-Encoding" -> "br")))
      say(s"the rest: ${both.send(get("/alone.txt", "Accept-Encoding" -> "br, gzip")).header(Headers.ContentEncoding)}")
    }

/** Sessions (5.6, 9.3). */
object SessionScenarios:
  import ConformanceProgram.*

  private def counter(prefix: String): SessionIdGenerator =
    var n = 0
    () => { n += 1; s"$prefix$n" }

  private val logListener = new SessionListener:
    override def sessionCreated(s: Session, e: Option[HttpServerExchange]): Unit = say(s"listener: created ${s.id}")
    override def sessionDestroyed(s: Session, e: Option[HttpServerExchange], r: SessionDestroyedReason): Unit =
      say(s"listener: destroyed ${s.id} ($r)")
    override def attributeAdded(s: Session, n: String, v: Any): Unit             = say(s"listener: added $n=$v")
    override def attributeUpdated(s: Session, n: String, v: Any, o: Any): Unit   = say(s"listener: updated $n=$v (was $o)")
    override def attributeRemoved(s: Session, n: String, o: Any): Unit           = say(s"listener: removed $n (was $o)")
    override def sessionIdChanged(s: Session, old: String): Unit                 = say(s"listener: id changed $old -> ${s.id}")

  /** A counter in the session; `?invalidate`, `?rotate` and `?peek` (find without creating). */
  private val app: HttpHandler = x =>
    val q = x.queryParameters
    if q.contains("peek") then x.responseSender.send(s"peek ${Sessions.find(x).map(_.id)}")
    else
      val s = Sessions.getOrCreate(x)
      if q.contains("invalidate") then
        s.invalidate(Some(x))
        x.responseSender.send("invalidated")
      else
        if q.contains("rotate") then s.changeSessionId(x, x.getAttachment(Sessions.ConfigKey).get)
        val n = s.getAttribute("n").map(_.asInstanceOf[Int]).getOrElse(0) + 1
        s.setAttribute("n", n)
        x.responseSender.send(s"session ${s.id} n=$n")

  private def setup(
      maxSessions: Int = -1,
      evict: Boolean = true,
      config: SessionConfig = CookieSessionConfig()
  ): (InMemoryEngine, InMemorySessionManager) =
    val scheduler = new ManualScheduler(Start)
    val engine    = new InMemoryEngine(scheduler)
    val manager   = new InMemorySessionManager("test", scheduler, defaultTimeoutSeconds = 60, maxSessions = maxSessions,
      evictOnFull = evict, idGenerator = counter("id-"), sweepMillis = 1000)
    manager.addListener(logListener)
    manager.start()
    HttpServer.builder.engine(engine).setHandler(new SessionHandler(manager, config, app))
      .onError((_, t) => say(s"error listener: ${t.getClass.getSimpleName}: ${t.getMessage}")).build().start()
    (engine, manager)

  private def withCookie(target: String, id: String, secure: Boolean = false): TestRequest =
    TestRequest(Methods.Get, target, Seq("Host" -> "a", "Cookie" -> s"JSESSIONID=$id"), secure = secure)

  def register(): Unit =
    scenario("session-create-and-find") {
      val (e, m) = setup()
      show(e.send(get("/?peek")))
      show(e.send(get("/")))
      show(e.send(withCookie("/", "id-1")))
      show(e.send(withCookie("/?peek", "id-1")))
      say("an unknown id creates a new session")
      show(e.send(withCookie("/", "forged")))
      say("secure exchange: the cookie is Secure")
      show(e.send(TestRequest(Methods.Get, "/", Seq("Host" -> "a"), secure = true)))
      say(s"sessions ${m.sessionIds.toSeq.sorted}; count ${m.sessionCount}")
      val s = m.find("id-1").get
      say(s"attributes ${s.attributeNames}; created ${s.creationTime == Start}; timeout ${s.maxInactiveInterval}")
      s.setAttribute("n", null)
      say(s"after setting null: ${s.getAttribute("n")}")
    }

    scenario("session-expiry") {
      val (e, m) = setup()
      e.send(get("/"))
      e.send(get("/"))
      e.scheduler.advance(30000)
      show(e.send(withCookie("/", "id-1")))
      say("at 61 s the sweep ends id-2, whose last request was at 0 s; id-1 was used at 30 s")
      e.scheduler.advance(31000)
      say(s"sessions ${m.sessionIds.toSeq.sorted}")
      e.scheduler.advance(29000)
      say(s"at 90 s: sessions ${m.sessionIds.toSeq.sorted}")
      say("a session expired but not swept yet is found expired at once")
      val (e2, m2) = setup()
      e2.send(get("/"))
      m2.find("id-1").get.maxInactiveInterval = 1
      e2.scheduler.advance(1000)
      show(e2.send(withCookie("/?peek", "id-1")))
    }

    scenario("session-running-requests") {
      val scheduler = new ManualScheduler(Start)
      val engine    = new InMemoryEngine(scheduler)
      val manager   = new InMemorySessionManager("long", scheduler, defaultTimeoutSeconds = 1, idGenerator = counter("long-"), sweepMillis = 500)
      manager.addListener(logListener)
      manager.start()
      HttpServer.builder.engine(engine).setHandler(new SessionHandler(manager, CookieSessionConfig(), { x =>
        val s = Sessions.getOrCreate(x)
        x.dispatch()
        say(s"request holds ${s.id}; running ${s.activeRequests}")
        x.scheduler.schedule(5000)(() => x.execute(x.responseSender.send("done")))
      })).build().start()
      val r = engine.send(get("/"))
      scheduler.advance(4000)
      say(s"at 4 s, request running: sessions ${manager.sessionIds}")
      scheduler.advance(1000)
      show(r)
      say(s"running ${manager.find("long-1").map(_.activeRequests)}")
      scheduler.advance(1000)
      say(s"one second after the request ended: sessions ${manager.sessionIds}")
    }

    scenario("session-cap") {
      val (e, m) = setup(maxSessions = 2)
      e.send(get("/"))
      e.scheduler.advance(10)
      e.send(get("/"))
      e.scheduler.advance(10)
      e.send(withCookie("/", "id-1"))
      say("full: the session inactive longest (id-2) is evicted")
      show(e.send(get("/")))
      say(s"sessions ${m.sessionIds.toSeq.sorted}")
      val (f, _) = setup(maxSessions = 1, evict = false)
      f.send(get("/"))
      say("full and not evicting: 503")
      show(f.send(get("/")))
    }

    scenario("session-id-change-and-invalidate") {
      val (e, m) = setup()
      e.send(get("/"))
      show(e.send(withCookie("/?rotate", "id-1")))
      show(e.send(withCookie("/", "id-1")))
      show(e.send(withCookie("/", "id-2")))
      show(e.send(withCookie("/?invalidate", "id-2")))
      say(s"sessions ${m.sessionIds}")
      e.send(get("/"))
      val live = m.find("id-4").get
      m.stop()
      say(s"after stop: ${m.sessionCount} sessions")
      throws("the attributes of an ended session")(live.attributeNames)
    }

    scenario("session-config-and-ids") {
      val (e, _) = setup(config = CookieSessionConfig(cookieName = "SID", path = "/app", domain = Some("example.com"),
        secure = Some(true), sameSite = Some(SameSite.Strict), maxAge = Some(3600)))
      show(e.send(get("/")))
      show(e.send(TestRequest(Methods.Get, "/", Seq("Host" -> "a", "Cookie" -> "SID=id-1"))))
      val ids = (1 to 1000).map(_ => SessionIdGenerator.secureRandom.createSessionId())
      check("1000 random ids: 32 hex digits each, all different",
        ids.forall(i => i.length == 32 && i.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) && ids.distinct.size == 1000)
      say("no SessionHandler before the handler")
      show(server(x => Sessions.find(x)).send(get("/")))
    }

/** One of the application's handlers, ported (18.2): anjunar's `SecurityHeadersHandler` with `ContentSecurityPolicy`. */
object Application:
  import ConformanceProgram.*

  def register(): Unit =
    scenario("application-security-headers") {
      val scheduler = new ManualScheduler(Start)
      val engine    = new InMemoryEngine(scheduler)
      val manager   = new InMemorySessionManager("app", scheduler, idGenerator = { var n = 0; () => { n += 1; s"app-session-$n" } })
      val page: HttpHandler = x =>
        Sessions.getOrCreate(x)
        if x.requestPath.endsWith(".json") then x.responseHeaders.put(Headers.ContentType, "application/json")
        else if x.requestPath.startsWith("/service/ebook/") then x.responseHeaders.put(Headers.ContentType, "application/pdf")
        else x.responseHeaders.put(Headers.ContentType, "text/html; charset=UTF-8")
        x.responseSender.send("ok")
      val root = new SecurityHeadersHandler(
        new SessionHandler(manager, CookieSessionConfig(), page),
        cspEnforce = false,
        externallySecure = _.isSecure,
        issuerOrigin = Some("https://issuer.example")
      )
      HttpServer.builder.engine(engine).setHandler(root).build().start()
      say("a page over http")
      show(engine.send(get("/")))
      say("a page over https: HSTS and a Secure session cookie")
      show(engine.send(TestRequest(Methods.Get, "/", Seq("Host" -> "a"), secure = true)))
      say("JSON: no policy")
      show(engine.send(get("/api/x.json")))
      say("an e-book stream may be framed by the site")
      show(engine.send(get("/service/ebook/files/book-1")))
      say("the MCP connect page allows the issuer as a form action")
      show(engine.send(get("/mcp/connect")))
    }
