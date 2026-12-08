package probe

import java.io.InputStream
import java.net.{InetSocketAddress, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path}

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.*
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The probes of the parser review (docs/parser-review/report.md). One process: a server on the JVM's engine with the
  * routes below, and a raw-socket client that sends each probe and prints every response it gets back on that
  * connection, and whether the server closed it.
  *
  * Routes of the core (`/core`): `echo/...` answers without reading a body; `blocking-catch` reads the body through
  * the blocking stream and answers 200 with what happened (an application that catches I/O errors);
  * `blocking-throw` lets the read's exception escape (the core answers with its status); `async` reads it with the
  * receiver; `negative-length`, `interim` and `mem` are explained where they are used. Routes of the servlet deployment
  * (`/app`): `/read` reads the body through the servlet input stream, `/paths/` and below prints the paths, a filter
  * refuses `/private/` and `/protected-files/` and below with 403, and the default servlet serves a directory holding
  * `WEB-INF/secret.txt`, `private/secret.txt`, `protected-files/secret.txt` and `public/index.txt`.
  *
  * Run with `sbt run`, or `sbt "run F1"` for the probes whose id starts with F1. It needs scala-ee-servlet
  * 1.0.0-SNAPSHOT published locally (`publishAllLocal` in scala-ee-servlet).
  */
object Probe:
  // -- display ---------------------------------------------------------------------------------------------------------

  def esc(s: String): String =
    val b = new StringBuilder
    s.foreach {
      case '\r'                        => b ++= "\\r"
      case '\n'                        => b ++= "\\n"
      case '\t'                        => b ++= "\\t"
      case '\\'                        => b ++= "\\\\"
      case c if c >= 0x20 && c < 0x7f => b += c
      case c if c < 0x100              => b ++= "\\x" + String.format("%02X", Integer.valueOf(c.toInt))
      case c                           => b ++= "\\u" + String.format("%04X", Integer.valueOf(c.toInt))
    }
    b.toString

  def clip(s: String, n: Int): String = if s.length <= n then s else s.take(n) + s"...(${s.length} chars)"

  // -- the client ------------------------------------------------------------------------------------------------------

  enum Step:
    case Send(bytes: Array[Byte])
    case Pause(millis: Int)

  def send(s: String): Step = Step.Send(s.getBytes(ISO_8859_1))

  /** A head from its lines, then `body` as written. */
  def req(body: String, lines: String*): String = lines.mkString("\r\n") + "\r\n\r\n" + body

  final case class Result(bytes: Array[Byte], closed: Boolean)

  def run(port: Int, steps: Seq[Step], idleMillis: Int = 900): Result =
    val s = new Socket()
    s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
    val out    = s.getOutputStream
    val in     = s.getInputStream
    val got    = new java.io.ByteArrayOutputStream
    var closed = false
    val buf    = new Array[Byte](65536)
    def drainFor(millis: Int): Unit =
      val until = System.nanoTime() + millis * 1000000L
      while !closed && System.nanoTime() < until do
        s.setSoTimeout(math.max(1, ((until - System.nanoTime()) / 1000000L).toInt))
        try
          val n = in.read(buf)
          if n < 0 then closed = true else got.write(buf, 0, n)
        catch
          case _: SocketTimeoutException => ()
          case _: java.io.IOException    => closed = true
    try
      steps.foreach {
        case Step.Send(bytes) =>
          try { out.write(bytes); out.flush() }
          catch case _: java.io.IOException => closed = true
        case Step.Pause(ms) => drainFor(ms)
      }
      // Silent for `idleMillis` after the last byte, or closed.
      var before = -1
      while !closed && got.size != before do
        before = got.size
        drainFor(idleMillis)
    finally s.close()
    Result(got.toByteArray, closed)

  /** The responses in `raw`, one line each: status line, the framing headers, the body. */
  def responses(raw: Array[Byte]): Seq[String] =
    val text = new String(raw, ISO_8859_1)
    val out  = mutable.ArrayBuffer.empty[String]
    var pos  = 0
    var stop = false
    while !stop && pos < text.length do
      if !text.startsWith("HTTP/", pos) then
        out += s"(bytes that are no response: '${clip(esc(text.substring(pos)), 200)}')"
        stop = true
      else
        val end = text.indexOf("\r\n\r\n", pos)
        if end < 0 then
          out += s"(incomplete head: '${clip(esc(text.substring(pos)), 200)}')"
          stop = true
        else
          val lines   = text.substring(pos, end).split("\r\n").toSeq
          val status  = lines.head
          val code    = status.split(' ')(1).toInt
          val headers = lines.tail.map { l => val i = l.indexOf(':'); l.substring(0, i).trim -> l.substring(i + 1).trim }
          def header(n: String) = headers.collectFirst { case (k, v) if k.equalsIgnoreCase(n) => v }
          var at = end + 4
          val body =
            if code < 200 || code == 204 || code == 304 then ""
            else header("Content-Length").flatMap(_.toLongOption) match
              case Some(n) if n >= 0 =>
                val e = math.min(text.length.toLong, at + n).toInt
                val b = text.substring(at, e)
                at = e
                b
              case Some(n) =>
                // A negative length: what follows cannot be framed; show it all.
                val b = text.substring(at)
                at = text.length
                b
              case None if header("Transfer-Encoding").exists(_.equalsIgnoreCase("chunked")) =>
                val b    = new StringBuilder
                var more = true
                while more do
                  val le   = text.indexOf("\r\n", at)
                  if le < 0 then more = false
                  else
                    val size = Integer.parseInt(text.substring(at, le).takeWhile(_ != ';'), 16)
                    at = le + 2
                    if size == 0 then
                      at = text.indexOf("\r\n", at) + 2
                      more = false
                    else
                      b ++= text.substring(at, math.min(text.length, at + size))
                      at = math.min(text.length, at + size + 2)
                b.toString
              case None =>
                val b = text.substring(at)
                at = text.length
                b
          val framing = Seq("Content-Length", "Transfer-Encoding", "Connection").flatMap(n => header(n).map(v => s"$n: $v"))
          out += s"$status | ${framing.mkString("; ")} | body '${clip(esc(body), 160)}'"
          pos = at
    out.toSeq

  def probe(port: Int, id: String, title: String, steps: Seq[Step], idleMillis: Int = 900): Unit =
    println(s"== $id $title")
    steps.foreach {
      case Step.Send(b) => println(s"  > ${clip(esc(new String(b, ISO_8859_1)), 400)}")
      case Step.Pause(ms) => println(s"  . pause $ms ms")
    }
    val r = run(port, steps, idleMillis)
    val rs = responses(r.bytes)
    if rs.isEmpty then println("  < (no response)")
    rs.foreach(l => println(s"  < $l"))
    println(s"  responses ${rs.count(_.startsWith("HTTP/"))}; connection ${if r.closed then "closed by the server" else s"still open after $idleMillis ms of silence"}")
    println()

  // -- the server ------------------------------------------------------------------------------------------------------

  def write(root: Path, rel: String, text: String): Unit =
    val p = root.resolve(rel)
    Files.createDirectories(p.getParent)
    Files.write(p, text.getBytes(UTF_8))

  def start(root: Path): (HttpServer, Int) =
    val core = new PathHandler(x =>
      x.responseSender.send(s"seen ${x.requestMethod} ${x.requestURI} path=${x.requestPath} host=${x.hostName}"))
      .addExactPath("/blocking-catch", { x =>
        val b    = x.startBlocking()
        val text =
          try s"read ${b.inputStream.readAllBytes().length} bytes"
          catch case t: Throwable => s"read failed: ${t.getMessage}"
        b.outputStream.write(text.getBytes(UTF_8))
        b.outputStream.close()
      })
      .addExactPath("/blocking-throw", { x =>
        val n = x.startBlocking().inputStream.readAllBytes().length
        x.responseSender.send(s"read $n bytes")
      })
      .addExactPath("/async", x =>
        x.requestReceiver.receiveFullBytes((b: Array[Byte]) => x.responseSender.send(s"read ${b.length} bytes"), (_: Throwable) => ()))
      // An application that copies a length it was given into the response header.
      .addExactPath("/negative-length", { x =>
        x.responseHeaders.put("Content-Length", "-1")
        x.responseSender.send("abc".getBytes(UTF_8), () => x.endExchange(), (_: Throwable) => ())
      })
      // An application that sets an interim status as the status of its response.
      .addExactPath("/interim", { x =>
        x.statusCode = 102
        x.endExchange()
      })
      // An application that switches to a protocol which echoes what it receives (as the repository's wire server does).
      .addExactPath("/upgrade", x =>
        x.upgrade("echo")(c => c.onData(b => c.write(("echo:" + new String(b, UTF_8)).getBytes(UTF_8)), () => c.close())))
      .addExactPath("/mem", { x =>
        System.gc(); Thread.sleep(100); System.gc()
        val rt = Runtime.getRuntime
        x.responseSender.send(s"heap used ${(rt.totalMemory - rt.freeMemory) / (1024 * 1024)} MiB")
      })

    val deny = new Filter:
      def doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain): Unit =
        response.asInstanceOf[HttpServletResponse].sendError(403)
    val paths = new HttpServlet:
      override protected def service(rq: HttpServletRequest, rs: HttpServletResponse): Unit =
        rs.contentType = "text/plain"
        rs.writer.print(s"uri ${rq.requestURI}; servlet path ${rq.servletPath}; path info ${rq.pathInfo.getOrElse("-")}")
    val read = new HttpServlet:
      override protected def service(rq: HttpServletRequest, rs: HttpServletResponse): Unit =
        val n = rq.inputStream.readAllBytes().length
        rs.contentType = "text/plain"
        rs.writer.print(s"read $n bytes")
    val info = Servlets.deployment
      .setContextPath("/app")
      .setResourceManager(ResourceManager.directory(root.toString))
      .addServlet(Servlets.servlet("paths", paths).addMapping("/paths/*"))
      .addServlet(Servlets.servlet("read", read).addMapping("/read"))
      .addFilter(Servlets.filter("deny", deny))
      .addFilterUrlMapping("deny", "/private/*")
      .addFilterUrlMapping("deny", "/protected-files/*")
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()

    val handler = new PathHandler().addPrefixPath("/core", core).addPrefixPath("/app", manager.start())
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.BodyTimeout, 1000)
      .setOption(ServerOptions.HeadTimeout, 3000)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .setOption(ServerOptions.RequestTimeout, 10000)
      .setOption(ServerOptions.ShutdownTimeout, 1000)
      .onError((_, _) => ())
      .setHandler(handler)
      .build()
    val listeners = Await.result(server.start(), 10.seconds)
    (server, listeners.head.address.port)

  // -- the probes ------------------------------------------------------------------------------------------------------

  def main(args: Array[String]): Unit =
    val root = Files.createTempDirectory("parser-review")
    write(root, "WEB-INF/secret.txt", "WEB-INF SECRET")
    write(root, "private/secret.txt", "PRIVATE SECRET")
    write(root, "public/index.txt", "public")
    // A name longer than 8.3, so that Windows gives it a short name (PROTEC~1) where the volume makes them.
    write(root, "protected-files/secret.txt", "PROTECTED SECRET")
    val (server, port) = start(root)
    println(s"java ${System.getProperty("java.version")} (${System.getProperty("java.vm.name")}), ${System.getProperty("os.name")}")
    println(s"resources in a temporary directory; server on 127.0.0.1:$port")
    println()
    val only = args.toSet
    def p(id: String, title: String, steps: Seq[Step], idle: Int = 900): Unit =
      if only.isEmpty || only.exists(id.startsWith) then probe(port, id, title, steps, idle)

    // F1: a framing error found while the application reads the body through the blocking stream.
    // Its Content-Length takes the 7 bytes that follow the chunk data for the front end: CRLF, "0", CRLF, CRLF.
    val smuggled = req("", "GET /core/smuggled HTTP/1.1", "Host: a", "Content-Length: 7")
    // As a front end that accepts leading zeros reads it: one chunk of `smuggled.length + 5` bytes, then the last chunk.
    val inChunk  = "0\r\n\r\n" + smuggled
    val size16   = { val h = Integer.toHexString(inChunk.length); "0" * (16 - h.length) + h }
    val chunked  = (path: String) => req(s"$size16\r\n$inChunk\r\n0\r\n\r\n", s"POST $path HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")
    p("F1-a", "blocking reader that catches the error: chunk size 'ZZ', then a last chunk and a second request",
      Seq(send(req("ZZ\r\n0\r\n\r\nGET /core/smuggled HTTP/1.1\r\nHost: a\r\n\r\n", "POST /core/blocking-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"))))
    p("F1-b", s"blocking reader that catches the error: chunk size of 16 digits ($size16 = ${inChunk.length} bytes for a front end that accepts leading zeros), the chunk holding a request",
      Seq(send(chunked("/core/blocking-catch"))))
    p("F1-c", "blocking reader that lets the error escape (the core answers 400): the same bytes", Seq(send(chunked("/core/blocking-throw"))))
    p("F1-d", "servlet reading request.inputStream (the container answers): the same bytes", Seq(send(chunked("/app/read"))))
    p("F1-e", "control: the receiver (asynchronous read) with the same bytes", Seq(send(chunked("/core/async"))))
    p("F1-f", "blocking reader, body timeout (1000 ms here) inside a chunk-size line: '1' sent, then after the timeout '0' + a second request",
      Seq(send(req("1", "POST /core/blocking-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")), Step.Pause(1300),
          send("0\r\n\r\nGET /core/smuggled-after-timeout HTTP/1.1\r\nHost: a\r\n\r\n")), idle = 1500)
    p("F1-g", "blocking reader that catches the error: chunk data not followed by CRLF",
      Seq(send(req("3\r\nabcXY\r\n0\r\n\r\nGET /core/smuggled HTTP/1.1\r\nHost: a\r\n\r\n", "POST /core/blocking-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"))))
    p("F1-h", "blocking reader that catches the error: one stray byte after the chunk data, then CRLF",
      Seq(send(req("3\r\nabcX\r\n0\r\n\r\nGET /core/smuggled HTTP/1.1\r\nHost: a\r\n\r\n", "POST /core/blocking-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"))))

    // F2: path normalisation (RequestTarget) as the decoded path shows it.
    for t <- Seq(
        "/core/echo/admin//../x", "/core/echo//x//y//", "/core/echo/a/..;/b", "/core/echo/a/.;/b", "/core/echo/a/%2e%2e;/b",
        "/core/echo/a;jsessionid=1/b", "/core/echo/a/;p/b", "/core/echo/a%01b", "/core/echo/a%0D%0Ab", "/core/echo/a%7Fb",
        "/core/echo/a%E2%82b", "/core/echo/a%C0%AEb", "/core/echo/a%FFb", "/core/echo/a%252e%252e/b",
        // refused, as they should be:
        "/core/echo/a/%2e%2e/b", "/core/echo/a/.%2e/b", "/../x", "/core/../../x","/core/echo/a%2Fb", "/core/echo/a%5Cb",
        "/core/echo/a\\b", "/core/echo/a%00b", "/core/echo/a#f", "/core/echo/a%zzb", "/core/echo/a%4")
    do p(s"F2 $t", "", Seq(send(req("", s"GET $t HTTP/1.1", "Host: a"))))

    // F3: the default servlet and the filter, against the file system.
    for t <- Seq(
        "/app/public/index.txt", "/app/WEB-INF/secret.txt", "/app/web-inf/secret.txt", "/app//WEB-INF/secret.txt",
        "/app/public/..//WEB-INF/secret.txt", "/app/private/secret.txt", "/app//private/secret.txt", "/app/PRIVATE/secret.txt",
        "/app/private./secret.txt", "/app/WEB-INF./secret.txt", "/app/PRIVAT~1/secret.txt", "/app/WEB-IN~1/secret.txt",
        "/app/private%20/secret.txt", "/app/private/secret.txt::$DATA",
        "/app/protected-files/secret.txt", "/app/PROTEC~1/secret.txt", "/app/protec~1/secret.txt",
        "/app/paths/x", "/app/paths//x",
        "/app/x//../paths/y")
    do p(s"F3 $t", "", Seq(send(req("", s"GET $t HTTP/1.1", "Host: a"))))

    // F4: absolute form and Host.
    p("F4-a", "absolute form whose authority differs from Host", Seq(send(req("", "GET http://evil.example/core/echo HTTP/1.1", "Host: good.example"))))
    p("F4-b", "absolute form with user info and a port", Seq(send(req("", "GET http://user:pw@evil.example:8443/core/echo HTTP/1.1", "Host: good.example"))))
    p("F4-c", "absolute form https on a plain listener", Seq(send(req("", "GET https://evil.example/core/echo HTTP/1.1", "Host: good.example"))))
    p("F4-d", "absolute form without an authority", Seq(send(req("", "GET http:///core/echo HTTP/1.1", "Host: good.example"))))

    // F9: Upgrade as the core grants it.
    p("F9-a", "Upgrade in an HTTP/1.0 request", Seq(send(req("", "GET /core/upgrade HTTP/1.0", "Upgrade: echo")), Step.Pause(300), send("ping")))
    p("F9-b", "Upgrade without the 'upgrade' connection option", Seq(send(req("", "GET /core/upgrade HTTP/1.1", "Host: a", "Upgrade: echo")), Step.Pause(300), send("ping")))
    p("F9-c", "Upgrade on a request with content: what becomes of the content", Seq(send(req("hello", "POST /core/upgrade HTTP/1.1", "Host: a", "Upgrade: echo", "Connection: upgrade", "Content-Length: 5"))))

    // F5: what an application can make the response framing say.
    p("F5-a", "Content-Length: -1 set by the application, then a pipelined request",
      Seq(send(req("", "GET /core/negative-length HTTP/1.1", "Host: a") + req("", "GET /core/echo/next HTTP/1.1", "Host: a"))))
    p("F5-b", "status 102 set by the application as its final status, then a pipelined request",
      Seq(send(req("", "GET /core/interim HTTP/1.1", "Host: a") + req("", "GET /core/echo/next HTTP/1.1", "Host: a"))))

    // F6: the receiver allocates the declared Content-Length before a byte of the body arrives.
    if only.isEmpty || only.exists("F6".startsWith) then
      println("== F6 20 connections each declaring Content-Length: 10000000 to the receiver, no body sent")
      def mem(): String = responses(run(port, Seq(send(req("", "GET /core/mem HTTP/1.1", "Host: a", "Connection: close"))), 300).bytes).mkString
      println(s"  before: ${mem()}")
      val sockets = (1 to 20).map { _ =>
        val s = new Socket()
        s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
        s.getOutputStream.write(req("", "POST /core/async HTTP/1.1", "Host: a", "Content-Length: 10000000").getBytes(ISO_8859_1))
        s.getOutputStream.flush()
        s
      }
      Thread.sleep(300)
      println(s"  with the 20 heads sent (bytes of body sent: 0): ${mem()}")
      sockets.foreach(_.close())
      Thread.sleep(1500)
      println(s"  after they closed: ${mem()}")
      println()

    // F7: framing refusals that hold (a sample; the repository's wire corpus has more).
    val te = (headers: Seq[String], body: String) => send(req(body, ("POST /core/async HTTP/1.1" +: "Host: a" +: headers)*) + req("", "GET /core/smuggled HTTP/1.1", "Host: a"))
    p("F7-01", "Content-Length and Transfer-Encoding", Seq(te(Seq("Content-Length: 5", "Transfer-Encoding: chunked"), "0\r\n\r\n")))
    p("F7-02", "Transfer-Encoding in HTTP/1.0", Seq(send(req("0\r\n\r\n", "POST /core/async HTTP/1.0", "Transfer-Encoding: chunked"))))
    p("F7-03", "chunked twice", Seq(te(Seq("Transfer-Encoding: chunked, chunked"), "0\r\n\r\n")))
    p("F7-04", "chunked not last", Seq(te(Seq("Transfer-Encoding: chunked, identity"), "0\r\n\r\n")))
    p("F7-05", "gzip, chunked", Seq(te(Seq("Transfer-Encoding: gzip, chunked"), "0\r\n\r\n")))
    p("F7-06", "chunked with a parameter", Seq(te(Seq("Transfer-Encoding: chunked;q=1"), "0\r\n\r\n")))
    p("F7-07", "space before the colon", Seq(te(Seq("Transfer-Encoding : chunked"), "0\r\n\r\n")))
    p("F7-08", "vertical tab before the value", Seq(te(Seq("Transfer-Encoding:\u000bchunked"), "0\r\n\r\n")))
    p("F7-09", "Content-Length +5", Seq(te(Seq("Content-Length: +5"), "hello")))
    p("F7-10", "Content-Length list 5, 5", Seq(te(Seq("Content-Length: 5, 5"), "hello")))
    p("F7-11", "two Content-Length fields", Seq(te(Seq("Content-Length: 5", "Content-Length: 5"), "hello")))
    p("F7-12", "Content-Length of 19 digits", Seq(te(Seq("Content-Length: 1000000000000000000"), "hello")))
    p("F7-13", "bare LF ending a chunk-size line", Seq(te(Seq("Transfer-Encoding: chunked"), "5\nhello\r\n0\r\n\r\n")))
    p("F7-14", "bare LF inside a chunk extension", Seq(te(Seq("Transfer-Encoding: chunked"), "5;a\nb\r\nhello\r\n0\r\n\r\n")))
    p("F7-15", "LF only after the chunk data", Seq(te(Seq("Transfer-Encoding: chunked"), "5\r\nhello\n0\r\n\r\n")))
    p("F7-16", "chunk size with 0x prefix", Seq(te(Seq("Transfer-Encoding: chunked"), "0x5\r\nhello\r\n0\r\n\r\n")))
    p("F7-17", "chunk size followed by a space and no extension", Seq(te(Seq("Transfer-Encoding: chunked"), "5 \r\nhello\r\n0\r\n\r\n")))
    p("F7-18", "chunk size of 16 hex digits (overflow guard)", Seq(te(Seq("Transfer-Encoding: chunked"), "ffffffffffffffff\r\nhello\r\n0\r\n\r\n")))
    p("F7-19", "obs-fold", Seq(send(req("", "GET /core/echo HTTP/1.1", "Host: a", "X: a", " b"))))
    p("F7-20", "white space line before the first header", Seq(send(req("", "GET /core/echo HTTP/1.1", " X: a", "Host: a"))))
    p("F7-21", "bare LF line ends", Seq(send("GET /core/echo HTTP/1.1\nHost: a\n\n")))
    p("F7-22", "NUL in a header value", Seq(send(req("", "GET /core/echo HTTP/1.1", "Host: a", "X: a\u0000b"))))
    p("F7-23", "two Host fields", Seq(send(req("", "GET /core/echo HTTP/1.1", "Host: a", "Host: b"))))
    p("F7-24", "no Host in HTTP/1.1", Seq(send(req("", "GET /core/echo HTTP/1.1"))))
    p("F7-25", "Host with user info", Seq(send(req("", "GET /core/echo HTTP/1.1", "Host: a@b"))))
    p("F7-26", "tab between method and target", Seq(send(req("", "GET\t/core/echo HTTP/1.1", "Host: a"))))
    p("F7-27", "two spaces between method and target", Seq(send(req("", "GET  /core/echo HTTP/1.1", "Host: a"))))
    p("F7-28", "lower-case version", Seq(send(req("", "GET /core/echo http/1.1", "Host: a"))))
    p("F7-29", "HTTP/2.0", Seq(send(req("", "GET /core/echo HTTP/2.0", "Host: a"))))
    p("F7-30", "CONNECT authority form", Seq(send(req("", "CONNECT a:443 HTTP/1.1", "Host: a:443"))))
    p("F7-31", "Expect other than 100-continue", Seq(te(Seq("Content-Length: 5", "Expect: 100-continuex"), "hello")))
    p("F7-32", "Expect: 100-continue, body sent after the 100", Seq(send(req("", "POST /core/async HTTP/1.1", "Host: a", "Content-Length: 5", "Expect: 100-continue")), Step.Pause(300), send("hello")))
    p("F7-33", "Expect: 100-continue answered before the body is read (echo), body never sent", Seq(send(req("", "POST /core/echo HTTP/1.1", "Host: a", "Content-Length: 5", "Expect: 100-continue"))))
    p("F7-34", "control: valid chunked body with extension and trailer, then a pipelined request", Seq(te(Seq("Transfer-Encoding: chunked"), "5;a=b\r\nhello\r\n0\r\nX-T: 1\r\n\r\n")))
    p("F7-35", "unread Content-Length body is drained, then a pipelined request", Seq(send(req("hello", "POST /core/echo HTTP/1.1", "Host: a", "Content-Length: 5") + req("", "GET /core/smuggled HTTP/1.1", "Host: a"))))

    // F8: chunk extensions are bounded per line, not per body.
    if only.isEmpty || only.exists("F8".startsWith) then
      val ext   = ";" + "x" * 4000
      val body  = (1 to 2000).map(_ => s"1$ext\r\na\r\n").mkString + "0\r\n\r\n"
      p("F8", s"2000 chunks of one byte, each with a 4000-byte extension (${body.length} bytes on the wire for 2000 bytes of data)",
        Seq(send(req(body, "POST /core/async HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"))))

    Await.result(server.stop(), 10.seconds)
    println("done")
