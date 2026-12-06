package com.anjunar.scalaee.servlet.s0.servlet

import java.io.{BufferedReader, ByteArrayInputStream, ByteArrayOutputStream, InputStream, InputStreamReader, OutputStream, OutputStreamWriter, PrintWriter}
import java.nio.charset.{Charset, StandardCharsets}

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal
import scala.util.{Failure, Success}

import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection}
import com.anjunar.scalaee.servlet.s0.http.*

/** S0's container (ARCHITECTURE.md 8): a deployment is an `HttpHandler` on the core. */

trait InstanceHandle[T]:
  def instance: T
  def release(): Unit

/** 8.3, Undertow's `InstanceFactory` (K10). */
trait InstanceFactory[T]:
  def create(): InstanceHandle[T]

object InstanceFactory:
  def immediate[T](value: T): InstanceFactory[T] = () =>
    new InstanceHandle[T]:
      def instance: T     = value
      def release(): Unit = ()

  def apply[T](make: () => T): InstanceFactory[T] = () =>
    val value = make()
    new InstanceHandle[T]:
      def instance: T     = value
      def release(): Unit = ()

  /** The default without CDI: Reflection's constructor dispatcher on the public no-argument constructor (8.3). */
  def reflective[T](descriptor: ClassDescriptor[T]): InstanceFactory[T] =
    val constructor = descriptor.constructors.find(_.parameters.isEmpty).getOrElse(
      throw new DeploymentException(Seq(s"W104 ${descriptor.fullName} has no described public no-argument constructor"))
    )
    apply(() => constructor.newInstance())

final case class ServletInfo(
    name: String,
    factory: InstanceFactory[HttpServlet],
    mappings: Seq[String],
    asyncSupported: Boolean = false,
    loadOnStartup: Boolean = false
)

final case class FilterInfo(name: String, factory: InstanceFactory[Filter], asyncSupported: Boolean = false)

final case class FilterMapping(filterName: String, urlPattern: Option[String], servletName: Option[String])

/** 8.1, Undertow's thread set-up actions under a neutral name: an integration wraps every turn of a request. The
  * request is ended inside the turn whose `request.isEnded` is true when `body` returns.
  */
trait RequestSetupAction:
  def turn[T](request: ContainerRequest, first: Boolean)(body: => T): T

final class DeploymentInfo:
  var deploymentName                  = "s0"
  var contextPath                     = ""
  val servlets                        = mutable.ArrayBuffer.empty[ServletInfo]
  val filters                         = mutable.ArrayBuffer.empty[FilterInfo]
  val filterMappings                  = mutable.ArrayBuffer.empty[FilterMapping]
  val requestListeners                = mutable.ArrayBuffer.empty[ServletRequestListener]
  val sessionListeners                = mutable.ArrayBuffer.empty[HttpSessionListener]
  val setupActions                    = mutable.ArrayBuffer.empty[RequestSetupAction]
  var maxEntitySize: Long             = 10L * 1024 * 1024
  var defaultEncoding                 = "UTF-8"
  /** None: buffer where the platform cannot block (7.3); Some(true) forces contract B, Some(false) contract A. */
  var bufferedBody: Option[Boolean]   = None
  var sessionIds: () => String        = () => Platform.sessionId()
  var sessionCookie                   = "JSESSIONID"
  var servletInstanceFactory: Option[ClassDescriptor[?] => InstanceFactory[HttpServlet]] = None

  def addServlet(info: ServletInfo): DeploymentInfo                = { servlets += info; this }
  def addFilter(info: FilterInfo, urlPattern: String): DeploymentInfo =
    filters += info
    filterMappings += FilterMapping(info.name, Some(urlPattern), None)
    this

  /** 8.2: every class of Reflection's registry that carries `@WebServlet` or `@WebFilter`. */
  def discover(packagePrefix: String): DeploymentInfo =
    val registry = Reflection.registry
    registry.annotatedWith[WebServlet].filter(_.fullName.startsWith(packagePrefix)).sortBy(_.fullName).foreach { d =>
      val a       = d.annotation[WebServlet].get
      val factory = servletInstanceFactory match
        case Some(f) => f(d)
        case None    => InstanceFactory.reflective(d.asInstanceOf[ClassDescriptor[HttpServlet]])
      servlets += ServletInfo(d.name, factory, Seq(a.value), a.asyncSupported)
    }
    registry.annotatedWith[WebFilter].filter(_.fullName.startsWith(packagePrefix)).sortBy(_.fullName).foreach { d =>
      val a = d.annotation[WebFilter].get
      addFilter(FilterInfo(d.name, InstanceFactory.reflective(d.asInstanceOf[ClassDescriptor[Filter]]), a.asyncSupported), a.value)
    }
    this

/** 8.4: the rules of Spec 12.1 and 12.2 (K30). */
private final case class Match(servlet: ServletInfo, servletPath: String, pathInfo: Option[String], mapping: HttpServletMapping)

private final class PathMatcher(servlets: Seq[ServletInfo]):
  private val contextRoot = servlets.find(_.mappings.contains(""))
  private val default     = servlets.find(_.mappings.contains("/"))
  private val exact       = servlets.flatMap(s => s.mappings.filter(m => m.startsWith("/") && m != "/" && !m.endsWith("/*")).map(_ -> s)).toMap
  private val prefix      = servlets.flatMap(s => s.mappings.filter(_.endsWith("/*")).map(_.dropRight(2) -> s)).toMap
  private val extension   = servlets.flatMap(s => s.mappings.filter(_.startsWith("*.")).map(_.drop(2) -> s)).toMap

  def apply(rawPath: String): Option[Match] =
    val path = if rawPath.isEmpty then "/" else rawPath
    contextRoot.filter(_ => path == "/").map(s => Match(s, "", Some("/"), HttpServletMapping("", "", s.name, MappingMatch.ContextRoot)))
      .orElse(exact.get(path).map(s => Match(s, path, None, HttpServletMapping(path.drop(1), path, s.name, MappingMatch.Exact))))
      .orElse {
        var candidate = path
        var found: Option[Match] = None
        while found.isEmpty && candidate != null do
          prefix.get(candidate).foreach { s =>
            val info = if path.length > candidate.length then Some(path.substring(candidate.length)) else None
            found = Some(Match(s, candidate, info, HttpServletMapping(info.fold("")(_.drop(1)), candidate + "/*", s.name, MappingMatch.Path)))
          }
          candidate = if candidate.isEmpty then null else candidate.substring(0, math.max(0, candidate.lastIndexOf('/')))
        found
      }
      .orElse {
        val last = path.substring(path.lastIndexOf('/') + 1)
        val dot  = last.lastIndexOf('.')
        if dot < 0 then None
        else
          extension.get(last.substring(dot + 1)).map(s =>
            Match(s, path, None, HttpServletMapping(path.drop(1).dropRight(last.length - dot), "*." + last.substring(dot + 1), s.name, MappingMatch.Extension))
          )
      }
      .orElse(default.map(s => Match(s, path, None, HttpServletMapping("", "/", s.name, MappingMatch.Default))))

  def filterApplies(pattern: String, path: String): Boolean =
    if pattern == "/*" then true
    else if pattern.endsWith("/*") then path == pattern.dropRight(2) || path.startsWith(pattern.dropRight(1))
    else if pattern.startsWith("*.") then path.endsWith(pattern.drop(1))
    else pattern == path

final class DeploymentManager(val info: DeploymentInfo):
  private var deployed                = false
  private val filterHandles           = mutable.LinkedHashMap.empty[String, InstanceHandle[Filter]]
  private val servletHandles          = mutable.LinkedHashMap.empty[String, InstanceHandle[HttpServlet]]
  private var matcher: PathMatcher    = null
  val sessions                        = new SessionManager(this)
  val context: ServletContext = new ServletContext:
    private val attributes = mutable.HashMap.empty[String, Any]
    def contextPath: String                         = info.contextPath
    def getAttribute(name: String): Option[Any]     = attributes.get(name)
    def setAttribute(name: String, value: Any): Unit = attributes.update(name, value)

  /** Builds and validates (8.2); problems are collected and thrown together, each with a code. */
  def deploy(): Unit =
    val problems = mutable.ArrayBuffer.empty[String]
    val seen     = mutable.HashMap.empty[String, String]
    for s <- info.servlets; m <- s.mappings do
      val legal = m.isEmpty || m == "/" || (m.startsWith("/") && (m.indexOf('*') < 0 || (m.endsWith("/*") && m.indexOf('*') == m.length - 1))) ||
        (m.startsWith("*.") && m.indexOf('/') < 0 && m.lastIndexOf('*') == 0)
      if !legal then problems += s"W103 servlet ${s.name}: illegal url-pattern '$m'"
      seen.get(m) match
        case Some(other) => problems += s"W101 url-pattern '$m' is mapped to servlets $other and ${s.name} (Spec 12.2)"
        case None        => seen.update(m, s.name)
    for fm <- info.filterMappings do
      if !info.filters.exists(_.name == fm.filterName) then problems += s"W102 filter mapping names an unknown filter ${fm.filterName}"
      fm.servletName.foreach(n => if !info.servlets.exists(_.name == n) then problems += s"W102 filter ${fm.filterName} is mapped to an unknown servlet $n")
    if problems.nonEmpty then throw new DeploymentException(problems.toSeq)
    matcher = new PathMatcher(info.servlets.toSeq)
    deployed = true

  def start(): HttpHandler =
    if !deployed then throw new IllegalStateException("deploy() first")
    info.filters.foreach { f =>
      val h = f.factory.create()
      h.instance.init()
      filterHandles.update(f.name, h)
    }
    info.servlets.filter(_.loadOnStartup).foreach(servlet)
    new ServletInitialHandler(this)

  def stop(): Unit =
    servletHandles.valuesIterator.foreach(h => { h.instance.destroy(); h.release() })
    filterHandles.valuesIterator.foreach(h => { h.instance.destroy(); h.release() })
    servletHandles.clear()
    filterHandles.clear()
    sessions.invalidateAll()

  private[servlet] def pathMatcher: PathMatcher = matcher

  private[servlet] def servlet(s: ServletInfo): HttpServlet =
    synchronized {
      servletHandles.getOrElseUpdate(s.name, {
        val h = s.factory.create()
        h.instance.init(new ServletConfig:
          def servletName: String            = s.name
          def servletContext: ServletContext = context
        )
        h
      }).instance
    }

  private[servlet] def filtersFor(path: String, servlet: ServletInfo): Seq[(FilterInfo, Filter)] =
    info.filterMappings.toSeq.filter(fm => fm.urlPattern.exists(p => matcher.filterApplies(p, path)) || fm.servletName.contains(servlet.name))
      .map(fm => info.filters.find(_.name == fm.filterName).get).distinct
      .map(f => f -> filterHandles(f.name).instance)

  /** Wraps one turn in every set-up action, outermost first. */
  private[servlet] def turn[T](request: ContainerRequest, first: Boolean)(body: => T): T =
    def wrap(actions: List[RequestSetupAction]): T = actions match
      case Nil       => body
      case a :: rest => a.turn(request, first)(wrap(rest))
    val previous = request.turnOwner
    request.turnOwner = Thread.currentThread()
    try wrap(info.setupActions.toList)
    finally request.turnOwner = previous

/** 8.1: match, build request and response, run the filter chain and the servlet; contract B where the platform cannot
  * block (7.3).
  */
private final class ServletInitialHandler(manager: DeploymentManager) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    manager.pathMatcher(exchange.relativePath) match
      case None => Handlers.notFound.handleRequest(exchange)
      case Some(m) =>
        exchange.maxEntitySize = math.min(exchange.maxEntitySize, manager.info.maxEntitySize)
        val buffered = manager.info.bufferedBody.getOrElse(!exchange.canBlock)
        val hasBody  = exchange.requestContentLength.exists(_ > 0) || exchange.requestHeaders.contains("Transfer-Encoding")
        exchange.dispatch()
        if buffered && hasBody then
          exchange.requestReceiver.receiveFullBytes(bytes => run(exchange, m, Some(bytes)), _ => ())
        else run(exchange, m, if buffered then Some(Array.emptyByteArray) else None)

  private def run(exchange: HttpServerExchange, m: Match, body: Option[Array[Byte]]): Unit =
    val request  = new ContainerRequest(exchange, manager, m.servlet, m.servletPath, m.pathInfo, m.mapping, body)
    val response = request.response
    val chain    = manager.filtersFor(exchange.relativePath, m.servlet)
    request.asyncSupported = m.servlet.asyncSupported && chain.forall(_._1.asyncSupported)
    manager.turn(request, first = true) {
      manager.info.requestListeners.foreach(_.requestInitialized(request))
      try
        val servlet = manager.servlet(m.servlet)
        def proceed(rest: List[Filter]): FilterChain = (req, res) =>
          rest match
            case Nil       => servlet.service(req, res)
            case f :: tail => f.doFilter(req, res, proceed(tail))
        proceed(chain.map(_._2).toList).doFilter(request, response)
      catch case NonFatal(t) => request.failed(t)
      if !request.isAsyncStarted then request.end()
    }

/** One request of the container: the request and its response, its async context and its notes for integrations. */
final class ContainerRequest private[servlet] (
    val exchange: HttpServerExchange,
    val manager: DeploymentManager,
    val servletInfo: ServletInfo,
    val servletPath: String,
    val pathInfo: Option[String],
    val httpServletMapping: HttpServletMapping,
    body: Option[Array[Byte]]
) extends HttpServletRequest:
  val response                          = new ContainerResponse(exchange, this)
  /** Integrations keep their per-request state here (CDI's snapshot, 12.2). */
  val notes                             = mutable.HashMap.empty[String, Any]
  private val attributes                = mutable.LinkedHashMap.empty[String, Any]
  private var ended                     = false
  private var async: Option[ContainerAsync] = None
  private var stream: Option[InputStream] = None
  private var formCache: Option[Seq[(String, String)]] = None
  private var partsCache: Option[Seq[Part]] = None
  private var session: Option[ManagedSession] = None
  private var sessionLooked             = false
  private[servlet] var asyncSupported   = false
  /** The thread running a turn of this request, if any (experiment 5: `complete()` from elsewhere needs a turn). */
  @volatile private[servlet] var turnOwner: Thread = null
  private[servlet] def inTurn: Boolean = turnOwner eq Thread.currentThread()

  def method: String                    = exchange.requestMethod
  def requestURI: String                = exchange.requestURI.takeWhile(_ != '?')
  def contextPath: String               = manager.info.contextPath
  def queryString: Option[String]       = Option(exchange.queryString).filter(_.nonEmpty)
  def getHeader(name: String)           = exchange.requestHeaders.get(name)
  def getHeaders(name: String)          = exchange.requestHeaders.getAll(name)
  def headerNames: Seq[String]          = exchange.requestHeaders.names
  def contentType: Option[String]       = getHeader("Content-Type")
  def contentLength: Long               = exchange.requestContentLength.getOrElse(-1L)
  def isSecure: Boolean                 = exchange.connection.secure
  def remoteAddr: String                = exchange.sourceAddress
  def isBodyBuffered: Boolean           = body.isDefined
  def isEnded: Boolean                  = ended
  def isAsyncStarted: Boolean           = async.isDefined
  def isAsyncSupported: Boolean         = asyncSupported
  def cookies: Seq[(String, String)]    = getHeaders("Cookie").flatMap(Cookie.parseHeader)

  /** The client's charset, else the deployment's default; None only where neither is set (MATERIAL.md K34). */
  def characterEncoding: Option[String] =
    contentType.flatMap(ct => ct.split(';').map(_.trim).find(p => Ascii.lower(p).startsWith("charset=")).map(_.drop(8).trim.stripPrefix("\"").stripSuffix("\"")))
      .orElse(Option(manager.info.defaultEncoding))
  private def charset: Charset = Charset.forName(characterEncoding.getOrElse("ISO-8859-1"))

  def inputStream: InputStream = stream.getOrElse {
    val s = body match
      case Some(bytes) => new ByteArrayInputStream(bytes)
      case None        => exchange.startBlocking().inputStream
    stream = Some(s)
    s
  }
  def reader: BufferedReader = new BufferedReader(new InputStreamReader(inputStream, charset))

  private def allBodyBytes(): Array[Byte] = body.getOrElse(inputStream.readAllBytes())

  private def form: Seq[(String, String)] = formCache.getOrElse {
    val fromBody =
      if contentType.exists(ct => Ascii.lower(ct).startsWith("application/x-www-form-urlencoded")) then
        UrlCoding.parseQuery(new String(allBodyBytes(), StandardCharsets.US_ASCII))
      else Nil
    val all = exchange.queryParameters ++ fromBody
    formCache = Some(all)
    all
  }
  def getParameter(name: String): Option[String]      = form.find(_._1 == name).map(_._2)
  def getParameterValues(name: String): Seq[String]   = form.filter(_._1 == name).map(_._2)
  def parameterNames: Seq[String]                     = form.map(_._1).distinct

  def parts: Seq[Part] = partsCache.getOrElse {
    val ct = contentType.getOrElse("")
    if !Ascii.lower(ct).startsWith("multipart/form-data") then throw new ServletException("not a multipart request")
    val boundary = ct.split(';').map(_.trim).find(p => Ascii.lower(p).startsWith("boundary=")).map(_.drop(9).stripPrefix("\"").stripSuffix("\""))
      .getOrElse(throw new ServletException("multipart request without boundary"))
    val ps = Multipart.parse(allBodyBytes(), boundary)
    partsCache = Some(ps)
    ps
  }
  def getPart(name: String): Option[Part] = parts.find(_.name == name)

  def getAttribute(name: String): Option[Any]      = attributes.get(name)
  def setAttribute(name: String, value: Any): Unit = attributes.update(name, value)

  // -- sessions (9) ---------------------------------------------------------------------------------------------------

  private def lookup(): Option[ManagedSession] =
    if !sessionLooked then
      sessionLooked = true
      session = cookies.filter(_._1 == manager.info.sessionCookie).iterator.map(_._2).flatMap(manager.sessions.find).nextOption()
      session.foreach(_.touch())
    session.filter(_.isValid)

  def getSession(create: Boolean): Option[HttpSession] =
    lookup().orElse {
      if !create then None
      else
        if response.isCommitted then throw new IllegalStateException("cannot create a session after the response was committed")
        val s = manager.sessions.create()
        session = Some(s)
        setSessionCookie(s.id)
        session
    }
  def getSession(): HttpSession = getSession(true).get
  def currentSession: Option[ManagedSession] = lookup()

  def changeSessionId(): String =
    val s = lookup().getOrElse(throw new IllegalStateException("no session"))
    manager.sessions.changeId(s)
    setSessionCookie(s.id)
    s.id

  private def setSessionCookie(id: String): Unit =
    exchange.responseCookies.update(manager.info.sessionCookie,
      Cookie(manager.info.sessionCookie, id, path = Some(if contextPath.isEmpty then "/" else contextPath), httpOnly = true,
        sameSite = Some("Lax"), secure = isSecure))

  // -- asynchronous processing (10) -----------------------------------------------------------------------------------

  def startAsync(): AsyncContext =
    if !asyncSupported then
      throw new IllegalStateException(s"startAsync: a filter or the servlet ${servletInfo.name} does not support asynchronous processing")
    if async.isDefined then throw new IllegalStateException("startAsync called twice")
    val a = new ContainerAsync(this)
    async = Some(a)
    a

  private[servlet] def failed(t: Throwable): Unit =
    exchange.errorListener(exchange, t)
    // Through sendError, not the writer: the servlet may hold the output stream (found in experiment 1, where the
    // writer's ISE escaped and the failure was reported twice).
    // A malformed or oversized body read by the servlet keeps its status (400, 413), as in the core.
    val code = t match
      case s: HttpStatusException => s.status
      case _                      => 500
    if !response.isCommitted then response.sendError(code, StatusCodes.reason(code))

  /** Ends the request: listeners, the response, the exchange. Called inside a turn. */
  private[servlet] def end(): Unit =
    if !ended then
      ended = true
      manager.info.requestListeners.reverseIterator.foreach(_.requestDestroyed(this))
      response.finish()

private final class ContainerAsync(request: ContainerRequest) extends AsyncContext:
  private val listeners = mutable.ArrayBuffer.empty[AsyncListener]
  private var done      = false

  def addListener(listener: AsyncListener): Unit = listeners += listener

  /** Ends the request in a turn of its own when called from outside one (another thread, a timer): the set-up actions
    * then wrap the end, so that what an integration binds is there for the listeners and is released once
    * (experiment 5).
    */
  def complete(): Unit =
    if request.inTurn then completeNow()
    else request.exchange.execute(request.manager.turn(request, first = false)(completeNow()))

  private def completeNow(): Unit =
    if !done then
      done = true
      listeners.foreach(_.onComplete())
      request.end()

  def completeWith(result: Future[Unit]): Unit =
    result.onComplete { r =>
      request.exchange.execute {
        request.manager.turn(request, first = false) {
          r match
            case Success(_) => ()
            case Failure(t) =>
              listeners.foreach(_.onError(t))
              request.failed(t)
          complete()
        }
      }
    }(using ExecutionContext.parasitic)

  def start(body: => Unit): Unit =
    request.exchange.execute {
      request.manager.turn(request, first = false) {
        try body
        catch
          case NonFatal(t) =>
            request.failed(t)
            complete()
      }
    }

/** 8.8: buffers up to `bufferSize`, commits on overflow, on `flushBuffer` or at the end; a `Content-Length` when the
  * whole body fits the buffer.
  */
final class ContainerResponse private[servlet] (exchange: HttpServerExchange, request: ContainerRequest) extends HttpServletResponse:
  private val bufferSize                = 8192
  private val buffer                    = new ByteArrayOutputStream()
  private var encoding: Option[String]  = None
  private var printWriter: Option[PrintWriter] = None
  private var output: Option[OutputStream] = None
  private var errorSent                 = false

  def status: Int                       = exchange.statusCode
  def status_=(code: Int): Unit         = if !isCommitted then exchange.statusCode = code
  def setHeader(name: String, value: String): Unit = if !isCommitted then exchange.responseHeaders.put(name, value)
  def addHeader(name: String, value: String): Unit = if !isCommitted then exchange.responseHeaders.add(name, value)
  def getHeader(name: String): Option[String]      = exchange.responseHeaders.get(name)
  def contentType: Option[String]       = getHeader("Content-Type")
  def contentType_=(value: String): Unit =
    val withCharset =
      if Ascii.lower(value).contains("charset=") || !Ascii.lower(value).startsWith("text/") && !Ascii.lower(value).contains("json") then value
      else s"$value; charset=$characterEncoding"
    setHeader("Content-Type", withCharset)
  def characterEncoding: String         = encoding.getOrElse(request.manager.info.defaultEncoding)
  def characterEncoding_=(value: String): Unit = if printWriter.isEmpty then encoding = Some(value)
  def isCommitted: Boolean              = exchange.isResponseStarted
  def addCookie(cookie: Cookie): Unit   = exchange.responseCookies.update(cookie.name, cookie)

  def outputStream: OutputStream =
    if printWriter.isDefined then throw new IllegalStateException("getWriter() was called before getOutputStream()")
    output.getOrElse {
      val o = new OutputStream:
        def write(b: Int): Unit = if !errorSent then { buffer.write(b); overflow() }
        override def write(b: Array[Byte], off: Int, len: Int): Unit = if !errorSent then { buffer.write(b, off, len); overflow() }
        override def flush(): Unit = if !draining then flushBuffer()
      output = Some(o)
      o
    }

  def writer: PrintWriter =
    printWriter.getOrElse {
      if output.isDefined then throw new IllegalStateException("getOutputStream() was called before getWriter()")
      val o = outputStream
      output = None
      val w = new PrintWriter(new OutputStreamWriter(o, Charset.forName(characterEncoding)), false)
      printWriter = Some(w)
      output = Some(o)
      w
    }

  private var draining = false
  /** Moves what the writer holds into the buffer without sending it: the writer's flush reaches the stream's. */
  private def drainWriter(): Unit =
    draining = true
    try printWriter.foreach(_.flush())
    finally draining = false

  /** Sends whole buffers of `bufferSize` bytes, so that chunk boundaries do not depend on how a platform's writer
    * passes bytes on (the JDK's encoder in 8 kB steps, Scala.js's in 4 kB steps; found in experiment 1).
    */
  private def overflow(): Unit =
    while buffer.size() >= bufferSize do
      val all = buffer.toByteArray
      buffer.reset()
      buffer.write(all, bufferSize, all.length - bufferSize)
      send(java.util.Arrays.copyOf(all, bufferSize))

  private def sendBuffered(): Unit =
    val bytes = buffer.toByteArray
    buffer.reset()
    send(bytes)

  /** Contract A waits until the bytes have left where the platform can block (7.3): on the JVM the write blocks
    * anyway; under JSPI the turn suspends until Node's `drain` (experiment 4). A failed write fails the exchange.
    */
  private def send(bytes: Array[Byte]): Unit =
    if exchange.canBlock then
      exchange.connection.block((done, _) => exchange.responseSender.send(bytes, done, t => { exchange.fail(t); done() }))
    else exchange.responseSender.send(bytes, () => (), t => exchange.fail(t))

  def flushBuffer(): Unit =
    drainWriter()
    sendBuffered()

  def resetBuffer(): Unit =
    if isCommitted then throw new IllegalStateException("resetBuffer after the commit")
    drainWriter()
    buffer.reset()

  def sendError(code: Int, message: String = ""): Unit =
    if isCommitted then throw new IllegalStateException("sendError after the commit")
    resetBuffer()
    exchange.statusCode = code
    if message.nonEmpty then
      exchange.responseHeaders.put("Content-Type", "text/plain; charset=UTF-8")
      val b = message.getBytes(StandardCharsets.UTF_8)
      buffer.write(b, 0, b.length)
    errorSent = true

  def sendRedirect(location: String): Unit =
    if isCommitted then throw new IllegalStateException("sendRedirect after the commit")
    resetBuffer()
    exchange.statusCode = 302
    exchange.responseHeaders.put("Location", location)
    errorSent = true

  private[servlet] def finish(): Unit =
    drainWriter()
    if exchange.isComplete then ()
    else if !isCommitted then exchange.responseSender.send(buffer.toByteArray)
    else
      if buffer.size() > 0 then sendBuffered()
      exchange.endExchange()

// -- sessions (9) ---------------------------------------------------------------------------------------------------------

final class ManagedSession private[servlet] (private var currentId: String, manager: SessionManager) extends HttpSession:
  private val attributes      = mutable.LinkedHashMap.empty[String, Any]
  private var valid           = true
  private var fresh           = true
  private var interval        = 1800
  /** Integrations keep their per-session state here (CDI's `SessionState`, 9.5). */
  val notes                   = mutable.HashMap.empty[String, Any]
  def id: String              = currentId
  private[servlet] def id_=(value: String): Unit = currentId = value
  def isValid: Boolean        = valid
  def isNew: Boolean          = fresh
  private[servlet] def touch(): Unit = fresh = false
  def getAttribute(name: String): Option[Any]      = { check(); attributes.get(name) }
  def setAttribute(name: String, value: Any): Unit = { check(); attributes.update(name, value) }
  def removeAttribute(name: String): Unit          = { check(); attributes.remove(name) }
  def attributeNames: Seq[String]                  = { check(); attributes.keys.toSeq }
  def maxInactiveInterval: Int                     = interval
  def maxInactiveInterval_=(seconds: Int): Unit    = interval = seconds
  def invalidate(): Unit =
    check()
    valid = false
    manager.remove(this)
  private def check(): Unit = if !valid then throw new IllegalStateException(s"session $currentId is invalidated")

/** 9.3: in memory; no expiry timer in S0. */
final class SessionManager private[servlet] (manager: DeploymentManager):
  private val sessions = mutable.HashMap.empty[String, ManagedSession]

  def find(id: String): Option[ManagedSession] = synchronized(sessions.get(id))

  def create(): ManagedSession =
    val s = synchronized {
      val s = new ManagedSession(manager.info.sessionIds(), this)
      sessions.update(s.id, s)
      s
    }
    manager.info.sessionListeners.foreach(_.sessionCreated(s))
    s

  def changeId(s: ManagedSession): Unit =
    val old = s.id
    synchronized {
      sessions.remove(old)
      s.id = manager.info.sessionIds()
      sessions.update(s.id, s)
    }
    manager.info.sessionListeners.foreach(_.sessionIdChanged(s, old))

  private[servlet] def remove(s: ManagedSession): Unit =
    synchronized(sessions.remove(s.id))
    manager.info.sessionListeners.foreach(_.sessionDestroyed(s))

  def invalidateAll(): Unit = synchronized(sessions.values.toSeq).foreach(s => if s.isValid then s.invalidate())

// -- multipart (8.8) ------------------------------------------------------------------------------------------------------

private object Multipart:
  private final class InMemoryPart(val name: String, val submittedFileName: Option[String], val contentType: Option[String], val bytes: Array[Byte]) extends Part:
    def size: Long              = bytes.length.toLong
    def inputStream: InputStream = new ByteArrayInputStream(bytes)

  private def indexOf(hay: Array[Byte], needle: Array[Byte], from: Int): Int =
    var i = from
    val last = hay.length - needle.length
    while i <= last do
      var j = 0
      while j < needle.length && hay(i + j) == needle(j) do j += 1
      if j == needle.length then return i
      i += 1
    -1

  def parse(body: Array[Byte], boundary: String): Seq[Part] =
    val delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1)
    val crlfcrlf  = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)
    val parts     = mutable.ArrayBuffer.empty[Part]
    var at        = indexOf(body, delimiter, 0)
    if at < 0 then throw new ServletException("multipart body without delimiter")
    var done = false
    while !done do
      val afterDelimiter = at + delimiter.length
      if afterDelimiter + 1 < body.length && body(afterDelimiter) == '-' && body(afterDelimiter + 1) == '-' then done = true
      else
        val headStart = afterDelimiter + 2
        val headEnd   = indexOf(body, crlfcrlf, headStart)
        if headEnd < 0 then throw new ServletException("multipart part without header end")
        val next = indexOf(body, ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1), headEnd + 4)
        if next < 0 then throw new ServletException("multipart part without closing delimiter")
        val headers = new String(body, headStart, headEnd - headStart, StandardCharsets.UTF_8).split("\r\n").toSeq
        def header(n: String) = headers.find(h => Ascii.lower(h).startsWith(Ascii.lower(n) + ":")).map(h => h.substring(h.indexOf(':') + 1).trim)
        val disposition = header("Content-Disposition").getOrElse(throw new ServletException("part without Content-Disposition"))
        def param(p: String) = disposition.split(';').map(_.trim).find(_.startsWith(p + "=")).map(_.drop(p.length + 1).stripPrefix("\"").stripSuffix("\""))
        parts += new InMemoryPart(param("name").getOrElse(""), param("filename"), header("Content-Type"),
          java.util.Arrays.copyOfRange(body, headEnd + 4, next))
        at = next + 2
    parts.toSeq
