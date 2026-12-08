package com.anjunar.scalaee.servlet.tests

import java.io.{ByteArrayOutputStream, IOException}
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.collection.mutable
import scala.util.control.NonFatal

/** The servlet wire tests of S3 (docs/ARCHITECTURE.md 18.2, 18.3): requests as bytes over a socket to a running
  * `ServletWireServer`, one line per case. The same client against the JVM's engine and Node's, so that `servletWireCheck`
  * compares what the container does on each: uploads within and beyond the limits, forms, sessions, the default servlet.
  */
object ServletWireClient:
  final case class Answer(status: String, headers: Seq[(String, String)], body: Array[Byte]):
    def header(name: String): Option[String] = headers.find(_._1.equalsIgnoreCase(name)).map(_._2)

  private val Boundary = "----scala-ee-wire-7f3a"

  /** Deterministic content that holds every byte value, line breaks and dashes among them. */
  def content(n: Int): Array[Byte] = Array.tabulate[Byte](n)(i => ((i * 31 + i / 251 + 7) % 256).toByte)

  private def part(head: String, content: Array[Byte]): Array[Byte] =
    s"--$Boundary\r\n$head\r\n\r\n".getBytes(UTF_8) ++ content ++ "\r\n".getBytes(UTF_8)
  def field(name: String, value: String): Array[Byte] = part(s"Content-Disposition: form-data; name=\"$name\"", value.getBytes(UTF_8))
  def file(name: String, fileName: String, content: Array[Byte]): Array[Byte] =
    part(s"Content-Disposition: form-data; name=\"$name\"; filename=\"$fileName\"\r\nContent-Type: application/octet-stream", content)
  def multipart(parts: Array[Byte]*): Array[Byte] = parts.foldLeft(Array.emptyByteArray)(_ ++ _) ++ s"--$Boundary--\r\n".getBytes(UTF_8)

  private def chunked(body: Array[Byte], size: Int): Array[Byte] =
    val out = new ByteArrayOutputStream(body.length + 1024)
    var i   = 0
    while i < body.length do
      val n = math.min(size, body.length - i)
      out.write((Integer.toHexString(n) + "\r\n").getBytes(ISO_8859_1))
      out.write(body, i, n)
      out.write("\r\n".getBytes(ISO_8859_1))
      i += n
    out.write("0\r\n\r\n".getBytes(ISO_8859_1))
    out.toByteArray

  def request(method: String, target: String, headers: Seq[(String, String)] = Nil, body: Array[Byte] = null, chunkSize: Int = 0): Array[Byte] =
    val lines = mutable.ArrayBuffer(s"$method $target HTTP/1.1", "Host: localhost", "Connection: close")
    headers.foreach((n, v) => lines += s"$n: $v")
    if body != null then lines += (if chunkSize > 0 then "Transfer-Encoding: chunked" else s"Content-Length: ${body.length}")
    val head = (lines.mkString("\r\n") + "\r\n\r\n").getBytes(ISO_8859_1)
    if body == null then head else head ++ (if chunkSize > 0 then chunked(body, chunkSize) else body)

  def upload(target: String, body: Array[Byte], chunkSize: Int = 0): Array[Byte] =
    request("POST", target, Seq("Content-Type" -> s"multipart/form-data; boundary=$Boundary"), body, chunkSize)

  /** Sends the bytes and reads until the server closes. A server that refuses a body answers before the whole request
    * was sent. Until 1.1 it could close while the client still wrote, which reset the connection and lost the answer
    * if the client had not read it yet (A-S4); the engines now linger when they close. The answer is read by a second
    * thread while the request is written, as a browser reads it; `readLate` lets that thread start late.
    */
  def send(port: Int, bytes: Array[Byte], readLate: Int = 0): Either[String, Answer] =
    val socket = new Socket()
    try
      socket.connect(new InetSocketAddress("127.0.0.1", port), 5000)
      socket.setSoTimeout(15000)
      val all    = new ByteArrayOutputStream()
      val reader = new Thread(() =>
        try
          if readLate > 0 then Thread.sleep(readLate)
          val in     = socket.getInputStream
          val buffer = new Array[Byte](8192)
          var n      = in.read(buffer)
          while n >= 0 do
            all.synchronized(all.write(buffer, 0, n))
            n = in.read(buffer)
        catch case _: IOException => ()
      )
      reader.start()
      try
        val out = socket.getOutputStream
        var i   = 0
        while i < bytes.length do
          val n = math.min(16384, bytes.length - i)
          out.write(bytes, i, n)
          i += n
        out.flush()
      catch case _: IOException => ()
      reader.join(20000)
      parse(all.synchronized(all.toByteArray)).toRight("no answer")
    catch case NonFatal(t) => Left(s"${t.getClass.getSimpleName}")
    finally socket.close()

  private def parse(raw: Array[Byte]): Option[Answer] =
    val text = new String(raw, ISO_8859_1)
    val end  = text.indexOf("\r\n\r\n")
    if end < 0 then None
    else
      val lines   = text.substring(0, end).split("\r\n").toSeq
      val headers = lines.drop(1).map { l =>
        val c = l.indexOf(':')
        l.substring(0, c) -> l.substring(c + 1).trim
      }
      val rest = java.util.Arrays.copyOfRange(raw, end + 4, raw.length)
      val body =
        if headers.exists((n, v) => n.equalsIgnoreCase("Transfer-Encoding") && v.equalsIgnoreCase("chunked")) then unchunk(rest) else rest
      Some(Answer(lines.head.split(" ", 3).lift(1).getOrElse("?"), headers, body))

  private def unchunk(raw: Array[Byte]): Array[Byte] =
    val out = new ByteArrayOutputStream()
    var i   = 0
    var go  = true
    while go do
      var j = i
      while j + 1 < raw.length && !(raw(j) == '\r' && raw(j + 1) == '\n') do j += 1
      val size = try Integer.parseInt(new String(raw, i, j - i, ISO_8859_1).takeWhile(_ != ';').trim, 16) catch case _: Exception => 0
      if size == 0 || j + 2 + size > raw.length then go = false
      else
        out.write(raw, j + 2, size)
        i = j + 2 + size + 2
    out.toByteArray

  private val ids = "[0-9a-f]{32}".r
  private def clean(s: String): String =
    ids.replaceAllIn(s, "<id>").flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  private def line(name: String, port: Int, bytes: Array[Byte], show: Seq[String] = Nil, readLate: Int = 0): Option[Answer] =
    val answer = send(port, bytes, readLate)
    answer match
      case Left(problem) => println(s"$name: $problem")
      case Right(a) =>
        val headers = show.flatMap(n => a.header(n).map(v => s"$n: $v"))
        val text    = new String(a.body, UTF_8).trim
        val body    = if text.length > 200 then s"${text.take(60)}... ${ServletWireServer.describe(a.body)}" else text
        println(clean(s"$name: ${a.status}${if headers.isEmpty then "" else headers.mkString("; ", "; ", "")}; $body"))
    answer.toOption

  /** Sends a request to `/app/gone`, which goes asynchronous and answers nothing, and closes the connection; then asks
    * what its listener heard, until it heard the end or two seconds passed.
    */
  private def clientGone(port: Int): Unit =
    val socket = new Socket()
    try
      socket.connect(new InetSocketAddress("127.0.0.1", port), 5000)
      val out = socket.getOutputStream
      out.write("GET /app/gone HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(ISO_8859_1))
      out.flush()
      Thread.sleep(300)
    finally socket.close()
    var heard = ""
    var tries = 0
    while !heard.contains("onComplete") && tries < 20 do
      Thread.sleep(100)
      heard = send(port, request("GET", "/app/gone-report")).toOption.map(a => new String(a.body, UTF_8)).getOrElse("")
      tries += 1
    println(clean(s"client-gone: $heard"))

  /** Sends `GET /app/half`, which answers 300 ms later, and ends the client's side at once (a half-close); reads what
    * comes back until the server closes, then asks what the request's listener heard (XR-RS1 point 6).
    */
  private def halfClose(name: String, port: Int): Unit =
    val socket = new Socket()
    val got =
      try
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5000)
        socket.setSoTimeout(5000)
        val out = socket.getOutputStream
        out.write("GET /app/half HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(ISO_8859_1))
        out.flush()
        socket.shutdownOutput()
        val in  = socket.getInputStream
        val all = new ByteArrayOutputStream()
        val b   = new Array[Byte](4096)
        var n   = in.read(b)
        while n >= 0 do
          all.write(b, 0, n)
          n = in.read(b)
        val text = new String(all.toByteArray, ISO_8859_1)
        if text.isEmpty then "no answer, the connection closed"
        else s"${text.takeWhile(_ != '\r')}; answered ${text.contains("answered after the client's half-close")}"
      catch case e: IOException => s"${e.getClass.getSimpleName}"
      finally socket.close()
    var heard = ""
    var tries = 0
    while !heard.contains("onComplete") && tries < 30 do
      Thread.sleep(100)
      heard = send(port, request("GET", "/app/half-report")).toOption.map(a => new String(a.body, UTF_8)).getOrElse("")
      tries += 1
    println(clean(s"$name: $got; heard $heard"))

  /** The parser review's F-1: a chunked body whose framing breaks while the servlet reads it, followed by a request the
    * broken framing must not reveal. Prints every status line that came back, the first answer's body and Connection,
    * and whether the server closed: one answer, then closed.
    */
  private def broken(name: String, port: Int, target: String, body: String): Unit =
    val socket = new Socket()
    val got =
      try
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5000)
        socket.setSoTimeout(1500)
        val out = socket.getOutputStream
        out.write((s"POST $target HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n" + body).getBytes(ISO_8859_1))
        out.flush()
        val in  = socket.getInputStream
        val all = new ByteArrayOutputStream()
        val b   = new Array[Byte](4096)
        var end = "open"
        var go  = true
        while go do
          try
            val n = in.read(b)
            if n < 0 then { end = "closed"; go = false } else all.write(b, 0, n)
          catch
            case _: java.net.SocketTimeoutException => go = false
            case _: IOException                     => { end = "reset"; go = false }
        val text     = new String(all.toByteArray, ISO_8859_1)
        // Not anchored to a line: a body without a final line break runs into the next status line.
        val statuses = """HTTP/1\.1 (\d{3}) """.r.findAllMatchIn(text).map(_.group(1)).mkString(", ")
        val first = parse(all.toByteArray).map { a =>
          val length = a.header("Content-Length").flatMap(_.toIntOption).getOrElse(a.body.length)
          s"; first: '${new String(a.body.take(length), UTF_8).trim}', Connection ${a.header("Connection").getOrElse("-")}"
        }
        s"answers [$statuses]${first.getOrElse("")}; $end"
      catch case e: IOException => e.getClass.getSimpleName
      finally socket.close()
    println(clean(s"$name: $got"))

  def run(port: Int): Unit =
    def get(name: String, target: String, headers: Seq[(String, String)] = Nil, show: Seq[String] = Nil) =
      line(name, port, request("GET", target, headers), show)
    def up(name: String, body: Array[Byte], target: String = "/app/upload", chunkSize: Int = 0) =
      line(name, port, upload(target, body, chunkSize))

    println("=== uploads within the limits")
    up("upload-fields-and-a-small-file", multipart(field("title", "zwölf"), file("file", "a.bin", content(10)), field("note", "x")))
    up("upload-every-byte-value", multipart(file("file", "all.bin", content(70000))))
    up("upload-a-file-of-exactly-the-limit", multipart(file("file", "max.bin", content(200000))))
    up("upload-a-request-just-inside-its-limit", multipart(file("a", "a.bin", content(149000)), file("b", "b.bin", content(150000))))
    up("upload-chunked", multipart(field("title", "chunked"), file("file", "c.bin", content(100000))), chunkSize = 3000)
    up("upload-and-write-a-large-part", multipart(file("file", "w.bin", content(120000))), "/app/upload?write=large.bin")
    up("upload-and-write-a-small-part", multipart(file("file", "w.bin", content(100))), "/app/upload?write=small.bin")
    up("upload-an-empty-file-and-fifty-parts", multipart((file("file", "", Array.emptyByteArray) +: (1 to 49).map(i => field(s"f$i", "v")))*))

    println("=== uploads beyond the limits")
    up("upload-a-file-one-byte-over", multipart(file("file", "over.bin", content(200001))))
    up("upload-a-request-over-its-limit", multipart(file("a", "a.bin", content(160000)), file("b", "b.bin", content(160000))))
    up("upload-chunked-over-the-request-limit", multipart(file("a", "a.bin", content(160000)), file("b", "b.bin", content(160000))), chunkSize = 4000)
    up("upload-over-the-entity-limit", multipart(file("a", "a.bin", content(190000)), file("b", "b.bin", content(190000)), file("c", "c.bin", content(190000))))
    up("upload-fifty-one-parts", multipart((1 to 51).map(i => field(s"f$i", "v"))*))
    up("upload-a-part-header-over-its-limit", multipart(part(s"Content-Disposition: form-data; name=\"a\"\r\nX-Long: ${"h" * 1100}", content(1))))
    up("upload-cut-off-inside-a-part", multipart(file("file", "cut.bin", content(5000))).dropRight(40))
    up("upload-without-a-boundary-line", "no multipart at all".getBytes(UTF_8))
    line("upload-to-a-servlet-without-a-configuration", port, upload("/app/form", multipart(field("a", "1"))))

    println("=== no temporary file is left")
    get("temporary-files", "/app/temp")

    println("=== forms")
    val form = Seq("Content-Type" -> "application/x-www-form-urlencoded")
    line("form-utf-8", port, request("POST", "/app/form?a=query", form, "a=zw%C3%B6lf&b=x+y&c".getBytes(UTF_8)))
    line("form-latin-1", port, request("POST", "/app/form", Seq("Content-Type" -> "application/x-www-form-urlencoded; charset=ISO-8859-1"), "a=%F6".getBytes(UTF_8)))
    line("form-chunked", port, request("POST", "/app/form", form, ("a=1&" * 200 + "b=2").getBytes(UTF_8), chunkSize = 50))
    line("form-broken-escape", port, request("POST", "/app/form", form, "a=%zz".getBytes(UTF_8)))
    line("form-too-many-parameters", port, request("POST", "/app/form", form, ("a=1&" * 1001).getBytes(UTF_8)))

    println("=== sessions")
    val first  = get("session-new", "/app/session", show = Seq("Set-Cookie"))
    val cookie = first.flatMap(_.header("Set-Cookie")).map(_.takeWhile(_ != ';')).getOrElse("JSESSIONID=none")
    get("session-joined", "/app/session", Seq("Cookie" -> cookie), Seq("Set-Cookie"))
    val changed = get("session-id-changed", "/app/session?change", Seq("Cookie" -> cookie), Seq("Set-Cookie"))
    val renewed = changed.flatMap(_.header("Set-Cookie")).map(_.takeWhile(_ != ';')).getOrElse("JSESSIONID=none")
    get("session-old-id", "/app/session", Seq("Cookie" -> cookie), Seq("Set-Cookie"))
    get("session-ended", "/app/session?end", Seq("Cookie" -> renewed), Seq("Set-Cookie"))
    get("session-after-its-end", "/app/session", Seq("Cookie" -> renewed), Seq("Set-Cookie"))

    println("=== the default servlet")
    val show = Seq("Content-Type", "Content-Length", "Content-Range", "Location", "ETag")
    get("static-welcome-file", "/app/", show = show)
    val data = get("static-file", "/app/files/data.bin", show = show)
    get("static-range", "/app/files/data.bin", Seq("Range" -> "bytes=65-74"), show)
    get("static-not-modified", "/app/files/data.bin", Seq("If-None-Match" -> data.flatMap(_.header("ETag")).getOrElse("\"none\"")), show)
    line("static-head", port, request("HEAD", "/app/files/data.bin"), show)
    get("static-directory-without-slash", "/app/files", show = show)
    get("static-missing", "/app/files/none.bin", show = show)
    line("static-post", port, request("POST", "/app/files/data.bin", body = "x".getBytes(UTF_8)), Seq("Allow"))
    // The parser review's F-2 and F-4: /WEB-INF stays hidden behind an empty segment; path parameters do not hide a file.
    get("static-web-inf", "/app/WEB-INF/web.xml", show = show)
    get("static-web-inf-after-an-empty-segment", "/app//WEB-INF/web.xml", show = show)
    get("static-web-inf-after-empty-segments", "/app///WEB-INF//web.xml", show = show)
    get("static-web-inf-lower-case", "/app/web-inf/web.xml", show = show)
    get("static-dot-dot-with-parameters", "/app/files/..;/WEB-INF/web.xml", show = show)
    get("static-path-parameters", "/app/files;v=1/data.bin;jsessionid=x", show = Seq("Content-Length"))

    println("=== a filter on a sub-path of a servlet's mapping (the parser review's F-4 and F-2)")
    // A filter on /api/admin/* answers 403; the servlet on /api/* names the paths it is given. Parameters, empty and dot
    // segments do not take a request past the filter. An encoded semicolon is part of a name, not a parameter (3.5.2):
    // `admin;x` is not the admin path, for the container and for any layer that matches on the decoded path.
    for t <- Seq(
        "/app/api/users", "/app/api/admin/users", "/app/api/admin;x/users", "/app/api/admin;x=1;y=2/users",
        "/app/api//admin/users", "/app/api/admin//users", "/app/api/x/../admin/users", "/app/api/x;p/../admin/users",
        "/app/api/%61dmin/users", "/app/api/admin%3Bx/users", "/app/api/ADMIN/users", "/app/api/admin/..;/users"
      )
    do get(s"filter-on-a-sub-path $t", t)

    println("=== a body whose framing breaks while the servlet reads it (the parser review's F-1)")
    val smuggled = "GET /app/form?smuggled=1 HTTP/1.1\r\nHost: localhost\r\n\r\n"
    val f1b      = "0000000000000040\r\n0\r\n\r\nGET /app/form?smuggled=1 HTTP/1.1\r\nHost: localhost\r\nContent-Length: 7\r\n\r\n\r\n0\r\n\r\n"
    broken("F1-a-input-stream-caught", port, "/app/read-catch", "ZZ\r\n0\r\n\r\n" + smuggled)
    broken("F1-b-input-stream-caught", port, "/app/read-catch", f1b)
    broken("F1-d-input-stream-escaped", port, "/app/read-escape", f1b)
    broken("F1-h-input-stream-caught", port, "/app/read-catch", "3\r\nabcX\r\n0\r\n\r\n" + smuggled)
    broken("F1-whole-body-then-a-request", port, "/app/read-catch", "3\r\nabc\r\n0\r\n\r\n" + smuggled)

    println("=== contract A: a body read as it arrives, a large response with flushes (S4)")
    line("stream-a-body-as-it-arrives", port, request("POST", "/app/stream", Nil, content(300000)))
    line("stream-chunked", port, request("POST", "/app/stream", Nil, content(100000), chunkSize = 7000))
    line("stream-over-the-entity-limit", port, request("POST", "/app/stream", Nil, content(600000)))
    // The Anjunar stack audit's A-S4: a client that reads only after it sent the whole body still gets the answer; the
    // engines linger when they close, so that the rest of the refused body does not reset the connection.
    line("stream-over-the-entity-limit-read-late", port, request("POST", "/app/stream", Nil, content(600000)), readLate = 300)
    get("large-response-with-flushes", "/app/large", show = Seq("Transfer-Encoding"))

    println("=== the client goes away from an asynchronous request (XR-RS1 point 10)")
    clientGone(port)

    // XR-RS1 points 5 and 6: a second server of the same deployment with `AllowHalfOpen` and `AllowEncodedSlash` on.
    val second = send(port, request("GET", "/app/second-port")).toOption.flatMap(a => new String(a.body, UTF_8).trim.toIntOption).getOrElse(-1)

    println("=== a client that half-closes while its request waits (XR-RS1 point 6)")
    halfClose("half-close-by-default", port)
    halfClose("half-close-allowed", second)

    println("=== an encoded slash in the path (XR-RS1 point 5)")
    for t <- Seq("/app/paths/a%2Fb", "/app/paths/x%2fb%25r", "/app/paths/..%2F..%2Fsecret", "/app/paths/a%5Cb") do
      line(s"encoded-slash-by-default $t", port, request("GET", t))
      line(s"encoded-slash-allowed $t", second, request("GET", t))

    send(port, request("GET", "/app/shutdown"))
