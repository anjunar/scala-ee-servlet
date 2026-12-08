package com.anjunar.scalaee.servlet.container.internal

import java.io.{BufferedReader, ByteArrayInputStream, InputStream, InputStreamReader, OutputStreamWriter, PrintWriter}
import java.nio.charset.Charset

import scala.collection.mutable

import com.anjunar.scalaee.http.{Cookie, HttpDate, HttpServerExchange, UpgradedConnection}
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

private[container] object Text:
  def lower(s: String): String = s.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)

  /** The pieces between semicolons, as `String.split` gives them (no empty pieces at the end), without the regular
    * expression that `split` compiles on every call on Scala.js: this runs for every response (B-S3).
    */
  private def pieces(value: String): Seq[String] =
    val out  = mutable.ArrayBuffer.empty[String]
    var from = 0
    var at   = value.indexOf(';')
    while at >= 0 do
      out += value.substring(from, at)
      from = at + 1
      at = value.indexOf(';', from)
    out += value.substring(from)
    while out.length > 1 && out.last.isEmpty do out.remove(out.length - 1)
    if out.length == 1 && out.head.isEmpty && value.nonEmpty then out.clear()
    out.toSeq

  private def isCharset(piece: String): Boolean = lower(piece).startsWith("charset=")

  /** The value of a `charset` parameter of a media type, unquoted. */
  def charsetOf(contentType: String): Option[String] =
    if contentType.indexOf(';') < 0 then None
    else
      pieces(contentType).iterator.drop(1).map(_.trim).find(isCharset)
        .map(_.substring(8).trim.stripPrefix("\"").stripSuffix("\"")).filter(_.nonEmpty)

  /** The media type without its `charset` parameter; other parameters are kept. */
  def withoutCharset(contentType: String): String =
    if contentType.indexOf(';') < 0 then
      val one = contentType.trim
      if one.length >= 8 && isCharset(one) then "" else one
    else pieces(contentType).iterator.map(_.trim).filterNot(isCharset).mkString(";")

  /** The media type of a `Content-Type` or the disposition of a `Content-Disposition`: lower case, without parameters. */
  def mediaType(value: String): String =
    val semicolon = value.indexOf(';')
    lower((if semicolon < 0 then value else value.substring(0, semicolon)).trim)

  /** The parameters of a header value after its first `;`, names in lower case; a quoted value is unquoted, and of
    * the backslash escapes only `\"` and `\\` are read, so that a Windows path in a file name stays what it is.
    */
  def parameters(value: String): Seq[(String, String)] =
    val out = mutable.ArrayBuffer.empty[(String, String)]
    val n   = value.length
    var i   = value.indexOf(';')
    while i >= 0 && i < n do
      i += 1
      val start = i
      while i < n && value.charAt(i) != '=' && value.charAt(i) != ';' do i += 1
      val name = lower(value.substring(start, i).trim)
      if i < n && value.charAt(i) == '=' then
        i += 1
        if i < n && value.charAt(i) == '"' then
          i += 1
          val b = new java.lang.StringBuilder
          while i < n && value.charAt(i) != '"' do
            if value.charAt(i) == '\\' && i + 1 < n && (value.charAt(i + 1) == '"' || value.charAt(i + 1) == '\\') then
              b.append(value.charAt(i + 1))
              i += 2
            else
              b.append(value.charAt(i))
              i += 1
          while i < n && value.charAt(i) != ';' do i += 1
          out += name -> b.toString
        else
          val from = i
          while i < n && value.charAt(i) != ';' do i += 1
          out += name -> value.substring(from, i).trim
      else if name.nonEmpty then out += name -> ""
    out.toSeq

  def checkCharset(name: String): Charset =
    try Charset.forName(name)
    catch case _: IllegalArgumentException => throw new java.io.UnsupportedEncodingException(name)

/** The body of a request: the bytes read before the servlet ran (contract B), or the core's blocking stream
  * (contract A, 7.3), opened at the first read.
  *
  * With a `ReadListener` (Servlet 6.1's non-blocking I/O, docs/ARCHITECTURE.md 10.3; asynchronous requests only) the
  * bytes come in parts instead: contract B's body as one part, contract A's through the core's receiver, paused while a
  * part waits to be read and resumed when `isReady` finds none. `onDataAvailable` runs when a part arrives that the
  * listener waits for (the first, and each after `isReady` returned false), `onAllDataRead` once the last byte is read
  * and the body ended; every call is a turn of the request. `read` never blocks then: without a part it throws
  * `IllegalStateException`.
  */
private final class BodyStream(request: ContainerRequest, buffered: Array[Byte]) extends ServletInputStream:
  private var in: InputStream = null
  private var finished        = false
  // The listener mode.
  private var listener: ReadListener = null
  private val parts                  = mutable.Queue.empty[Array[Byte]]
  private var at                     = 0
  private var ended                  = false
  /** The listener waits for a part: the first, or one after `isReady` returned false. */
  private var waiting                = true
  private var allRead                = false

  private def input: InputStream =
    if in == null then
      in = if buffered != null then new ByteArrayInputStream(buffered) else request.exchange.startBlocking().inputStream
    in

  private def hasData: Boolean = parts.nonEmpty

  def read(): Int =
    if listener != null then
      val one = new Array[Byte](1)
      if read(one, 0, 1) < 0 then -1 else one(0) & 0xff
    else
      val b = input.read()
      if b < 0 then finished = true
      b

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if listener != null then
      if len == 0 then 0
      else if hasData then
        val part = parts.head
        val n    = math.min(len, part.length - at)
        System.arraycopy(part, at, b, off, n)
        at += n
        if at == part.length then
          parts.dequeue()
          at = 0
        n
      else if ended then
        finished = true
        -1
      else throw new IllegalStateException("read while isReady is false (non-blocking I/O)")
    else
      val n = input.read(b, off, len)
      if n < 0 then finished = true
      n

  override def available(): Int =
    if listener != null then (if hasData then parts.head.length - at else 0)
    else input.available()

  def isFinished: Boolean = if listener != null then ended && !hasData else finished

  def isReady: Boolean =
    if listener == null || hasData || ended then true
    else
      if !waiting then
        waiting = true
        request.exchange.requestReceiver.resume()
      false

  def setReadListener(l: ReadListener): Unit =
    if l == null then throw new NullPointerException("setReadListener(null)")
    if !request.life.isStarted then
      throw new IllegalStateException("setReadListener: the request is not asynchronous (non-blocking I/O)")
    if listener != null then throw new IllegalStateException("setReadListener was already called (non-blocking I/O)")
    if in != null then throw new IllegalStateException("setReadListener after the body was read")
    listener = l
    if buffered != null then
      if buffered.nonEmpty then parts.enqueue(buffered)
      ended = true
      arrived()
    else
      val receiver = request.exchange.requestReceiver
      receiver.receivePartialBytes(
        (part, last) =>
          if last then ended = true
          else
            receiver.pause()
            if part.nonEmpty then parts.enqueue(part)
          arrived()
        ,
        t => request.life.later(l.onError(t))
      )

  /** A part or the end arrived: a turn for the listener if it waits for one. */
  private def arrived(): Unit =
    if waiting && (hasData || ended) then
      waiting = false
      request.life.later(callListener())

  private def callListener(): Unit =
    try
      if hasData then listener.onDataAvailable()
      if ended && !hasData && !allRead then
        allRead = true
        listener.onAllDataRead()
    catch case scala.util.control.NonFatal(t) => listener.onError(t)

/** One request of the container (docs/ARCHITECTURE.md 8.8): a view of the core's exchange with what the specification
  * adds. Belongs to one execution at a time (7.5).
  */
private[container] final class ContainerRequest(
    val exchange: HttpServerExchange,
    val manager: DeploymentManager,
    val matched: Matched,
    /** The body read before `service` (contract B), else `None` (contract A). */
    body: Option[Array[Byte]]
) extends HttpServletRequest with HttpServletRequestHandle:
  private def info: DeploymentInfo = manager.info
  val response: ContainerResponse  = new ContainerResponse(exchange, manager, this)
  /** The request's turns and its asynchronous state (10.1). */
  val life: RequestLife            = new RequestLife(this, manager)
  private var attributes: mutable.LinkedHashMap[String, Any] = null
  private var notesMap: mutable.Map[String, Any]             = null
  private var encoding: Option[String]                       = null
  private var stream: ServletInputStream                     = null
  private var bufferedReader: BufferedReader                 = null
  private var id: String                                     = null
  private var params: Map[String, Seq[String]]               = null
  private var paramFailure: RuntimeException                 = null
  private var partList: Seq[ContainerPart]                   = null
  private var partsFailure: Throwable                        = null
  /** The parameters or the parts took the body: the stream and the reader are empty (Spec 3.1.1). */
  private var bodyTaken                                      = false
  /** The servlet a forward or an include is running, for its multipart configuration. */
  var dispatchServlet: ServletEntry                          = null
  /** Whether the filters of the request's chain and its servlet allow `startAsync`. */
  var asyncSupported: Boolean = false
  /** Set once the request listeners were told of the request, so that they are told of its end. */
  var initialised: Boolean = false

  def request: HttpServletRequest = this
  def ended: Boolean              = life.isCompleted
  def notes: mutable.Map[String, Any] =
    if notesMap == null then notesMap = mutable.HashMap.empty
    notesMap

  // -- the request line and the paths (Spec 3.5, 12) -------------------------------------------------------------------------

  def method: String                         = exchange.requestMethod
  def requestURI: String                     = exchange.requestURI
  def requestURL: String                     =
    val defaultPort = if isSecure then 443 else 80
    val port        = serverPort
    s"$scheme://$serverName${if port == defaultPort then "" else s":$port"}$requestURI"
  def contextPath: String                    = info.contextPath
  def servletPath: String                    = matched.servletPath
  def pathInfo: Option[String]               = matched.pathInfo
  def queryString: Option[String]            = if exchange.queryString.isEmpty then None else Some(exchange.queryString)
  def httpServletMapping: HttpServletMapping = matched.mapping
  def dispatcherType: DispatcherType         = DispatcherType.Request

  // -- headers (Spec 3.6) ----------------------------------------------------------------------------------------------------

  def getHeader(name: String): Option[String]   = exchange.requestHeaders.get(name)
  def getHeaders(name: String): Seq[String]     = exchange.requestHeaders.getAll(name)
  def headerNames: Seq[String]                  = exchange.requestHeaders.names
  def getIntHeader(name: String): Option[Int]   = getHeader(name).map(v => Integer.parseInt(v.trim))
  def getDateHeader(name: String): Option[Long] = getHeader(name).map(v =>
    HttpDate.parse(v).getOrElse(throw new IllegalArgumentException(s"header $name is not an HTTP date: '$v'")))
  def cookies: Seq[Cookie] = exchange.requestCookies.toSeq.map((n, v) => Cookie(n, v))

  def contentLength: Option[Long]  = exchange.requestContentLength
  def contentType: Option[String]  = getHeader("Content-Type")

  // -- the connection (Spec 3.4, 3.9) ----------------------------------------------------------------------------------------

  def protocol: String  = exchange.protocol
  def scheme: String    = exchange.requestScheme
  def isSecure: Boolean = exchange.isSecure
  def serverName: String = exchange.hostName
  def serverPort: Int =
    val host  = getHeader("Host").getOrElse("")
    val colon = host.lastIndexOf(':')
    if colon > host.lastIndexOf(']') && colon >= 0 then host.substring(colon + 1).toIntOption.getOrElse(exchange.destinationAddress.port)
    else if host.nonEmpty then (if isSecure then 443 else 80)
    else exchange.destinationAddress.port
  def remoteAddr: String = exchange.sourceAddress.host
  def remotePort: Int    = exchange.sourceAddress.port
  def localAddr: String  = exchange.destinationAddress.host
  def localPort: Int     = exchange.destinationAddress.port

  def locales: Seq[LanguageTag] =
    val tags = LanguageTag.acceptLanguages(getHeaders("Accept-Language"))
    if tags.isEmpty then Seq(info.defaultLocale) else tags
  def locale: LanguageTag = locales.head

  def requestId: String =
    if id == null then id = manager.nextRequestId()
    id
  def protocolRequestId: String = ""
  def servletConnection: ServletConnection = new ServletConnection:
    def connectionId: String         = exchange.sourceAddress.toString
    def protocol: String             = Text.lower(exchange.protocol)
    def protocolConnectionId: String = ""
    def isSecure: Boolean            = exchange.isSecure

  def isBodyBuffered: Boolean = body.isDefined
  def scheduler: com.anjunar.scalaee.http.spi.Scheduler = exchange.scheduler

  // -- attributes (Spec 3.10) ------------------------------------------------------------------------------------------------

  def getAttribute(name: String): Option[Any] = if attributes == null then None else attributes.get(name)
  def attributeNames: Seq[String]             = if attributes == null then Nil else attributes.keys.toSeq
  def setAttribute(name: String, value: Any): Unit =
    if name == null then throw new IllegalArgumentException("an attribute needs a name")
    if value == null then removeAttribute(name)
    else
      if attributes == null then attributes = mutable.LinkedHashMap.empty
      val old = attributes.put(name, value)
      val ls  = manager.runtime.listeners.requestAttributeListeners
      if ls.nonEmpty then
        old match
          case None    => ls.foreach(_.attributeAdded(new ServletRequestAttributeEvent(manager.servletContext, this, name, value)))
          case Some(o) => ls.foreach(_.attributeReplaced(new ServletRequestAttributeEvent(manager.servletContext, this, name, o)))
  def removeAttribute(name: String): Unit =
    if attributes != null then
      attributes.remove(name).foreach { old =>
        manager.runtime.listeners.requestAttributeListeners.foreach(
          _.attributeRemoved(new ServletRequestAttributeEvent(manager.servletContext, this, name, old)))
      }

  // -- the body (Spec 3.1, 3.12) ---------------------------------------------------------------------------------------------

  def characterEncoding: Option[String] =
    if encoding == null then encoding = contentType.flatMap(Text.charsetOf)
    encoding
  def setCharacterEncoding(value: String): Unit =
    if bufferedReader == null && params == null then
      Text.checkCharset(value)
      encoding = Some(value)

  private def charset: Charset = Text.checkCharset(characterEncoding.getOrElse(info.defaultRequestEncoding))

  def inputStream: ServletInputStream =
    if bufferedReader != null then throw new IllegalStateException("getReader() was called before getInputStream()")
    openStream()

  private def openStream(): ServletInputStream =
    if stream == null then
      stream = body match
        case _ if bodyTaken => new BodyStream(this, Array.emptyByteArray)
        case Some(bytes) => new BodyStream(this, bytes)
        case None        => new BodyStream(this, null)
    stream

  def reader: BufferedReader =
    if bufferedReader == null then
      if stream != null then throw new IllegalStateException("getInputStream() was called before getReader()")
      val cs = charset
      bufferedReader = new BufferedReader(new InputStreamReader(openStream(), cs))
    bufferedReader

  // -- parameters (Spec 3.1): the query, then the body of a form or the text parts of a multipart request -----------------------

  /** Read once, on the first call of the parameter family. A body that cannot be read as parameters throws an
    * `IllegalStateException` here and on every later call (Servlet 6.1), answered with 400 or 413 when nothing handles it.
    */
  def parameterMap: Map[String, Seq[String]] =
    if paramFailure != null then throw paramFailure
    if params == null then
      try params = loadParameters()
      catch
        case e: RuntimeException =>
          paramFailure = e
          throw e
    params

  private def loadParameters(): Map[String, Seq[String]] =
    val query = exchange.queryParameters
    val max   = info.maxParameters
    var count = 0
    if query.nonEmpty then
      query.valuesIterator.foreach(count += _.size)
      if count > max then throw new RequestBodyException(400, s"the request has more than $max parameters")
    val media = if method == "POST" && stream == null && bufferedReader == null then contentType.map(Text.mediaType).getOrElse("") else ""
    // The parts may have been read already; a form body is read here and nowhere else.
    val form      = media == "application/x-www-form-urlencoded" && !bodyTaken
    val multipart = media == "multipart/form-data" && multipartConfig.isDefined
    if !form && !multipart then query
    else
      val merged = mutable.LinkedHashMap.empty[String, mutable.ArrayBuffer[String]]
      query.foreach((k, v) => merged.update(k, mutable.ArrayBuffer.from(v)))
      if multipart then
        val fields =
          try parts.collect { case p: ContainerPart if p.submittedFileName.isEmpty => p }
          catch
            case e: IllegalStateException => throw e
            case e: com.anjunar.scalaee.http.HttpStatusException => throw new RequestBodyException(e.status, e.getMessage, e)
            case e: (java.io.IOException | ServletException) => throw new RequestBodyException(400, e.getMessage, e)
        val cs = charset
        fields.foreach { p =>
          count += 1
          if count > max then throw new RequestBodyException(400, s"the request has more than $max parameters")
          merged.getOrElseUpdate(p.name, mutable.ArrayBuffer.empty) += p.text(cs)
        }
      else
        val cs    = charset
        val bytes =
          try
            body.getOrElse {
              val in = exchange.startBlocking().inputStream
              in.readAllBytes()
            }
          catch
            case e: com.anjunar.scalaee.http.HttpStatusException => throw new RequestBodyException(e.status, e.getMessage, e)
            case e: java.io.IOException => throw new RequestBodyException(400, s"the form body could not be read: ${e.getMessage}", e)
        bodyTaken = true
        Forms.parse(bytes, cs, merged, count, max)
      merged.view.mapValues(_.toSeq).toMap

  def getParameter(name: String): Option[String]    = parameterMap.get(name).flatMap(_.headOption)
  def getParameterValues(name: String): Seq[String] = parameterMap.getOrElse(name, Nil)
  def parameterNames: Seq[String]                   = parameterMap.keys.toSeq

  // -- dispatch (Spec ch. 9) -------------------------------------------------------------------------------------------------

  def getRequestDispatcher(path: String): Option[RequestDispatcher] =
    Dispatcher.relative(manager, servletPath + pathInfo.getOrElse(""), path)
  def servletContext: ServletContext = manager.servletContext

  // -- asynchronous processing (Spec 2.3.3.3; 10.1) -------------------------------------------------------------------------------------------

  def startAsync(): AsyncContext = startAsync(this, response)
  def startAsync(request: ServletRequest, response: ServletResponse): AsyncContext =
    if !isAsyncSupported then
      throw new IllegalStateException(s"startAsync: a filter or the servlet ${matched.servlet.name} does not support asynchronous processing")
    life.begin(request, response)
  def isAsyncStarted: Boolean   = life.isStarted
  def isAsyncSupported: Boolean = asyncSupported
  def asyncContext: AsyncContext =
    if life.begun then life else throw new IllegalStateException("the request is not asynchronous")

  // -- security (Q-S7, XR-RS1 point 10): what the application's mechanism set, kept on the exchange ----------------------

  def authentication: Option[Authentication] = exchange.getAttachment(Authentication.Key)
  def setAuthentication(a: Authentication): Unit =
    if a == null then throw new IllegalArgumentException("setAuthentication: null; use logout to remove it")
    exchange.putAttachment(Authentication.Key, a)
  def logout(): Unit                       = exchange.removeAttachment(Authentication.Key)
  def userPrincipal: Option[UserPrincipal] = authentication.map(_.principal)
  def remoteUser: Option[String]           = authentication.map(_.principal.name)
  def authType: Option[String]             = authentication.map(_.authType)
  def isUserInRole(role: String): Boolean  = role != "*" && authentication.exists(a => role == "**" || a.isUserInRole(role))

  // -- sessions (Spec ch. 7; 9) ---------------------------------------------------------------------------------------------

  private var session: ContainerSession = null

  /** One view per request, while the session lives; after `invalidate`, a new session may be created (Spec 7.3). */
  def getSession(create: Boolean): Option[HttpSession] =
    if session != null && session.isLive then Some(session)
    else
      val sessions = manager.runtime.sessions
      session = sessions.find(exchange).orNull
      if session == null && create then
        if response.isCommitted then
          throw new IllegalStateException("getSession(true) after the response was committed: the cookie cannot be set (Spec 7.1)")
        session = sessions.create(exchange)
      Option(session)
  def getSession(): HttpSession = getSession(true).get
  def changeSessionId(): String =
    getSession(false) match
      case Some(s: ContainerSession) => s.changeId(exchange)
      case _ => throw new IllegalStateException("changeSessionId: the request has no session (Spec 7.1)")
  def requestedSessionId: Option[String] = manager.runtime.sessions.requestedId(exchange)
  /** Whether the id the client sent names a session of the store that lives. */
  def isRequestedSessionIdValid: Boolean =
    requestedSessionId.exists(id => manager.runtime.sessions.sessionManager.find(id).isDefined)
  /** The id travels by cookie only (9.2). */
  def isRequestedSessionIdFromCookie: Boolean = requestedSessionId.isDefined

  // -- parts (Spec 3.2; 8.8) ------------------------------------------------------------------------------------------------

  private def multipartConfig: Option[MultipartConfigElement] =
    val servlet = if dispatchServlet != null then dispatchServlet else matched.servlet
    servlet.info.multipartConfig.orElse(info.defaultMultipartConfig)

  /** Parsed once. `ServletException` for a request that is not `multipart/form-data`; `IllegalStateException` without a
    * multipart configuration or beyond one of its limits (413); `IOException` for a malformed body (400).
    */
  def parts: Seq[Part] =
    if partsFailure != null then throw partsFailure
    if partList == null then
      try partList = loadParts()
      catch
        case scala.util.control.NonFatal(t) =>
          partsFailure = t
          throw t
    partList
  def getPart(name: String): Option[Part] = parts.find(_.name == name)

  private def loadParts(): Seq[ContainerPart] =
    val declared = contentType.getOrElse("")
    if Text.mediaType(declared) != "multipart/form-data" then throw new ServletException("the request is not multipart/form-data (Spec 3.2)")
    val servlet = if dispatchServlet != null then dispatchServlet else matched.servlet
    val config  = multipartConfig.getOrElse(
      throw new IllegalStateException(s"servlet ${servlet.name} has no multipart configuration (Spec 3.2)"))
    if stream != null || bufferedReader != null || bodyTaken then
      throw new IllegalStateException("the body was read before the parts were asked for")
    val boundary = Text.parameters(declared).collectFirst { case ("boundary", b) if b.nonEmpty => b }
      .getOrElse(throw Multipart.malformed("multipart/form-data without a boundary"))
    if config.maxRequestSize >= 0 && contentLength.exists(_ > config.maxRequestSize) then
      throw Multipart.tooLarge(s"the request is larger than the ${config.maxRequestSize} bytes its multipart configuration allows")
    val limits = new Multipart.Limits(config.maxRequestSize, config.maxFileSize, info.maxParts, info.maxPartHeaderSize)
    bodyTaken = true
    val parsed = body match
      case Some(bytes) => Multipart.parse(new ByteArrayInputStream(bytes), boundary, limits, _ => new Multipart.SliceSink(bytes))
      case None =>
        Multipart.parse(exchange.startBlocking().inputStream, boundary, limits,
          head => new Multipart.StoreSink(config.fileSizeThreshold, head.fileName.isDefined, config.location))
    val list = parsed.map((head, data) => new ContainerPart(head, data, config.location))
    // The storage of the parts ends with the request.
    exchange.addExchangeCompleteListener(_ => list.foreach(p => try p.delete() catch case scala.util.control.NonFatal(_) => ()))
    list

  /** The handler `upgrade` created, with its instance handle: the container answers 101 and hands it the connection
    * when the request's turn ends (Spec 2.3.3.5, docs/ARCHITECTURE.md 10.5).
    */
  private[container] var upgradeHandler: (HttpUpgradeHandler, InstanceHandle[?]) = null

  def upgrade[T <: HttpUpgradeHandler](handlerClass: ClassDescriptor[T]): T =
    if life.begun then throw new IllegalStateException("upgrade of an asynchronous request")
    if response.isCommitted then throw new IllegalStateException("upgrade after the response was committed")
    if upgradeHandler != null || rawUpgrade != null then throw new IllegalStateException("upgrade was called twice")
    val handle =
      try manager.info.classInstanceFactory(handlerClass).createInstance()
      catch case scala.util.control.NonFatal(t) => throw new ServletException(s"${handlerClass.fullName} cannot be created: ${t.getMessage}", t)
    val handler = handle.instance.asInstanceOf[T]
    upgradeHandler = (handler, handle)
    handler

  /** A raw upgrade by a protocol on top of the container (`ProtocolUpgrade`, A-S5): the protocol and
    * the listener that gets the core's connection. The container answers 101 when the request's turn ends, as for
    * `upgrade`.
    */
  private[container] var rawUpgrade: (String, UpgradedConnection => Unit) = null

  private[container] def upgradeRaw(protocol: String, listener: UpgradedConnection => Unit): Unit =
    if life.begun then throw new IllegalStateException("upgrade of an asynchronous request")
    if response.isCommitted then throw new IllegalStateException("upgrade after the response was committed")
    if upgradeHandler != null || rawUpgrade != null then throw new IllegalStateException("upgrade was called twice")
    rawUpgrade = (protocol, listener)
  /** The core reads no trailers in 1.0: the map is empty once the body is read. */
  def trailerFields: Map[String, String] = Map.empty
  def isTrailerFieldsReady: Boolean      = true

  override def toString: String = s"ContainerRequest($method $requestURI)"

/** The response of a request (8.8): buffers up to `bufferSize`, commits when the buffer overflows, on `flushBuffer` or
  * at the end; a `Content-Length` when the whole body fits the buffer, chunked encoding otherwise. Writes block where the
  * platform can (contract A); elsewhere they are handed to the engine without waiting, counted against
  * `maxPendingResponseBytes` (contract B, 7.3).
  */
private[container] final class ContainerResponse(
    val exchange: HttpServerExchange,
    manager: DeploymentManager,
    request: ContainerRequest
) extends HttpServletResponse:
  private def info: DeploymentInfo = manager.info

  private var size                   = info.responseBufferSize
  private var buffer: Array[Byte]    = null
  private var count                  = 0
  private var written                = 0L
  private var mediaType: Option[String]       = None
  private var explicitEncoding: Option[String] = None
  private var currentLocale: Option[LanguageTag] = None
  private var printWriter: PrintWriter        = null
  private var stream: ServletOutputStream     = null
  private var usingWriter                     = false
  private var draining                        = false
  private var pending                         = 0L
  /** The write listener of 10.3: writes never wait for the client then, on any platform. */
  private var writeListener: WriteListener    = null
  /** `isReady` returned false: `onWritePossible` when what is in flight has left. */
  private var wantWrite                       = false
  /** `sendError`, `sendRedirect`, a forward that ended or a reached `Content-Length`: later output is ignored. */
  private var closed                          = false
  /** The default servlet gave the exchange to the core, which sends a resource and ends it (8.4). */
  private var handedOver                      = false
  /** The error `sendError` asked for, answered when the request ends (8.7). */
  var pendingError: Option[(Int, String)]     = None

  // -- status and headers (Spec 5.2, 5.3); ignored after the commit, as the specification says ---------------------------------

  def status: Int = exchange.statusCode
  def status_=(code: Int): Unit = if !isCommitted then exchange.statusCode = code

  def containsHeader(name: String): Boolean   = exchange.responseHeaders.contains(name)
  def getHeader(name: String): Option[String] =
    if Text.lower(name) == "content-type" then contentType else exchange.responseHeaders.get(name)
  def getHeaders(name: String): Seq[String]   = exchange.responseHeaders.getAll(name)
  def headerNames: Seq[String]                = exchange.responseHeaders.names

  def setHeader(name: String, value: String): Unit =
    if !isCommitted && name != null then
      Text.lower(name) match
        case "content-type" => if value == null then mediaType = None else contentType = value
        case _ => if value == null then exchange.responseHeaders.remove(name) else exchange.responseHeaders.put(name, value)
  def addHeader(name: String, value: String): Unit =
    if !isCommitted && name != null && value != null then
      if Text.lower(name) == "content-type" then contentType = value else exchange.responseHeaders.add(name, value)
  def setIntHeader(name: String, value: Int): Unit          = setHeader(name, value.toString)
  def addIntHeader(name: String, value: Int): Unit          = addHeader(name, value.toString)
  def setDateHeader(name: String, epochMillis: Long): Unit  = setHeader(name, HttpDate.format(epochMillis))
  def addDateHeader(name: String, epochMillis: Long): Unit  = addHeader(name, HttpDate.format(epochMillis))
  def addCookie(cookie: Cookie): Unit                       = if !isCommitted then exchange.setResponseCookie(cookie)

  def contentLength: Option[Long] = exchange.responseHeaders.get("Content-Length").flatMap(_.toLongOption)
  def contentLength_=(length: Long): Unit =
    if !isCommitted then
      if length < 0 then exchange.responseHeaders.remove("Content-Length")
      else exchange.responseHeaders.put("Content-Length", length.toString)

  // -- content type and encoding (Spec 5.6) -----------------------------------------------------------------------------------

  def characterEncoding: String = explicitEncoding.getOrElse(info.defaultResponseEncoding)
  def characterEncoding_=(value: String): Unit =
    if !isCommitted && !usingWriter && value != null then explicitEncoding = Some(value)

  def contentType: Option[String] =
    mediaType.map(m => if explicitEncoding.isDefined || usingWriter then s"$m;charset=$characterEncoding" else m)
  def contentType_=(value: String): Unit =
    if !isCommitted && value != null then
      mediaType = Some(Text.withoutCharset(value))
      if !usingWriter then Text.charsetOf(value).foreach(c => explicitEncoding = Some(c))

  def locale: LanguageTag = currentLocale.getOrElse(info.defaultLocale)
  def locale_=(tag: LanguageTag): Unit =
    if !isCommitted && tag != null then
      currentLocale = Some(tag)
      exchange.responseHeaders.put("Content-Language", tag.toString)

  // -- the body (Spec 5.1, 5.5) -----------------------------------------------------------------------------------------------

  def outputStream: ServletOutputStream =
    if usingWriter then throw new IllegalStateException("getWriter() was called before getOutputStream()")
    rawStream

  private def rawStream: ServletOutputStream =
    if stream == null then
      stream = new ServletOutputStream:
        def write(b: Int): Unit = bytes(Array(b.toByte), 0, 1)
        override def write(b: Array[Byte], off: Int, len: Int): Unit = bytes(b, off, len)
        override def flush(): Unit = if !draining then flushBuffer()
        override def close(): Unit = if !draining then closeOutput()
        def isReady: Boolean = writeReady()
        def setWriteListener(listener: WriteListener): Unit = startWriteListener(listener)
    stream

  def writer: PrintWriter =
    if printWriter == null then
      if stream != null && !usingWriter then throw new IllegalStateException("getOutputStream() was called before getWriter()")
      val cs = Text.checkCharset(characterEncoding)
      usingWriter = true
      val out: java.io.Writer = cs.name match
        case "UTF-8"      => new DirectWriter(0)
        case "ISO-8859-1" => new DirectWriter(1)
        case "US-ASCII"   => new DirectWriter(2)
        case _            => new OutputStreamWriter(rawStream, cs)
      printWriter = new PrintWriter(out, false):
        // Closing the writer ends the response as closing the stream does, without the flush a writer does first, so
        // that a response that fits the buffer keeps its Content-Length (as Undertow's close does).
        override def close(): Unit = if !draining then closeOutput()
    printWriter

  /** The writer for the three charsets nearly every response uses. It encodes straight into the response's buffer, where
    * `OutputStreamWriter` brings an encoder and a buffer of its own for every response (B-S3, B-S4), and it is the same
    * code on every platform. A surrogate without its partner and a character the charset lacks become `?`, as the JDK's
    * encoder replaces them; a high surrogate at the end of a write waits for the next one.
    */
  private final class DirectWriter(kind: Int) extends java.io.Writer:
    private var high: Char       = 0
    private var out: Array[Byte] = null
    private var n                = 0

    /** Room for `chars` characters: at most three bytes each, and four for one that completes a waiting surrogate. */
    private def room(chars: Int): Unit =
      val need = chars * 3 + 4
      if out == null || out.length < need then out = new Array[Byte](need)

    private def emit(): Unit =
      if n > 0 then
        val k = n
        n = 0
        bytes(out, 0, k)

    private def put(c: Char): Unit =
      if high == 0 then plain(c)
      else
        val h = high
        high = 0
        if !Character.isLowSurrogate(c) then
          // The high surrogate had no partner.
          out(n) = '?'
          n += 1
          plain(c)
        else if kind == 0 then
          val cp = Character.toCodePoint(h, c)
          out(n) = (0xf0 | (cp >> 18)).toByte
          out(n + 1) = (0x80 | ((cp >> 12) & 0x3f)).toByte
          out(n + 2) = (0x80 | ((cp >> 6) & 0x3f)).toByte
          out(n + 3) = (0x80 | (cp & 0x3f)).toByte
          n += 4
        else
          out(n) = '?'
          n += 1

    private def plain(c: Char): Unit =
      if c < 0x80 then
        out(n) = c.toByte
        n += 1
      else if Character.isHighSurrogate(c) then high = c
      else if Character.isLowSurrogate(c) then
        out(n) = '?'
        n += 1
      else if kind == 0 then
        if c < 0x800 then
          out(n) = (0xc0 | (c >> 6)).toByte
          out(n + 1) = (0x80 | (c & 0x3f)).toByte
          n += 2
        else
          out(n) = (0xe0 | (c >> 12)).toByte
          out(n + 1) = (0x80 | ((c >> 6) & 0x3f)).toByte
          out(n + 2) = (0x80 | (c & 0x3f)).toByte
          n += 3
      else
        out(n) = if kind == 1 && c < 0x100 then c.toByte else '?'
        n += 1

    override def write(c: Int): Unit =
      room(1)
      put(c.toChar)
      emit()

    def write(chars: Array[Char], off: Int, len: Int): Unit =
      var i   = off
      val end = off + len
      while i < end do
        val stop = math.min(end, i + 2048)
        room(stop - i)
        while i < stop do
          put(chars(i))
          i += 1
        emit()

    override def write(s: String): Unit = write(s, 0, s.length)

    override def write(s: String, off: Int, len: Int): Unit =
      var i   = off
      val end = off + len
      while i < end do
        val stop = math.min(end, i + 2048)
        room(stop - i)
        while i < stop do
          put(s.charAt(i))
          i += 1
        emit()

    /** The servlet flushes its writer: the response is flushed, as through the stream. */
    def flush(): Unit = if !draining then flushBuffer()
    def close(): Unit = ()

  def bufferSize: Int = size
  def bufferSize_=(value: Int): Unit =
    if written > 0 || isCommitted then throw new IllegalStateException("setBufferSize after content was written (Spec 5.1)")
    size = math.max(value, 1)
    buffer = null

  def isCommitted: Boolean = closed || pendingError.isDefined || exchange.isResponseStarted

  /** Moves what the writer's encoder holds into the buffer without sending it. */
  private def drainWriter(): Unit =
    if printWriter != null then
      draining = true
      try printWriter.flush()
      finally draining = false

  private def bytes(b: Array[Byte], off: Int, len: Int): Unit =
    if !closed && pendingError.isEmpty && !exchange.isComplete then
      // The buffer grows from 256 bytes to the buffer size, so that a small response does not allocate the whole of it
      // (B-S4); it commits only when the buffer size is reached, as before.
      if buffer == null then buffer = new Array[Byte](math.min(size, 256))
      var o = off
      var l = len
      while l > 0 do
        if count == size then sendBuffer()
        else if count == buffer.length then buffer = java.util.Arrays.copyOf(buffer, math.min(size, buffer.length * 2))
        val n = math.min(l, buffer.length - count)
        System.arraycopy(b, o, buffer, count, n)
        count += n
        o += n
        l -= n
      written += len
      contentLength.foreach(declared => if written >= declared then closeOutput())

  /** Puts the type and the charset into the headers before the head is written. */
  private def prepareHead(): Unit =
    if !exchange.isResponseStarted then contentType.foreach(t => exchange.responseHeaders.put("Content-Type", t))

  private def sendBuffer(): Unit =
    prepareHead()
    val out = java.util.Arrays.copyOf(buffer, count)
    count = 0
    send(out)

  private def send(out: Array[Byte]): Unit =
    if exchange.canBlock && writeListener == null then exchange.responseSender.sendAndWait(out)
    else
      pending += out.length
      if writeListener == null && pending > info.maxPendingResponseBytes then
        throw new java.io.IOException(s"the client left more than ${info.maxPendingResponseBytes} bytes unread (docs/ARCHITECTURE.md 7.3)")
      exchange.responseSender.send(out, () => left(out.length), t => writeFailed(t))

  /** A part has left; with a write listener waiting, `onWritePossible` in a turn of its own once nothing is in flight. */
  private def left(n: Int): Unit =
    pending -= n
    if wantWrite && pending == 0 then
      wantWrite = false
      request.life.later(writePossible())

  private def writeFailed(t: Throwable): Unit =
    val l = writeListener
    if l == null then exchange.fail(t) else request.life.later(l.onError(t))

  /** `isReady` of the stream (10.3): true without a listener; with one, while nothing written is still in flight. */
  private def writeReady(): Boolean =
    if writeListener == null || pending == 0 then true
    else
      wantWrite = true
      false

  private def startWriteListener(l: WriteListener): Unit =
    if l == null then throw new NullPointerException("setWriteListener(null)")
    if !request.life.isStarted then
      throw new IllegalStateException("setWriteListener: the request is not asynchronous (non-blocking I/O)")
    if writeListener != null then throw new IllegalStateException("setWriteListener was already called (non-blocking I/O)")
    writeListener = l
    request.life.later(writePossible())

  private def writePossible(): Unit =
    try writeListener.onWritePossible()
    catch case scala.util.control.NonFatal(t) => writeListener.onError(t)

  def flushBuffer(): Unit =
    if !exchange.isComplete then
      drainWriter()
      if buffer != null && count > 0 then sendBuffer()
      else if !exchange.isResponseStarted then
        prepareHead()
        send(Array.emptyByteArray)

  def resetBuffer(): Unit =
    if isCommitted then throw new IllegalStateException("resetBuffer after the commit (Spec 5.1)")
    drainWriter()
    count = 0
    written = 0

  def reset(): Unit =
    if isCommitted then throw new IllegalStateException("reset after the commit (Spec 5.1)")
    resetBuffer()
    exchange.statusCode = 200
    exchange.responseHeaders.clear()
    exchange.responseCookies.foreach(c => exchange.removeResponseCookie(c.name))
    mediaType = None
    explicitEncoding = None
    currentLocale = None
    printWriter = null
    stream = null
    usingWriter = false

  // -- errors and redirects (Spec 5.4, 10.9) --------------------------------------------------------------------------------

  def sendError(code: Int): Unit = sendError(code, "")
  def sendError(code: Int, message: String): Unit =
    if isCommitted then throw new IllegalStateException("sendError after the commit (Spec 10.9.2)")
    resetBuffer()
    exchange.statusCode = code
    pendingError = Some(code -> Option(message).getOrElse(""))

  def sendRedirect(location: String): Unit                      = sendRedirect(location, 302, true)
  def sendRedirect(location: String, code: Int): Unit           = sendRedirect(location, code, true)
  def sendRedirect(location: String, clearBuffer: Boolean): Unit = sendRedirect(location, 302, clearBuffer)
  def sendRedirect(location: String, code: Int, clearBuffer: Boolean): Unit =
    if isCommitted then throw new IllegalStateException("sendRedirect after the commit (Spec 5.4)")
    if code < 300 || code > 399 then throw new IllegalArgumentException(s"a redirect needs a 3xx status, not $code")
    // What the writer holds belongs to the buffer that is kept or cleared.
    if clearBuffer then resetBuffer() else drainWriter()
    exchange.statusCode = code
    exchange.responseHeaders.put("Location", Dispatcher.redirectLocation(request.requestURI, location))
    closed = true

  // -- the end -----------------------------------------------------------------------------------------------------------------

  /** The servlet closed the stream or the writer, or a forward ended: send what is buffered and end the exchange. */
  def closeOutput(): Unit =
    if !exchange.isComplete then
      drainWriter()
      closed = true
      // An error the target of a forward asked for is answered when the request ends (8.7).
      if pendingError.isEmpty then finish()

  /** Clears the error state so that an error page can write the answer (8.7). */
  def beginErrorPage(): Unit =
    pendingError = None
    closed = false
    count = 0
    written = 0
    mediaType = None
    explicitEncoding = None
    printWriter = null
    stream = null
    usingWriter = false

  /** Writes the short plain answer of 8.7 where no error page matched; never a stack trace. */
  def writeDefaultError(code: Int, message: String): Unit =
    if !exchange.isResponseStarted then
      beginErrorPage()
      exchange.statusCode = code
      val reason = com.anjunar.scalaee.http.StatusCodes.reason(code)
      val text   = s"$code $reason${if message.nonEmpty && message != reason then s": $message" else ""}\n"
      contentType = "text/plain;charset=UTF-8"
      val b = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
      bytes(b, 0, b.length)

  /** Whether nothing was written yet, so that the core may answer in the response's place. */
  def canHandOver: Boolean =
    !isCommitted && { drainWriter(); count == 0 }

  /** The core answers from here on: the response takes no more output and does not end the exchange. */
  def handOver(): Unit =
    handedOver = true
    closed = true

  /** Ends the exchange: what is buffered goes out, with a `Content-Length` when nothing was sent yet. */
  def finish(): Unit =
    if !handedOver && !exchange.isComplete then
      drainWriter()
      if !exchange.isResponseStarted then
        prepareHead()
        val out = if buffer == null || count == 0 then Array.emptyByteArray else java.util.Arrays.copyOf(buffer, count)
        count = 0
        exchange.responseSender.send(out)
      else
        if count > 0 then sendBuffer()
        exchange.endExchange()
