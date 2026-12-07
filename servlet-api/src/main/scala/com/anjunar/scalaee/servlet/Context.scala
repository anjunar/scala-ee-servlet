package com.anjunar.scalaee.servlet

import com.anjunar.scalaee.reflection.ClassDescriptor

/** The deployment as its servlets see it (Spec ch. 4; docs/ARCHITECTURE.md 8.6). Removed: `getRealPath`, class-loader
  * resources, `getContext(path)`, `log`, the JSP methods and registration by class name (11.4).
  */
@com.anjunar.scalaee.servlet.annotation.Described
trait ServletContext:
  /** `""` for the root, else `/name` without a trailing slash. */
  def contextPath: String
  def servletContextName: String

  def getInitParameter(name: String): Option[String]
  def initParameterNames: Seq[String]
  /** Only while the context initialises; `false` if the parameter is set already. */
  def setInitParameter(name: String, value: String): Boolean

  def getAttribute(name: String): Option[Any]
  def attributeNames: Seq[String]
  /** Setting `null` removes the attribute. */
  def setAttribute(name: String, value: Any): Unit
  def removeAttribute(name: String): Unit

  /** `None` for a path that does not start with `/`. */
  def getRequestDispatcher(path: String): Option[RequestDispatcher]
  def getNamedDispatcher(servletName: String): Option[RequestDispatcher]

  def getMimeType(file: String): Option[String]

  /** 6 and 1: the version of the specification this container follows (Q-S4). */
  def majorVersion: Int = 6
  def minorVersion: Int = 1
  def effectiveMajorVersion: Int = 6
  def effectiveMinorVersion: Int = 1
  def serverInfo: String

  /** Programmatic registration (Spec 4.4), only while the context initialises: from a `ServletContainerInitializer` or
    * a `ServletContextListener` declared in the deployment. `None` if the name is taken.
    */
  def addServlet(name: String, servlet: Servlet): Option[ServletRegistration.Dynamic]
  def addServlet(name: String, servletClass: ClassDescriptor[? <: Servlet]): Option[ServletRegistration.Dynamic]
  def addFilter(name: String, filter: Filter): Option[FilterRegistration.Dynamic]
  def addFilter(name: String, filterClass: ClassDescriptor[? <: Filter]): Option[FilterRegistration.Dynamic]
  /** A listener of one or more of the types of 8.6; anything else throws `IllegalArgumentException`. */
  def addListener(listener: EventListener): Unit
  def addListener(listenerClass: ClassDescriptor[? <: EventListener]): Unit

  def getServletRegistration(name: String): Option[ServletRegistration]
  def servletRegistrations: Map[String, ServletRegistration]
  def getFilterRegistration(name: String): Option[FilterRegistration]
  def filterRegistrations: Map[String, FilterRegistration]

  /** In minutes; the deployment's default for new sessions. */
  def sessionTimeout: Int
  def sessionTimeout_=(minutes: Int): Unit

  /** The default for requests that declare no charset, and for responses (8.8): UTF-8 unless the deployment says
    * otherwise.
    */
  def requestCharacterEncoding: String
  def requestCharacterEncoding_=(encoding: String): Unit
  def responseCharacterEncoding: String
  def responseCharacterEncoding_=(encoding: String): Unit

/** A servlet's or a filter's registration (Spec 4.4). */
trait Registration:
  def name: String
  /** The class, when the registration names one; `None` for an instance. */
  def className: Option[String]
  def getInitParameter(name: String): Option[String]
  /** `false` if the parameter is set already. */
  def setInitParameter(name: String, value: String): Boolean
  /** The names that were already set; those are left as they were. */
  def setInitParameters(parameters: Map[String, String]): Set[String]
  def initParameters: Map[String, String]

trait ServletRegistration extends Registration:
  /** Adds URL patterns; returns those already mapped to another servlet, which are not added (Spec 4.4.1.3). */
  def addMapping(urlPatterns: String*): Set[String]
  def mappings: Seq[String]

object ServletRegistration:
  trait Dynamic extends ServletRegistration:
    def setLoadOnStartup(order: Int): Unit
    def setAsyncSupported(supported: Boolean): Unit
    def setMultipartConfig(config: MultipartConfigElement): Unit

trait FilterRegistration extends Registration:
  /** `isMatchAfter` false puts the mapping before those declared in the deployment, true after them (Spec 4.4.1.4). */
  def addMappingForServletNames(dispatcherTypes: Set[DispatcherType], isMatchAfter: Boolean, servletNames: String*): Unit
  def addMappingForUrlPatterns(dispatcherTypes: Set[DispatcherType], isMatchAfter: Boolean, urlPatterns: String*): Unit
  def servletNameMappings: Seq[String]
  def urlPatternMappings: Seq[String]

object FilterRegistration:
  trait Dynamic extends FilterRegistration:
    def setAsyncSupported(supported: Boolean): Unit

/** The multipart configuration of a servlet (`@MultipartConfig`, Spec 3.2; docs/ARCHITECTURE.md 8.8). Sizes in bytes; -1 is
  * unlimited within the deployment's entity limit.
  */
final case class MultipartConfigElement(
    location: String = "",
    maxFileSize: Long = -1L,
    maxRequestSize: Long = -1L,
    fileSizeThreshold: Int = 0
)

// -- filters (Spec ch. 6) -------------------------------------------------------------------------------------------------

/** A filter (Spec ch. 6; 8.5): it may wrap the request and the response, end the chain, or act after it. */
trait Filter:
  def init(config: FilterConfig): Unit = ()
  def doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain): Unit
  def destroy(): Unit = ()

trait FilterChain:
  def doFilter(request: ServletRequest, response: ServletResponse): Unit

trait FilterConfig:
  def filterName: String
  def servletContext: ServletContext
  def getInitParameter(name: String): Option[String]
  def initParameterNames: Seq[String]

/** A filter with its configuration kept (Jakarta's `GenericFilter`). */
abstract class GenericFilter extends Filter with FilterConfig:
  private var config: Option[FilterConfig] = None

  override def init(config: FilterConfig): Unit =
    this.config = Some(config)
    init()

  def init(): Unit = ()

  def filterConfig: FilterConfig =
    config.getOrElse(throw new IllegalStateException(s"${getClass.getName} is not initialised: init(config) has not run"))

  def filterName: String                             = filterConfig.filterName
  def servletContext: ServletContext                 = filterConfig.servletContext
  def getInitParameter(name: String): Option[String] = filterConfig.getInitParameter(name)
  def initParameterNames: Seq[String]                = filterConfig.initParameterNames

// -- listeners and events (Spec ch. 11) -----------------------------------------------------------------------------------

class ServletContextEvent(val servletContext: ServletContext) extends java.util.EventObject(servletContext)

class ServletContextAttributeEvent(context: ServletContext, val name: String, val value: Any) extends ServletContextEvent(context)

class ServletRequestEvent(val servletContext: ServletContext, val servletRequest: ServletRequest)
    extends java.util.EventObject(servletContext)

class ServletRequestAttributeEvent(context: ServletContext, request: ServletRequest, val name: String, val value: Any)
    extends ServletRequestEvent(context, request)

/** The marker of every listener of 8.6, as `java.util.EventListener` is Jakarta's; the Scala API's own, because Scala.js
  * has no `java.util.EventListener`.
  */
trait EventListener

/** Called in declaration order when the context initialises and in reverse order when it is destroyed (8.6). */
trait ServletContextListener extends EventListener:
  def contextInitialized(event: ServletContextEvent): Unit = ()
  def contextDestroyed(event: ServletContextEvent): Unit   = ()

trait ServletContextAttributeListener extends EventListener:
  def attributeAdded(event: ServletContextAttributeEvent): Unit    = ()
  /** `event.value` is the old value. */
  def attributeReplaced(event: ServletContextAttributeEvent): Unit = ()
  def attributeRemoved(event: ServletContextAttributeEvent): Unit  = ()

trait ServletRequestListener extends EventListener:
  def requestInitialized(event: ServletRequestEvent): Unit = ()
  def requestDestroyed(event: ServletRequestEvent): Unit   = ()

trait ServletRequestAttributeListener extends EventListener:
  def attributeAdded(event: ServletRequestAttributeEvent): Unit    = ()
  /** `event.value` is the old value. */
  def attributeReplaced(event: ServletRequestAttributeEvent): Unit = ()
  def attributeRemoved(event: ServletRequestAttributeEvent): Unit  = ()

// -- asynchronous processing (Spec 2.3.3.3, ch. 3 and 5; docs/ARCHITECTURE.md 10, S4) -------------------------------------

/** The asynchronous state of a request (10.1). */
trait AsyncContext:
  def request: ServletRequest
  def response: ServletResponse
  def hasOriginalRequestAndResponse: Boolean
  def dispatch(): Unit
  def dispatch(path: String): Unit
  def dispatch(context: ServletContext, path: String): Unit
  def complete(): Unit
  /** `complete()` on success; `onError` and an error dispatch on failure (10.1). */
  def completeWith(result: scala.concurrent.Future[Unit]): Unit
  /** The specification's `start(Runnable)`: a later turn of this request on its execution (10.2). */
  def start(body: => Unit): Unit
  /** Runs `body` as a later turn of this request after `delayMillis` on the server's clock (XR-RS1 point 9), as `start`
    * does: with the request's context, and not at all once the request completed. Cancel it to drop it. The test kit's
    * manual clock fires it when the test advances.
    */
  def schedule(delayMillis: Long)(body: => Unit): com.anjunar.scalaee.http.spi.Cancellable
  def addListener(listener: AsyncListener): Unit
  def addListener(listener: AsyncListener, request: ServletRequest, response: ServletResponse): Unit
  /** Milliseconds; 30,000 by default, 0 or less for none. */
  def timeout: Long
  def timeout_=(millis: Long): Unit

object AsyncContext:
  /** The attributes an asynchronous dispatch sets, from the request it was started with (Spec 9.7.2). */
  val AsyncRequestUri  = "jakarta.servlet.async.request_uri"
  val AsyncContextPath = "jakarta.servlet.async.context_path"
  val AsyncMapping     = "jakarta.servlet.async.mapping"
  val AsyncPathInfo    = "jakarta.servlet.async.path_info"
  val AsyncServletPath = "jakarta.servlet.async.servlet_path"
  val AsyncQueryString = "jakarta.servlet.async.query_string"
  /** Milliseconds, as the specification sets it. */
  val DefaultTimeout   = 30000L

final class AsyncEvent(
    val asyncContext: AsyncContext,
    val suppliedRequest: Option[ServletRequest],
    val suppliedResponse: Option[ServletResponse],
    val throwable: Option[Throwable]
)

trait AsyncListener extends EventListener:
  def onComplete(event: AsyncEvent): Unit   = ()
  def onTimeout(event: AsyncEvent): Unit    = ()
  def onError(event: AsyncEvent): Unit      = ()
  def onStartAsync(event: AsyncEvent): Unit = ()

trait ReadListener extends EventListener:
  def onDataAvailable(): Unit
  def onAllDataRead(): Unit
  def onError(t: Throwable): Unit

trait WriteListener extends EventListener:
  def onWritePossible(): Unit
  def onError(t: Throwable): Unit
