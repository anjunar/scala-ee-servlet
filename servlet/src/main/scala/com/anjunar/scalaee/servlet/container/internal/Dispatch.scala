package com.anjunar.scalaee.servlet.container.internal

import java.nio.charset.StandardCharsets.UTF_8

import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{AttachmentKey, HttpHandler, HttpServerExchange, HttpStatusException}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** Runs a filter chain and then the servlet (Spec 6.2.1). One object per invocation; `doFilter` moves along it. */
private[container] final class ChainRun(filters: Array[FilterEntry], servlet: ServletEntry) extends FilterChain:
  private var position = 0
  def doFilter(request: ServletRequest, response: ServletResponse): Unit =
    if position < filters.length then
      val f = filters(position)
      position += 1
      f.filter.doFilter(request, response, this)
    else
      servlet.unavailable match
        case Some((404, message)) => throw new UnavailableException(message)
        case Some((503, message)) => throw new UnavailableException(message, 60)
        case Some((_, message))   => throw new ServletException(message)
        case None                 => servlet.servlet.service(request, response)

/** Path utilities of dispatch: dot segments, relative paths, the query of a dispatcher's path. */
private[container] object Paths:
  /** Removes `.` and `..` segments (RFC 3986 5.2.4); `None` if the path leaves the root. */
  def normalise(path: String): Option[String] =
    val out = scala.collection.mutable.ArrayBuffer.empty[String]
    var ok  = true
    val segments = path.split("/", -1).drop(1)
    segments.foreach {
      case "."  => ()
      case ".." => if out.isEmpty then ok = false else out.remove(out.length - 1)
      case s    => out += s
    }
    val trailing = segments.lastOption.exists(s => s == "." || s == "..")
    if !ok then None else Some("/" + out.mkString("/") + (if trailing && out.nonEmpty then "/" else ""))

  /** The target of a redirect that adds the slash a context root or a directory lacks: the path as the client sent it,
    * with one slash in front. A `Location` that starts with two names another host (the core's `Redirects`).
    */
  def withSlash(requestURI: String): String =
    val rest = requestURI.dropWhile(_ == '/')
    if rest.isEmpty then "/" else "/" + rest + "/"

  private def hex(c: Char): Int =
    if c >= '0' && c <= '9' then c - '0'
    else if c >= 'a' && c <= 'f' then c - 'a' + 10
    else if c >= 'A' && c <= 'F' then c - 'A' + 10
    else -1

  /** Percent-decoding as UTF-8, `+` as a space; a malformed escape is kept as it is. */
  def decode(s: String): String =
    if s.indexOf('%') < 0 && s.indexOf('+') < 0 then s
    else
      val out = new java.io.ByteArrayOutputStream(s.length)
      var i   = 0
      while i < s.length do
        val c = s.charAt(i)
        if c == '+' then { out.write(' '); i += 1 }
        else if c == '%' && i + 2 < s.length && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0 then
          out.write(hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2)))
          i += 3
        else
          val b = c.toString.getBytes(UTF_8)
          out.write(b, 0, b.length)
          i += 1
      new String(out.toByteArray, UTF_8)

  /** The parameters of a query, in order, decoded. */
  def parseQuery(query: String): Seq[(String, String)] =
    if query.isEmpty then Nil
    else
      query.split('&').toSeq.filter(_.nonEmpty).map { p =>
        val eq = p.indexOf('=')
        if eq < 0 then decode(p) -> "" else decode(p.substring(0, eq)) -> decode(p.substring(eq + 1))
      }

  /** New parameters first, then the old ones (Spec 9.1.1). */
  def merge(query: Option[String], old: Map[String, Seq[String]]): Map[String, Seq[String]] =
    query match
      case None => old
      case Some(q) =>
        val fresh = scala.collection.mutable.LinkedHashMap.empty[String, Seq[String]]
        parseQuery(q).foreach((k, v) => fresh.update(k, fresh.getOrElse(k, Nil) :+ v))
        val merged = scala.collection.mutable.LinkedHashMap.empty[String, Seq[String]]
        fresh.foreach((k, v) => merged.update(k, v ++ old.getOrElse(k, Nil)))
        old.foreach((k, v) => if !merged.contains(k) then merged.update(k, v))
        merged.toMap

/** A request seen through a forward, an include or an error dispatch (Spec 9.3, 9.4, 10.9): the paths and the
  * dispatcher type of the dispatch, the parameters of its query first, and the attributes the specification defines.
  */
private[container] final class DispatchedRequest(
    wrapped: HttpServletRequest,
    kind: DispatcherType,
    target: Option[(Matched, String)],
    query: Option[String],
    extra: Map[String, Any],
    manager: DeploymentManager
) extends HttpServletRequestWrapper(wrapped):
  private val changesPath =
    target.isDefined && (kind == DispatcherType.Forward || kind == DispatcherType.Error || kind == DispatcherType.Async)
  private var params: Map[String, Seq[String]] = null

  override def dispatcherType: DispatcherType = kind
  override def requestURI: String = target match
    case Some((_, path)) if changesPath => manager.info.contextPath + path
    case _                              => super.requestURI
  override def requestURL: String =
    if !changesPath then super.requestURL
    else
      val base = super.requestURL
      base.substring(0, base.length - super.requestURI.length) + requestURI
  override def servletPath: String = target match
    case Some((m, _)) if changesPath => m.servletPath
    case _                           => super.servletPath
  override def pathInfo: Option[String] = target match
    case Some((m, _)) if changesPath => m.pathInfo
    case _                           => super.pathInfo
  override def queryString: Option[String] =
    if changesPath && (kind == DispatcherType.Forward || kind == DispatcherType.Async) && query.isDefined then query else super.queryString
  override def httpServletMapping: HttpServletMapping = target match
    case Some((m, _)) if changesPath => m.mapping
    case _                           => super.httpServletMapping

  override def parameterMap: Map[String, Seq[String]] =
    if params == null then params = Paths.merge(query, super.parameterMap)
    params
  override def getParameter(name: String): Option[String]    = parameterMap.get(name).flatMap(_.headOption)
  override def getParameterValues(name: String): Seq[String] = parameterMap.getOrElse(name, Nil)
  override def parameterNames: Seq[String]                   = parameterMap.keys.toSeq

  override def getAttribute(name: String): Option[Any] = extra.get(name).orElse(super.getAttribute(name))
  override def attributeNames: Seq[String]             = (extra.keys.toSeq ++ super.attributeNames).distinct

  override def getRequestDispatcher(path: String): Option[RequestDispatcher] =
    Dispatcher.relative(manager, servletPath + pathInfo.getOrElse(""), path)

/** An included servlet cannot change the status or the headers: those calls are ignored (Spec 9.3). */
private[container] final class IncludeResponse(wrapped: HttpServletResponse) extends HttpServletResponseWrapper(wrapped):
  override def status_=(code: Int): Unit                              = ()
  override def setHeader(name: String, value: String): Unit           = ()
  override def addHeader(name: String, value: String): Unit           = ()
  override def setIntHeader(name: String, value: Int): Unit           = ()
  override def addIntHeader(name: String, value: Int): Unit           = ()
  override def setDateHeader(name: String, epochMillis: Long): Unit   = ()
  override def addDateHeader(name: String, epochMillis: Long): Unit   = ()
  override def addCookie(cookie: com.anjunar.scalaee.http.Cookie): Unit = ()
  override def contentType_=(value: String): Unit                     = ()
  override def characterEncoding_=(encoding: String): Unit            = ()
  override def contentLength_=(length: Long): Unit                    = ()
  override def locale_=(tag: LanguageTag): Unit                       = ()
  override def bufferSize_=(size: Int): Unit                          = ()
  override def reset(): Unit                                          = ()
  override def sendError(code: Int, message: String): Unit            = ()
  override def sendError(code: Int): Unit                             = ()
  override def sendRedirect(location: String, code: Int, clearBuffer: Boolean): Unit = ()
  override def sendRedirect(location: String): Unit                   = ()
  override def sendRedirect(location: String, code: Int): Unit        = ()
  override def sendRedirect(location: String, clearBuffer: Boolean): Unit = ()

/** A dispatcher to a path or to a named servlet (Spec ch. 9; 8.7). */
private[container] final class Dispatcher(manager: DeploymentManager, target: Dispatcher.Target) extends RequestDispatcher:
  import Dispatcher.Target

  private def base(request: ServletRequest): ContainerRequest = request match
    case c: ContainerRequest       => c
    case w: ServletRequestWrapper  => base(w.request)
    case _ => throw new IllegalArgumentException("a dispatch needs the container's request or a wrapper of it (Spec 9.2)")

  private def http(request: ServletRequest): HttpServletRequest = request match
    case h: HttpServletRequest => h
    case _ => throw new IllegalArgumentException("this container dispatches HTTP requests only")

  private def httpResponse(response: ServletResponse): HttpServletResponse = response match
    case h: HttpServletResponse => h
    case _ => throw new IllegalArgumentException("this container dispatches HTTP responses only")

  def forward(request: ServletRequest, response: ServletResponse): Unit =
    val origin = base(request)
    if response.isCommitted then throw new IllegalStateException("forward after the response was committed (Spec 9.4)")
    response.resetBuffer()
    val rq = http(request)
    val wrapped = target match
      case Target.ToPath(m, path, query) =>
        val extra =
          if rq.getAttribute(RequestDispatcher.ForwardRequestUri).isDefined then Map.empty[String, Any]
          else
            Map[String, Any](
              RequestDispatcher.ForwardRequestUri  -> rq.requestURI,
              RequestDispatcher.ForwardContextPath -> rq.contextPath,
              RequestDispatcher.ForwardServletPath -> rq.servletPath,
              RequestDispatcher.ForwardMapping     -> rq.httpServletMapping
            ) ++ rq.pathInfo.map(RequestDispatcher.ForwardPathInfo -> _) ++ rq.queryString.map(RequestDispatcher.ForwardQueryString -> _)
        new DispatchedRequest(rq, DispatcherType.Forward, Some(m -> path), query, extra, manager)
      case Target.Named(_) => new DispatchedRequest(rq, DispatcherType.Forward, None, None, Map.empty, manager)
    run(origin, wrapped, response, DispatcherType.Forward)
    origin.response.closeOutput()

  def include(request: ServletRequest, response: ServletResponse): Unit =
    val origin = base(request)
    val rq = http(request)
    val wrapped = target match
      case Target.ToPath(m, path, query) =>
        val extra = Map[String, Any](
          RequestDispatcher.IncludeRequestUri  -> (manager.info.contextPath + path),
          RequestDispatcher.IncludeContextPath -> manager.info.contextPath,
          RequestDispatcher.IncludeServletPath -> m.servletPath,
          RequestDispatcher.IncludeMapping     -> m.mapping
        ) ++ m.pathInfo.map(RequestDispatcher.IncludePathInfo -> _) ++ query.map(RequestDispatcher.IncludeQueryString -> _)
        new DispatchedRequest(rq, DispatcherType.Include, Some(m -> path), query, extra, manager)
      case Target.Named(_) => new DispatchedRequest(rq, DispatcherType.Include, None, None, Map.empty, manager)
    run(origin, wrapped, new IncludeResponse(httpResponse(response)), DispatcherType.Include)

  /** While the target runs, it is the servlet whose multipart configuration reads the request's parts (Spec 3.2). */
  private def run(origin: ContainerRequest, request: ServletRequest, response: ServletResponse, kind: DispatcherType): Unit =
    val mapping = manager.runtime.mapping
    val before  = origin.dispatchServlet
    try
      target match
        case Target.ToPath(m, _, _) =>
          origin.dispatchServlet = m.servlet
          new ChainRun(m.chain(kind), m.servlet).doFilter(request, response)
        case Target.Named(s) =>
          origin.dispatchServlet = s
          new ChainRun(mapping.namedChain(s, kind), s).doFilter(request, response)
    finally origin.dispatchServlet = before

private[container] object Dispatcher:
  enum Target:
    case ToPath(matched: Matched, path: String, query: Option[String])
    case Named(servlet: ServletEntry)

  /** A dispatcher for a path relative to the context root, with an optional query; `None` if the path leaves it. */
  def forPath(manager: DeploymentManager, pathAndQuery: String): Option[RequestDispatcher] =
    val runtime = manager.runtimeOrNull
    if runtime == null then None
    else
      val q     = pathAndQuery.indexOf('?')
      val raw   = if q < 0 then pathAndQuery else pathAndQuery.substring(0, q)
      val query = if q < 0 then None else Some(pathAndQuery.substring(q + 1))
      Paths.normalise(raw).map { path =>
        new Dispatcher(manager, Target.ToPath(runtime.mapping(path), path, query))
      }

  /** Resolves `path` against the directory of `current` when it does not start with `/` (Spec 9.1). */
  def relative(manager: DeploymentManager, current: String, path: String): Option[RequestDispatcher] =
    if path == null then None
    else if path.startsWith("/") then forPath(manager, path)
    else
      val dir = current.substring(0, current.lastIndexOf('/') + 1)
      forPath(manager, (if dir.isEmpty then "/" else dir) + path)

  /** The `Location` of a redirect (Spec 5.4): a URL with a scheme or a network path stays; a path relative to the
    * request is resolved against its directory; dot segments are removed.
    */
  def redirectLocation(requestURI: String, location: String): String =
    val colon = location.indexOf(':')
    val slash = location.indexOf('/')
    if location.startsWith("//") || (colon > 0 && (slash < 0 || colon < slash)) then location
    else
      val (path, rest) =
        val cut = location.indexWhere(c => c == '?' || c == '#')
        if cut < 0 then (location, "") else (location.substring(0, cut), location.substring(cut))
      val absolute =
        if path.startsWith("/") then path
        else if path.isEmpty then requestURI
        else requestURI.substring(0, requestURI.lastIndexOf('/') + 1) + path
      Paths.normalise(absolute).getOrElse("/") + rest

/** Error pages (8.7, Spec 10.9): an exception or a status mapped to a location, dispatched with the `Error` type; without
  * a page, a short plain answer.
  */
private[container] object ErrorPages:
  /** The cause a `ServletException` wraps, through every level. */
  def rootCause(t: Throwable): Throwable = t match
    case s: ServletException if s.getCause != null && !s.isInstanceOf[UnavailableException] => rootCause(s.getCause)
    case other                                                                             => other

  def statusFor(t: Throwable): Int = rootCause(t) match
    case u: UnavailableException => if u.isPermanent then 404 else 503
    case h: HttpStatusException  => h.status
    case s: HasStatus            => s.status
    case _                       => 500

  private def pageFor(pages: Seq[ErrorPage], t: Throwable): Option[ErrorPage] =
    var c: Class[?] = t.getClass
    var found: Option[ErrorPage] = None
    while found.isEmpty && c != null do
      val k = c
      found = pages.find(_.exceptionType.exists(_ == k))
      c = c.getSuperclass
    found

  /** Answers a failure or a pending `sendError` of `request` (8.7). Called once, when the servlet has returned. */
  def complete(manager: DeploymentManager, request: ContainerRequest, failure: Option[Throwable]): Unit =
    val response = request.response
    val exchange = request.exchange
    failure match
      case Some(t) =>
        // `fail` reports to the error listener itself.
        if exchange.isResponseStarted then exchange.fail(t)
        else
          exchange.reportError(t)
          dispatch(manager, request, statusFor(t), Some(t), "")
      case None =>
        response.pendingError.foreach((code, message) => dispatch(manager, request, code, None, message))

  private def dispatch(manager: DeploymentManager, request: ContainerRequest, code: Int, failure: Option[Throwable], message: String): Unit =
    val response = request.response
    val pages    = manager.info.errorPages.toSeq
    val page     = failure.flatMap(t => pageFor(pages, t).orElse(pageFor(pages, rootCause(t))))
      .orElse(pages.find(_.code.contains(code)))
      .orElse(pages.find(p => p.code.isEmpty && p.exceptionType.isEmpty))
    page match
      case None => response.writeDefaultError(code, message)
      case Some(p) =>
        val path    = Paths.normalise(p.location).getOrElse("/")
        val matched = manager.runtime.mapping(path)
        response.beginErrorPage()
        request.exchange.statusCode = code
        val cause = failure.map(rootCause)
        val extra = Map[String, Any](
          RequestDispatcher.ErrorStatusCode  -> code,
          RequestDispatcher.ErrorMessage     -> failure.fold(message)(t => Option(t.getMessage).getOrElse("")),
          RequestDispatcher.ErrorRequestUri  -> request.requestURI,
          RequestDispatcher.ErrorServletName -> request.matched.servlet.name,
          RequestDispatcher.ErrorMethod      -> request.method
        ) ++ cause.map(RequestDispatcher.ErrorException -> _) ++ cause.map(c => RequestDispatcher.ErrorExceptionType -> c.getClass) ++
          request.queryString.map(RequestDispatcher.ErrorQueryString -> _)
        val wrapped = new DispatchedRequest(request, DispatcherType.Error, Some(matched -> path), None, extra, manager)
        try new ChainRun(matched.chain(DispatcherType.Error), matched.servlet).doFilter(wrapped, response)
        catch
          case NonFatal(t) =>
            if request.exchange.isResponseStarted then request.exchange.fail(t)
            else
              request.exchange.reportError(t)
              response.writeDefaultError(code, "")
        // A page that called sendError itself gets the plain answer: error pages are not chained.
        response.pendingError.foreach((c, m) => response.writeDefaultError(c, m))

/** The entry of a deployment (8.1): maps the path, chooses the contract (7.3), builds the request and the response, and
  * runs the outer wrappers, the listeners, the inner wrappers and the filter chain inside the set-up actions; ends the
  * request with its error page.
  */
private[container] final class ServletInitialHandler(manager: DeploymentManager, next: HttpHandler) extends HttpHandler:
  private val info = manager.info

  def handleRequest(exchange: HttpServerExchange): Unit =
    val relative = exchange.relativePath
    if relative.isEmpty && info.contextPath.nonEmpty then
      exchange.statusCode = 302
      exchange.responseHeaders.put("Location", Paths.withSlash(exchange.requestURI) + (if exchange.queryString.isEmpty then "" else "?" + exchange.queryString))
      exchange.endExchange()
    else
      val matched   = manager.runtime.mapping(if relative.isEmpty then "/" else relative)
      val servlet   = matched.servlet.info
      if servlet.streaming && !exchange.canBlock then
        exchange.fail(new IllegalStateException(
          s"servlet ${servlet.name} is @Streaming and needs contract A, which this exchange cannot give (docs/ARCHITECTURE.md 7.3; on WebAssembly, ServerOptions.DirectStyle gives it)"))
      else
        val buffered = !servlet.streaming && servlet.bufferRequestBody.orElse(info.bufferRequestBodies).getOrElse(!exchange.canBlock)
        // A limit that a handler in front set for this request stays: the Anjunar stack raises it for media uploads
        // (A-S1). Otherwise the deployment's and the server's both apply.
        if !exchange.maxEntitySizeSet then exchange.maxEntitySize = math.min(exchange.maxEntitySize, info.maxEntitySize)
        val hasBody = exchange.requestContentLength.exists(_ > 0) || exchange.requestHeaders.contains("Transfer-Encoding")
        if buffered && hasBody then
          exchange.dispatch()
          exchange.requestReceiver.receiveFullBytes(bytes => run(exchange, matched, Some(bytes)), t => exchange.fail(t))
        else run(exchange, matched, if buffered then Some(Array.emptyByteArray) else None)

  private def run(exchange: HttpServerExchange, matched: Matched, body: Option[Array[Byte]]): Unit =
    val request  = new ContainerRequest(exchange, manager, matched, body)
    request.asyncSupported = matched.servlet.info.asyncSupported && matched.chain(DispatcherType.Request).forall(_.info.asyncSupported)
    exchange.putAttachment(ServletInitialHandler.Key, request)
    // The request ends when this turn does, unless it went asynchronous (RequestLife, 10.1).
    request.life.turn(first = true) {
      manager.runtime.sessions.begin(exchange)
      next.handleRequest(exchange)
    }

private[container] object ServletInitialHandler:
  val Key: AttachmentKey[ContainerRequest] = AttachmentKey[ContainerRequest]("scala-ee-servlet.request")

  private def current(exchange: HttpServerExchange): ContainerRequest =
    exchange.getAttachment(Key).getOrElse(throw new IllegalStateException("no servlet request on this exchange"))

  /** After the outer wrappers: the request listeners (8.1). */
  def listeners(manager: DeploymentManager, next: HttpHandler): HttpHandler = exchange =>
    val request = current(exchange)
    val ls      = manager.runtime.listeners.requestListeners
    if ls.nonEmpty then
      val event = new ServletRequestEvent(manager.servletContext, request)
      request.initialised = true
      ls.foreach(_.requestInitialized(event))
    next.handleRequest(exchange)

  /** After the inner wrappers: the filter chain and the servlet. */
  val chain: HttpHandler = exchange =>
    val request = current(exchange)
    new ChainRun(request.matched.chain(DispatcherType.Request), request.matched.servlet).doFilter(request, request.response)
