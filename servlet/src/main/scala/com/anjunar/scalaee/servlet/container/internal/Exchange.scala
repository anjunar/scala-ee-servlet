package com.anjunar.scalaee.servlet.container.internal

import java.io.{BufferedReader, ByteArrayInputStream, InputStream, InputStreamReader, OutputStreamWriter, PrintWriter}
import java.nio.charset.Charset

import scala.collection.mutable

import com.anjunar.scalaee.http.{Cookie, HttpDate, HttpServerExchange}
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

private[container] object Text:
  def lower(s: String): String = s.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)

  /** The value of a `charset` parameter of a media type, unquoted. */
  def charsetOf(contentType: String): Option[String] =
    contentType.split(';').iterator.drop(1).map(_.trim).find(p => lower(p).startsWith("charset="))
      .map(_.substring(8).trim.stripPrefix("\"").stripSuffix("\"")).filter(_.nonEmpty)

  /** The media type without its `charset` parameter; other parameters are kept. */
  def withoutCharset(contentType: String): String =
    contentType.split(';').iterator.map(_.trim).filterNot(p => lower(p).startsWith("charset=")).mkString(";")

  def checkCharset(name: String): Charset =
    try Charset.forName(name)
    catch case _: IllegalArgumentException => throw new java.io.UnsupportedEncodingException(name)

/** The body of a request: the bytes read before the servlet ran (contract B), or the core's blocking stream
  * (contract A, 7.3).
  */
private final class BodyStream(in: InputStream) extends ServletInputStream:
  private var finished = false
  def read(): Int =
    val b = in.read()
    if b < 0 then finished = true
    b
  override def read(b: Array[Byte], off: Int, len: Int): Int =
    val n = in.read(b, off, len)
    if n < 0 then finished = true
    n
  override def available(): Int = in.available()
  def isFinished: Boolean       = finished
  def isReady: Boolean          = true
  def setReadListener(listener: ReadListener): Unit =
    throw new IllegalStateException("setReadListener: the request is not asynchronous (read listeners arrive with S4)")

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
  private var attributes: mutable.LinkedHashMap[String, Any] = null
  private var notesMap: mutable.Map[String, Any]             = null
  private var encoding: Option[String]                       = null
  private var stream: ServletInputStream                     = null
  private var bufferedReader: BufferedReader                 = null
  private var id: String                                     = null
  /** Whether the filters of the request's chain and its servlet allow `startAsync`. */
  var asyncSupported: Boolean = false
  /** Set once the request listeners were told of the request, so that they are told of its end. */
  var initialised: Boolean = false

  def request: HttpServletRequest = this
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
  def characterEncoding_=(value: String): Unit =
    if bufferedReader == null then
      Text.checkCharset(value)
      encoding = Some(value)

  private def charset: Charset = Text.checkCharset(characterEncoding.getOrElse(info.defaultRequestEncoding))

  def inputStream: ServletInputStream =
    if bufferedReader != null then throw new IllegalStateException("getReader() was called before getInputStream()")
    openStream()

  private def openStream(): ServletInputStream =
    if stream == null then
      stream = body match
        case Some(bytes) => new BodyStream(new ByteArrayInputStream(bytes))
        case None        => new BodyStream(exchange.startBlocking().inputStream)
    stream

  def reader: BufferedReader =
    if bufferedReader == null then
      if stream != null then throw new IllegalStateException("getInputStream() was called before getReader()")
      val cs = charset
      bufferedReader = new BufferedReader(new InputStreamReader(openStream(), cs))
    bufferedReader

  // -- parameters (Spec 3.1): the query in S2; a form body joins in S3 --------------------------------------------------------

  def parameterMap: Map[String, Seq[String]]        = exchange.queryParameters
  def getParameter(name: String): Option[String]    = parameterMap.get(name).flatMap(_.headOption)
  def getParameterValues(name: String): Seq[String] = parameterMap.getOrElse(name, Nil)
  def parameterNames: Seq[String]                   = parameterMap.keys.toSeq

  // -- dispatch (Spec ch. 9) -------------------------------------------------------------------------------------------------

  def getRequestDispatcher(path: String): Option[RequestDispatcher] =
    Dispatcher.relative(manager, servletPath + pathInfo.getOrElse(""), path)
  def servletContext: ServletContext = manager.servletContext

  // -- asynchronous processing: S4 -------------------------------------------------------------------------------------------

  def startAsync(): AsyncContext = startAsync(this, response)
  def startAsync(request: ServletRequest, response: ServletResponse): AsyncContext =
    if !isAsyncSupported then
      throw new IllegalStateException(s"startAsync: a filter or the servlet ${matched.servlet.name} does not support asynchronous processing")
    throw new UnsupportedOperationException("asynchronous processing arrives with S4 (docs/ARCHITECTURE.md 18.2)")
  def isAsyncStarted: Boolean   = false
  def isAsyncSupported: Boolean = asyncSupported
  def asyncContext: AsyncContext = throw new IllegalStateException("the request is not asynchronous")

  // -- security (Q-S7), sessions and parts (S3), upgrade (S4) ---------------------------------------------------------------

  def userPrincipal: Option[UserPrincipal] = None
  def remoteUser: Option[String]           = None
  def authType: Option[String]             = None

  private def notYet(what: String, phase: String) =
    new UnsupportedOperationException(s"$what arrives with $phase (docs/ARCHITECTURE.md 18.2)")
  def getSession(create: Boolean): Option[HttpSession] = throw notYet("HttpSession", "S3")
  def getSession(): HttpSession                        = throw notYet("HttpSession", "S3")
  def changeSessionId(): String                        = throw notYet("HttpSession", "S3")
  def requestedSessionId: Option[String]               = throw notYet("HttpSession", "S3")
  def isRequestedSessionIdValid: Boolean               = throw notYet("HttpSession", "S3")
  def isRequestedSessionIdFromCookie: Boolean          = throw notYet("HttpSession", "S3")
  def parts: Seq[Part]                                 = throw notYet("multipart", "S3")
  def getPart(name: String): Option[Part]              = throw notYet("multipart", "S3")
  def upgrade[T <: HttpUpgradeHandler](handlerClass: ClassDescriptor[T]): T = throw notYet("upgrade", "S4")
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
  /** `sendError`, `sendRedirect`, a forward that ended or a reached `Content-Length`: later output is ignored. */
  private var closed                          = false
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
        def isReady: Boolean = true
        def setWriteListener(listener: WriteListener): Unit =
          throw new IllegalStateException("setWriteListener: the request is not asynchronous (write listeners arrive with S4)")
    stream

  def writer: PrintWriter =
    if printWriter == null then
      if stream != null && !usingWriter then throw new IllegalStateException("getOutputStream() was called before getWriter()")
      val cs = Text.checkCharset(characterEncoding)
      usingWriter = true
      printWriter = new PrintWriter(new OutputStreamWriter(rawStream, cs), false):
        // Closing the writer ends the response as closing the stream does, without the flush a writer does first, so
        // that a response that fits the buffer keeps its Content-Length (as Undertow's close does).
        override def close(): Unit = if !draining then closeOutput()
    printWriter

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
    if exchange.canBlock then exchange.responseSender.sendAndWait(out)
    else
      pending += out.length
      if pending > info.maxPendingResponseBytes then
        throw new java.io.IOException(s"the client left more than ${info.maxPendingResponseBytes} bytes unread (docs/ARCHITECTURE.md 7.3)")
      exchange.responseSender.send(out, () => pending -= out.length, t => exchange.fail(t))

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
      finish()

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

  /** Ends the exchange: what is buffered goes out, with a `Content-Length` when nothing was sent yet. */
  def finish(): Unit =
    if !exchange.isComplete then
      drainWriter()
      if !exchange.isResponseStarted then
        prepareHead()
        val out = if buffer == null || count == 0 then Array.emptyByteArray else java.util.Arrays.copyOf(buffer, count)
        count = 0
        exchange.responseSender.send(out)
      else
        if count > 0 then sendBuffer()
        exchange.endExchange()
