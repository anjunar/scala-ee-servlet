package com.anjunar.scalaee.servlet.container

import scala.collection.mutable

import com.anjunar.scalaee.http.{HandlerWrapper, ResourceManager}
import com.anjunar.scalaee.http.handlers.MimeMappings
import com.anjunar.scalaee.http.session.{SessionConfig, SessionManager}
import com.anjunar.scalaee.reflection.{ClassDescriptor, Invocability, Reflection}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.annotation.*

/** Creates one servlet, filter or listener and releases it (docs/ARCHITECTURE.md 8.3, Undertow's `InstanceFactory`). */
trait InstanceFactory[+T]:
  def createInstance(): InstanceHandle[T]

trait InstanceHandle[+T]:
  def instance: T
  def release(): Unit

object InstanceFactory:
  /** The application built the object itself (Undertow's `ImmediateInstanceFactory`). */
  def immediate[T](value: T): InstanceFactory[T] = () =>
    new InstanceHandle[T]:
      def instance: T     = value
      def release(): Unit = ()

  /** The default without CDI: Reflection's constructor dispatcher on the public no-argument constructor. A class without
    * one is the deployment problem W104.
    */
  def reflective[T](descriptor: ClassDescriptor[T]): InstanceFactory[T] =
    val constructor = descriptor.constructors.find(c => c.parameters.isEmpty && c.invocability == Invocability.Invocable)
      .getOrElse(throw new DeploymentException(Seq(DeploymentProblem("W104",
        s"${descriptor.fullName} has no described public no-argument constructor; give it one or an instance factory (8.3)"))))
    () =>
      val value = constructor.newInstance()
      new InstanceHandle[T]:
        def instance: T     = value
        def release(): Unit = ()

/** One problem of a deployment, with its stable code (8.2). */
final case class DeploymentProblem(code: String, message: String):
  override def toString: String = s"$code $message"

/** The problems of a deployment, collected and thrown together (8.2, 11.6). */
final class DeploymentException(val problems: Seq[DeploymentProblem])
    extends RuntimeException(problems.mkString("deployment failed: ", "; ", ""))

/** Wraps every turn of a request (8.1): an integration binds what it needs around `body` and unbinds it after. `first`
  * is true for the turn in which the request starts; later turns belong to asynchronous requests (S4).
  */
trait RequestSetupAction:
  def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T

/** What a set-up action sees of a request: the request itself, and notes for its own state (CDI's snapshot, 12.2). */
trait HttpServletRequestHandle:
  def request: com.anjunar.scalaee.servlet.http.HttpServletRequest
  def notes: mutable.Map[String, Any]
  /** Whether the request has ended: true at the end of the turn in which it completed, after the request listeners'
    * `requestDestroyed`, so that an integration ends its own per-request state last (12.2).
    */
  def ended: Boolean

/** Where a servlet, a filter or a listener comes from: a class, to be created by the deployment's class factory, or a
  * factory of the application's.
  */
enum Source[+T]:
  case Described(descriptor: ClassDescriptor[? <: T])
  case Factory(factory: InstanceFactory[T])

  def className: Option[String] = this match
    case Described(d) => Some(d.fullName)
    case Factory(_)   => None

/** A servlet of a deployment (Undertow's `ServletInfo`, 8.2). */
final class ServletInfo(val name: String, val source: Source[Servlet]):
  val mappings                                  = mutable.ArrayBuffer.empty[String]
  val initParams                                = mutable.LinkedHashMap.empty[String, String]
  var loadOnStartup: Int                        = -1
  var asyncSupported: Boolean                   = false
  /** `@Streaming`: needs contract A (7.3). */
  var streaming: Boolean                        = false
  /** `None`: the platform decides (contract B where it cannot block); `Some(true)` buffers the body on every platform. */
  var bufferRequestBody: Option[Boolean]        = None
  var multipartConfig: Option[MultipartConfigElement] = None

  def addMapping(pattern: String): ServletInfo              = { mappings += pattern; this }
  def addMappings(patterns: String*): ServletInfo           = { mappings ++= patterns; this }
  def addInitParam(name: String, value: String): ServletInfo = { initParams.update(name, value); this }
  def setLoadOnStartup(order: Int): ServletInfo             = { loadOnStartup = order; this }
  def setAsyncSupported(supported: Boolean): ServletInfo    = { asyncSupported = supported; this }
  def setStreaming(value: Boolean): ServletInfo             = { streaming = value; this }
  def setBufferRequestBody(value: Boolean): ServletInfo     = { bufferRequestBody = Some(value); this }
  def setMultipartConfig(config: MultipartConfigElement): ServletInfo = { multipartConfig = Some(config); this }
  override def toString: String = s"ServletInfo($name, ${mappings.mkString(", ")})"

/** A filter of a deployment (8.5). */
final class FilterInfo(val name: String, val source: Source[Filter]):
  val initParams                 = mutable.LinkedHashMap.empty[String, String]
  var asyncSupported: Boolean    = false

  def addInitParam(name: String, value: String): FilterInfo = { initParams.update(name, value); this }
  def setAsyncSupported(supported: Boolean): FilterInfo    = { asyncSupported = supported; this }
  override def toString: String = s"FilterInfo($name)"

/** A filter mapping: URL patterns or servlet names, for some dispatcher types, in declaration order (Spec 6.2.4). */
final case class FilterMappingInfo(
    filterName: String,
    target: FilterMappingInfo.Target,
    dispatcherTypes: Set[DispatcherType]
)

object FilterMappingInfo:
  enum Target:
    case UrlPattern(pattern: String)
    case ServletName(name: String)

/** A listener of one or more of the types of 8.6. */
final class ListenerInfo(val source: Source[com.anjunar.scalaee.servlet.EventListener]):
  override def toString: String = s"ListenerInfo(${source.className.getOrElse("instance")})"

/** An error page (8.7): a status code or an exception type mapped to a location of the deployment; with neither, the
  * default page for every error no other page answers (Spec 10.9.2).
  */
final case class ErrorPage(location: String, code: Option[Int], exceptionType: Option[Class[? <: Throwable]])

/** A `ServletContainerInitializer` with the classes it handles (8.2). */
final class InitializerInfo(val source: Source[ServletContainerInitializer], val handlesTypes: Seq[Class[?]]):
  override def toString: String = s"InitializerInfo(${source.className.getOrElse("instance")})"

/** A deployment's description, programmatic and discovered (8.2), after Undertow's `DeploymentInfo`. Built before
  * `deploy()`; not changed afterwards except through the servlet context while it initialises.
  */
final class DeploymentInfo:
  var deploymentName: String                = "deployment"
  var displayName: String                   = ""
  var contextPath: String                   = ""
  val servlets                              = mutable.ArrayBuffer.empty[ServletInfo]
  val filters                               = mutable.ArrayBuffer.empty[FilterInfo]
  val filterMappings                        = mutable.ArrayBuffer.empty[FilterMappingInfo]
  val listeners                             = mutable.ArrayBuffer.empty[ListenerInfo]
  val initializers                          = mutable.ArrayBuffer.empty[InitializerInfo]
  val initParameters                        = mutable.LinkedHashMap.empty[String, String]
  val errorPages                            = mutable.ArrayBuffer.empty[ErrorPage]
  val initialHandlerChainWrappers           = mutable.ArrayBuffer.empty[HandlerWrapper]
  val outerHandlerChainWrappers             = mutable.ArrayBuffer.empty[HandlerWrapper]
  val innerHandlerChainWrappers             = mutable.ArrayBuffer.empty[HandlerWrapper]
  val setupActions                          = mutable.ArrayBuffer.empty[RequestSetupAction]
  /** The request and response charset where none is declared (8.8): UTF-8, not the specification's ISO-8859-1. */
  var defaultRequestEncoding: String        = "UTF-8"
  var defaultResponseEncoding: String       = "UTF-8"
  var defaultLocale: LanguageTag            = LanguageTag.English
  /** The largest request body; 10 MB. A buffered body (contract B) is read up to it (7.3). */
  var maxEntitySize: Long                   = 10L * 1024 * 1024
  /** `None`: buffer where the platform cannot block (7.3); `Some(true)` buffers everywhere. */
  var bufferRequestBodies: Option[Boolean]  = None
  var responseBufferSize: Int               = 8192
  /** Contract B on a platform that cannot block: what the client may leave unread before the request fails (7.3). */
  var maxPendingResponseBytes: Long         = 16L * 1024 * 1024
  /** Entries of the mapping cache (8.4); the cache is cleared when it is full. */
  var mappingCacheSize: Int                 = 1024
  /** Minutes without a request after which a session of the deployment's own store expires; 0 or less: never (9.3). */
  var defaultSessionTimeout: Int            = 30
  /** The session store (9.3). `None`: an in-memory store of the deployment's own, started with its first session and
    * stopped with the deployment. An application's store is the application's to configure, start and stop; its
    * sessions outlive the deployment.
    */
  var sessionManager: Option[SessionManager] = None
  /** How the session id travels (9.2). `None`: the cookie `JSESSIONID` on the context path, `HttpOnly`, `SameSite=Lax`,
    * `Secure` on a secure request.
    */
  var sessionConfig: Option[SessionConfig]  = None
  /** The cap of the deployment's own session store; beyond it the session inactive longest is evicted. -1: no cap. */
  var maxSessions: Int                      = -1
  /** The most parameters of a request, the query's and the body's together (14). */
  var maxParameters: Int                    = 1000
  /** The most parts of a `multipart/form-data` request (14). */
  var maxParts: Int                         = 50
  /** The most bytes of the header section of one part (14). */
  var maxPartHeaderSize: Int                = 1024
  /** The multipart configuration of servlets that declare none; `None`: such a servlet reads no parts (Spec 3.2). */
  var defaultMultipartConfig: Option[MultipartConfigElement] = None
  var mimeMappings: Map[String, String]     = MimeMappings.defaults
  /** What the default servlet serves (8.4); `None`: it answers 404. */
  var resourceManager: Option[ResourceManager] = None
  /** The names tried, in order, on a directory of the resource manager (Spec 10.10): a resource first, then a servlet
    * mapped to the name.
    */
  var welcomePages: Seq[String]             = Seq("index.html")
  var serverInfo: String                    = "Scala EE Servlet/1.0"
  /** Creates the classes of the deployment; the CDI module replaces it (12.2). */
  var classInstanceFactory: ClassDescriptor[?] => InstanceFactory[Any] = d => InstanceFactory.reflective(d.asInstanceOf[ClassDescriptor[Any]])
  /** Problems found by `discover`, reported by `deploy()`. */
  private[container] val discoveryProblems  = mutable.ArrayBuffer.empty[DeploymentProblem]

  def setDeploymentName(name: String): DeploymentInfo     = { deploymentName = name; this }
  def setDisplayName(name: String): DeploymentInfo        = { displayName = name; this }
  /** `"/"` and `""` are the root; otherwise `/name` (W110). */
  def setContextPath(path: String): DeploymentInfo        = { contextPath = if path == "/" then "" else path; this }
  def addServlet(info: ServletInfo): DeploymentInfo       = { servlets += info; this }
  def addServlets(infos: ServletInfo*): DeploymentInfo    = { servlets ++= infos; this }
  def addFilter(info: FilterInfo): DeploymentInfo         = { filters += info; this }
  def addFilterUrlMapping(filterName: String, pattern: String, dispatchers: DispatcherType*): DeploymentInfo =
    filterMappings += FilterMappingInfo(filterName, FilterMappingInfo.Target.UrlPattern(pattern), dispatcherSet(dispatchers))
    this
  def addFilterServletNameMapping(filterName: String, servletName: String, dispatchers: DispatcherType*): DeploymentInfo =
    filterMappings += FilterMappingInfo(filterName, FilterMappingInfo.Target.ServletName(servletName), dispatcherSet(dispatchers))
    this
  def addListener(info: ListenerInfo): DeploymentInfo     = { listeners += info; this }
  def addServletContainerInitializer(info: InitializerInfo): DeploymentInfo = { initializers += info; this }
  def addInitParameter(name: String, value: String): DeploymentInfo = { initParameters.update(name, value); this }
  def addErrorPage(page: ErrorPage): DeploymentInfo       = { errorPages += page; this }
  def addInitialHandlerChainWrapper(w: HandlerWrapper): DeploymentInfo = { initialHandlerChainWrappers += w; this }
  def addOuterHandlerChainWrapper(w: HandlerWrapper): DeploymentInfo   = { outerHandlerChainWrappers += w; this }
  def addInnerHandlerChainWrapper(w: HandlerWrapper): DeploymentInfo   = { innerHandlerChainWrappers += w; this }
  def addRequestSetupAction(a: RequestSetupAction): DeploymentInfo     = { setupActions += a; this }
  def setDefaultEncoding(encoding: String): DeploymentInfo =
    defaultRequestEncoding = encoding
    defaultResponseEncoding = encoding
    this
  def setDefaultLocale(tag: LanguageTag): DeploymentInfo  = { defaultLocale = tag; this }
  def setMaxEntitySize(bytes: Long): DeploymentInfo       = { maxEntitySize = bytes; this }
  def setBufferRequestBodies(value: Boolean): DeploymentInfo = { bufferRequestBodies = Some(value); this }
  def setResponseBufferSize(bytes: Int): DeploymentInfo   = { responseBufferSize = bytes; this }
  def setMaxPendingResponseBytes(bytes: Long): DeploymentInfo = { maxPendingResponseBytes = bytes; this }
  def setDefaultSessionTimeout(minutes: Int): DeploymentInfo = { defaultSessionTimeout = minutes; this }
  def setResourceManager(m: ResourceManager): DeploymentInfo = { resourceManager = Some(m); this }
  def setWelcomePages(names: String*): DeploymentInfo     = { welcomePages = names.toSeq; this }
  def addWelcomePage(name: String): DeploymentInfo        = { welcomePages = welcomePages :+ name; this }
  def setSessionManager(m: SessionManager): DeploymentInfo = { sessionManager = Some(m); this }
  def setSessionConfig(c: SessionConfig): DeploymentInfo  = { sessionConfig = Some(c); this }
  def setMaxSessions(n: Int): DeploymentInfo              = { maxSessions = n; this }
  def setMaxParameters(n: Int): DeploymentInfo            = { maxParameters = n; this }
  def setMaxParts(n: Int): DeploymentInfo                 = { maxParts = n; this }
  def setMaxPartHeaderSize(bytes: Int): DeploymentInfo    = { maxPartHeaderSize = bytes; this }
  def setDefaultMultipartConfig(c: MultipartConfigElement): DeploymentInfo = { defaultMultipartConfig = Some(c); this }
  def setClassInstanceFactory(f: ClassDescriptor[?] => InstanceFactory[Any]): DeploymentInfo = { classInstanceFactory = f; this }

  private def dispatcherSet(ds: Seq[DispatcherType]): Set[DispatcherType] =
    if ds.isEmpty then Set(DispatcherType.Request) else ds.toSet

  /** Adds every class of Reflection's registry that carries `@WebServlet`, `@WebFilter`, `@WebListener` or
    * `@HandlesTypes` (8.2), in the order of their names.
    */
  def discover(): DeploymentInfo = discoverIn(Nil)

  /** As `discover()`, limited to the classes of `packages` and their subpackages. */
  def discover(packages: String*): DeploymentInfo = discoverIn(packages)

  private def discoverIn(packages: Seq[String]): DeploymentInfo =
    val registry = Reflection.registry
    def inScope(d: ClassDescriptor[?]): Boolean =
      packages.isEmpty || packages.exists(p => d.packageName == p || d.packageName.startsWith(p + "."))
    def found[A](using com.anjunar.scalaee.reflection.TypeToken[A]): Seq[ClassDescriptor[?]] =
      registry.annotatedWith[A].filter(inScope).sortBy(_.fullName)
    def is(d: ClassDescriptor[?], cls: Class[?]): Boolean = cls.isAssignableFrom(d.runtimeClass)
    def problem(message: String): Unit = discoveryProblems += DeploymentProblem("W109", message)

    found[WebServlet].foreach { d =>
      val a        = d.annotation[WebServlet].get
      val patterns = (if a.value.nonEmpty then Seq(a.value) else Nil) ++ a.urlPatterns.toSeq
      if !is(d, classOf[Servlet]) then problem(s"${d.fullName} carries @WebServlet but is not a Servlet")
      else if a.value.nonEmpty && a.urlPatterns.nonEmpty then problem(s"${d.fullName}: @WebServlet sets both value and urlPatterns")
      else if patterns.isEmpty then problem(s"${d.fullName}: @WebServlet names no URL pattern")
      else
        val info = new ServletInfo(if a.name.nonEmpty then a.name else d.fullName, Source.Described(d.asInstanceOf[ClassDescriptor[Servlet]]))
        info.addMappings(patterns*).setLoadOnStartup(a.loadOnStartup).setAsyncSupported(a.asyncSupported)
          .setStreaming(d.isAnnotated[Streaming])
        a.initParams.foreach(p => info.addInitParam(p.name, p.value))
        d.annotation[MultipartConfig].foreach(m =>
          info.setMultipartConfig(MultipartConfigElement(m.location, m.maxFileSize, m.maxRequestSize, m.fileSizeThreshold)))
        servlets += info
    }
    found[WebFilter].foreach { d =>
      val a        = d.annotation[WebFilter].get
      val patterns = (if a.value.nonEmpty then Seq(a.value) else Nil) ++ a.urlPatterns.toSeq
      if !is(d, classOf[Filter]) then problem(s"${d.fullName} carries @WebFilter but is not a Filter")
      else if a.value.nonEmpty && a.urlPatterns.nonEmpty then problem(s"${d.fullName}: @WebFilter sets both value and urlPatterns")
      else if patterns.isEmpty && a.servletNames.isEmpty then problem(s"${d.fullName}: @WebFilter names no URL pattern and no servlet")
      else
        val name = if a.filterName.nonEmpty then a.filterName else d.fullName
        val info = new FilterInfo(name, Source.Described(d.asInstanceOf[ClassDescriptor[Filter]])).setAsyncSupported(a.asyncSupported)
        a.initParams.foreach(p => info.addInitParam(p.name, p.value))
        filters += info
        val types = a.dispatcherTypes.toSeq
        patterns.foreach(p => addFilterUrlMapping(name, p, types*))
        a.servletNames.foreach(s => addFilterServletNameMapping(name, s, types*))
    }
    found[WebListener].foreach { d =>
      if !is(d, classOf[com.anjunar.scalaee.servlet.EventListener]) then problem(s"${d.fullName} carries @WebListener but is not a listener")
      else listeners += new ListenerInfo(Source.Described(d.asInstanceOf[ClassDescriptor[com.anjunar.scalaee.servlet.EventListener]]))
    }
    found[HandlesTypes].foreach { d =>
      val a = d.annotation[HandlesTypes].get
      if !is(d, classOf[ServletContainerInitializer]) then
        discoveryProblems += DeploymentProblem("W111", s"${d.fullName} carries @HandlesTypes but is not a ServletContainerInitializer")
      else initializers += new InitializerInfo(Source.Described(d.asInstanceOf[ClassDescriptor[ServletContainerInitializer]]), a.value)
    }
    this

/** The entry points of the container (8.2), after Undertow's `Servlets`. */
object Servlets:
  def deployment: DeploymentInfo = new DeploymentInfo

  def servlet(name: String, servletClass: ClassDescriptor[? <: Servlet]): ServletInfo = new ServletInfo(name, Source.Described(servletClass))
  def servlet(name: String, instance: Servlet): ServletInfo = new ServletInfo(name, Source.Factory(InstanceFactory.immediate(instance)))
  def servlet(name: String, factory: InstanceFactory[Servlet]): ServletInfo = new ServletInfo(name, Source.Factory(factory))

  def filter(name: String, filterClass: ClassDescriptor[? <: Filter]): FilterInfo = new FilterInfo(name, Source.Described(filterClass))
  def filter(name: String, instance: Filter): FilterInfo = new FilterInfo(name, Source.Factory(InstanceFactory.immediate(instance)))

  def listener(listenerClass: ClassDescriptor[? <: com.anjunar.scalaee.servlet.EventListener]): ListenerInfo = new ListenerInfo(Source.Described(listenerClass))
  def listener(instance: com.anjunar.scalaee.servlet.EventListener): ListenerInfo = new ListenerInfo(Source.Factory(InstanceFactory.immediate(instance)))

  def initializer(instance: ServletContainerInitializer, handlesTypes: Class[?]*): InitializerInfo =
    new InitializerInfo(Source.Factory(InstanceFactory.immediate(instance)), handlesTypes)

  def errorPage(location: String): ErrorPage                       = ErrorPage(location, None, None)
  def errorPage(location: String, code: Int): ErrorPage            = ErrorPage(location, Some(code), None)
  def errorPage(location: String, exceptionType: Class[? <: Throwable]): ErrorPage = ErrorPage(location, None, Some(exceptionType))

  /** A new container: it holds deployments by name. */
  def newContainer(): ServletContainer = new ServletContainer

  /** The process's container, as Undertow's `Servlets.defaultContainer()`. */
  val defaultContainer: ServletContainer = new ServletContainer

/** Holds deployments by name (Undertow's `ServletContainer`). */
final class ServletContainer:
  private val deployments = new java.util.concurrent.ConcurrentHashMap[String, DeploymentManager]()

  /** A manager for `info`; deploy and start it. A deployment of the same name is replaced. */
  def addDeployment(info: DeploymentInfo): DeploymentManager =
    val m = new DeploymentManager(info)
    deployments.put(info.deploymentName, m)
    m

  def getDeployment(name: String): Option[DeploymentManager] = Option(deployments.get(name))

  def removeDeployment(name: String): Unit =
    val m = deployments.remove(name)
    if m != null then m.undeploy()

  def deploymentNames: Seq[String] =
    val b = Seq.newBuilder[String]
    deployments.keySet().forEach(k => b += k)
    b.result().sorted
