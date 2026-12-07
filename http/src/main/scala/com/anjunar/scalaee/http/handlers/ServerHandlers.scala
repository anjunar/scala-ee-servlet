package com.anjunar.scalaee.http.handlers

import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}

import scala.concurrent.{Future, Promise}

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.{Ascii, Compressor, Platform}

/** Response compression with gzip (docs/ARCHITECTURE.md 5.4), through the platform's deflater: `java.util.zip` on the
  * JVM, `node:zlib` on Node.js. A response is compressed when the client accepts gzip, its status has a body (not
  * 1xx, 204, 206 or 304), it has no `Content-Encoding` yet, its content type is compressible and its declared length,
  * if any, is at least `minimumSize`. A compressible response gets `Vary: Accept-Encoding` whether it is compressed or
  * not; a strong `ETag` of a compressed one becomes weak, since its bytes differ from the uncompressed representation's.
  * `HEAD` is never compressed.
  */
final class EncodingHandler(next: HttpHandler, minimumSize: Long = 256, compressible: String => Boolean = EncodingHandler.textual)
    extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    if exchange.requestMethod != Methods.Head then
      exchange.setResponseTransform(new EncodingHandler.Gzip(
        EncodingHandler.acceptsGzip(exchange.requestHeaders.getAll(Headers.AcceptEncoding)), minimumSize, compressible))
    next.handleRequest(exchange)

object EncodingHandler:
  /** Text, JSON, JavaScript, XML and SVG: what compresses well. */
  val textual: String => Boolean = t =>
    t.startsWith("text/") || t == "application/json" || t == "application/javascript" || t == "application/xml" ||
      t.endsWith("+json") || t.endsWith("+xml") || t == "image/svg+xml"

  /** Whether `Accept-Encoding` admits gzip: `gzip` or `*` with a weight above zero, and gzip not refused by name. */
  def acceptsGzip(values: Seq[String]): Boolean =
    val codings = values.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty).map { c =>
      val parts = c.split(';').map(_.trim)
      val q = parts.drop(1).collectFirst {
        case p if p.length > 2 && Ascii.equalsIgnoreCase(p.substring(0, 2), "q=") => p.substring(2).toDoubleOption.getOrElse(0.0)
      }.getOrElse(1.0)
      Ascii.lower(parts(0)) -> q
    }
    codings.find(_._1 == "gzip") match
      case Some((_, q)) => q > 0
      case None         => codings.exists((c, q) => c == "*" && q > 0)

  private final class Gzip(accepted: Boolean, minimumSize: Long, compressible: String => Boolean) extends BodyTransform:
    private var compressor: Compressor = null

    def begin(exchange: HttpServerExchange, contentLength: Option[Long]): Boolean =
      val h      = exchange.responseHeaders
      val status = exchange.statusCode
      val tpe    = h.get(Headers.ContentType).map(t => Ascii.lower(t.takeWhile(_ != ';').trim))
      val eligible =
        status >= 200 && status != 204 && status != 206 && status != 304 && !h.contains(Headers.ContentEncoding) &&
          tpe.exists(compressible)
      if !eligible then false
      else
        if !h.getAll(Headers.Vary).exists(v => v.split(',').exists(p => Ascii.equalsIgnoreCase(p.trim, Headers.AcceptEncoding) || p.trim == "*")) then
          h.add(Headers.Vary, Headers.AcceptEncoding)
        if !accepted || contentLength.exists(_ < minimumSize) then false
        else
          h.put(Headers.ContentEncoding, "gzip")
          h.get(Headers.ETag).foreach(e => if !e.startsWith("W/") then h.put(Headers.ETag, "W/" + e))
          compressor = Platform.gzip()
          true

    def part(bytes: Array[Byte]): Array[Byte] = if bytes.length == 0 then bytes else compressor.part(bytes)
    def end(): Array[Byte]                    = compressor.end()

/** The client's address and scheme as a trusted proxy saw them (5.4): from `Forwarded` (RFC 7239), else from
  * `X-Forwarded-For`, `-Proto`, `-Host` and `-Port`, into `sourceAddress`, `requestScheme` and `Host`. Only when the
  * connection's peer is trusted; trusting is explicit and by address. Of a list, the **last** element counts, the one
  * the trusted proxy itself appended; the ones before it are the client's to write and are not believed. A value that
  * is no address (`unknown`, an obfuscated `_name`) leaves the address as it is.
  */
final class ProxyPeerAddressHandler(next: HttpHandler, trusted: SocketAddress => Boolean) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    if trusted(exchange.sourceAddress) then ProxyPeerAddressHandler.apply(exchange)
    next.handleRequest(exchange)

object ProxyPeerAddressHandler:
  /** Trusts the peers with these addresses (`127.0.0.1`, `::1`, …). */
  def trusting(addresses: String*): SocketAddress => Boolean =
    val set = addresses.toSet
    a => set.contains(a.host)

  private def last(values: Seq[String]): Option[String] =
    values.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty).lastOption

  private def unquote(s: String): String = if s.length >= 2 && s.head == '"' && s.last == '"' then s.substring(1, s.length - 1) else s

  /** `host`, `[v6]`, `host:port` or `[v6]:port`; `None` for `unknown`, `_obfuscated` and what is malformed. */
  private[handlers] def node(value: String, defaultPort: Int): Option[SocketAddress] =
    val v = unquote(value.trim)
    if v.isEmpty || Ascii.equalsIgnoreCase(v, "unknown") || v.startsWith("_") then None
    else if v.startsWith("[") then
      val close = v.indexOf(']')
      if close < 0 then None
      else
        val host = v.substring(1, close)
        val rest = v.substring(close + 1)
        if rest.isEmpty then Some(SocketAddress(host, defaultPort))
        else if rest.startsWith(":") then rest.substring(1).toIntOption.filter(p => p > 0 && p < 65536).map(SocketAddress(host, _))
        else None
    else
      val colon = v.indexOf(':')
      if colon < 0 then Some(SocketAddress(v, defaultPort))
      else if v.indexOf(':', colon + 1) >= 0 then Some(SocketAddress(v, defaultPort)) // an IPv6 address without brackets
      else v.substring(colon + 1).toIntOption.filter(p => p > 0 && p < 65536).map(SocketAddress(v.substring(0, colon), _))

  private def scheme(s: String): Option[String] =
    val l = Ascii.lower(unquote(s.trim))
    if l == "http" || l == "https" then Some(l) else None

  private def apply(exchange: HttpServerExchange): Unit =
    val h = exchange.requestHeaders
    last(h.getAll(Headers.Forwarded)) match
      case Some(element) =>
        val pairs = element.split(';').flatMap { p =>
          val eq = p.indexOf('=')
          if eq <= 0 then None else Some(Ascii.lower(p.substring(0, eq).trim) -> p.substring(eq + 1).trim)
        }.toMap
        pairs.get("proto").flatMap(scheme).foreach(exchange.requestScheme = _)
        pairs.get("for").flatMap(node(_, 0)).foreach(exchange.sourceAddress = _)
        pairs.get("host").map(unquote).filter(_.nonEmpty).foreach(v => h.put(Headers.Host, v))
      case None =>
        last(h.getAll(Headers.XForwardedProto)).flatMap(scheme).foreach(exchange.requestScheme = _)
        val port = last(h.getAll("X-Forwarded-Port")).flatMap(_.toIntOption).filter(p => p > 0 && p < 65536)
        last(h.getAll(Headers.XForwardedFor)).flatMap(node(_, port.getOrElse(0))).foreach(exchange.sourceAddress = _)
        last(h.getAll(Headers.XForwardedHost)).foreach { host =>
          h.put(Headers.Host, port.fold(host)(p => if host.contains(':') && !host.endsWith("]") then host else s"$host:$p"))
        }

/** Graceful shutdown (5.4, 5.5): while it is shut down, new exchanges are refused with 503 and `Connection: close`;
  * `awaitShutdown` completes when the exchanges that were running have ended. `start` opens it again. Put it first
  * in the chain, call `shutdown()`, wait for `awaitShutdown`, then `server.stop()`.
  */
final class GracefulShutdownHandler(next: HttpHandler) extends HttpHandler:
  private val active  = new AtomicInteger
  private val stopped = new AtomicReference[Option[Promise[Unit]]](None)

  def handleRequest(exchange: HttpServerExchange): Unit =
    active.incrementAndGet()
    if stopped.get.isDefined then
      done()
      exchange.statusCode = StatusCodes.ServiceUnavailable
      exchange.responseHeaders.put(Headers.Connection, "close")
      exchange.endExchange()
    else
      exchange.addExchangeCompleteListener(_ => done())
      next.handleRequest(exchange)

  private def done(): Unit =
    if active.decrementAndGet() == 0 then stopped.get.foreach(_.trySuccess(()))

  /** Refuses new exchanges from now on. */
  def shutdown(): Unit =
    val p = Promise[Unit]()
    if stopped.compareAndSet(None, Some(p)) && active.get == 0 then p.trySuccess(())

  /** Completes when every exchange running at `shutdown` has ended; fails if `shutdown` was not called. */
  def awaitShutdown: Future[Unit] =
    stopped.get.fold(Future.failed(new IllegalStateException("shutdown() was not called")))(_.future)

  /** The number of exchanges running now. */
  def activeExchanges: Int = active.get

  /** Accepts exchanges again. */
  def start(): Unit = stopped.set(None)
