package com.anjunar.scalaee.servlet

import java.io.{BufferedReader, InputStream, OutputStream, PrintWriter}

/** A request, independent of the protocol (Spec ch. 3; docs/ARCHITECTURE.md 8.8, 11.1). Absent values are `None`,
  * parameterless getters are members, setters are assignments (Q-S8).
  */
trait ServletRequest:
  def getAttribute(name: String): Option[Any]
  def attributeNames: Seq[String]
  /** Setting `null` removes the attribute, as the specification says. */
  def setAttribute(name: String, value: Any): Unit
  def removeAttribute(name: String): Unit

  /** The charset the client declared in `Content-Type`, or the one set before the body was read; `None` without
    * either, as the specification's `null` (8.8).
    */
  def characterEncoding: Option[String]
  /** Has no effect once the reader or the parameters have been taken. An unknown charset throws
    * `java.io.UnsupportedEncodingException`.
    *
    * A method, not `characterEncoding_=`: a setter whose type differs from its getter's (here `String` and
    * `Option[String]`) is a property Reflection 1.0 cannot describe, and so the request could not be a generated client
    * proxy, which the built-in bean of `scala-ee-servlet-cdi` is (12.2).
    */
  def setCharacterEncoding(encoding: String): Unit

  /** The declared length of the body, `None` when not declared (chunked or none). */
  def contentLength: Option[Long]
  def contentType: Option[String]

  /** The body as bytes. A request gives the stream or the reader, not both. */
  def inputStream: ServletInputStream
  /** The body as text in `characterEncoding`, or the deployment's request encoding (UTF-8 by default, 8.8). */
  def reader: BufferedReader

  def getParameter(name: String): Option[String]
  def parameterNames: Seq[String]
  def getParameterValues(name: String): Seq[String]
  def parameterMap: Map[String, Seq[String]]

  /** `HTTP/1.1` or `HTTP/1.0`. */
  def protocol: String
  def scheme: String
  def serverName: String
  def serverPort: Int
  def remoteAddr: String
  def remotePort: Int
  def localAddr: String
  def localPort: Int

  /** The client's preferred language from `Accept-Language`, else the deployment's default. */
  def locale: LanguageTag
  /** In the order of preference; the deployment's default alone when the client sent none. */
  def locales: Seq[LanguageTag]

  def isSecure: Boolean

  /** `None` for a path that leaves the deployment; a relative path is resolved against the current servlet path. */
  def getRequestDispatcher(path: String): Option[RequestDispatcher]

  def servletContext: ServletContext

  /** Puts the request into asynchronous mode (10.1). Throws `IllegalStateException` when a filter or the servlet does
    * not support it, or it is already asynchronous.
    */
  def startAsync(): AsyncContext
  def startAsync(request: ServletRequest, response: ServletResponse): AsyncContext
  def isAsyncStarted: Boolean
  def isAsyncSupported: Boolean
  /** Throws `IllegalStateException` when the request is not asynchronous. */
  def asyncContext: AsyncContext

  def dispatcherType: DispatcherType

  /** An id of this request, unique while the deployment runs (Servlet 6.0). */
  def requestId: String
  /** The protocol's own id of the request: none for HTTP/1.1. */
  def protocolRequestId: String
  def servletConnection: ServletConnection

  /** Whether the container read the whole body before calling the servlet (contract B of 7.3). */
  def isBodyBuffered: Boolean

  /** The timers and the clock of the request's server (XR-RS1 point 9): `now()` in milliseconds since the epoch, and
    * `schedule`, whose task runs on the server's timer execution, not as a turn of this request; use
    * `AsyncContext.schedule` for that. The test kit's manual clock drives both.
    */
  def scheduler: com.anjunar.scalaee.http.spi.Scheduler

/** A response, independent of the protocol (Spec ch. 5). */
trait ServletResponse:
  /** The charset of the writer: set explicitly, through `contentType` or the deployment's default (UTF-8). */
  def characterEncoding: String
  /** Has no effect after `writer` was taken or after the commit. */
  def characterEncoding_=(encoding: String): Unit

  /** The type as set, with its charset once one is set or the writer was taken. */
  def contentType: Option[String]
  /** A `charset` parameter sets `characterEncoding`, unless the writer was taken. No effect after the commit. */
  @com.anjunar.scalaee.reflection.annotation.unreflected def contentType_=(value: String): Unit

  /** Sets `Content-Length`; no effect after the commit. */
  /** The `Content-Length` set, if any. */
  def contentLength: Option[Long]
  @com.anjunar.scalaee.reflection.annotation.unreflected def contentLength_=(length: Long): Unit

  def outputStream: ServletOutputStream
  def writer: PrintWriter

  def bufferSize: Int
  /** Throws `IllegalStateException` once content was written. */
  def bufferSize_=(size: Int): Unit
  def flushBuffer(): Unit
  /** Throws `IllegalStateException` after the commit. */
  def resetBuffer(): Unit
  def isCommitted: Boolean
  /** Clears the buffer, the status and the headers, and forgets which of `writer` and `outputStream` was taken. Throws
    * `IllegalStateException` after the commit.
    */
  def reset(): Unit

  def locale: LanguageTag
  /** Sets `Content-Language`, and the charset where none was set (the specification's locale-encoding mapping is not
    * kept: the deployment's default applies).
    */
  def locale_=(tag: LanguageTag): Unit

abstract class ServletInputStream extends InputStream:
  /** Reads a line into `b` up to `len` bytes, the `\n` included; -1 at the end. */
  def readLine(b: Array[Byte], off: Int, len: Int): Int =
    if len <= 0 then 0
    else
      var count = 0
      var c     = 0
      var go    = true
      while go && count < len && { c = read(); c } != -1 do
        b(off + count) = c.toByte
        count += 1
        if c == '\n' then go = false
      if count == 0 then -1 else count

  def isFinished: Boolean
  def isReady: Boolean
  /** Asynchronous mode only (10.3, S4). */
  def setReadListener(listener: ReadListener): Unit

abstract class ServletOutputStream extends OutputStream:
  def print(s: String): Unit = write(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
  def println(s: String): Unit =
    print(s)
    println()
  def println(): Unit = write(ServletOutputStream.CrLf)
  def isReady: Boolean
  /** Asynchronous mode only (10.3, S4). */
  def setWriteListener(listener: WriteListener): Unit

object ServletOutputStream:
  private val CrLf = Array[Byte]('\r', '\n')

/** The connection a request came on (Servlet 6.0, 11.3). */
trait ServletConnection:
  def connectionId: String
  def protocol: String
  def protocolConnectionId: String
  def isSecure: Boolean

/** A BCP 47 language tag (11.1), in place of `java.util.Locale`, which does not link on Scala.js without a further
  * library. The tag is kept as sent, its case normalised: language lower case, region upper case.
  */
final case class LanguageTag private (tag: String):
  def language: String       = tag.takeWhile(_ != '-')
  def region: Option[String] = tag.split('-').drop(1).find(s => s.length == 2 || (s.length == 3 && s.forall(_.isDigit)))
  override def toString: String = tag

object LanguageTag:
  val English: LanguageTag = new LanguageTag("en")

  private def lower(s: String): String = s.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)
  private def upper(s: String): String = s.map(c => if c >= 'a' && c <= 'z' then (c - 32).toChar else c)
  private def isAlnum(c: Char): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')

  /** Parses a tag such as `de`, `de-AT`, `zh-Hant-TW`; `None` for anything that is not one. */
  def parse(value: String): Option[LanguageTag] =
    val parts = value.trim.split('-').toSeq
    if parts.isEmpty || parts.exists(p => p.isEmpty || p.length > 8 || !p.forall(isAlnum)) then None
    else if parts.head.length < 2 || parts.head.length > 8 || !parts.head.forall(c => (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) then None
    else
      val normal = parts.zipWithIndex.map { (p, i) =>
        if i == 0 then lower(p)
        else if p.length == 2 then upper(p)
        else if p.length == 4 then upper(p.take(1)) + lower(p.drop(1))
        else lower(p)
      }
      Some(new LanguageTag(normal.mkString("-")))

  def apply(value: String): LanguageTag =
    parse(value).getOrElse(throw new IllegalArgumentException(s"not a language tag: '$value'"))

  /** The tags of `Accept-Language` headers in the order of preference (`q`, then position); `*` and tags with `q=0`
    * are left out.
    */
  def acceptLanguages(headers: Seq[String]): Seq[LanguageTag] =
    val entries = headers.flatMap(_.split(',')).zipWithIndex.flatMap { (entry, position) =>
      val fields = entry.split(';').map(_.trim)
      val q = fields.drop(1).find(f => f.startsWith("q=") || f.startsWith("Q=")).flatMap(f => f.drop(2).toDoubleOption).getOrElse(1.0)
      if q <= 0 || fields(0) == "*" then None else parse(fields(0)).map(t => (t, q, position))
    }
    entries.sortBy(e => (-e._2, e._3)).map(_._1).distinct

/** The authenticated user of a request (11.1), in place of `java.security.Principal`. */
trait UserPrincipal:
  def name: String

object UserPrincipal:
  def apply(name: String): UserPrincipal =
    val n = name
    new UserPrincipal:
      def name: String              = n
      override def toString: String = s"UserPrincipal($n)"

/** Who a request is authenticated as (Q-S7, XR-RS1 point 10): the principal, how, and its roles. An authentication
  * mechanism the application installs sets it: a filter with `HttpServletRequest.setAuthentication`, or a handler of
  * the core in front of the deployment with the exchange attachment `Authentication.Key`. The container checks no
  * credentials and declares no roles itself (no `login` or `authenticate` in 1.0).
  */
trait Authentication:
  def principal: UserPrincipal
  /** `BASIC`, `FORM`, `CLIENT_CERT`, `DIGEST` or a mechanism's own name. */
  def authType: String
  def isUserInRole(role: String): Boolean

object Authentication:
  /** The exchange attachment a core handler sets; the request's `setAuthentication` sets the same. */
  val Key: com.anjunar.scalaee.http.AttachmentKey[Authentication] =
    com.anjunar.scalaee.http.AttachmentKey[Authentication]("scala-ee.servlet.authentication")

  val BasicAuth      = "BASIC"
  val FormAuth       = "FORM"
  val ClientCertAuth = "CLIENT_CERT"
  val DigestAuth     = "DIGEST"

  /** A user `name` in a fixed set of `roles`. */
  def apply(name: String, authType: String, roles: Set[String]): Authentication =
    val p = UserPrincipal(name)
    val t = authType
    new Authentication:
      def principal: UserPrincipal            = p
      def authType: String                    = t
      def isUserInRole(role: String): Boolean = roles.contains(role)
      override def toString: String           = s"Authentication($name, $t, ${roles.toSeq.sorted.mkString(",")})"

/** Wraps a request and delegates everything (Spec 6.2.2); a filter overrides what it changes. */
class ServletRequestWrapper(private var wrapped: ServletRequest) extends ServletRequest:
  def request: ServletRequest = wrapped
  def request_=(r: ServletRequest): Unit =
    if r == null then throw new IllegalArgumentException("the wrapped request cannot be null")
    wrapped = r

  /** Whether this wrapper, or one it wraps, is `other` (Spec 6.2.2's `isWrapperFor`). */
  def isWrapperFor(other: ServletRequest): Boolean = (wrapped eq other) || (wrapped match
    case w: ServletRequestWrapper => w.isWrapperFor(other)
    case _                        => false)

  def getAttribute(name: String): Option[Any]            = wrapped.getAttribute(name)
  def attributeNames: Seq[String]                        = wrapped.attributeNames
  def setAttribute(name: String, value: Any): Unit       = wrapped.setAttribute(name, value)
  def removeAttribute(name: String): Unit                = wrapped.removeAttribute(name)
  def characterEncoding: Option[String]                  = wrapped.characterEncoding
  def setCharacterEncoding(encoding: String): Unit       = wrapped.setCharacterEncoding(encoding)
  def contentLength: Option[Long]                        = wrapped.contentLength
  def contentType: Option[String]                        = wrapped.contentType
  def inputStream: ServletInputStream                    = wrapped.inputStream
  def reader: BufferedReader                             = wrapped.reader
  def getParameter(name: String): Option[String]         = wrapped.getParameter(name)
  def parameterNames: Seq[String]                        = wrapped.parameterNames
  def getParameterValues(name: String): Seq[String]      = wrapped.getParameterValues(name)
  def parameterMap: Map[String, Seq[String]]             = wrapped.parameterMap
  def protocol: String                                   = wrapped.protocol
  def scheme: String                                     = wrapped.scheme
  def serverName: String                                 = wrapped.serverName
  def serverPort: Int                                    = wrapped.serverPort
  def remoteAddr: String                                 = wrapped.remoteAddr
  def remotePort: Int                                    = wrapped.remotePort
  def localAddr: String                                  = wrapped.localAddr
  def localPort: Int                                     = wrapped.localPort
  def locale: LanguageTag                                = wrapped.locale
  def locales: Seq[LanguageTag]                          = wrapped.locales
  def isSecure: Boolean                                  = wrapped.isSecure
  def getRequestDispatcher(path: String): Option[RequestDispatcher] = wrapped.getRequestDispatcher(path)
  def servletContext: ServletContext                     = wrapped.servletContext
  def startAsync(): AsyncContext                         = wrapped.startAsync()
  def startAsync(request: ServletRequest, response: ServletResponse): AsyncContext = wrapped.startAsync(request, response)
  def isAsyncStarted: Boolean                            = wrapped.isAsyncStarted
  def isAsyncSupported: Boolean                          = wrapped.isAsyncSupported
  def asyncContext: AsyncContext                         = wrapped.asyncContext
  def dispatcherType: DispatcherType                     = wrapped.dispatcherType
  def requestId: String                                  = wrapped.requestId
  def protocolRequestId: String                          = wrapped.protocolRequestId
  def servletConnection: ServletConnection               = wrapped.servletConnection
  def isBodyBuffered: Boolean                            = wrapped.isBodyBuffered
  def scheduler: com.anjunar.scalaee.http.spi.Scheduler  = wrapped.scheduler

/** Wraps a response and delegates everything (Spec 6.2.2). */
class ServletResponseWrapper(private var wrapped: ServletResponse) extends ServletResponse:
  def response: ServletResponse = wrapped
  def response_=(r: ServletResponse): Unit =
    if r == null then throw new IllegalArgumentException("the wrapped response cannot be null")
    wrapped = r

  def isWrapperFor(other: ServletResponse): Boolean = (wrapped eq other) || (wrapped match
    case w: ServletResponseWrapper => w.isWrapperFor(other)
    case _                         => false)

  def characterEncoding: String                   = wrapped.characterEncoding
  def characterEncoding_=(encoding: String): Unit = wrapped.characterEncoding = encoding
  def contentType: Option[String]                 = wrapped.contentType
  def contentType_=(value: String): Unit          = wrapped.contentType = value
  def contentLength: Option[Long]                 = wrapped.contentLength
  def contentLength_=(length: Long): Unit         = wrapped.contentLength = length
  def outputStream: ServletOutputStream           = wrapped.outputStream
  def writer: PrintWriter                         = wrapped.writer
  def bufferSize: Int                             = wrapped.bufferSize
  def bufferSize_=(size: Int): Unit               = wrapped.bufferSize = size
  def flushBuffer(): Unit                         = wrapped.flushBuffer()
  def resetBuffer(): Unit                         = wrapped.resetBuffer()
  def isCommitted: Boolean                        = wrapped.isCommitted
  def reset(): Unit                               = wrapped.reset()
  def locale: LanguageTag                         = wrapped.locale
  def locale_=(tag: LanguageTag): Unit            = wrapped.locale = tag
