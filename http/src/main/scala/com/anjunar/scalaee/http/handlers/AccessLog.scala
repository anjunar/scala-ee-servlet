package com.anjunar.scalaee.http.handlers

import com.anjunar.scalaee.http.*

/** Where the lines of an access log go (Undertow's `AccessLogReceiver`): a logger, a file, the console. Called once per
  * request, when its exchange completes, on the exchange's execution: on Node.js it must not block, on the JVM it
  * should not block for long. A function `String => Unit` converts to it. The core brings none: console output is the
  * application's (the forbidden-API scan of 4.2 keeps it out of shared code).
  */
trait AccessLogReceiver:
  def logMessage(message: String): Unit

/** A line per request (1.1; the Anjunar stack audit's A-S3), after Undertow's `AccessLogHandler` and Apache's log
  * formats: written when the exchange completes (ended, aborted or upgraded), with the final status, the bytes of the
  * body and the time the request took. Put it outermost, so that it sees every request:
  * `builder.wrapHandler(next => new AccessLogHandler(next, line => logger.info(line)))`. `pattern` is
  * `AccessLogHandler.Combined` (the default), `AccessLogHandler.Common`, the words `common` and `combined` as
  * Undertow takes them, or a pattern of these:
  *
  * | | |
  * |---|---|
  * | `%h`, `%a` | the client's address, as `sourceAddress` has it (no name lookup; `ProxyPeerAddressHandler` sets it) |
  * | `%A`, `%p` | the server's address and port |
  * | `%v` | the host the request named (`hostName`) |
  * | `%m`, `%U`, `%q`, `%H` | the method, the path as sent, `?` and the query (or nothing), the protocol |
  * | `%r` | the request line, `%m %U%q %H` |
  * | `%s` | the status |
  * | `%b`, `%B` | the bytes of the body handed to the engine (`responseBytesSent`), after gzip; `-` or `0` for none |
  * | `%D`, `%T` | the time from the request to its completion: milliseconds (as Undertow's; Apache's `%D` counts microseconds), whole seconds |
  * | `%t` | the time of the request, `[08/Dec/2026:17:45:12 +0000]`, in UTC |
  * | `%u` | the user `user` names, `-` for none; `%l` is always `-` |
  * | `%{i,Name}`, `%{o,Name}`, `%{c,Name}` | a request header, a response header, a request cookie; `-` if absent |
  * | `%%` | `%` |
  *
  * Values from the request are written with `"` and `\` escaped and every character outside printable ASCII as
  * `\xNN` (`\uNNNN` above 0xFF), so that a request cannot forge a line or a field.
  *
  * Undertow's long forms (`%{REQUEST_LINE}`), its `%I` (thread) and `%S` (session) are not taken. A pattern with an
  * unknown or unfinished `%` token throws `IllegalArgumentException` when the handler is made.
  *
  * @param user the user of an exchange, for `%u`; the core knows none. A servlet deployment's, as its authentication
  *             mechanism set it: `x => x.getAttachment(Authentication.Key).map(_.principal.name)`
  */
final class AccessLogHandler(
    next: HttpHandler,
    receiver: AccessLogReceiver,
    pattern: String = AccessLogHandler.Combined,
    user: HttpServerExchange => Option[String] = _ => None
) extends HttpHandler:
  private val parts = AccessLogHandler.parse(pattern)

  def handleRequest(exchange: HttpServerExchange): Unit =
    val started = exchange.scheduler.now()
    exchange.addExchangeCompleteListener(x => receiver.logMessage(AccessLogHandler.line(parts, x, started, x.scheduler.now(), user)))
    next.handleRequest(exchange)

object AccessLogHandler:
  /** Apache's and Undertow's common log format. */
  val Common: String = "%h %l %u %t \"%r\" %s %b"
  /** The common format with the referrer and the user agent. */
  val Combined: String = Common + " \"%{i,Referer}\" \"%{i,User-Agent}\""

  private val Tokens = "aAbBDhHlmpqrsTtuUv"

  private[handlers] sealed trait Part
  private final case class Text(text: String)               extends Part
  private final case class Token(token: Char)               extends Part
  private final case class Named(kind: Char, name: String) extends Part

  private[handlers] def parse(pattern: String): Vector[Part] =
    val p = pattern match
      case "common"   => Common
      case "combined" => Combined
      case other      => other
    def bad(why: String): Nothing = throw new IllegalArgumentException(s"access log pattern '$pattern': $why")
    val parts = Vector.newBuilder[Part]
    val text  = new java.lang.StringBuilder
    def flush(): Unit = if text.length > 0 then { parts += Text(text.toString); text.setLength(0) }
    var i = 0
    while i < p.length do
      val c = p.charAt(i)
      if c != '%' then
        text.append(c)
        i += 1
      else if i + 1 >= p.length then bad("it ends with %")
      else
        val t = p.charAt(i + 1)
        if t == '%' then
          text.append('%')
          i += 2
        else if t == '{' then
          val close = p.indexOf('}', i + 2)
          if close < 0 then bad("a %{ without }")
          val inner = p.substring(i + 2, close)
          if inner.length < 3 || inner.charAt(1) != ',' || !"ioc".contains(inner.charAt(0)) then
            bad(s"%{$inner} is not %{i,Name}, %{o,Name} or %{c,Name}")
          flush()
          parts += Named(inner.charAt(0), inner.substring(2))
          i = close + 1
        else if Tokens.indexOf(t) >= 0 then
          flush()
          parts += Token(t)
          i += 2
        else bad(s"unknown token %$t")
    flush()
    parts.result()

  private[handlers] def line(parts: Vector[Part], x: HttpServerExchange, started: Long, ended: Long,
                             user: HttpServerExchange => Option[String]): String =
    val b = new java.lang.StringBuilder(160)
    def value(v: Option[String]): Unit = v.fold(b.append('-'))(s => escape(b, s))
    def query(): Unit = if x.queryString.nonEmpty then { b.append('?'); escape(b, x.queryString) }
    parts.foreach {
      case Text(t) => b.append(t)
      case Named(kind, name) =>
        kind match
          case 'i' => value(x.requestHeaders.get(name))
          case 'o' => value(x.responseHeaders.get(name))
          case _   => value(x.requestCookie(name))
      case Token(t) =>
        t match
          case 'a' | 'h' => escape(b, x.sourceAddress.host)
          case 'A'       => escape(b, x.destinationAddress.host)
          case 'p'       => b.append(x.destinationAddress.port)
          case 'v'       => escape(b, x.hostName)
          case 'm'       => escape(b, x.requestMethod)
          case 'U'       => escape(b, x.requestURI)
          case 'q'       => query()
          case 'H'       => escape(b, x.protocol)
          case 'r'       =>
            escape(b, x.requestMethod)
            b.append(' ')
            escape(b, x.requestURI)
            query()
            b.append(' ')
            escape(b, x.protocol)
          case 's' => b.append(x.statusCode)
          case 'b' => if x.responseBytesSent == 0 then b.append('-') else b.append(x.responseBytesSent)
          case 'B' => b.append(x.responseBytesSent)
          case 'D' => b.append(math.max(0L, ended - started))
          case 'T' => b.append(math.max(0L, ended - started) / 1000)
          case 't' => b.append(HttpDate.accessLog(started))
          case 'u' => value(user(x))
          case _   => b.append('-') // 'l'
    }
    b.toString

  /** `s` with `"` and `\` escaped and every character outside printable ASCII as `\xNN` (`\uNNNN` above 0xFF). */
  private def escape(b: java.lang.StringBuilder, s: String): Unit =
    var i = 0
    while i < s.length do
      val c = s.charAt(i)
      if c == '"' || c == '\\' then b.append('\\').append(c)
      else if c >= 0x20 && c < 0x7f then b.append(c)
      else if c <= 0xff then b.append("\\x").append(Hex(c >> 4)).append(Hex(c & 0xf))
      else b.append("\\u").append(Hex(c >> 12)).append(Hex((c >> 8) & 0xf)).append(Hex((c >> 4) & 0xf)).append(Hex(c & 0xf))
      i += 1

  private val Hex = "0123456789abcdef".toCharArray
