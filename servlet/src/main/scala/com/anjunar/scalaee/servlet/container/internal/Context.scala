package com.anjunar.scalaee.servlet.container.internal

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*

/** The servlet context of a deployment (docs/ARCHITECTURE.md 8.6, Spec ch. 4). Attributes are a concurrent map, so that
  * requests on the JVM may share them; registration is open only while the context initialises.
  */
private[container] final class ContainerContext(val manager: DeploymentManager) extends ServletContext:
  private def info: DeploymentInfo = manager.info
  private val attributes           = new java.util.concurrent.ConcurrentHashMap[String, Any]()
  /** Written while the deployment starts and stops; requests read what the start published: the handler reaches the
    * engine's threads after `start()` returns, so no field here needs to be volatile (shared code takes no locks, 5.1).
    */
  private[container] var phase: ContainerContext.Phase = ContainerContext.Phase.Deployed
  /** Where `isMatchAfter = false` mappings go: before every mapping declared in the deployment. */
  private var leadingMappings = 0

  def contextPath: String        = info.contextPath
  def servletContextName: String = if info.displayName.nonEmpty then info.displayName else info.deploymentName
  def serverInfo: String         = info.serverInfo

  def getInitParameter(name: String): Option[String] = info.initParameters.get(name)
  def initParameterNames: Seq[String]                = info.initParameters.keys.toSeq
  def setInitParameter(name: String, value: String): Boolean =
    checkInitialising("setInitParameter")
    if info.initParameters.contains(name) then false
    else
      info.initParameters.update(name, value)
      true

  // -- attributes (Spec 4.5) ----------------------------------------------------------------------------------------------

  def getAttribute(name: String): Option[Any] = Option(attributes.get(name))
  def attributeNames: Seq[String] =
    val b = Seq.newBuilder[String]
    attributes.keySet().forEach(k => b += k)
    b.result().sorted
  def setAttribute(name: String, value: Any): Unit =
    if name == null then throw new IllegalArgumentException("an attribute needs a name")
    if value == null then removeAttribute(name)
    else
      val old = attributes.put(name, value)
      val listeners = manager.runtimeOrNull
      if listeners != null then
        if old == null then listeners.listeners.contextAttributeListeners.foreach(_.attributeAdded(new ServletContextAttributeEvent(this, name, value)))
        else listeners.listeners.contextAttributeListeners.foreach(_.attributeReplaced(new ServletContextAttributeEvent(this, name, old)))
  def removeAttribute(name: String): Unit =
    val old = attributes.remove(name)
    val listeners = manager.runtimeOrNull
    if old != null && listeners != null then
      listeners.listeners.contextAttributeListeners.foreach(_.attributeRemoved(new ServletContextAttributeEvent(this, name, old)))

  // -- dispatchers (Spec ch. 9) -------------------------------------------------------------------------------------------

  def getRequestDispatcher(path: String): Option[RequestDispatcher] =
    if path == null || !path.startsWith("/") then None
    else Dispatcher.forPath(manager, path)

  def getNamedDispatcher(servletName: String): Option[RequestDispatcher] =
    val r = manager.runtimeOrNull
    if r == null then None else r.mapping.servletNamed(servletName).map(s => new Dispatcher(manager, Dispatcher.Target.Named(s)))

  def getMimeType(file: String): Option[String] =
    Patterns.extension(file).flatMap(e => info.mimeMappings.get(e.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)))

  // -- registration (Spec 4.4) ----------------------------------------------------------------------------------------------

  private def checkInitialising(what: String): Unit =
    if phase != ContainerContext.Phase.InitialisingByInitializer && phase != ContainerContext.Phase.InitialisingByListener then
      throw new IllegalStateException(s"$what: the servlet context has been initialised (Spec 4.4)")

  def addServlet(name: String, servlet: Servlet): Option[ServletRegistration.Dynamic] =
    addServletInfo(name, Source.Factory(InstanceFactory.immediate(servlet)))
  def addServlet(name: String, servletClass: ClassDescriptor[? <: Servlet]): Option[ServletRegistration.Dynamic] =
    addServletInfo(name, Source.Described(servletClass))

  private def addServletInfo(name: String, source: Source[Servlet]): Option[ServletRegistration.Dynamic] =
    checkInitialising("addServlet")
    if name == null || name.isEmpty then throw new IllegalArgumentException("a servlet needs a name")
    if info.servlets.exists(_.name == name) then None
    else
      val s = new ServletInfo(name, source)
      info.servlets += s
      Some(new ServletRegistrationImpl(s))

  def addFilter(name: String, filter: Filter): Option[FilterRegistration.Dynamic] =
    addFilterInfo(name, Source.Factory(InstanceFactory.immediate(filter)))
  def addFilter(name: String, filterClass: ClassDescriptor[? <: Filter]): Option[FilterRegistration.Dynamic] =
    addFilterInfo(name, Source.Described(filterClass))

  private def addFilterInfo(name: String, source: Source[Filter]): Option[FilterRegistration.Dynamic] =
    checkInitialising("addFilter")
    if name == null || name.isEmpty then throw new IllegalArgumentException("a filter needs a name")
    if info.filters.exists(_.name == name) then None
    else
      val f = new FilterInfo(name, source)
      info.filters += f
      Some(new FilterRegistrationImpl(f))

  def addListener(listener: com.anjunar.scalaee.servlet.EventListener): Unit =
    addListenerSource(Source.Factory(InstanceFactory.immediate(listener)), Some(listener))
  def addListener(listenerClass: ClassDescriptor[? <: com.anjunar.scalaee.servlet.EventListener]): Unit =
    addListenerSource(Source.Described(listenerClass), None)

  private def addListenerSource(source: Source[com.anjunar.scalaee.servlet.EventListener], instance: Option[com.anjunar.scalaee.servlet.EventListener]): Unit =
    checkInitialising("addListener")
    if phase == ContainerContext.Phase.InitialisingByListener then
      val l = instance.getOrElse(manager.instantiateListener(source))
      if l.isInstanceOf[ServletContextListener] then
        throw new UnsupportedOperationException("a ServletContextListener cannot be added by a listener (Spec 4.4.3.5)")
      if !Listeners.isListener(l) then throw new IllegalArgumentException(s"${l.getClass.getName} is no listener of 8.6")
      manager.registerListener(l)
    else
      instance.foreach(l => if !Listeners.isListener(l) then throw new IllegalArgumentException(s"${l.getClass.getName} is no listener of 8.6"))
      info.listeners += new ListenerInfo(source)

  def getServletRegistration(name: String): Option[ServletRegistration] =
    info.servlets.find(_.name == name).map(new ServletRegistrationImpl(_))
  def servletRegistrations: Map[String, ServletRegistration] =
    info.servlets.map(s => s.name -> (new ServletRegistrationImpl(s): ServletRegistration)).toMap
  def getFilterRegistration(name: String): Option[FilterRegistration] =
    info.filters.find(_.name == name).map(new FilterRegistrationImpl(_))
  def filterRegistrations: Map[String, FilterRegistration] =
    info.filters.map(f => f.name -> (new FilterRegistrationImpl(f): FilterRegistration)).toMap

  def sessionTimeout: Int                  = info.defaultSessionTimeout
  def sessionTimeout_=(minutes: Int): Unit = { checkInitialising("setSessionTimeout"); info.defaultSessionTimeout = minutes }

  def requestCharacterEncoding: String = info.defaultRequestEncoding
  def requestCharacterEncoding_=(encoding: String): Unit =
    checkInitialising("setRequestCharacterEncoding")
    info.defaultRequestEncoding = encoding
  def responseCharacterEncoding: String = info.defaultResponseEncoding
  def responseCharacterEncoding_=(encoding: String): Unit =
    checkInitialising("setResponseCharacterEncoding")
    info.defaultResponseEncoding = encoding

  private abstract class RegistrationBase(params: scala.collection.mutable.LinkedHashMap[String, String], source: Source[?]) extends Registration:
    def className: Option[String]                     = source.className
    def getInitParameter(name: String): Option[String] = params.get(name)
    def initParameters: Map[String, String]           = params.toMap
    def setInitParameter(name: String, value: String): Boolean =
      checkInitialising("setInitParameter")
      if name == null || value == null then throw new IllegalArgumentException("an init parameter needs a name and a value")
      if params.contains(name) then false else { params.update(name, value); true }
    def setInitParameters(parameters: Map[String, String]): Set[String] =
      checkInitialising("setInitParameters")
      val taken = parameters.keySet.filter(params.contains)
      parameters.foreach((k, v) => if !taken.contains(k) then params.update(k, v))
      taken

  private final class ServletRegistrationImpl(s: ServletInfo) extends RegistrationBase(s.initParams, s.source) with ServletRegistration.Dynamic:
    def name: String = s.name
    def addMapping(urlPatterns: String*): Set[String] =
      checkInitialising("addMapping")
      val conflicts = urlPatterns.filter(p => info.servlets.exists(o => (o ne s) && o.mappings.contains(p))).toSet
      urlPatterns.filterNot(conflicts.contains).foreach(p => if !s.mappings.contains(p) then s.mappings += p)
      conflicts
    def mappings: Seq[String]                       = s.mappings.toSeq
    def setLoadOnStartup(order: Int): Unit          = { checkInitialising("setLoadOnStartup"); s.loadOnStartup = order }
    def setAsyncSupported(supported: Boolean): Unit = { checkInitialising("setAsyncSupported"); s.asyncSupported = supported }
    def setMultipartConfig(config: MultipartConfigElement): Unit =
      checkInitialising("setMultipartConfig")
      s.multipartConfig = Some(config)

  private final class FilterRegistrationImpl(f: FilterInfo) extends RegistrationBase(f.initParams, f.source) with FilterRegistration.Dynamic:
    def name: String = f.name
    private def add(m: FilterMappingInfo, isMatchAfter: Boolean): Unit =
      if isMatchAfter then info.filterMappings += m
      else
        info.filterMappings.insert(leadingMappings, m)
        leadingMappings += 1
    private def types(ts: Set[DispatcherType]) = if ts.isEmpty then Set(DispatcherType.Request) else ts
    def addMappingForServletNames(dispatcherTypes: Set[DispatcherType], isMatchAfter: Boolean, servletNames: String*): Unit =
      checkInitialising("addMappingForServletNames")
      servletNames.foreach(n => add(FilterMappingInfo(f.name, FilterMappingInfo.Target.ServletName(n), types(dispatcherTypes)), isMatchAfter))
    def addMappingForUrlPatterns(dispatcherTypes: Set[DispatcherType], isMatchAfter: Boolean, urlPatterns: String*): Unit =
      checkInitialising("addMappingForUrlPatterns")
      urlPatterns.foreach(p => add(FilterMappingInfo(f.name, FilterMappingInfo.Target.UrlPattern(p), types(dispatcherTypes)), isMatchAfter))
    def servletNameMappings: Seq[String] = info.filterMappings.toSeq.filter(_.filterName == f.name).collect {
      case FilterMappingInfo(_, FilterMappingInfo.Target.ServletName(n), _) => n
    }
    def urlPatternMappings: Seq[String] = info.filterMappings.toSeq.filter(_.filterName == f.name).collect {
      case FilterMappingInfo(_, FilterMappingInfo.Target.UrlPattern(p), _) => p
    }
    def setAsyncSupported(supported: Boolean): Unit = { checkInitialising("setAsyncSupported"); f.asyncSupported = supported }

private[container] object ContainerContext:
  enum Phase:
    case Deployed, InitialisingByInitializer, InitialisingByListener, Started, Stopped

/** The typed listener lists of a started deployment (8.6). */
private[container] final class Listeners:
  val contextListeners          = scala.collection.mutable.ArrayBuffer.empty[ServletContextListener]
  val contextAttributeListeners = scala.collection.mutable.ArrayBuffer.empty[ServletContextAttributeListener]
  val requestListeners          = scala.collection.mutable.ArrayBuffer.empty[ServletRequestListener]
  val requestAttributeListeners = scala.collection.mutable.ArrayBuffer.empty[ServletRequestAttributeListener]
  val httpSessionListeners          = scala.collection.mutable.ArrayBuffer.empty[com.anjunar.scalaee.servlet.http.HttpSessionListener]
  val httpSessionAttributeListeners = scala.collection.mutable.ArrayBuffer.empty[com.anjunar.scalaee.servlet.http.HttpSessionAttributeListener]
  val httpSessionIdListeners        = scala.collection.mutable.ArrayBuffer.empty[com.anjunar.scalaee.servlet.http.HttpSessionIdListener]

  def add(l: com.anjunar.scalaee.servlet.EventListener): Unit =
    l match { case x: ServletContextListener => contextListeners += x; case _ => () }
    l match { case x: ServletContextAttributeListener => contextAttributeListeners += x; case _ => () }
    l match { case x: ServletRequestListener => requestListeners += x; case _ => () }
    l match { case x: ServletRequestAttributeListener => requestAttributeListeners += x; case _ => () }
    l match { case x: com.anjunar.scalaee.servlet.http.HttpSessionListener => httpSessionListeners += x; case _ => () }
    l match { case x: com.anjunar.scalaee.servlet.http.HttpSessionAttributeListener => httpSessionAttributeListeners += x; case _ => () }
    l match { case x: com.anjunar.scalaee.servlet.http.HttpSessionIdListener => httpSessionIdListeners += x; case _ => () }

private[container] object Listeners:
  import com.anjunar.scalaee.servlet.http.*
  def isSessionListener(l: Any): Boolean =
    l.isInstanceOf[HttpSessionListener] || l.isInstanceOf[HttpSessionAttributeListener] || l.isInstanceOf[HttpSessionIdListener]
  def isListener(l: Any): Boolean =
    l.isInstanceOf[ServletContextListener] || l.isInstanceOf[ServletContextAttributeListener] ||
      l.isInstanceOf[ServletRequestListener] || l.isInstanceOf[ServletRequestAttributeListener] || isSessionListener(l)
  def isListenerClass(c: Class[?]): Boolean =
    Seq[Class[?]](classOf[ServletContextListener], classOf[ServletContextAttributeListener], classOf[ServletRequestListener],
      classOf[ServletRequestAttributeListener], classOf[HttpSessionListener], classOf[HttpSessionAttributeListener],
      classOf[HttpSessionIdListener]).exists(_.isAssignableFrom(c))
