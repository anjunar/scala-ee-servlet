package com.anjunar.scalaee.servlet.s0.servlet

import java.io.{BufferedReader, InputStream, OutputStream, PrintWriter}

import scala.annotation.StaticAnnotation
import scala.concurrent.Future

import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.servlet.s0.http.Cookie

/** S0's servlet API (ARCHITECTURE.md 11): the shapes of 11.1 for what the experiments use, not the whole API. */

/** 11.2, reduced to one pattern for S0. Carriers are found in Reflection's registry (8.2). */
@reflect final class WebServlet(val value: String, val asyncSupported: Boolean = false) extends StaticAnnotation

@reflect final class WebFilter(val value: String, val asyncSupported: Boolean = false) extends StaticAnnotation

class ServletException(message: String, cause: Throwable = null) extends RuntimeException(message, cause)

/** The problems of a deployment, collected and thrown together (8.2). */
final class DeploymentException(val problems: Seq[String]) extends RuntimeException(problems.mkString("; "))

enum MappingMatch:
  case ContextRoot, Default, Exact, Extension, Path

enum DispatcherType:
  case Request, Forward, Include, Error, Async

final case class HttpServletMapping(matchValue: String, pattern: String, servletName: String, mappingMatch: MappingMatch)

trait ServletContext:
  def contextPath: String
  def getAttribute(name: String): Option[Any]
  def setAttribute(name: String, value: Any): Unit

trait ServletConfig:
  def servletName: String
  def servletContext: ServletContext

abstract class HttpServlet:
  private var config: Option[ServletConfig] = None

  def init(config: ServletConfig): Unit =
    this.config = Some(config)
    init()
  def init(): Unit    = ()
  def destroy(): Unit = ()
  def servletConfig: ServletConfig = config.getOrElse(throw new IllegalStateException("not initialised"))

  def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
    request.method match
      case "GET"     => doGet(request, response)
      case "HEAD"    => doHead(request, response)
      case "POST"    => doPost(request, response)
      case "PUT"     => doPut(request, response)
      case "DELETE"  => doDelete(request, response)
      case "PATCH"   => doPatch(request, response)
      case "OPTIONS" => doOptions(request, response)
      case "TRACE"   => notAllowed(response)
      case _         => response.sendError(501)

  protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit    = notAllowed(response)
  protected def doHead(request: HttpServletRequest, response: HttpServletResponse): Unit   = doGet(request, response)
  protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit   = notAllowed(response)
  protected def doPut(request: HttpServletRequest, response: HttpServletResponse): Unit    = notAllowed(response)
  protected def doDelete(request: HttpServletRequest, response: HttpServletResponse): Unit = notAllowed(response)
  protected def doPatch(request: HttpServletRequest, response: HttpServletResponse): Unit  = notAllowed(response)
  protected def doOptions(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.setHeader("Allow", "GET, HEAD, POST, PUT, DELETE, PATCH, OPTIONS")
  private def notAllowed(response: HttpServletResponse): Unit = response.sendError(405)

trait FilterChain:
  def doFilter(request: HttpServletRequest, response: HttpServletResponse): Unit

trait Filter:
  def init(): Unit = ()
  def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit
  def destroy(): Unit = ()

trait ServletRequestListener:
  def requestInitialized(request: HttpServletRequest): Unit = ()
  def requestDestroyed(request: HttpServletRequest): Unit   = ()

trait HttpSessionListener:
  def sessionCreated(session: HttpSession): Unit   = ()
  def sessionDestroyed(session: HttpSession): Unit = ()
  def sessionIdChanged(session: HttpSession, oldId: String): Unit = ()

trait HttpSession:
  def id: String
  def getAttribute(name: String): Option[Any]
  def setAttribute(name: String, value: Any): Unit
  def removeAttribute(name: String): Unit
  def attributeNames: Seq[String]
  def invalidate(): Unit
  def isNew: Boolean
  def maxInactiveInterval: Int
  def maxInactiveInterval_=(seconds: Int): Unit

trait Part:
  def name: String
  def submittedFileName: Option[String]
  def contentType: Option[String]
  def size: Long
  def bytes: Array[Byte]
  def inputStream: InputStream

trait AsyncListener:
  def onComplete(): Unit             = ()
  def onError(t: Throwable): Unit    = ()

trait AsyncContext:
  def complete(): Unit
  /** `complete()` on success; a 500 and `complete()` on failure (10.1). */
  def completeWith(result: Future[Unit]): Unit
  /** The specification's `start(Runnable)`: a later turn of this request (10.2). */
  def start(body: => Unit): Unit
  def addListener(listener: AsyncListener): Unit

trait HttpServletRequest:
  def method: String
  def requestURI: String
  def contextPath: String
  def servletPath: String
  def pathInfo: Option[String]
  def queryString: Option[String]
  def getHeader(name: String): Option[String]
  def getHeaders(name: String): Seq[String]
  def headerNames: Seq[String]
  def getParameter(name: String): Option[String]
  def getParameterValues(name: String): Seq[String]
  def parameterNames: Seq[String]
  def contentType: Option[String]
  def contentLength: Long
  def characterEncoding: Option[String]
  def inputStream: InputStream
  def reader: BufferedReader
  def cookies: Seq[(String, String)]
  def getSession(): HttpSession
  def getSession(create: Boolean): Option[HttpSession]
  def changeSessionId(): String
  def getAttribute(name: String): Option[Any]
  def setAttribute(name: String, value: Any): Unit
  def parts: Seq[Part]
  def getPart(name: String): Option[Part]
  def startAsync(): AsyncContext
  def isAsyncStarted: Boolean
  def isAsyncSupported: Boolean
  /** 7.3: whether the container read the body before `service` (contract B). */
  def isBodyBuffered: Boolean
  def httpServletMapping: HttpServletMapping
  def isSecure: Boolean
  def remoteAddr: String

trait HttpServletResponse:
  def status: Int
  def status_=(code: Int): Unit
  def setHeader(name: String, value: String): Unit
  def addHeader(name: String, value: String): Unit
  def getHeader(name: String): Option[String]
  def contentType: Option[String]
  def contentType_=(value: String): Unit
  def characterEncoding: String
  def characterEncoding_=(value: String): Unit
  def writer: PrintWriter
  def outputStream: OutputStream
  def isCommitted: Boolean
  def flushBuffer(): Unit
  def resetBuffer(): Unit
  def sendError(code: Int, message: String = ""): Unit
  def sendRedirect(location: String): Unit
  def addCookie(cookie: Cookie): Unit
