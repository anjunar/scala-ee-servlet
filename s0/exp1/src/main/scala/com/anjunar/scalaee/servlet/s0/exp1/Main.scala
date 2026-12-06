package com.anjunar.scalaee.servlet.s0.exp1

import java.io.{BufferedReader, ByteArrayOutputStream, InputStreamReader, OutputStreamWriter, PrintWriter, ByteArrayInputStream}
import java.nio.charset.{Charset, StandardCharsets}

import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiment 1 (ARCHITECTURE.md 18.1): one program, four targets. A handler and a servlet, with a filter, a session
  * and a multipart upload, on the in-memory engine. One section per scenario; the logs are compared with golden files
  * on HotSpot, in a native image, on Node.js linked to JavaScript and on Node.js linked to WebAssembly.
  */
object Main:
  def main(args: Array[String]): Unit =
    Scenarios.all.foreach { (name, body) =>
      println(s"=== $name")
      try body()
      catch case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}")
    }

object Show:
  /** Non-ASCII and control characters as escapes, so that the log does not depend on the console's encoding (the JVM
    * and a native image print in the platform's; found in experiment 1).
    */
  def esc(s: String): String =
    s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  def apply(label: String, r: TestResponse): Unit =
    println(s"$label -> ${r.status}${if r.complete then "" else " (open)"}${r.aborted.fold("")(a => s" aborted $a")}")
    r.headers.foreach((n, v) => println(s"  $n: ${esc(v)}"))
    if r.body.size() > 0 then println(s"  body: ${if r.body.size() > 200 then s"${r.body.size()} bytes" else esc(r.text)}")
    println(s"  events: ${r.events.mkString(", ")}")

  def expect(what: String, ok: Boolean): Unit = println(s"  ${if ok then "ok" else "FAIL"} $what")

object Scenarios:
  private def counterIds(): () => String =
    var n = 0
    () => { n += 1; s"sid-$n" }

  private def engine(handler: HttpHandler, scheduler: Scheduler = new Scheduler): InMemoryEngine =
    new InMemoryEngine(handler, scheduler, blocking = Platform.name == "jvm")

  private def get(target: String, headers: (String, String)*) = TestRequest("GET", target, headers)

  private def servlet(name: String, mappings: String*)(f: (HttpServletRequest, HttpServletResponse) => Unit): ServletInfo =
    ServletInfo(name, InstanceFactory.immediate(new HttpServlet:
      override def service(request: HttpServletRequest, response: HttpServletResponse): Unit = f(request, response)
    ), mappings)

  private def deploy(info: DeploymentInfo): (DeploymentManager, HttpHandler) =
    val m = new DeploymentManager(info)
    m.deploy()
    (m, m.start())

  val all: Seq[(String, () => Unit)] = Seq(
    "core-basics"                  -> coreBasics,
    "core-commit-listeners"        -> coreCommitListeners,
    "core-errors"                  -> coreErrors,
    "core-dispatch"                -> coreDispatch,
    "servlet-mapping"              -> servletMapping,
    "servlet-deployment-problems"  -> deploymentProblems,
    "servlet-filters"              -> servletFilters,
    "servlet-form-and-encoding"    -> formAndEncoding,
    "servlet-session"              -> servletSession,
    "servlet-multipart"            -> servletMultipart,
    "servlet-async"                -> servletAsync,
    "servlet-async-not-supported"  -> asyncNotSupported,
    "servlet-responses"            -> servletResponses,
    "servlet-discovery"            -> servletDiscovery,
    "contracts"                    -> contracts,
    "library-types"                -> libraryTypes
  )

  private def coreBasics(): Unit =
    val root = new PathHandler(Handlers.notFound)
      .addExactPath("/core/hello", HttpHandler(_.responseSender.send("hello")))
      .addPrefixPath("/core/static", HttpHandler(e => e.responseSender.send(s"relative=${e.relativePath} query=${e.queryString}")))
    val e = engine(root.handler)
    Show("GET /core/hello", e.send(get("/core/hello")))
    Show("HEAD /core/hello", e.send(TestRequest("HEAD", "/core/hello")))
    Show("GET /core/static/a/b%20c.css?x=1", e.send(get("/core/static/a/b%20c.css?x=1")))
    Show("GET /nothing", e.send(get("/nothing")))

  private def coreCommitListeners(): Unit =
    var late = ""
    val handler = HttpHandler { e =>
      e.addResponseCommitListener(x => x.responseHeaders.add("X-Order", "first-registered"))
      e.addResponseCommitListener(x => x.responseHeaders.add("X-Order", "second-registered"))
      e.responseHeaders.put("Content-Type", "text/plain")
      e.responseSender.send("committed")
      try e.responseHeaders.put("X-Late", "1")
      catch case t: IllegalStateException => late = s"${t.getClass.getSimpleName}: ${t.getMessage}"
      try e.statusCode = 201
      catch case t: IllegalStateException => late += s" | ${t.getClass.getSimpleName}: ${t.getMessage}"
    }
    Show("GET /", engine(handler).send(get("/")))
    println(s"  after the commit: $late")

  private def coreErrors(): Unit =
    val e = engine(new PathHandler(Handlers.notFound)
      .addExactPath("/throw", HttpHandler(_ => throw new RuntimeException("boom")))
      .addExactPath("/limit", HttpHandler { x =>
        x.maxEntitySize = 8
        x.requestReceiver.receiveFullBytes(b => x.responseSender.send(s"${b.length}"), t => println(s"  receiver error: ${t.getClass.getSimpleName}"))
      })
      .addExactPath("/split", HttpHandler { x =>
        try x.responseHeaders.put("X-Split", "a\r\nSet-Cookie: evil=1")
        catch case t: IllegalArgumentException => x.responseSender.send(t.getMessage)
      }).handler)
    Show("GET /throw", e.send(get("/throw")))
    Show("POST /limit (20 bytes, declared)", e.send(TestRequest("POST", "/limit", Seq("Content-Length" -> "20"), Array.fill(20)('a'.toByte))))
    Show("POST /limit (20 bytes, chunked)", e.send(TestRequest("POST", "/limit", Seq("Transfer-Encoding" -> "chunked"), Array.fill(20)('a'.toByte), chunkSize = 5)))
    Show("GET /split", e.send(get("/split")))
    println(s"  reported: ${e.errors.mkString(" | ")}")

  private def coreDispatch(): Unit =
    val scheduler = new Scheduler
    val e = engine(new PathHandler(Handlers.notFound)
      .addExactPath("/later", HttpHandler { x =>
        x.dispatch()
        scheduler.post(() => x.execute(x.responseSender.send("sent in a later turn")))
      })
      .addExactPath("/chain", HttpHandler { x =>
        x.responseHeaders.put("X-First", "1")
        x.dispatch(HttpHandler(y => y.responseSender.send("second handler, after the first returned")))
      })
      .addExactPath("/forgotten", HttpHandler(_.responseHeaders.put("X-Note", "handler returned without ending"))).handler, scheduler)
    val later = e.send(get("/later"))
    println(s"  /later complete before the scheduler ran: ${later.complete}")
    println(s"  scheduler ran ${scheduler.runAll()} tasks")
    Show("GET /later", later)
    Show("GET /chain", e.send(get("/chain")))
    Show("GET /forgotten", e.send(get("/forgotten")))

  private def servletMapping(): Unit =
    val info = new DeploymentInfo
    def echo(name: String, mappings: String*) = servlet(name, mappings*) { (req, res) =>
      val m = req.httpServletMapping
      res.writer.write(s"${m.servletName} servletPath='${req.servletPath}' pathInfo=${req.pathInfo.fold("null")(p => s"'$p'")} match=${m.mappingMatch} pattern='${m.pattern}' value='${m.matchValue}'")
    }
    Seq(echo("root", ""), echo("servlet1", "/foo/bar/*"), echo("servlet2", "/baz/*"), echo("servlet3", "/catalog"),
      echo("servlet4", "*.bop"), echo("default", "/")).foreach(info.addServlet)
    val (_, handler) = deploy(info)
    val e = engine(handler)
    for path <- Seq("", "/", "/foo/bar/index.html", "/foo/bar/index.bop", "/baz", "/baz/index.html", "/catalog",
        "/catalog/index.html", "/catalog/racecar.bop", "/index.bop", "/Catalog") do
      println(s"  '$path' -> ${e.send(get(path)).text}")

  private def deploymentProblems(): Unit =
    val info = new DeploymentInfo
    info.addServlet(servlet("a", "/x")((_, _) => ())).addServlet(servlet("b", "/x", "a/*", "*.y/z")((_, _) => ()))
    info.filterMappings += FilterMapping("ghost", Some("/*"), None)
    try { new DeploymentManager(info).deploy(); println("  FAIL deployed") }
    catch case d: DeploymentException => d.problems.foreach(p => println(s"  $p"))

  private def servletFilters(): Unit =
    val info = new DeploymentInfo
    def filter(tag: String): FilterInfo = FilterInfo(tag, InstanceFactory.immediate(new Filter:
      def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
        val trail = request.getAttribute("trail").fold("")(_.toString)
        request.setAttribute("trail", s"$trail$tag>")
        response.addHeader("X-Filter", tag)
        chain.doFilter(request, response)
        response.writer.write(s"<$tag")
    ))
    info.addFilter(filter("F1"), "/*").addFilter(filter("F2"), "/f/*").addFilter(filter("F3"), "*.txt")
    info.addServlet(servlet("s", "/")((req, res) => res.writer.write(s"${req.getAttribute("trail").getOrElse("")}servlet")))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Show("GET /f/a.txt", e.send(get("/f/a.txt")))
    Show("GET /g", e.send(get("/g")))

  private def formAndEncoding(): Unit =
    val info = new DeploymentInfo
    info.addServlet(servlet("form", "/form")((req, res) =>
      res.contentType = "text/plain"
      res.writer.write(s"name=${req.getParameter("name").getOrElse("-")} x=${req.getParameterValues("x").mkString(",")} " +
        s"q=${req.getParameter("q").getOrElse("-")} names=${req.parameterNames.mkString(",")} encoding=${req.characterEncoding.getOrElse("none")}")
    ))
    val (_, handler) = deploy(info)
    val e    = engine(handler)
    val body = "name=J%C3%BCrgen+M%C3%BCller&x=1&x=2".getBytes(StandardCharsets.US_ASCII)
    Show("POST /form?q=%E2%82%AC", e.send(TestRequest("POST", "/form?q=%E2%82%AC",
      Seq("Content-Type" -> "application/x-www-form-urlencoded", "Content-Length" -> body.length.toString), body)))

  private def servletSession(): Unit =
    val info = new DeploymentInfo
    info.sessionIds = counterIds()
    info.sessionListeners += new HttpSessionListener:
      override def sessionCreated(s: HttpSession): Unit   = println(s"  listener: created ${s.id}")
      override def sessionDestroyed(s: HttpSession): Unit = println(s"  listener: destroyed ${s.id}")
      override def sessionIdChanged(s: HttpSession, old: String): Unit = println(s"  listener: id changed $old -> ${s.id}")
    info.addServlet(servlet("count", "/count")((req, res) =>
      val s = req.getSession()
      val n = s.getAttribute("n").fold(1)(_.asInstanceOf[Int] + 1)
      s.setAttribute("n", n)
      res.writer.write(s"session=${s.id} new=${s.isNew} n=$n")
    ))
    info.addServlet(servlet("peek", "/peek")((req, res) => res.writer.write(s"session=${req.getSession(false).fold("none")(_.id)}")))
    info.addServlet(servlet("login", "/login")((req, res) => res.writer.write(s"new id=${req.changeSessionId()}")))
    info.addServlet(servlet("logout", "/logout")((req, res) => { req.getSession(false).foreach(_.invalidate()); res.writer.write("bye") }))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Show("GET /count", e.send(get("/count")))
    Show("GET /count (cookie sid-1)", e.send(get("/count", "Cookie" -> "JSESSIONID=sid-1")))
    Show("GET /login (cookie sid-1)", e.send(get("/login", "Cookie" -> "JSESSIONID=sid-1")))
    Show("GET /peek (old cookie sid-1)", e.send(get("/peek", "Cookie" -> "JSESSIONID=sid-1")))
    Show("GET /count (cookie sid-2)", e.send(get("/count", "Cookie" -> "theme=dark; JSESSIONID=sid-2")))
    Show("GET /logout (cookie sid-2)", e.send(get("/logout", "Cookie" -> "JSESSIONID=sid-2")))
    Show("GET /peek (cookie sid-2)", e.send(get("/peek", "Cookie" -> "JSESSIONID=sid-2")))

  private def servletMultipart(): Unit =
    val info = new DeploymentInfo
    info.addServlet(servlet("upload", "/upload")((req, res) =>
      req.parts.foreach { p =>
        res.writer.write(s"[${p.name} file=${p.submittedFileName.getOrElse("-")} type=${p.contentType.getOrElse("-")} size=${p.size} " +
          s"head=${new String(p.bytes.take(12), StandardCharsets.UTF_8)}]")
      }
    ))
    val (_, handler) = deploy(info)
    val e        = engine(handler)
    val boundary = "----s0boundary"
    val file     = Array.tabulate[Byte](3000)(i => ('a' + i % 26).toByte)
    val out      = new ByteArrayOutputStream()
    def w(s: String) = out.write(s.getBytes(StandardCharsets.UTF_8))
    w(s"--$boundary\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nGrüße\r\n")
    w(s"--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"letters.txt\"\r\nContent-Type: text/plain\r\n\r\n")
    out.write(file)
    w(s"\r\n--$boundary--\r\n")
    val body = out.toByteArray
    Show("POST /upload", e.send(TestRequest("POST", "/upload",
      Seq("Content-Type" -> s"multipart/form-data; boundary=$boundary", "Content-Length" -> body.length.toString), body, chunkSize = 1024)))
    val small = new InMemoryEngine(handler, new Scheduler, blocking = false)
    info.maxEntitySize = 1000
    Show("POST /upload beyond the entity limit (1000 bytes)", small.send(TestRequest("POST", "/upload",
      Seq("Content-Type" -> s"multipart/form-data; boundary=$boundary", "Content-Length" -> body.length.toString), body, chunkSize = 1024)))

  private def servletAsync(): Unit =
    val scheduler = new Scheduler
    val pending   = Promise[Unit]()
    val info      = new DeploymentInfo
    info.requestListeners += new ServletRequestListener:
      override def requestInitialized(r: HttpServletRequest): Unit = println(s"  listener: initialized ${r.requestURI}")
      override def requestDestroyed(r: HttpServletRequest): Unit   = println(s"  listener: destroyed ${r.requestURI}")
    info.addServlet(ServletInfo("async", InstanceFactory.immediate(new HttpServlet:
      override def doGet(req: HttpServletRequest, res: HttpServletResponse): Unit =
        val async = req.startAsync()
        println(s"  service: startAsync, returning")
        async.completeWith(pending.future.map(_ => res.writer.write("completed later"))(using scala.concurrent.ExecutionContext.parasitic))
    ), Seq("/async"), asyncSupported = true))
    val (_, handler) = deploy(info)
    val r = engine(handler, scheduler).send(get("/async"))
    println(s"  after service: complete=${r.complete}")
    pending.success(())
    println(s"  scheduler ran ${scheduler.runAll()} tasks")
    Show("GET /async", r)

  private def asyncNotSupported(): Unit =
    val info = new DeploymentInfo
    info.addFilter(FilterInfo("sync-filter", InstanceFactory.immediate(new Filter:
      def doFilter(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain): Unit = chain.doFilter(req, res)
    )), "/*")
    info.addServlet(ServletInfo("async", InstanceFactory.immediate(new HttpServlet:
      override def doGet(req: HttpServletRequest, res: HttpServletResponse): Unit =
        println(s"  isAsyncSupported=${req.isAsyncSupported}")
        req.startAsync()
    ), Seq("/async"), asyncSupported = true))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Show("GET /async", e.send(get("/async")))
    println(s"  reported: ${e.errors.mkString(" | ")}")

  private def servletResponses(): Unit =
    val info = new DeploymentInfo
    info.addServlet(servlet("error", "/error")((_, res) => res.sendError(404, "nothing here")))
    info.addServlet(servlet("redirect", "/redirect")((_, res) => res.sendRedirect("/elsewhere")))
    info.addServlet(servlet("throw", "/throw")((_, res) => { res.writer.write("partial"); throw new IllegalStateException("servlet failed") }))
    info.addServlet(servlet("large", "/large")((_, res) => { res.contentType = "text/plain"; res.writer.write("x" * 20000) }))
    info.addServlet(servlet("bytes", "/bytes")((_, res) => { res.setHeader("Content-Type", "application/octet-stream"); res.outputStream.write(Array[Byte](1, 2, 3)) }))
    info.addServlet(servlet("both", "/both")((_, res) => { res.outputStream; res.writer }))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Seq("/error", "/redirect", "/throw", "/large", "/bytes", "/both").foreach(p => Show(s"GET $p", e.send(get(p))))
    println(s"  reported: ${e.errors.mkString(" | ")}")

  private def servletDiscovery(): Unit =
    val info = new DeploymentInfo().discover("com.anjunar.scalaee.servlet.s0.exp1.discovered")
    info.servlets.foreach(s => println(s"  servlet ${s.name} ${s.mappings.mkString(",")} async=${s.asyncSupported}"))
    info.filters.foreach(f => println(s"  filter ${f.name}"))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Show("GET /hello?name=Node", e.send(get("/hello?name=Node")))
    Show("GET /api/orders/7", e.send(get("/api/orders/7")))

  private def contracts(): Unit =
    println("[per-platform]")
    val info = new DeploymentInfo
    info.addServlet(servlet("echo", "/echo")((req, res) =>
      val text = new String(req.inputStream.readAllBytes(), StandardCharsets.UTF_8)
      res.writer.write(s"platform=${Platform.name} buffered=${req.isBodyBuffered} read='$text'")
    ))
    val (_, handler) = deploy(info)
    val e = engine(handler)
    Show("POST /echo", e.send(TestRequest("POST", "/echo", Seq("Content-Length" -> "5", "Expect" -> "100-continue"), "hello".getBytes(StandardCharsets.UTF_8))))
    // The line separator PrintWriter.println writes: the platform's, so a servlet that uses println differs by host.
    println(s"  System.lineSeparator: ${Show.esc(System.lineSeparator())}")

  /** A-S6: the Java library types the API keeps (11.1). */
  private def libraryTypes(): Unit =
    for name <- Seq("UTF-8", "ISO-8859-1", "US-ASCII", "UTF-16") do
      val ok = try { Charset.forName(name); true } catch case NonFatal(_) => false
      println(s"  Charset $name: ${if ok then "available" else "missing"}")
    val out = new ByteArrayOutputStream()
    val pw  = new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), false)
    // Not println: its separator is the platform's (CRLF on Windows' JVM, LF on Node); see contracts.
    pw.print("Grüße "); pw.print(42); pw.print('\n'); pw.printf("%s-%d", "x", Integer.valueOf(7)); pw.flush()
    println(s"  PrintWriter over OutputStreamWriter: '${Show.esc(new String(out.toByteArray, StandardCharsets.UTF_8))}' (${out.size()} bytes)")
    val reader = new BufferedReader(new InputStreamReader(new ByteArrayInputStream("line one\nline two".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8))
    println(s"  BufferedReader.readLine: '${reader.readLine()}', '${reader.readLine()}', ${reader.readLine()}")
    val in = new ByteArrayInputStream(Array.tabulate[Byte](10)(_.toByte))
    println(s"  InputStream.readNBytes(4): ${in.readNBytes(4).mkString(",")}; readAllBytes: ${in.readAllBytes().length}; transferTo: ${new ByteArrayInputStream(Array[Byte](1, 2)).transferTo(new ByteArrayOutputStream())}")
    val bb = java.nio.ByteBuffer.wrap("abc".getBytes(StandardCharsets.US_ASCII))
    println(s"  ByteBuffer.wrap: remaining=${bb.remaining()}; decode: ${StandardCharsets.UTF_8.decode(bb)}")
