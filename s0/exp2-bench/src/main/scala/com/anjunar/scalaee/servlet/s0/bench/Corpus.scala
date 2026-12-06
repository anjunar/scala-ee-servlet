package com.anjunar.scalaee.servlet.s0.bench

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.Executors

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.exp2.Client

/** The malformed-request corpus of 18.1 experiment 2: the same bytes to our JVM engine, to Undertow's core and to the
  * JDK's server. Each server answers any request by reading its body and returning its length, so that what differs is
  * the server's reading of the request, not its handler.
  */
object Corpus:
  /** `valid`: must be answered 2xx. `malformed`: RFC 9112 forbids it or lets a recipient refuse it; 14 refuses it.
    * `either`: the RFCs allow both readings; recorded, not judged.
    */
  final case class Entry(group: String, name: String, bytes: Array[Byte], halfClose: Boolean = false, head: Boolean = false, note: String = "")

  private def b(s: String): Array[Byte] = s.getBytes(ISO_8859_1)
  private def r(lines: String*): Array[Byte] = b(lines.mkString("\r\n") + "\r\n\r\n")
  /** A head whose blank line is followed by `body` as written. */
  private def rb(body: String, lines: String*): Array[Byte] = b(lines.mkString("\r\n") + "\r\n\r\n" + body)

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

  /** What a server did with one entry: the statuses in order, and whether it closed. */
  final case class Outcome(statuses: Seq[Int], closed: Boolean, reset: Boolean, unparsed: Option[String]):
    def accepted: Boolean = statuses.nonEmpty && statuses.filter(_ >= 200).forall(s => s >= 200 && s < 300) && statuses.exists(_ >= 200)
    def show: String =
      val s = if statuses.isEmpty then "none" else statuses.mkString(",")
      s + (if reset then " reset" else if closed then " close" else "") + unparsed.fold("")(_ => " +garbage")

  def send(port: Int, e: Entry): Outcome =
    try
      val raw          = Client.talk(port, e.bytes, idleMillis = 400, halfClose = e.halfClose)
      val (rs, rest)   = Client.parseAll(raw.bytes, e.head)
      Outcome(rs.map(_.status), raw.closed, raw.reset, rest)
    catch case NonFatal(t) => Outcome(Nil, closed = true, reset = true, Some(t.getClass.getSimpleName))

  /** Runs the corpus on the given servers; returns the Markdown report and the number of entries where we are less
    * strict than Undertow or refuse a valid request.
    */
  def run(servers: Seq[Servers.Running]): (String, Int) =
    val pool = Executors.newFixedThreadPool(servers.size)
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    val rows = entries.map { e =>
      val outcomes = Await.result(Future.sequence(servers.map(s => Future(send(s.port, e)))), 60.seconds)
      (e, outcomes)
    }
    pool.shutdown()
    val s0       = servers.indexWhere(_.kind == "s0-core")
    val undertow = servers.indexWhere(_.kind == "undertow-core")
    var problems = 0
    val sb       = new StringBuilder
    sb ++= s"| Group | Request | ${servers.map(_.kind).mkString(" | ")} | Verdict |\n"
    sb ++= s"|---|---|${servers.map(_ => "---").mkString("|")}|---|\n"
    for (e, os) <- rows do
      val ours = os(s0)
      val ut   = os(undertow)
      val verdict = e.group match
        case "valid" =>
          if ours.accepted then "ok" else { problems += 1; "FAIL: a valid request refused" }
        case "malformed" =>
          (ours.accepted, ut.accepted) match
            case (false, false) => "both refuse"
            case (false, true)  => "stricter than Undertow"
            case (true, false)  => { problems += 1; "FAIL: less strict than Undertow" }
            case (true, true)   => { problems += 1; "FAIL: accepted" }
        case _ => if ours.accepted == ut.accepted then "same" else if ours.accepted then "we accept" else "we refuse"
      sb ++= s"| ${e.group} | `${e.name}`${if e.note.isEmpty then "" else s" (${e.note})"} | ${os.map(_.show).mkString(" | ")} | $verdict |\n"
    (sb.toString, problems)
