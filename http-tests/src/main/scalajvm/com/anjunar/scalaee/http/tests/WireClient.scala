package com.anjunar.scalaee.http.tests

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, InputStream}
import java.net.{InetSocketAddress, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.collection.mutable
import scala.util.control.NonFatal

/** The wire tests of S1 (docs/ARCHITECTURE.md 18.2, 18.3): raw bytes to a running wire server, every response parsed
  * without trusting the server, one line per case. The same client against the JVM's engine and Node's, so that
  * `wireCheck` compares what the engines do, not what two clients see. The corpus of malformed requests is S0's
  * (experiment 2, E-S6), unchanged.
  */
object WireClient:
  final case class Response(status: Int, reason: String, headers: Seq[(String, String)], body: Array[Byte])

  /** What came back on one connection: every byte until the server closed or was silent for `idleMillis`. */
  final case class Raw(bytes: Array[Byte], closed: Boolean, reset: Boolean)

  final case class Entry(group: String, name: String, bytes: Array[Byte], halfClose: Boolean = false, head: Boolean = false,
                         note: String = "", idleMillis: Int = 400)

  private def b(s: String): Array[Byte] = s.getBytes(ISO_8859_1)
  private def r(lines: String*): Array[Byte] = b(lines.mkString("\r\n") + "\r\n\r\n")
  /** A head whose blank line is followed by `body` as written. */
  private def rb(body: String, lines: String*): Array[Byte] = b(lines.mkString("\r\n") + "\r\n\r\n" + body)

  /** S0's corpus (E-S6): `valid` must be answered 2xx; `malformed` RFC 9112 forbids or lets a recipient refuse, and 14
    * refuses; `either` the RFCs allow both readings.
    */
  val entries: Seq[Entry] = Seq(
    // -- valid ------------------------------------------------------------------------------------------------------------
    Entry("valid", "get", r("GET / HTTP/1.1", "Host: a")),
    Entry("valid", "head", r("HEAD / HTTP/1.1", "Host: a"), head = true),
    Entry("valid", "post-content-length", rb("hello", "POST / HTTP/1.1", "Host: a", "Content-Length: 5")),
    Entry("valid", "post-chunked", rb("5\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("valid", "chunk-extension-and-trailer", rb("5;a=b\r\nhello\r\n0\r\nX-T: 1\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("valid", "transfer-encoding-case", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: Chunked")),
    Entry("valid", "content-length-zero", rb("", "POST / HTTP/1.1", "Host: a", "Content-Length: 0")),
    Entry("valid", "pipelined", r("GET / HTTP/1.1", "Host: a") ++ r("GET /2 HTTP/1.1", "Host: a")),
    Entry("valid", "http-1.0-without-host", r("GET / HTTP/1.0")),
    Entry("valid", "absolute-form", r("GET http://a/x HTTP/1.1", "Host: a")),
    Entry("valid", "options-asterisk", r("OPTIONS * HTTP/1.1", "Host: a")),
    Entry("valid", "one-empty-line-first", b("\r\n") ++ r("GET / HTTP/1.1", "Host: a")),
    Entry("valid", "http-1.2-as-1.1", r("GET / HTTP/1.2", "Host: a"), note = "RFC 9110 2.5: a higher minor version is read as the highest implemented"),
    Entry("valid", "obs-text-in-value", r("GET / HTTP/1.1", "Host: a", "X: café")),
    Entry("valid", "white-space-around-value", r("GET / HTTP/1.1", "Host:   a  ")),
    Entry("valid", "empty-value", r("GET / HTTP/1.1", "Host: a", "X:")),
    Entry("valid", "expect-100-body-sent-at-once", rb("body", "POST / HTTP/1.1", "Host: a", "Content-Length: 4", "Expect: 100-continue")),
    Entry("valid", "dot-segment-inside-root", r("GET /a/../b HTTP/1.1", "Host: a")),
    Entry("valid", "encoded-letter", r("GET /%41 HTTP/1.1", "Host: a")),
    Entry("valid", "path-parameters-removed", r("GET /a;p=1/b;q HTTP/1.1", "Host: a")),
    Entry("valid", "empty-segments-removed", r("GET //a//b HTTP/1.1", "Host: a")),
    Entry("valid", "connection-close", r("GET / HTTP/1.1", "Host: a", "Connection: close")),

    // -- malformed: framing (request smuggling) ---------------------------------------------------------------------------
    Entry("malformed", "content-length-and-chunked", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Content-Length: 5", "Transfer-Encoding: chunked")),
    Entry("malformed", "cl-te-smuggling", rb("0\r\n\r\nX", "POST / HTTP/1.1", "Host: a", "Content-Length: 6", "Transfer-Encoding: chunked")),
    Entry("malformed", "two-equal-content-lengths", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 3", "Content-Length: 3"), note = "RFC 9112 6.3 lets a recipient accept equal values"),
    Entry("malformed", "two-different-content-lengths", rb("abcd", "POST / HTTP/1.1", "Host: a", "Content-Length: 3", "Content-Length: 4")),
    Entry("malformed", "content-length-list", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 3, 3")),
    Entry("malformed", "content-length-negative", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: -1")),
    Entry("malformed", "content-length-plus", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: +3")),
    Entry("malformed", "content-length-hex", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 0x3")),
    Entry("malformed", "content-length-inner-space", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 3 3")),
    Entry("malformed", "content-length-overflow", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 99999999999999999999")),
    Entry("malformed", "te-gzip-then-chunked", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: gzip, chunked"), note = "501 Not Implemented is the RFC's answer"),
    Entry("malformed", "te-chunked-then-gzip", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked, gzip")),
    Entry("malformed", "te-unknown", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: gzip")),
    Entry("malformed", "te-identity", rb("abc", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: identity")),
    Entry("malformed", "te-chunked-twice", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked", "Transfer-Encoding: chunked")),
    Entry("malformed", "te-in-http-1.0", rb("0\r\n\r\n", "POST / HTTP/1.0", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "te-xchunked", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: xchunked")),
    Entry("malformed", "te-vertical-tab", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding:\u000bchunked")),
    Entry("malformed", "te-space-before-colon", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding : chunked")),
    Entry("malformed", "chunk-size-not-hex", rb("zz\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-size-overflow", rb("ffffffffffffffffffff\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-size-negative", rb("-5\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-data-without-crlf", rb("5\r\nhelloX0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-lines-with-bare-lf", rb("5\nhello\n0\n\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-extension-control", rb("5;a=\u0001\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("malformed", "chunk-extension-10k", rb("5;" + "a" * 10000 + "\r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    // The parser review's F-8: 20 chunk extensions of 4,000 bytes each, under MaxChunkLine each, 80 kB together.
    Entry("malformed", "chunk-extensions-80k", rb(Seq.fill(20)("1;" + "e" * 4000 + "\r\nx\r\n").mkString + "0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),

    // -- malformed: request line -------------------------------------------------------------------------------------------
    Entry("malformed", "request-line-bare-lf", b("GET / HTTP/1.1\nHost: a\n\n")),
    Entry("malformed", "request-line-two-spaces", r("GET  / HTTP/1.1", "Host: a")),
    Entry("malformed", "request-line-tab", r("GET\t/ HTTP/1.1", "Host: a")),
    Entry("malformed", "request-line-trailing-space", r("GET / HTTP/1.1 ", "Host: a")),
    Entry("malformed", "version-lower-case", r("GET / http/1.1", "Host: a")),
    Entry("malformed", "version-2.0", r("GET / HTTP/2.0", "Host: a"), note = "505 is the RFC's answer"),
    Entry("malformed", "version-0.9", r("GET / HTTP/0.9", "Host: a")),
    Entry("malformed", "version-garbage", r("GET / HTTP/1.1x", "Host: a")),
    Entry("malformed", "method-not-a-token", r("G(T / HTTP/1.1", "Host: a")),
    Entry("malformed", "method-empty", r(" / HTTP/1.1", "Host: a")),
    Entry("malformed", "target-with-space", r("GET /a b HTTP/1.1", "Host: a")),
    Entry("malformed", "target-control-character", r("GET /a\u0001 HTTP/1.1", "Host: a")),
    Entry("malformed", "target-raw-non-ascii", r("GET /ä HTTP/1.1", "Host: a")),
    Entry("malformed", "target-fragment", r("GET /a#b HTTP/1.1", "Host: a")),
    Entry("malformed", "target-relative", r("GET a HTTP/1.1", "Host: a")),
    Entry("malformed", "target-asterisk-with-get", r("GET * HTTP/1.1", "Host: a")),
    Entry("malformed", "target-authority-form", r("CONNECT a:443 HTTP/1.1", "Host: a")),
    Entry("malformed", "path-leaves-root", r("GET /../etc/passwd HTTP/1.1", "Host: a")),
    Entry("malformed", "path-leaves-root-encoded", r("GET /%2e%2e/etc/passwd HTTP/1.1", "Host: a")),
    Entry("malformed", "path-encoded-slash", r("GET /a%2Fb HTTP/1.1", "Host: a")),
    Entry("malformed", "path-encoded-nul", r("GET /a%00b HTTP/1.1", "Host: a")),
    Entry("malformed", "path-bad-escape", r("GET /a%zz HTTP/1.1", "Host: a")),
    Entry("malformed", "path-backslash", r("GET /a\\b HTTP/1.1", "Host: a")),
    // The parser review's F-2, F-4 and F-7: what Servlet 6.1 3.5.2 refuses in a path.
    Entry("malformed", "path-dot-dot-removes-empty-segment", r("GET /a//../b HTTP/1.1", "Host: a")),
    Entry("malformed", "path-dot-dot-with-parameters", r("GET /a/..;x/b HTTP/1.1", "Host: a")),
    Entry("malformed", "path-empty-segment-with-parameters", r("GET /a/;x/b HTTP/1.1", "Host: a")),
    Entry("malformed", "path-encoded-control", r("GET /a%01b HTTP/1.1", "Host: a")),
    Entry("malformed", "path-overlong-utf-8", r("GET /%C0%AFetc HTTP/1.1", "Host: a")),
    Entry("malformed", "absolute-form-userinfo", r("GET http://u@a/ HTTP/1.1", "Host: a")),
    Entry("malformed", "request-line-20k", r("GET /" + "a" * 20000 + " HTTP/1.1", "Host: a"), note = "414 above the limit; Undertow's default limit is higher"),

    // -- malformed: header section -----------------------------------------------------------------------------------------
    Entry("malformed", "header-bare-lf", b("GET / HTTP/1.1\r\nHost: a\nX: b\r\n\r\n")),
    Entry("malformed", "header-bare-cr", b("GET / HTTP/1.1\r\nHost: a\rX: b\r\n\r\n")),
    Entry("malformed", "header-space-before-colon", r("GET / HTTP/1.1", "Host : a")),
    Entry("malformed", "header-obs-fold", r("GET / HTTP/1.1", "Host: a", "X: a", " b")),
    Entry("malformed", "header-nul", r("GET / HTTP/1.1", "Host: a", "X: a\u0000b")),
    Entry("malformed", "header-del", r("GET / HTTP/1.1", "Host: a", "X: a\u007fb")),
    Entry("malformed", "header-name-with-space", r("GET / HTTP/1.1", "Host: a", "X Y: a")),
    Entry("malformed", "header-name-not-a-token", r("GET / HTTP/1.1", "Host: a", "X(: a")),
    Entry("malformed", "header-empty-name", r("GET / HTTP/1.1", "Host: a", ": a")),
    Entry("malformed", "header-without-colon", r("GET / HTTP/1.1", "Host: a", "Xyz")),
    Entry("malformed", "host-missing", r("GET / HTTP/1.1")),
    Entry("malformed", "host-twice", r("GET / HTTP/1.1", "Host: a", "Host: b")),
    Entry("malformed", "host-with-space", r("GET / HTTP/1.1", "Host: a b")),
    Entry("malformed", "host-with-userinfo", r("GET / HTTP/1.1", "Host: u@a")),
    Entry("malformed", "header-value-70k", r("GET / HTTP/1.1", "Host: a", "X: " + "v" * 70000), note = "431 above the limit"),
    Entry("malformed", "headers-300", r(Seq("GET / HTTP/1.1", "Host: a") ++ (1 to 300).map(i => s"X-$i: v")*), note = "431 above the limit"),
    Entry("malformed", "expect-unknown", r("GET / HTTP/1.1", "Host: a", "Expect: foo"), note = "417 is the RFC's answer"),

    // -- malformed: the connection ends early ------------------------------------------------------------------------------
    Entry("malformed", "end-inside-the-head", b("GET / HTTP/1.1\r\nHost: a\r\n"), halfClose = true),
    Entry("malformed", "body-shorter-than-content-length", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 10"), halfClose = true),
    Entry("malformed", "end-inside-a-chunk", rb("5\r\nhel", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"), halfClose = true),

    // -- either: the RFCs allow both readings ------------------------------------------------------------------------------
    Entry("either", "chunk-size-trailing-space", rb("5 \r\nhello\r\n0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("either", "ten-empty-lines-first", b("\r\n" * 10) ++ r("GET / HTTP/1.1", "Host: a")),
    Entry("either", "content-length-leading-zeros", rb("abc", "POST / HTTP/1.1", "Host: a", "Content-Length: 003")),
    Entry("either", "te-trailing-comma", rb("0\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked,")),
    Entry("either", "expect-100-in-http-1.0", rb("body", "POST / HTTP/1.0", "Content-Length: 4", "Expect: 100-continue")),
    Entry("either", "content-length-in-trailer", rb("5\r\nhello\r\n0\r\nContent-Length: 5\r\n\r\n", "POST / HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("either", "absolute-form-other-host", r("GET http://b/ HTTP/1.1", "Host: a")),
    Entry("either", "get-with-body", rb("abc", "GET / HTTP/1.1", "Host: a", "Content-Length: 3"))
  )

  /** The request a broken body framing must not reveal (F-1). */
  private val Smuggled = "GET /hello?smuggled HTTP/1.1\r\nHost: a\r\n\r\n"

  /** F1-b: a front end that reads `0000000000000040` as 64 sees one request; this engine refuses the 16-digit size. */
  private val F1b = "0000000000000040\r\n0\r\n\r\nGET /hello?smuggled HTTP/1.1\r\nHost: a\r\nContent-Length: 7\r\n\r\n\r\n0\r\n\r\n"

  /** The core's behaviour on the wire: the server's handlers of `WireServer`. */
  val functional: Seq[Entry] = Seq(
    Entry("wire", "hello", r("GET /hello HTTP/1.1", "Host: a")),
    Entry("wire", "keep-alive-two-requests", r("GET /hello HTTP/1.1", "Host: a") ++ r("GET /hello?again HTTP/1.1", "Host: a")),
    Entry("wire", "head", r("HEAD /hello HTTP/1.1", "Host: a"), head = true),
    Entry("wire", "http-1.0", r("GET /hello HTTP/1.0")),
    Entry("wire", "post-echo", rb("hello", "POST /echo/%C3%A4?x=%20 HTTP/1.1", "Host: a", "Content-Length: 5")),
    Entry("wire", "post-chunked-echo", rb("3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n", "POST /echo HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "chunked-response", r("GET /chunks HTTP/1.1", "Host: a")),
    Entry("wire", "chunked-response-http-1.0", r("GET /chunks HTTP/1.0")),
    Entry("wire", "big-response", r("GET /big?n=200000 HTTP/1.1", "Host: a")),
    Entry("wire", "answered-later", r("GET /later HTTP/1.1", "Host: a")),
    Entry("wire", "block-waits-for-a-later-completion", r("GET /block-later HTTP/1.1", "Host: a")),
    Entry("wire", "block-without-completion", r("GET /block-never HTTP/1.1", "Host: a"), idleMillis = 3000),
    Entry("wire", "request-timeout", r("GET /never HTTP/1.1", "Host: a"), idleMillis = 3000),
    Entry("wire", "handler-fails", r("GET /fail HTTP/1.1", "Host: a")),
    Entry("wire", "handler-fails-after-start", r("GET /fail-late HTTP/1.1", "Host: a")),
    Entry("wire", "connection-close-by-handler", r("GET /close HTTP/1.1", "Host: a") ++ r("GET /hello HTTP/1.1", "Host: a")),
    Entry("wire", "body-limit-declared", rb("x" * 10, "POST /count HTTP/1.1", "Host: a", "Content-Length: 200000")),
    Entry("wire", "body-limit-chunked", rb(Seq.fill(30)("1000\r\n" + "y" * 4096 + "\r\n").mkString + "0\r\n\r\n", "POST /count HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "body-unread-is-drained", rb("abc", "POST /hello HTTP/1.1", "Host: a", "Content-Length: 3") ++ r("GET /hello HTTP/1.1", "Host: a")),
    // The parser review's F-1 (docs/parser-review/report.md): a body whose framing breaks while a blocking handler reads
    // it. One answer, and the connection closed: what follows the broken framing is never read as a request.
    Entry("wire", "F1-a-catch", rb("ZZ\r\n0\r\n\r\n" + Smuggled, "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-b-catch", rb(F1b, "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-c-escape", rb(F1b, "POST /read-escape HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-e-receiver", rb(F1b, "POST /count HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-g-catch", rb("3\r\nabcXY\r\n0\r\n\r\n" + Smuggled, "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-h-catch", rb("3\r\nabcX\r\n0\r\n\r\n" + Smuggled, "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-h-escape", rb("3\r\nabcX\r\n0\r\n\r\n" + Smuggled, "POST /read-escape HTTP/1.1", "Host: a", "Transfer-Encoding: chunked")),
    Entry("wire", "F1-cut-off-catch", rb("abc", "POST /read-catch HTTP/1.1", "Host: a", "Content-Length: 10"), halfClose = true),
    // F-9 (RFC 9110 7.8): an upgrade the client did not ask for properly is not switched, and content never reaches the
    // new protocol.
    Entry("wire", "upgrade-http-1.0", r("GET /upgrade HTTP/1.0", "Upgrade: echo", "Connection: Upgrade")),
    Entry("wire", "upgrade-without-connection-option", r("GET /upgrade HTTP/1.1", "Host: a", "Upgrade: echo")),
    Entry("wire", "upgrade-with-content", rb("hello", "POST /upgrade HTTP/1.1", "Host: a", "Upgrade: echo", "Connection: Upgrade", "Content-Length: 5")),
    Entry("wire", "F1-read-whole",rb("3\r\nabc\r\n0\r\n\r\n", "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked") ++
      r("GET /hello HTTP/1.1", "Host: a")),
    Entry("wire", "expect-refused-without-continue", rb("", "POST /expect HTTP/1.1", "Host: a", "Content-Length: 4", "Expect: 100-continue")),
    Entry("wire", "static-file", r("GET /static/index.html HTTP/1.1", "Host: a")),
    Entry("wire", "static-range", r("GET /static/data.bin HTTP/1.1", "Host: a", "Range: bytes=10-14")),
    Entry("wire", "static-not-modified", r("GET /static/index.html HTTP/1.1", "Host: a", "If-Modified-Since: Sun, 06 Dec 2026 00:00:00 GMT")),
    Entry("wire", "static-missing", r("GET /static/nothing HTTP/1.1", "Host: a")),
    Entry("wire", "session", r("GET /session HTTP/1.1", "Host: a") ++ r("GET /session HTTP/1.1", "Host: a", "Cookie: JSESSIONID=wire-1"))
  )

  def connect(port: Int): Socket =
    val s = new Socket()
    s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
    s.setTcpNoDelay(true)
    s

  /** Sends `request` in one write, then reads until the server closes or is silent for `idleMillis`. */
  def talk(port: Int, request: Array[Byte], idleMillis: Int, halfClose: Boolean): Raw =
    val s = connect(port)
    try
      val out = s.getOutputStream
      out.write(request)
      out.flush()
      if halfClose then s.shutdownOutput()
      readAll(s, idleMillis)
    finally s.close()

  /** A-S2: a client that asks for a response and reads none of it. The server's write time-out ends the response:
    * `/flood-result` tells what the server's write heard, and the client finds its connection ended. `open` is the
    * socket, plain or TLS, `ask` sends a request on a connection of its own and returns the answer's body.
    */
  def writeTimeout(open: () => Socket, ask: Array[Byte] => String): String =
    try
      val s = open()
      try
        s.getOutputStream.write(r("GET /flood HTTP/1.1", "Host: a"))
        s.getOutputStream.flush()
        Thread.sleep(WireServer.WriteTimeoutMillis * 3L)
        val heard = ask(r("GET /flood-result HTTP/1.1", "Host: a"))
        val raw   = readAll(s, 2000)
        s"the server's write heard '$heard'; the connection ${if raw.closed then "ended" else "stayed open"}"
      finally s.close()
    catch case NonFatal(t) => s"failed ${t.getClass.getSimpleName}"

  /** XR-W2 (1.1): the same on an upgraded connection of /seam, whose command `stuck` writes until a write fails. */
  def upgradeWriteTimeout(open: () => Socket, ask: Array[Byte] => String): String =
    try
      val s = open()
      try
        s.getOutputStream.write(r("GET /seam HTTP/1.1", "Host: a", "Upgrade: seam", "Connection: Upgrade"))
        s.getOutputStream.flush()
        val head = new String(readAll(s, 400).bytes, ISO_8859_1)
        if !head.startsWith("HTTP/1.1 101") then s"no 101 (${esc(head.linesIterator.nextOption().getOrElse(""))})"
        else
          s.getOutputStream.write(b("stuck"))
          s.getOutputStream.flush()
          Thread.sleep(WireServer.WriteTimeoutMillis * 3L)
          val heard  = ask(r("GET /flood-result HTTP/1.1", "Host: a"))
          val reader = ask(r("GET /seam-last HTTP/1.1", "Host: a"))
          s"the server's write heard '$heard', its reader '$reader'; the connection ${if ends(s, 2000) then "ended" else "stayed open"}"
      finally s.close()
    catch case NonFatal(t) => s"failed ${t.getClass.getSimpleName}"

  /** Reads and drops what comes until the connection ends (true), is quiet for `idleMillis` or has sent 64 MiB
    * (false): a server whose writes never stop would otherwise fill the client's memory.
    */
  private def ends(s: Socket, idleMillis: Int): Boolean =
    s.setSoTimeout(idleMillis)
    val buf   = new Array[Byte](65536)
    var total = 0L
    var ended: Option[Boolean] = None
    while ended.isEmpty do
      try
        val n = s.getInputStream.read(buf)
        if n < 0 then ended = Some(true)
        else
          total += n
          if total > 64L * 1024 * 1024 then ended = Some(false)
      catch
        case _: SocketTimeoutException => ended = Some(false)
        case _: java.io.IOException    => ended = Some(true)
    ended.get

  def readAll(s: Socket, idleMillis: Int): Raw =
    s.setSoTimeout(idleMillis)
    val in     = s.getInputStream
    val all    = new ByteArrayOutputStream()
    val buf    = new Array[Byte](8192)
    var closed = false
    var reset  = false
    var going  = true
    while going do
      try
        val n = in.read(buf)
        if n < 0 then
          closed = true
          going = false
        else all.write(buf, 0, n)
      catch
        case _: SocketTimeoutException => going = false
        case _: java.io.IOException =>
          reset = true
          closed = true
          going = false
    Raw(all.toByteArray, closed, reset)

  /** Every complete response in `bytes`; a trailing fragment is described, not parsed. */
  def parseAll(bytes: Array[Byte], headRequest: Boolean): (Seq[Response], Option[String]) =
    val in  = new ByteArrayInputStream(bytes)
    val out = mutable.ArrayBuffer.empty[Response]
    var problem: Option[String] = None
    while in.available() > 0 && problem.isEmpty do
      // Without the bytes left: they count headers that differ by engine (Node's Keep-Alive hint).
      try out += read(in, headRequest)
      catch case e: Exception => problem = Some(s"${e.getClass.getSimpleName}: ${e.getMessage}")
    (out.toSeq, problem)

  private def read(in: InputStream, headRequest: Boolean): Response =
    val head  = readHead(in)
    val lines = head.split("\r\n").toSeq
    val statusLine = lines.head
    if !statusLine.startsWith("HTTP/1.1 ") && !statusLine.startsWith("HTTP/1.0 ") then
      throw new IllegalStateException(s"not a status line: '${esc(statusLine.take(60))}'")
    val code    = statusLine.substring(9, 12).toInt
    val reason  = if statusLine.length > 13 then statusLine.substring(13) else ""
    val headers = lines.tail.map { l =>
      val i = l.indexOf(':')
      l.substring(0, i) -> l.substring(i + 1).trim
    }
    def h(n: String) = headers.find(_._1.equalsIgnoreCase(n)).map(_._2)
    val chunked = h("Transfer-Encoding").exists(_.equalsIgnoreCase("chunked"))
    val body =
      if headRequest || code < 200 || code == 204 || code == 304 then Array.emptyByteArray
      else if chunked then readChunked(in)
      else
        h("Content-Length") match
          case Some(n) => readN(in, n.toInt)
          case None    => in.readAllBytes()
    Response(code, reason, headers, body)

  private def readHead(in: InputStream): String =
    val b     = new ByteArrayOutputStream()
    var state = 0
    while state < 4 do
      val c = in.read()
      if c < 0 then throw new EOFException(s"the connection ended inside a response head (${b.size()} bytes)")
      b.write(c)
      state =
        if c == 13 then (if state == 0 || state == 2 then state + 1 else 1)
        else if c == 10 && (state == 1 || state == 3) then state + 1
        else 0
    val s = new String(b.toByteArray, ISO_8859_1)
    s.substring(0, s.length - 4)

  private def readN(in: InputStream, n: Int): Array[Byte] =
    val a = in.readNBytes(n)
    if a.length < n then throw new EOFException(s"body ended after ${a.length} of $n bytes")
    a

  private def readLine(in: InputStream): String =
    val b = new ByteArrayOutputStream()
    var c = in.read()
    while c >= 0 && c != '\n' do
      if c != '\r' then b.write(c)
      c = in.read()
    if c < 0 then throw new EOFException("the connection ended inside a chunk line")
    new String(b.toByteArray, ISO_8859_1)

  private def readChunked(in: InputStream): Array[Byte] =
    val out  = new ByteArrayOutputStream()
    var size = Integer.parseInt(readLine(in).takeWhile(_ != ';'), 16)
    while size > 0 do
      out.write(readN(in, size))
      readLine(in)
      size = Integer.parseInt(readLine(in).takeWhile(_ != ';'), 16)
    var trailer = readLine(in)
    while trailer.nonEmpty do trailer = readLine(in)
    out.toByteArray

  def esc(s: String): String = s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  /** Headers that differ by engine without meaning anything: the date, Node's own `Keep-Alive` hint, and the
    * `Connection: keep-alive` Node adds, which says what HTTP/1.1 means without it (RFC 9112 9.3).
    */
  private val ignored = Set("date", "keep-alive")
  private def isIgnored(h: (String, String)): Boolean =
    val n = h._1.toLowerCase(java.util.Locale.ROOT)
    ignored.contains(n) || (n == "connection" && h._2.equalsIgnoreCase("keep-alive"))

  /** A response as one entry: status, the headers in order without the ignored ones, the body escaped. */
  def show(r: Response): String =
    val hs   = r.headers.filterNot(isIgnored).map((n, v) => s"$n: $v").mkString("; ")
    val text = new String(r.body, ISO_8859_1)
    val body = if r.body.length > 80 then s"${r.body.length} bytes" else esc(text)
    s"${r.status}${if hs.isEmpty then "" else s" [$hs]"}${if r.body.isEmpty then "" else s" '$body'"}"

  def line(port: Int, e: Entry): String =
    try
      val raw        = talk(port, e.bytes, e.idleMillis, e.halfClose)
      val (rs, rest) = parseAll(raw.bytes, e.head)
      val end        = if raw.reset then "reset" else if raw.closed then "closed" else "open"
      s"${e.group}/${e.name}: ${if rs.isEmpty then "no response" else rs.map(show).mkString(" || ")} | $end${rest.fold("")(p => s" | unparsed: $p")}"
    catch case NonFatal(t) => s"${e.group}/${e.name}: failed ${t.getClass.getSimpleName}"

  /** The two cases that need a conversation: 100 Continue before the body, and an upgrade. */
  private def expectContinue(port: Int): String =
    val s = connect(port)
    try
      s.getOutputStream.write(r("POST /count HTTP/1.1", "Host: a", "Content-Length: 4", "Expect: 100-continue"))
      s.getOutputStream.flush()
      val first = readAll(s, 400)
      s.getOutputStream.write(b("body"))
      s.getOutputStream.flush()
      val rest = readAll(s, 400)
      s"wire/expect-continue: before the body '${esc(new String(first.bytes, ISO_8859_1))}' || after ${parseAll(rest.bytes, false)._1.map(show).mkString(" || ")}"
    finally s.close()

  /** F1-f of the parser review: a body that stalls past the request timeout (the wire server's is 1.5 s) while a
    * blocking handler reads it, then goes on with a last chunk and a request, as the report's probe did: the part of
    * the size line sent before the stall must not be lost and the rest read as a new line. One answer, the connection
    * closed. What arrived during the stall is read first: on Windows a write to a closed connection resets it, and the
    * reset discards what was received.
    */
  private def stalledBody(port: Int): String =
    val s = connect(port)
    try
      s.getOutputStream.write(rb("1", "POST /read-catch HTTP/1.1", "Host: a", "Transfer-Encoding: chunked"))
      s.getOutputStream.flush()
      Thread.sleep(2000)
      val first = readAll(s, 300)
      val rest =
        if first.closed then first
        else
          try
            s.getOutputStream.write(b("0\r\n\r\nGET /hello?smuggled HTTP/1.1\r\nHost: a\r\n\r\n"))
            s.getOutputStream.flush()
            val more = readAll(s, 600)
            Raw(first.bytes ++ more.bytes, more.closed, more.reset)
          catch case _: java.io.IOException => Raw(first.bytes, true, true)
      val (rs, problem) = parseAll(rest.bytes, false)
      val end           = if rest.reset then "reset" else if rest.closed then "closed" else "open"
      s"wire/F1-f-stalled-body: ${if rs.isEmpty then "no response" else rs.map(show).mkString(" || ")} | $end${problem.fold("")(p => s" | unparsed: $p")}"
    catch case NonFatal(t) => s"wire/F1-f-stalled-body: failed ${t.getClass.getSimpleName}"
    finally s.close()

  /** F-11 of the parser review: `ServerOptions.MaxConnections` 1 on the wire server's second server. While one
    * connection is open a second is closed at once, without an answer; the first is served before and after.
    */
  private def maxConnections(port: Int): String =
    val name = "wire/max-connections"
    def answers(raw: Raw): String =
      val (rs, _) = parseAll(raw.bytes, false)
      val end     = if raw.reset then "reset" else if raw.closed then "closed" else "open"
      s"${if rs.isEmpty then "no response" else rs.map(show).mkString(" || ")} | $end"
    try
      val named = parseAll(talk(port, r("GET /limited-port HTTP/1.1", "Host: a", "Connection: close"), 400, false).bytes, false)._1
      named.headOption.flatMap(a => new String(a.body, ISO_8859_1).toIntOption).filter(_ > 0) match
        case None => s"$name: no limited server"
        case Some(limited) =>
          val first = connect(limited)
          try
            first.getOutputStream.write(r("GET / HTTP/1.1", "Host: a"))
            first.getOutputStream.flush()
            val before = readAll(first, 400)
            val second = connect(limited)
            val refused = try readAll(second, 400) finally second.close()
            first.getOutputStream.write(r("GET / HTTP/1.1", "Host: a"))
            first.getOutputStream.flush()
            val after = readAll(first, 400)
            s"$name: first ${answers(before)} || second ${answers(refused)} || first again ${answers(after)}"
          finally first.close()
    catch case NonFatal(t) => s"$name: failed ${t.getClass.getSimpleName}"

  private def upgrade(port: Int): String =
    val s = connect(port)
    try
      s.getOutputStream.write(r("GET /upgrade HTTP/1.1", "Host: a", "Upgrade: echo", "Connection: Upgrade"))
      s.getOutputStream.flush()
      val head = new String(readAll(s, 400).bytes, ISO_8859_1)
      s.getOutputStream.write(b("ping"))
      s.getOutputStream.flush()
      val echoed = new String(readAll(s, 400).bytes, ISO_8859_1)
      val status = head.linesIterator.next()
      val hs     = head.split("\r\n").toSeq.tail.filter(l => !l.toLowerCase(java.util.Locale.ROOT).startsWith("date:") && l.nonEmpty)
      s"wire/upgrade: $status [${hs.mkString("; ")}] then '${esc(echoed)}'"
    finally s.close()

  /** The security review's SV-7: a client that resets the connection after a request whose socket Node hands over, one
    * for an upgrade or a CONNECT, whatever it was answered. Until 1.0.1 the first one ended Node's process.
    */
  private def resets(port: Int): String =
    val name = "wire/reset-after-an-upgrade-request"
    val asks = Seq(
      r("GET /nowhere HTTP/1.1", "Host: a", "Upgrade: websocket", "Connection: Upgrade"),
      r("GET /%zz HTTP/1.1", "Host: a", "Upgrade: websocket", "Connection: Upgrade"),
      r("CONNECT a:1 HTTP/1.1", "Host: a:1")
    )
    try
      for ask <- asks; delay <- Seq(0, 20, 60) do
        val s = connect(port)
        s.getOutputStream.write(ask)
        s.getOutputStream.flush()
        Thread.sleep(delay)
        s.setSoLinger(true, 0)
        s.close()
      Thread.sleep(200)
      val (rs, _) = parseAll(talk(port, r("GET /nowhere HTTP/1.1", "Host: a", "Connection: close"), 400, false).bytes, false)
      s"$name: the next request is answered ${rs.headOption.fold("not at all")(_.status.toString)}"
    catch case NonFatal(t) => s"$name: failed ${t.getClass.getSimpleName}"

  /** F-AS10 (1.1): a conversation on /seam, the upgrade seam on the server's engine; `steps` is the case's result. */
  private def seam(port: Int, name: String)(steps: Socket => String): String =
    val s = connect(port)
    try
      val head = seamOpen(s)
      if !head.startsWith("HTTP/1.1 101") then s"wire/$name: no 101 (${esc(head.linesIterator.nextOption().getOrElse(""))})"
      else s"wire/$name: ${steps(s)}"
    catch case NonFatal(t) => s"wire/$name: failed ${t.getClass.getSimpleName}"
    finally s.close()

  private def seamOpen(s: Socket): String =
    s.getOutputStream.write(r("GET /seam HTTP/1.1", "Host: a", "Upgrade: seam", "Connection: Upgrade"))
    s.getOutputStream.flush()
    new String(readAll(s, 400).bytes, ISO_8859_1)

  private def send(s: Socket, text: String): Unit =
    s.getOutputStream.write(b(text))
    s.getOutputStream.flush()

  private def reply(s: Socket, idleMillis: Int = 400): String =
    val raw = readAll(s, idleMillis)
    s"'${esc(new String(raw.bytes, ISO_8859_1))}'${if raw.reset then " | reset" else if raw.closed then " | closed" else ""}"

  private def seamCases(port: Int): Seq[String] = Seq(
    seam(port, "seam-write-done") { s => send(s, "done?"); reply(s) },
    // Paused, the server reads nothing until its timer resumes it 300 ms later: 'after' waits in the transport.
    seam(port, "seam-pause") { s =>
      send(s, "pause")
      val first = reply(s, 100)
      send(s, "after")
      s"$first then ${reply(s, 600)}"
    },
    seam(port, "seam-echo-then-end") { s =>
      send(s, "hi")
      val first = reply(s)
      s.shutdownOutput()
      s"$first then ${reply(s)}"
    },
    seam(port, "seam-idle-timeout") { s => send(s, "idle"); reply(s, 1500) },
    seam(port, "seam-idle-timeout-set-later") { s => send(s, "idle-later"); reply(s, 3000) },
    seam(port, "seam-callback-throws") { s => send(s, "boom"); reply(s) },
    // Closing after a write while the client still sends: the output is shut first, what comes is dropped, so the
    // client reads all 64 KiB and the end, not a reset.
    seam(port, "seam-close-while-the-client-sends") { s =>
      send(s, "flood")
      Thread.sleep(100)
      send(s, "z" * 4096)
      val raw = readAll(s, 1500)
      s"${raw.bytes.length} bytes${if raw.reset then " | reset" else if raw.closed then " | closed" else ""}"
    },
    seam(port, "seam-reset-by-the-client") { s =>
      send(s, "hi")
      val first = reply(s)
      s.setSoLinger(true, 0)
      s.close()
      Thread.sleep(300)
      val last = parseAll(talk(port, r("GET /seam-last HTTP/1.1", "Host: a", "Connection: close"), 400, false).bytes, false)._1
      s"$first then the server's read ended with ${last.headOption.fold("no answer")(a => new String(a.body, ISO_8859_1))}"
    }
  )

  /** 1.1.2: many times a write on one thread while another one reads the same connection, eight at once, for a client that
    * takes the answer slowly. `ask` starts it, `rest` is sent once all of it came. On Windows one of some fifty such
    * writes never went on where both threads were virtual (JDK-8334574).
    */
  private def bothWays(port: Int, name: String, ask: Array[Byte], rest: Array[Byte] = Array.emptyByteArray): String =
    val asked = 160
    val whole = new java.util.concurrent.atomic.AtomicInteger
    val stuck = new java.util.concurrent.atomic.AtomicInteger
    val left  = new java.util.concurrent.atomic.AtomicInteger(asked)
    def one(): Unit =
      val s = new Socket()
      try
        s.setReceiveBufferSize(16 * 1024)
        s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
        s.setSoTimeout(3000)
        s.getOutputStream.write(ask)
        s.getOutputStream.flush()
        val buf  = new Array[Byte](4096)
        var body = -4 // the bytes after the blank line; below 0 while it has not come
        while body < WireServer.Much do
          val n = s.getInputStream.read(buf)
          if n < 0 then throw new EOFException
          var i = 0
          while body < 0 && i < n do
            body = if buf(i) == (if body % 2 == 0 then '\r' else '\n') then body + 1 else if buf(i) == '\r' then -3 else -4
            i += 1
          if body >= 0 then body += n - i
        if rest.nonEmpty then
          s.getOutputStream.write(rest)
          s.getOutputStream.flush()
        whole.incrementAndGet()
      catch case NonFatal(_) => stuck.incrementAndGet()
      finally
        // No port waits after a reset: these are many connections.
        s.setSoLinger(true, 0)
        s.close()
    val threads = Seq.fill(8)(Thread.ofPlatform().start(() => while stuck.get < 3 && left.getAndDecrement() > 0 do one()))
    threads.foreach(_.join())
    s"wire/$name: ${if whole.get == asked then "every answer came whole" else s"${stuck.get} of ${whole.get + stuck.get} answers stood still"}"

  private def bothWaysCases(port: Int): Seq[String] = Seq(
    bothWays(port, "both-ways", r("GET /both-ways HTTP/1.1", "Host: a")),
    bothWays(port, "both-ways-body", rb("ab", "POST /both-ways-body HTTP/1.1", "Host: a", "Content-Length: 4"), b("cd")),
    bothWays(port, "both-ways-upgraded", r("GET /both-ways-upgraded HTTP/1.1", "Host: a", "Upgrade: much", "Connection: Upgrade"))
  )

  def run(port: Int): Unit =
    println("=== wire")
    functional.foreach(e => println(line(port, e)))
    println(expectContinue(port))
    println(upgrade(port))
    println(resets(port))
    seamCases(port).foreach(println)
    bothWaysCases(port).foreach(println)
    println(stalledBody(port))
    println(maxConnections(port))
    println(s"wire/write-timeout: ${writeTimeout(() => connect(port), q =>
      parseAll(talk(port, q, 400, false).bytes, false)._1.headOption.fold("no answer")(a => new String(a.body, ISO_8859_1)))}")
    println(s"wire/seam-write-timeout: ${upgradeWriteTimeout(() => connect(port), q =>
      parseAll(talk(port, q, 400, false).bytes, false)._1.headOption.fold("no answer")(a => new String(a.body, ISO_8859_1)))}")

    println("=== corpus")
    entries.foreach(e => println(line(port, e)))
    // F-AS10: a connection with a shutdown hook, open while the server stops, hears its goodbye and the end.
    val hooked = connect(port)
    val hookedHead =
      try
        seamOpen(hooked)
        send(hooked, "hook")
        reply(hooked)
      catch case NonFatal(t) => s"failed ${t.getClass.getSimpleName}"
    // 1.0.1: an exchange still running when the server stops is answered before its connection closes. Until then the
    // JVM's engine could let the process exit at once when a handler called `stop`.
    val slow = connect(port)
    slow.getOutputStream.write(r("GET /slow HTTP/1.1", "Host: a"))
    slow.getOutputStream.flush()
    Thread.sleep(100)
    // Last: the server stops. How its connection ends as the process exits (FIN or reset) is not the engine's answer.
    println(line(port, Entry("wire", "shutdown", r("GET /shutdown HTTP/1.1", "Host: a"))).replaceAll(""" \| (closed|reset|open)$""", " | ends"))
    try println(s"wire/seam-shutdown-hook: $hookedHead then ${reply(hooked, 3000)}")
    catch case NonFatal(t) => println(s"wire/seam-shutdown-hook: failed ${t.getClass.getSimpleName}")
    finally hooked.close()
    val slowAnswer =
      try
        val (rs, _) = parseAll(readAll(slow, 3000).bytes, false)
        if rs.isEmpty then "no response" else rs.map(show).mkString(" || ")
      catch case NonFatal(t) => s"failed ${t.getClass.getSimpleName}"
      finally slow.close()
    println(s"wire/shutdown-waits-for-a-running-exchange: $slowAnswer")
