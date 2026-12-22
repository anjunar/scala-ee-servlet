package com.anjunar.scalaee.http.handlers

import scala.collection.mutable

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.{Ascii, Redirects, UrlCoding}

/** Longest prefix or exact path to a handler; sets `relativePath` (docs/ARCHITECTURE.md 5.4, Undertow's `PathHandler`).
  * Paths are matched against the decoded, normalised path. Built before the server starts; not changed while it runs.
  */
final class PathHandler(default: HttpHandler = ResponseCodeHandler.NotFound) extends HttpHandler:
  private val exact    = mutable.LinkedHashMap.empty[String, HttpHandler]
  private var prefixes = Vector.empty[(String, HttpHandler)]

  def addExactPath(path: String, handler: HttpHandler): PathHandler =
    exact.update(PathHandler.clean(path), handler)
    this

  /** `/api` matches `/api` and `/api/…`, not `/apix`; `/` matches everything. */
  def addPrefixPath(prefix: String, handler: HttpHandler): PathHandler =
    val p = PathHandler.clean(prefix)
    prefixes = (prefixes.filterNot(_._1 == p) :+ (p -> handler)).sortBy(-_._1.length)
    this

  def removePrefixPath(prefix: String): PathHandler =
    prefixes = prefixes.filterNot(_._1 == PathHandler.clean(prefix))
    this

  def handleRequest(exchange: HttpServerExchange): Unit =
    val path = exchange.relativePath
    exact.get(path) match
      case Some(h) =>
        exchange.relativePath = ""
        h.handleRequest(exchange)
      case None =>
        var i     = 0
        var found = false
        while !found && i < prefixes.length do
          val (p, h) = prefixes(i)
          if p == "/" || path == p || (path.startsWith(p) && path.charAt(p.length) == '/') then
            found = true
            exchange.relativePath = if p == "/" then path else path.substring(p.length)
            h.handleRequest(exchange)
          i += 1
        if !found then default.handleRequest(exchange)

object PathHandler:
  private def clean(p: String): String =
    val s = if p.startsWith("/") then p else "/" + p
    if s.length > 1 && s.endsWith("/") then s.dropRight(1) else s

/** Method and path template to a handler (5.4), for small services without servlets. A template is literal segments
  * and `{name}` segments; a final `*` takes the rest. The values are in the `RoutingHandler.Parameters` attachment.
  * No route for the path: the fallback (404); a route for the path but not the method: 405 with `Allow`.
  */
final class RoutingHandler(fallback: HttpHandler = ResponseCodeHandler.NotFound) extends HttpHandler:
  private final case class Route(method: String, segments: Vector[String], rest: Boolean, handler: HttpHandler)
  private var routes = Vector.empty[Route]

  def add(method: String, template: String, handler: HttpHandler): RoutingHandler =
    val segs = template.split('/').toVector.filter(_.nonEmpty)
    val rest = segs.lastOption.contains("*")
    routes = routes :+ Route(method, if rest then segs.dropRight(1) else segs, rest, handler)
    this

  def get(template: String, handler: HttpHandler): RoutingHandler    = add(Methods.Get, template, handler)
  def post(template: String, handler: HttpHandler): RoutingHandler   = add(Methods.Post, template, handler)
  def put(template: String, handler: HttpHandler): RoutingHandler    = add(Methods.Put, template, handler)
  def delete(template: String, handler: HttpHandler): RoutingHandler = add(Methods.Delete, template, handler)

  private def matches(r: Route, path: Vector[String]): Option[Map[String, String]] =
    if path.length < r.segments.length || (!r.rest && path.length != r.segments.length) then None
    else
      val b  = Map.newBuilder[String, String]
      var ok = true
      var i  = 0
      while ok && i < r.segments.length do
        val s = r.segments(i)
        if s.startsWith("{") && s.endsWith("}") then b += s.substring(1, s.length - 1) -> path(i)
        else ok = s == path(i)
        i += 1
      if r.rest then b += "*" -> path.drop(r.segments.length).mkString("/")
      if ok then Some(b.result()) else None

  def handleRequest(exchange: HttpServerExchange): Unit =
    val path    = exchange.relativePath.split('/').toVector.filter(_.nonEmpty)
    val method  = exchange.requestMethod
    val matched = routes.flatMap(r => matches(r, path).map(r -> _))
    val chosen  = matched.find(_._1.method == method).orElse(
      if method == Methods.Head then matched.find(_._1.method == Methods.Get) else None
    )
    chosen match
      case Some((r, params)) =>
        exchange.putAttachment(RoutingHandler.Parameters, params)
        r.handler.handleRequest(exchange)
      case None if matched.nonEmpty =>
        val allowed = matched.map(_._1.method).distinct
        exchange.statusCode = StatusCodes.MethodNotAllowed
        exchange.responseHeaders.put(Headers.Allow, (if allowed.contains(Methods.Get) then allowed :+ Methods.Head else allowed).distinct.mkString(", "))
        exchange.endExchange()
      case None => fallback.handleRequest(exchange)

object RoutingHandler:
  val Parameters: AttachmentKey[Map[String, String]] = AttachmentKey("routing-parameters")

/** Answers with a status and no body (Undertow's `ResponseCodeHandler`). */
final class ResponseCodeHandler(code: Int) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    exchange.statusCode = code
    exchange.endExchange()

object ResponseCodeHandler:
  val NotFound: HttpHandler           = new ResponseCodeHandler(StatusCodes.NotFound)
  val Forbidden: HttpHandler          = new ResponseCodeHandler(StatusCodes.Forbidden)
  val MethodNotAllowed: HttpHandler   = new ResponseCodeHandler(StatusCodes.MethodNotAllowed)
  val ServiceUnavailable: HttpHandler = new ResponseCodeHandler(StatusCodes.ServiceUnavailable)

/** Redirects to `location`; `${path}` and `${query}` in it are replaced by the request's relative path and query (the
  * two exchange attributes Undertow's `RedirectHandler` is mostly used with). 302 by default.
  */
final class RedirectHandler(location: String, code: Int = StatusCodes.Found) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    val path   = exchange.relativePath.split("/", -1).map(UrlCoding.encode).mkString("/")
    val target = location.replace("${path}", path).replace("${query}", exchange.queryString)
    exchange.statusCode = code
    exchange.responseHeaders.put(Headers.Location, target)
    exchange.endExchange()

/** Content types by file extension. */
object MimeMappings:
  val defaults: Map[String, String] = Map(
    "html"  -> "text/html; charset=UTF-8",
    "htm"   -> "text/html; charset=UTF-8",
    "css"   -> "text/css; charset=UTF-8",
    "js"    -> "text/javascript; charset=UTF-8",
    "mjs"   -> "text/javascript; charset=UTF-8",
    "json"  -> "application/json",
    "map"   -> "application/json",
    "txt"   -> "text/plain; charset=UTF-8",
    "xml"   -> "application/xml",
    "svg"   -> "image/svg+xml",
    "png"   -> "image/png",
    "jpg"   -> "image/jpeg",
    "jpeg"  -> "image/jpeg",
    "gif"   -> "image/gif",
    "webp"  -> "image/webp",
    "avif"  -> "image/avif",
    "ico"   -> "image/x-icon",
    "woff"  -> "font/woff",
    "woff2" -> "font/woff2",
    "ttf"   -> "font/ttf",
    "wasm"  -> "application/wasm",
    "pdf"   -> "application/pdf",
    "zip"   -> "application/zip",
    "mp4"   -> "video/mp4",
    "webm"  -> "video/webm",
    "mp3"   -> "audio/mpeg"
  )

  def forName(name: String, mappings: Map[String, String] = defaults): String =
    val dot = name.lastIndexOf('.')
    if dot < 0 then "application/octet-stream"
    else mappings.getOrElse(Ascii.lower(name.substring(dot + 1)), "application/octet-stream")

/** Static resources (5.4): `ETag` and `Last-Modified`, conditional requests (RFC 9110 13), one byte range (RFC 9110
  * 14; a request for several ranges gets the whole resource, which the RFC allows), content types by extension, welcome
  * files for a directory, no directory listing (403). Only `GET` and `HEAD`; other methods get 405.
  */
final class ResourceHandler(
    manager: ResourceManager,
    next: HttpHandler = ResponseCodeHandler.NotFound,
    welcomeFiles: Seq[String] = Seq("index.html"),
    mimeMappings: Map[String, String] = MimeMappings.defaults,
    /** Seconds for `Cache-Control: max-age`; `None` sets no `Cache-Control`. */
    cacheSeconds: Option[Int] = None
) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    val method = exchange.requestMethod
    if method != Methods.Get && method != Methods.Head then
      exchange.statusCode = StatusCodes.MethodNotAllowed
      exchange.responseHeaders.put(Headers.Allow, "GET, HEAD")
      exchange.endExchange()
    else
      val path = if exchange.relativePath.isEmpty then "/" else exchange.relativePath
      manager.getResource(path) match
        case None => next.handleRequest(exchange)
        case Some(r) if r.isDirectory =>
          if !path.endsWith("/") then
            val q = if exchange.queryString.isEmpty then "" else "?" + exchange.queryString
            exchange.statusCode = StatusCodes.Found
            exchange.responseHeaders.put(Headers.Location, Redirects.withSlash(exchange.requestURI) + q)
            exchange.endExchange()
          else
            welcomeFiles.iterator.map(w => manager.getResource(path + w)).collectFirst { case Some(w) if !w.isDirectory => w } match
              case Some(w) => serve(exchange, w)
              case None =>
                exchange.statusCode = StatusCodes.Forbidden
                exchange.endExchange()
        case Some(r) => serve(exchange, r)

  /** Answers with `r`, or with the one of its `encodings` the client prefers: validators, the conditional requests, one
    * range, the content type. Each coding is a representation of its own, with its own `ETag` and length; a range counts
    * the bytes that are sent. Public for a caller that found the resource itself (the servlet container's default
    * servlet, 8.4).
    */
  def serve(exchange: HttpServerExchange, r: Resource): Unit =
    val h         = exchange.requestHeaders
    val encodings = r.encodings
    val coding    = ContentCodings.preferred(h.getAll(Headers.AcceptEncoding), encodings.map(_._1))
    val sent      = coding.flatMap(c => encodings.collectFirst { case (`c`, encoded) => encoded }).getOrElse(r)
    val etag      = sent.eTag
    val modified  = sent.lastModified.map(m => m - m % 1000)
    val length    = sent.contentLength
    val out       = exchange.responseHeaders
    if encodings.nonEmpty then ContentCodings.vary(out)
    etag.foreach(out.put(Headers.ETag, _))
    modified.foreach(m => out.put(Headers.LastModified, HttpDate.format(m)))
    out.put(Headers.AcceptRanges, "bytes")
    cacheSeconds.foreach(s => out.put(Headers.CacheControl, s"max-age=$s"))

    def matchesAny(values: Seq[String], weak: Boolean): Boolean =
      val tags = Ascii.list(values)
      tags.contains("*") && etag.nonEmpty || etag.exists { e =>
        tags.exists(t => t == e || (weak && t.startsWith("W/") && t.substring(2) == e))
      }

    // RFC 9110 13.2.2: If-Match, If-Unmodified-Since, If-None-Match, If-Modified-Since, then Range.
    if h.contains(Headers.IfMatch) && !matchesAny(h.getAll(Headers.IfMatch), weak = false) then done(exchange, StatusCodes.PreconditionFailed)
    else if !h.contains(Headers.IfMatch) && h.get(Headers.IfUnmodifiedSince).flatMap(HttpDate.parse).exists(d => modified.exists(_ > d)) then
      done(exchange, StatusCodes.PreconditionFailed)
    else if h.contains(Headers.IfNoneMatch) && matchesAny(h.getAll(Headers.IfNoneMatch), weak = true) then
      done(exchange, StatusCodes.NotModified)
    else if !h.contains(Headers.IfNoneMatch) && h.get(Headers.IfModifiedSince).flatMap(HttpDate.parse).exists(d => modified.exists(_ <= d)) then
      done(exchange, StatusCodes.NotModified)
    else
      out.put(Headers.ContentType, MimeMappings.forName(r.name, mimeMappings))
      coding.foreach(out.put(Headers.ContentEncoding, _))
      val ifRangeHolds = h.get(Headers.IfRange) match
        case None => true
        case Some(v) if v.startsWith("\"") => etag.contains(v)
        case Some(v) => HttpDate.parse(v).exists(d => modified.contains(d))
      ResourceHandler.range(h.getAll(Headers.Range), length) match
        case Some(Right((from, to))) if ifRangeHolds =>
          exchange.statusCode = StatusCodes.PartialContent
          out.put(Headers.ContentRange, s"bytes $from-$to/$length")
          exchange.responseSender.send(sent, from, to - from + 1)
        case Some(Left(())) if ifRangeHolds =>
          out.remove(Headers.ContentType)
          out.remove(Headers.ContentEncoding)
          out.put(Headers.ContentRange, s"bytes */$length")
          done(exchange, StatusCodes.RangeNotSatisfiable)
        case _ => exchange.responseSender.send(sent)

  private def done(exchange: HttpServerExchange, status: Int): Unit =
    exchange.statusCode = status
    exchange.endExchange()

object ResourceHandler:
  /** One range of a `Range` header against `length`: `Some(Right(from, to))` inclusive, `Some(Left(()))` if it cannot
    * be satisfied, `None` to send the whole resource (no header, another unit, several ranges, or a malformed one).
    */
  def range(values: Seq[String], length: Long): Option[Either[Unit, (Long, Long)]] =
    if values.size != 1 then None
    else
      val v = Ascii.trimOws(values.head)
      if !v.startsWith("bytes=") || v.indexOf(',') >= 0 then None
      else
        val spec = Ascii.trimOws(v.substring(6))
        val dash = spec.indexOf('-')
        if dash < 0 then None
        else
          val a = spec.substring(0, dash)
          val b = spec.substring(dash + 1)
          def num(s: String): Option[Long] = if s.nonEmpty && s.length <= 18 && s.forall(Ascii.isDigit) then Some(s.toLong) else None
          if a.isEmpty then
            num(b) match
              case Some(0L) => Some(Left(()))
              case Some(n)  => if length == 0 then Some(Left(())) else Some(Right((math.max(0L, length - n), length - 1)))
              case None     => None
          else
            (num(a), if b.isEmpty then Some(Long.MaxValue) else num(b)) match
              case (Some(from), Some(to)) if from <= to =>
                if from >= length then Some(Left(())) else Some(Right((from, math.min(to, length - 1))))
              case _ => None
