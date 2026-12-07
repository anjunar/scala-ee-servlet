package com.anjunar.scalaee.servlet.http

import java.io.InputStream

import com.anjunar.scalaee.http.Cookie
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*

/** An HTTP servlet (Spec 2.1.1; docs/ARCHITECTURE.md 11.3): `service` dispatches by method to `doGet`, `doPost`, …
  * A method the servlet does not override answers 405 with `Allow`.
  */
abstract class HttpServlet extends GenericServlet:
  /** Takes an HTTP request and response and calls the protected `service`. */
  def service(request: ServletRequest, response: ServletResponse): Unit =
    (request, response) match
      case (rq: HttpServletRequest, rs: HttpServletResponse) => service(rq, rs)
      case _ => throw new ServletException("an HttpServlet serves HTTP requests only")

  protected def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
    request.method match
      case "GET"     => doGet(request, response)
      case "HEAD"    => doHead(request, response)
      case "POST"    => doPost(request, response)
      case "PUT"     => doPut(request, response)
      case "DELETE"  => doDelete(request, response)
      case "PATCH"   => doPatch(request, response)
      case "OPTIONS" => doOptions(request, response)
      case "TRACE"   => doTrace(request, response)
      case _         => response.sendError(HttpServletResponse.SC_NOT_IMPLEMENTED, s"method ${request.method} is not implemented")

  protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit    = notAllowed(request, response)
  /** Runs `doGet`; the engine drops the body and the container keeps the `Content-Length` it would have had. */
  protected def doHead(request: HttpServletRequest, response: HttpServletResponse): Unit   = doGet(request, response)
  protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit   = notAllowed(request, response)
  protected def doPut(request: HttpServletRequest, response: HttpServletResponse): Unit    = notAllowed(request, response)
  protected def doDelete(request: HttpServletRequest, response: HttpServletResponse): Unit = notAllowed(request, response)
  protected def doPatch(request: HttpServletRequest, response: HttpServletResponse): Unit  = notAllowed(request, response)
  /** Answers 405: echoing the request, as the specification's default does, would echo its cookies too. */
  protected def doTrace(request: HttpServletRequest, response: HttpServletResponse): Unit  = notAllowed(request, response)

  /** Answers 200 with `Allow` from `allowedMethods`. */
  protected def doOptions(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.setHeader("Allow", allowedMethods.mkString(", "))

  /** The methods `Allow` names. The specification finds the overridden `doX` methods by Java reflection, which this
    * container does not use (4.2): a servlet overrides this to name its own. The default names every method `service`
    * dispatches but `TRACE`.
    */
  protected def allowedMethods: Seq[String] = Seq("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")

  private def notAllowed(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.setHeader("Allow", allowedMethods.mkString(", "))
    response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, s"method ${request.method} is not supported by this URL")

/** A filter for HTTP requests (Jakarta's `HttpFilter`). */
abstract class HttpFilter extends GenericFilter:
  def doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain): Unit =
    (request, response) match
      case (rq: HttpServletRequest, rs: HttpServletResponse) => doFilter(rq, rs, chain)
      case _ => throw new ServletException("an HttpFilter filters HTTP requests only")

  protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    chain.doFilter(request, response)

/** An HTTP request (Spec ch. 3; 8.8). */
@com.anjunar.scalaee.servlet.annotation.Described
trait HttpServletRequest extends ServletRequest:
  def method: String
  /** The path as the client sent it, without the query, still encoded. */
  def requestURI: String
  /** Scheme, host, port and `requestURI`, without the query. */
  def requestURL: String
  def contextPath: String
  /** Decoded; `""` for a path mapping of the whole space and the context root. */
  def servletPath: String
  /** Decoded; `None` where the mapping leaves nothing (exact and extension matches). */
  def pathInfo: Option[String]
  def queryString: Option[String]
  def httpServletMapping: HttpServletMapping

  def getHeader(name: String): Option[String]
  def getHeaders(name: String): Seq[String]
  def headerNames: Seq[String]
  /** `None` if absent; a value that is not a number throws `NumberFormatException`. */
  def getIntHeader(name: String): Option[Int]
  /** Milliseconds since the epoch; `None` if absent; a value that is not an HTTP date throws
    * `IllegalArgumentException`.
    */
  def getDateHeader(name: String): Option[Long]

  /** The request's cookies, name and value only. */
  def cookies: Seq[Cookie]

  // Security (Q-S7, XR-RS1 point 10): what the application's authentication mechanism set, else none.
  /** The principal of `authentication`. */
  def userPrincipal: Option[UserPrincipal]
  /** The principal's name. */
  def remoteUser: Option[String]
  def authType: Option[String]
  /** Whether the authenticated user is in `role`: false without an authentication and for `*`; `**` is any
    * authenticated user (Spec 13.3).
    */
  def isUserInRole(role: String): Boolean
  /** Set by a filter (`setAuthentication`) or a core handler in front of the deployment (`Authentication.Key`). */
  def authentication: Option[Authentication]
  /** Authenticates this request, its dispatches and its asynchronous turns as `authentication` (an exchange attachment,
    * so every wrapper sees it). A method, not `authentication_=`, for the reason of `setCharacterEncoding`.
    */
  def setAuthentication(authentication: Authentication): Unit
  /** Removes the authentication (the specification's `logout`). */
  def logout(): Unit

  // Sessions (9).
  def getSession(create: Boolean): Option[HttpSession]
  def getSession(): HttpSession
  def changeSessionId(): String
  def requestedSessionId: Option[String]
  def isRequestedSessionIdValid: Boolean
  def isRequestedSessionIdFromCookie: Boolean

  // Parts (8.8).
  def parts: Seq[Part]
  def getPart(name: String): Option[Part]

  /** 10.5: S4. */
  def upgrade[T <: HttpUpgradeHandler](handlerClass: ClassDescriptor[T]): T

  def trailerFields: Map[String, String]
  def isTrailerFieldsReady: Boolean

/** An HTTP response (Spec ch. 5; 8.8). Headers set after the commit are ignored, as the specification says. */
trait HttpServletResponse extends ServletResponse:
  def status: Int
  def status_=(code: Int): Unit

  def addCookie(cookie: Cookie): Unit
  def containsHeader(name: String): Boolean
  def getHeader(name: String): Option[String]
  def getHeaders(name: String): Seq[String]
  def headerNames: Seq[String]
  def setHeader(name: String, value: String): Unit
  def addHeader(name: String, value: String): Unit
  def setIntHeader(name: String, value: Int): Unit
  def addIntHeader(name: String, value: Int): Unit
  def setDateHeader(name: String, epochMillis: Long): Unit
  def addDateHeader(name: String, epochMillis: Long): Unit

  /** Commits the response with `code`: the deployment's error page for it, or a short plain answer (8.7). Throws
    * `IllegalStateException` after the commit.
    */
  def sendError(code: Int, message: String): Unit
  def sendError(code: Int): Unit
  /** 302 to `location`, made absolute against the request; throws `IllegalStateException` after the commit. */
  def sendRedirect(location: String): Unit
  /** Servlet 6.1: the status (a 3xx) and whether to clear the buffer (K25). */
  def sendRedirect(location: String, code: Int, clearBuffer: Boolean): Unit
  def sendRedirect(location: String, code: Int): Unit
  def sendRedirect(location: String, clearBuffer: Boolean): Unit

object HttpServletResponse:
  val SC_CONTINUE                        = 100
  val SC_SWITCHING_PROTOCOLS             = 101
  val SC_OK                              = 200
  val SC_CREATED                         = 201
  val SC_ACCEPTED                        = 202
  val SC_NON_AUTHORITATIVE_INFORMATION   = 203
  val SC_NO_CONTENT                      = 204
  val SC_RESET_CONTENT                   = 205
  val SC_PARTIAL_CONTENT                 = 206
  val SC_MULTIPLE_CHOICES                = 300
  val SC_MOVED_PERMANENTLY               = 301
  val SC_FOUND                           = 302
  val SC_SEE_OTHER                       = 303
  val SC_NOT_MODIFIED                    = 304
  val SC_TEMPORARY_REDIRECT              = 307
  val SC_PERMANENT_REDIRECT              = 308
  val SC_BAD_REQUEST                     = 400
  val SC_UNAUTHORIZED                    = 401
  val SC_FORBIDDEN                       = 403
  val SC_NOT_FOUND                       = 404
  val SC_METHOD_NOT_ALLOWED              = 405
  val SC_NOT_ACCEPTABLE                  = 406
  val SC_REQUEST_TIMEOUT                 = 408
  val SC_CONFLICT                        = 409
  val SC_GONE                            = 410
  val SC_LENGTH_REQUIRED                 = 411
  val SC_PRECONDITION_FAILED             = 412
  val SC_REQUEST_ENTITY_TOO_LARGE        = 413
  val SC_UNSUPPORTED_MEDIA_TYPE          = 415
  val SC_EXPECTATION_FAILED              = 417
  val SC_UNPROCESSABLE_CONTENT           = 422
  val SC_TOO_MANY_REQUESTS               = 429
  val SC_INTERNAL_SERVER_ERROR           = 500
  val SC_NOT_IMPLEMENTED                 = 501
  val SC_BAD_GATEWAY                     = 502
  val SC_SERVICE_UNAVAILABLE             = 503
  val SC_GATEWAY_TIMEOUT                 = 504
  val SC_HTTP_VERSION_NOT_SUPPORTED      = 505

class HttpServletRequestWrapper(initial: HttpServletRequest) extends ServletRequestWrapper(initial) with HttpServletRequest:
  private def http: HttpServletRequest = this.request.asInstanceOf[HttpServletRequest]

  def method: String                             = http.method
  def requestURI: String                         = http.requestURI
  def requestURL: String                         = http.requestURL
  def contextPath: String                        = http.contextPath
  def servletPath: String                        = http.servletPath
  def pathInfo: Option[String]                   = http.pathInfo
  def queryString: Option[String]                = http.queryString
  def httpServletMapping: HttpServletMapping     = http.httpServletMapping
  def getHeader(name: String): Option[String]    = http.getHeader(name)
  def getHeaders(name: String): Seq[String]      = http.getHeaders(name)
  def headerNames: Seq[String]                   = http.headerNames
  def getIntHeader(name: String): Option[Int]    = http.getIntHeader(name)
  def getDateHeader(name: String): Option[Long]  = http.getDateHeader(name)
  def cookies: Seq[Cookie]                       = http.cookies
  def userPrincipal: Option[UserPrincipal]       = http.userPrincipal
  def remoteUser: Option[String]                 = http.remoteUser
  def authType: Option[String]                   = http.authType
  def isUserInRole(role: String): Boolean        = http.isUserInRole(role)
  def authentication: Option[Authentication]     = http.authentication
  def setAuthentication(authentication: Authentication): Unit = http.setAuthentication(authentication)
  def logout(): Unit                             = http.logout()
  def getSession(create: Boolean): Option[HttpSession] = http.getSession(create)
  def getSession(): HttpSession                  = http.getSession()
  def changeSessionId(): String                  = http.changeSessionId()
  def requestedSessionId: Option[String]         = http.requestedSessionId
  def isRequestedSessionIdValid: Boolean         = http.isRequestedSessionIdValid
  def isRequestedSessionIdFromCookie: Boolean    = http.isRequestedSessionIdFromCookie
  def parts: Seq[Part]                           = http.parts
  def getPart(name: String): Option[Part]        = http.getPart(name)
  def upgrade[T <: HttpUpgradeHandler](handlerClass: ClassDescriptor[T]): T = http.upgrade(handlerClass)
  def trailerFields: Map[String, String]         = http.trailerFields
  def isTrailerFieldsReady: Boolean              = http.isTrailerFieldsReady

class HttpServletResponseWrapper(initial: HttpServletResponse) extends ServletResponseWrapper(initial) with HttpServletResponse:
  private def http: HttpServletResponse = this.response.asInstanceOf[HttpServletResponse]

  def status: Int                                    = http.status
  def status_=(code: Int): Unit                      = http.status = code
  def addCookie(cookie: Cookie): Unit                = http.addCookie(cookie)
  def containsHeader(name: String): Boolean          = http.containsHeader(name)
  def getHeader(name: String): Option[String]        = http.getHeader(name)
  def getHeaders(name: String): Seq[String]          = http.getHeaders(name)
  def headerNames: Seq[String]                       = http.headerNames
  def setHeader(name: String, value: String): Unit   = http.setHeader(name, value)
  def addHeader(name: String, value: String): Unit   = http.addHeader(name, value)
  def setIntHeader(name: String, value: Int): Unit   = http.setIntHeader(name, value)
  def addIntHeader(name: String, value: Int): Unit   = http.addIntHeader(name, value)
  def setDateHeader(name: String, epochMillis: Long): Unit = http.setDateHeader(name, epochMillis)
  def addDateHeader(name: String, epochMillis: Long): Unit = http.addDateHeader(name, epochMillis)
  def sendError(code: Int, message: String): Unit    = http.sendError(code, message)
  def sendError(code: Int): Unit                     = http.sendError(code)
  def sendRedirect(location: String): Unit           = http.sendRedirect(location)
  def sendRedirect(location: String, code: Int, clearBuffer: Boolean): Unit = http.sendRedirect(location, code, clearBuffer)
  def sendRedirect(location: String, code: Int): Unit = http.sendRedirect(location, code)
  def sendRedirect(location: String, clearBuffer: Boolean): Unit = http.sendRedirect(location, clearBuffer)

/** Which rule of Spec 12.2 mapped a request (8.4). */
enum MappingMatch:
  case ContextRoot, Default, Exact, Extension, Path

/** How a request was mapped to its servlet (Spec 12.3). `matchValue` is the part of the path that matched, without its
  * leading `/`.
  */
final case class HttpServletMapping(matchValue: String, pattern: String, servletName: String, mappingMatch: MappingMatch)

/** A session (Spec ch. 7; 9): a view of the core's session. */
@com.anjunar.scalaee.servlet.annotation.Described
trait HttpSession:
  def id: String
  def creationTime: Long
  def lastAccessedTime: Long
  def servletContext: ServletContext
  /** Seconds; 0 or less never expires. */
  def maxInactiveInterval: Int
  def maxInactiveInterval_=(seconds: Int): Unit
  def getAttribute(name: String): Option[Any]
  def attributeNames: Seq[String]
  def setAttribute(name: String, value: Any): Unit
  def removeAttribute(name: String): Unit
  def invalidate(): Unit
  def isNew: Boolean

class HttpSessionEvent(val session: HttpSession) extends java.util.EventObject(session)

class HttpSessionBindingEvent(session: HttpSession, val name: String, val value: Any) extends HttpSessionEvent(session)

trait HttpSessionListener extends com.anjunar.scalaee.servlet.EventListener:
  def sessionCreated(event: HttpSessionEvent): Unit   = ()
  def sessionDestroyed(event: HttpSessionEvent): Unit = ()

trait HttpSessionAttributeListener extends com.anjunar.scalaee.servlet.EventListener:
  def attributeAdded(event: HttpSessionBindingEvent): Unit    = ()
  def attributeReplaced(event: HttpSessionBindingEvent): Unit = ()
  def attributeRemoved(event: HttpSessionBindingEvent): Unit  = ()

trait HttpSessionIdListener extends com.anjunar.scalaee.servlet.EventListener:
  def sessionIdChanged(event: HttpSessionEvent, oldSessionId: String): Unit

/** A part of a `multipart/form-data` request (Spec 3.2; 8.8). */
trait Part:
  def name: String
  def submittedFileName: Option[String]
  def contentType: Option[String]
  def size: Long
  def inputStream: InputStream
  def getHeader(name: String): Option[String]
  def getHeaders(name: String): Seq[String]
  def headerNames: Seq[String]
  /** Writes the part to `fileName`, resolved against the multipart location (Spec 3.2). A part the container kept in a
    * temporary file is moved there: write it once, and read it before, not after.
    */
  def write(fileName: String): Unit
  def delete(): Unit

/** The handler of an upgraded connection (10.5; S4). */
trait HttpUpgradeHandler:
  def init(connection: WebConnection): Unit
  def destroy(): Unit

trait WebConnection extends AutoCloseable:
  def inputStream: ServletInputStream
  def outputStream: com.anjunar.scalaee.servlet.ServletOutputStream
