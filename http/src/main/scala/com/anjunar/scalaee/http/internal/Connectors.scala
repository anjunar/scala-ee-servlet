package com.anjunar.scalaee.http.internal

import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.spi.{EngineConfig, ExchangeConnection}

/** Undertow's `Connectors.executeRootHandler` (K4, K17) and the creation of an exchange: what every engine calls once it
  * has a request head.
  */
object Connectors:
  /** The exchange of a head that passed `HeadChecks` and `RequestTarget.parse`. */
  def create(
      config: EngineConfig,
      connection: ExchangeConnection,
      method: String,
      target: RequestTarget,
      protocol: String,
      headers: HeaderMap
  ): HttpServerExchange =
    new HttpServerExchange(
      connection,
      method,
      target.rawPath,
      target.query,
      target.path,
      protocol,
      headers,
      if connection.secure then "https" else "http",
      config.options,
      config.errorListener
    )

  /** Runs the root handler on a new exchange, then arms the request timeout (5.1, rule 2; 14) for an exchange still open,
    * counted from the start. Most exchanges end inside the root handler and never cost a timer: one per request made
    * the JVM's timer queue the bottleneck of B-S1 (docs/s1/report.md).
    */
  def serve(config: EngineConfig, exchange: HttpServerExchange): Unit =
    val timeout   = config.options(ServerOptions.RequestTimeout)
    val scheduler = exchange.connection.scheduler
    val started   = if timeout > 0 then scheduler.now() else 0L
    executeRootHandler(config.handler, exchange)
    if timeout > 0 && !exchange.isComplete then
      val remaining = math.max(1L, timeout - (scheduler.now() - started))
      val timer = scheduler.schedule(remaining) { () =>
        exchange.connection.execute(() => if !exchange.isComplete then exchange.fail(new RequestTimeoutException(timeout)))
      }
      exchange.addExchangeCompleteListener(_ => timer.cancel())
    // XR-RS1 point 10: an exchange left open is told when its client goes away.
    if !exchange.isComplete then exchange.connection.watchClient(() => exchange.clientGone())

  /** Calls the handler, then a handler it dispatched to, and ends what nobody dispatched or resumed (rule 1). */
  def executeRootHandler(handler: HttpHandler, exchange: HttpServerExchange): Unit =
    var next = handler
    while next != null do
      exchange.beginCall()
      try next.handleRequest(exchange)
      catch case NonFatal(t) => exchange.fail(t)
      next = exchange.takeDispatchTask()
    // A handler that took the streams wrote through them blocking: its writes do not keep the exchange open (7.2).
    if !exchange.isDispatched && (!exchange.isResumed || exchange.isBlocking) && !exchange.isComplete then exchange.endExchange()

/** An exchange nobody ended within `ServerOptions.RequestTimeout`: 503 if nothing was sent, else the connection closes. */
final class RequestTimeoutException(millis: Int)
    extends HttpStatusException(StatusCodes.ServiceUnavailable, s"the exchange did not end within $millis ms")

/** The framing of a request as its head declares it. */
final case class Framing(
    version: String,
    keepAlive: Boolean,
    chunked: Boolean,
    contentLength: Long,
    expectContinue: Boolean
):
  def hasBody: Boolean = chunked || contentLength > 0

/** The checks of a request head that do not depend on how it was read (RFC 9112, strictly; docs/ARCHITECTURE.md 6.3,
  * 14). The JVM's parser applies them after reading the lines; Node's engine applies them to what `IncomingMessage`
  * exposes, after Node's own parser, so that both engines refuse the same heads wherever they can see the same thing
  * (E-S7). Every refusal is an `HttpStatusException` carrying its status.
  */
object HeadChecks:
  private def values(headers: HeaderMap, name: String): scala.collection.Seq[String] =
    val v = headers.valuesOf(name)
    if v == null then Nil else v
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)
  private val HostChars = "-._~!$&'()*+,;=:[]%"
  private[internal] def isHostChar(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || Ascii.isDigit(c) || HostChars.indexOf(c.toInt) >= 0

  /** Whether `v` has only characters a `Host` field may have. */
  private[http] def isHost(v: String): Boolean = v.forall(isHostChar)

  /** `HTTP/x.y` to the version this server speaks: 1.0 and 1.1; a higher minor of 1 as 1.1 (RFC 9110 2.5); 505 else. */
  def version(v: String): String =
    if v == "HTTP/1.1" || v == "HTTP/1.0" then v
    else if v.length == 8 && v.startsWith("HTTP/") && Ascii.isDigit(v(5)) && v(6) == '.' && Ascii.isDigit(v(7)) then
      if v(5) == '1' then "HTTP/1.1" else throw new HttpStatusException(505, s"HTTP version $v")
    else bad("malformed HTTP version")

  def check(method: String, version: String, headers: HeaderMap, maxHeaders: Int): Framing =
    if !Ascii.isToken(method) then bad("illegal method")
    if headers.valueCount > maxHeaders then throw new HttpStatusException(431, "too many header fields")
    val http11  = version == "HTTP/1.1"
    // Without copies where a header is absent, which is the common case for all but Host (B-S3).
    val te      = values(headers, Headers.TransferEncoding)
    val cl      = values(headers, Headers.ContentLength)
    var chunked = false
    var length  = 0L
    if te.nonEmpty then
      // RFC 9112 6.1: Transfer-Encoding in HTTP/1.0 means faulty framing; 6.3: with Content-Length, refused here.
      if !http11 then bad("Transfer-Encoding in an HTTP/1.0 request")
      if cl.nonEmpty then bad("both Content-Length and Transfer-Encoding")
      val codings = Ascii.list(te).map(Ascii.lower)
      if codings == Seq("chunked") then chunked = true
      else if codings.isEmpty || codings.last != "chunked" || codings.count(_ == "chunked") > 1 then
        bad("chunked must be the final transfer coding, applied once")
      else throw new HttpStatusException(501, s"unsupported transfer coding ${codings.mkString(", ")}")
    else if cl.nonEmpty then
      if cl.size > 1 then bad("more than one Content-Length")
      val s = cl.head
      if s.isEmpty || s.length > 18 || !s.forall(Ascii.isDigit) then bad("malformed Content-Length")
      length = s.toLong

    val hosts = values(headers, Headers.Host)
    if hosts.size > 1 || (http11 && hosts.isEmpty) then bad("an HTTP/1.1 request needs exactly one Host")
    if hosts.exists(h => !h.forall(isHostChar)) then bad("malformed Host")

    var expect = false
    values(headers, Headers.Expect).foreach { e =>
      // RFC 9110 10.1.1: an HTTP/1.0 request's 100-continue is ignored; any other expectation fails.
      if Ascii.lower(Ascii.trimOws(e)) == "100-continue" then expect = http11
      else throw new HttpStatusException(417, s"unsupported expectation '$e'")
    }
    val tokens = Ascii.list(values(headers, Headers.Connection)).map(Ascii.lower)
    // docs/ARCHITECTURE.md 6.2: an HTTP/1.0 request is answered and its connection closed.
    Framing(version, http11 && !tokens.contains("close"), chunked, length, expect)
