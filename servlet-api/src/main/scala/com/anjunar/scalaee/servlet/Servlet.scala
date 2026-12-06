package com.anjunar.scalaee.servlet

/** A servlet (Servlet 6.1, ch. 2; docs/ARCHITECTURE.md 11.3). The container creates one instance per declaration, calls
  * `init` once, `service` for every request, concurrently on the JVM, and `destroy` once when the deployment stops.
  */
trait Servlet:
  def init(config: ServletConfig): Unit
  def servletConfig: ServletConfig
  def service(request: ServletRequest, response: ServletResponse): Unit
  def servletInfo: String = ""
  def destroy(): Unit

/** What the container tells a servlet about its declaration (Spec 2.3.2). */
trait ServletConfig:
  def servletName: String
  def servletContext: ServletContext
  def getInitParameter(name: String): Option[String]
  def initParameterNames: Seq[String]

/** A protocol-independent servlet with the configuration kept (Jakarta's `GenericServlet`). Override `init()` rather than
  * `init(config)`; one that overrides `init(config)` calls `super.init(config)` first.
  */
abstract class GenericServlet extends Servlet with ServletConfig:
  private var config: Option[ServletConfig] = None

  def init(config: ServletConfig): Unit =
    this.config = Some(config)
    init()

  /** Called by `init(config)` once the configuration is kept. */
  def init(): Unit = ()

  def destroy(): Unit = ()

  def servletConfig: ServletConfig =
    config.getOrElse(throw new IllegalStateException(s"${getClass.getName} is not initialised: init(config) has not run"))

  def servletName: String                            = servletConfig.servletName
  def servletContext: ServletContext                 = servletConfig.servletContext
  def getInitParameter(name: String): Option[String] = servletConfig.getInitParameter(name)
  def initParameterNames: Seq[String]                = servletConfig.initParameterNames

/** The general failure of a servlet or a filter (11.6): unchecked, as Scala has no checked exceptions. The container
  * answers it with 500 and the error pages of 8.7 match its root cause.
  */
class ServletException(message: String, cause: Throwable) extends RuntimeException(message, cause):
  def this(message: String) = this(message, null)
  def this(cause: Throwable) = this(if cause == null then null else cause.toString, cause)

  /** The cause, as the specification's `getRootCause`. */
  def rootCause: Option[Throwable] = Option(getCause)

/** A servlet or filter that is unavailable, permanently or for `unavailableSeconds` (Spec 2.3.3.2). Thrown by `init`,
  * the container takes the servlet out of service; thrown by `service`, the request is answered with 503.
  */
class UnavailableException(message: String, val unavailableSeconds: Int) extends ServletException(message):
  def this(message: String) = this(message, -1)
  def isPermanent: Boolean = unavailableSeconds <= 0

/** The dispatcher types of Spec 6.2.5: how a request reached a filter or a servlet. */
enum DispatcherType:
  case Forward, Include, Request, Async, Error

/** A forward or an include to another resource of the deployment (Spec ch. 9), with the request attributes the
  * specification defines in the companion.
  */
trait RequestDispatcher:
  def forward(request: ServletRequest, response: ServletResponse): Unit
  def include(request: ServletRequest, response: ServletResponse): Unit

object RequestDispatcher:
  val ForwardRequestUri  = "jakarta.servlet.forward.request_uri"
  val ForwardContextPath = "jakarta.servlet.forward.context_path"
  val ForwardMapping     = "jakarta.servlet.forward.mapping"
  val ForwardPathInfo    = "jakarta.servlet.forward.path_info"
  val ForwardServletPath = "jakarta.servlet.forward.servlet_path"
  val ForwardQueryString = "jakarta.servlet.forward.query_string"

  val IncludeRequestUri  = "jakarta.servlet.include.request_uri"
  val IncludeContextPath = "jakarta.servlet.include.context_path"
  val IncludeMapping     = "jakarta.servlet.include.mapping"
  val IncludePathInfo    = "jakarta.servlet.include.path_info"
  val IncludeServletPath = "jakarta.servlet.include.servlet_path"
  val IncludeQueryString = "jakarta.servlet.include.query_string"

  val ErrorException     = "jakarta.servlet.error.exception"
  val ErrorExceptionType = "jakarta.servlet.error.exception_type"
  val ErrorMessage       = "jakarta.servlet.error.message"
  val ErrorRequestUri    = "jakarta.servlet.error.request_uri"
  val ErrorServletName   = "jakarta.servlet.error.servlet_name"
  val ErrorStatusCode    = "jakarta.servlet.error.status_code"
  val ErrorQueryString   = "jakarta.servlet.error.query_string"
  val ErrorMethod        = "jakarta.servlet.error.method"

/** Found by the container's discovery when it carries `@HandlesTypes` (8.2), and run before the listeners when the
  * deployment starts, with the described classes its `@HandlesTypes` names: their subtypes and the classes they
  * annotate. Not found through `META-INF/services`.
  */
trait ServletContainerInitializer:
  def onStartup(classes: Seq[com.anjunar.scalaee.reflection.ClassDescriptor[?]], context: ServletContext): Unit
