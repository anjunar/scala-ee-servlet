package com.anjunar.scalaee.servlet.container

import java.util.concurrent.atomic.AtomicLong

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{HandlerWrapper, HttpHandler}
import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.internal.*

/** The lifecycle of one deployment (docs/ARCHITECTURE.md 8.2), after Undertow's `DeploymentManager`:
  *
  *   - `deploy()` validates the description and throws every problem together in a `DeploymentException`;
  *   - `start()` runs the initializers, creates the listeners and fires `contextInitialized`, validates again what they
  *     registered, creates and initialises the filters and the servlets, and returns the deployment's handler;
  *   - `stop()` destroys servlets and filters and fires `contextDestroyed`, in reverse order.
  *
  * Servlets are created when the deployment starts, all of them: those with a `loadOnStartup` first, in its order, then
  * the others in declaration order. The specification allows it (Spec 2.3.1), and it leaves no lazy creation that
  * would need a lock on the JVM (4.2).
  */
final class DeploymentManager(val info: DeploymentInfo):
  import DeploymentManager.State

  private var current: State            = State.Undeployed
  private val context                   = new ContainerContext(this)
  private var running: Runtime          = null // published to requests with the handler start() returns
  private val requestIds                = new AtomicLong()
  private val startProblems             = mutable.ArrayBuffer.empty[String]
  private val factories                 = mutable.HashMap.empty[AnyRef, InstanceFactory[Any]]

  def state: State                         = current
  def servletContext: ServletContext       = context
  /** What went wrong while starting without failing the deployment: servlets taken out of service, listeners that
    * threw (Spec 2.3.2.1).
    */
  def startReport: Seq[String]             = startProblems.toSeq
  /** The session store of the started deployment (9.3): its own, or the application's. */
  def sessionManager: com.anjunar.scalaee.http.session.SessionManager =
    if running == null || running.sessions == null then throw new IllegalStateException("the deployment is not started")
    running.sessions.sessionManager
  /** What session listeners threw outside a request: at a timeout, an eviction or the deployment's stop (Spec 11.6). */
  def sessionReport: Seq[String] =
    if running == null || running.sessions == null then Nil else running.sessions.failures

  private[container] def runtime: Runtime         = running
  private[container] def runtimeOrNull: Runtime   = running
  private[container] def nextRequestId(): String  = requestIds.incrementAndGet().toString

  // -- deploy -------------------------------------------------------------------------------------------------------------

  /** Validates the description (8.2). Every problem has a code; all are thrown together. */
  def deploy(): Unit =
    if current != State.Undeployed then throw new IllegalStateException(s"deploy(): the deployment is $current")
    val problems = validate()
    if problems.nonEmpty then throw new DeploymentException(problems)
    current = State.Deployed

  private def factoryFor(source: Source[Any], problems: mutable.ArrayBuffer[DeploymentProblem]): Option[InstanceFactory[Any]] =
    factories.get(source) match
      case Some(f) => Some(f)
      case None =>
        val f: Option[InstanceFactory[Any]] = source match
          case Source.Factory(factory) => Some(factory)
          case Source.Described(d) =>
            try Some(info.classInstanceFactory(d))
            catch
              case e: DeploymentException =>
                problems ++= e.problems
                None
              case NonFatal(e) =>
                problems += DeploymentProblem("W104", s"${d.fullName} cannot be created: ${e.getMessage}")
                None
        f.foreach(factories.update(source, _))
        f

  private def validate(): Seq[DeploymentProblem] =
    val problems = mutable.ArrayBuffer.empty[DeploymentProblem]
    problems ++= info.discoveryProblems
    def problem(code: String, message: String): Unit = problems += DeploymentProblem(code, message)

    val cp = info.contextPath
    if cp.nonEmpty && (!cp.startsWith("/") || cp.endsWith("/") || cp.exists(c => c == '*' || c == '?' || c == '#' || c == ' ')) then
      problem("W110", s"illegal context path '$cp': \"\" for the root, else /name without a trailing slash")

    info.servlets.groupBy(_.name).foreach((n, ss) => if ss.size > 1 then problem("W105", s"${ss.size} servlets are named $n"))
    info.filters.groupBy(_.name).foreach((n, fs) => if fs.size > 1 then problem("W105", s"${fs.size} filters are named $n"))

    val owner = mutable.LinkedHashMap.empty[String, String]
    for s <- info.servlets; m <- s.mappings.distinct do
      if Patterns.kind(m).isEmpty then problem("W103", s"servlet ${s.name}: illegal URL pattern '$m' (Spec 12.2)")
      else
        owner.get(m) match
          case Some(other) if other != s.name =>
            problem("W101", s"URL pattern '$m' is mapped to servlets $other and ${s.name} (Spec 12.2)")
          case _ => owner.update(m, s.name)

    for fm <- info.filterMappings do
      if !info.filters.exists(_.name == fm.filterName) then problem("W102", s"a filter mapping names the unknown filter ${fm.filterName}")
      fm.target match
        case FilterMappingInfo.Target.UrlPattern(p) =>
          if Patterns.kind(p).isEmpty then problem("W103", s"filter ${fm.filterName}: illegal URL pattern '$p' (Spec 12.2)")
        case FilterMappingInfo.Target.ServletName(n) =>
          if n != "*" && n != "default" && !info.servlets.exists(_.name == n) then problem("W102", s"filter ${fm.filterName} is mapped to the unknown servlet $n")

    if !ContainerPlatform.canStream then
      info.servlets.foreach { s =>
        if s.streaming then problem("W106", s"servlet ${s.name} is @Streaming, and ${ContainerPlatform.name} cannot give contract A (7.3)")
        // An asynchronous servlet that refuses a buffered body reads it in parts through a ReadListener (10.3).
        else if s.bufferRequestBody.contains(false) && !s.asyncSupported then
          problem("W106", s"servlet ${s.name} refuses a buffered body without asynchronous support, and ${ContainerPlatform.name} cannot give contract A (7.3)")
      }
      if info.bufferRequestBodies.contains(false) then
        problem("W106", s"the deployment refuses buffered bodies, and ${ContainerPlatform.name} cannot give contract A (7.3)")

    info.errorPages.foreach { p =>
      if !p.location.startsWith("/") then problem("W107", s"error page location '${p.location}' does not start with /")
      if p.code.isDefined && p.exceptionType.isDefined then problem("W107", s"error page ${p.location} names a status and an exception type")
      p.code.foreach(c => if c < 400 || c > 599 then problem("W107", s"error page ${p.location}: $c is no error status"))
    }
    val defaults = info.errorPages.count(p => p.code.isEmpty && p.exceptionType.isEmpty)
    if defaults > 1 then problem("W107", s"$defaults default error pages")
    info.errorPages.flatMap(_.code).groupBy(identity).foreach((c, cs) => if cs.size > 1 then problem("W107", s"status $c has ${cs.size} error pages"))
    info.errorPages.flatMap(_.exceptionType).groupBy(identity).foreach((c, cs) =>
      if cs.size > 1 then problem("W107", s"${c.getName} has ${cs.size} error pages"))

    info.welcomePages.foreach { w =>
      if w.isEmpty || w.startsWith("/") || w.endsWith("/") then
        problem("W112", s"illegal welcome page '$w': a name without a leading or a trailing slash (Spec 10.10)")
    }
    if info.maxParameters < 0 || info.maxParts < 0 || info.maxPartHeaderSize < 0 then
      problem("W113", "maxParameters, maxParts and maxPartHeaderSize cannot be negative")

    info.listeners.foreach { l =>
      l.source match
        case Source.Described(d) if !Listeners.isListenerClass(d.runtimeClass) =>
          problem("W108", s"${d.fullName} is no listener of 8.6")
        case _ => ()
    }
    info.initializers.foreach { i =>
      i.source match
        case Source.Described(d) if !classOf[ServletContainerInitializer].isAssignableFrom(d.runtimeClass) =>
          problem("W111", s"${d.fullName} is not a ServletContainerInitializer")
        case _ => ()
    }

    info.servlets.foreach(s => factoryFor(s.source, problems))
    info.filters.foreach(f => factoryFor(f.source, problems))
    info.listeners.foreach(l => factoryFor(l.source, problems))
    info.initializers.foreach(i => factoryFor(i.source, problems))
    problems.toSeq.distinct

  // -- start --------------------------------------------------------------------------------------------------------------

  private def create[T](source: Source[T]): InstanceHandle[T] =
    val problems = mutable.ArrayBuffer.empty[DeploymentProblem]
    factoryFor(source, problems) match
      case Some(f) => f.createInstance().asInstanceOf[InstanceHandle[T]]
      case None    => throw new DeploymentException(problems.toSeq)

  private[container] def instantiateListener(source: Source[com.anjunar.scalaee.servlet.EventListener]): com.anjunar.scalaee.servlet.EventListener =
    val h = create(source)
    running.handles += h
    h.instance

  private[container] def registerListener(l: com.anjunar.scalaee.servlet.EventListener): Unit = running.listeners.add(l)

  /** Starts the deployment and returns its handler (8.1). Throws `DeploymentException` when what the initializers and
    * listeners registered is not valid; the context is destroyed again first.
    */
  def start(): HttpHandler =
    if current != State.Deployed then throw new IllegalStateException(s"start(): the deployment is $current; deploy() first")
    startProblems.clear()
    val r = new Runtime
    running = r

    context.phase = ContainerContext.Phase.InitialisingByInitializer
    info.initializers.toSeq.foreach { i =>
      val h = create(i.source)
      r.handles += h
      h.instance.onStartup(handledClasses(i.handlesTypes), context)
    }
    info.listeners.toSeq.foreach { l =>
      val listener = create(l.source).instance
      if !Listeners.isListener(listener) then
        throw new DeploymentException(Seq(DeploymentProblem("W108", s"${listener.getClass.getName} is no listener of 8.6")))
      r.listeners.add(listener)
    }
    context.phase = ContainerContext.Phase.InitialisingByListener
    val event = new ServletContextEvent(context)
    r.listeners.contextListeners.toSeq.foreach(l => l.contextInitialized(event))

    val problems = validate()
    if problems.nonEmpty then
      r.listeners.contextListeners.reverseIterator.foreach(l => safely(l.contextDestroyed(event)))
      context.phase = ContainerContext.Phase.Stopped
      running = null
      throw new DeploymentException(problems)
    context.phase = ContainerContext.Phase.Started
    r.sessions = new SessionSupport(this, r.listeners)
    r.sessions.start()

    val filters = info.filters.toSeq.map { f =>
      val e = new FilterEntry(f)
      val h = create(f.source)
      e.handle = h
      e.filter = h.instance
      e.filter.init(filterConfig(f))
      e
    }
    val servlets = info.servlets.toSeq.map(s => new ServletEntry(s, builtIn = false))
    val builtIn  = new DefaultServlet(this)
    val notFound = new ServletEntry(new ServletInfo("default", Source.Factory(InstanceFactory.immediate(builtIn))), builtIn = true)
    notFound.servlet = builtIn
    r.servlets = servlets
    r.filters = filters
    r.mapping = new Mapping(servlets, filters.map(f => f.name -> f).toMap, info.filterMappings.toSeq, notFound, info.mappingCacheSize)
    val order    = servlets.filter(_.info.loadOnStartup >= 0).sortBy(_.info.loadOnStartup) ++ servlets.filter(_.info.loadOnStartup < 0)
    order.foreach(startServlet)

    def wrap(wrappers: Iterable[HandlerWrapper], h: HttpHandler): HttpHandler = wrappers.foldLeft(h)((acc, w) => w.wrap(acc))
    val inner   = wrap(info.innerHandlerChainWrappers, ServletInitialHandler.chain)
    val outer   = wrap(info.outerHandlerChainWrappers, ServletInitialHandler.listeners(this, inner))
    val handler = wrap(info.initialHandlerChainWrappers, new ServletInitialHandler(this, outer))
    current = State.Started
    handler

  private def startServlet(e: ServletEntry): Unit =
    try
      val h = create(e.info.source)
      e.handle = h
      e.servlet = h.instance
      e.servlet.init(servletConfig(e.info))
    catch
      case u: UnavailableException =>
        e.unavailable = Some((if u.isPermanent then 404 else 503) -> s"servlet ${e.name} is unavailable: ${u.getMessage}")
        startProblems += s"servlet ${e.name}: init threw UnavailableException (${u.getMessage}); out of service"
      case d: DeploymentException => throw d
      case NonFatal(t) =>
        e.unavailable = Some(500 -> s"servlet ${e.name} failed to initialise")
        startProblems += s"servlet ${e.name}: init threw ${t.getClass.getSimpleName} (${t.getMessage}); out of service"

  private def servletConfig(s: ServletInfo): ServletConfig = new ServletConfig:
    def servletName: String                            = s.name
    def servletContext: ServletContext                 = context
    def getInitParameter(name: String): Option[String] = s.initParams.get(name)
    def initParameterNames: Seq[String]                = s.initParams.keys.toSeq

  private def filterConfig(f: FilterInfo): FilterConfig = new FilterConfig:
    def filterName: String                             = f.name
    def servletContext: ServletContext                 = context
    def getInitParameter(name: String): Option[String] = f.initParams.get(name)
    def initParameterNames: Seq[String]                = f.initParams.keys.toSeq

  /** The described classes an initializer handles: subtypes of the named classes, and classes annotated with the named
    * annotations (Spec 8.2.4).
    */
  private def handledClasses(types: Seq[Class[?]]): Seq[ClassDescriptor[?]] =
    if types.isEmpty then Nil
    else
      Reflection.registry.classes.filter { d =>
        types.exists { t =>
          if classOf[scala.annotation.Annotation].isAssignableFrom(t) then d.annotations.exists(_.annotationType.fullName == t.getName)
          else (t ne d.runtimeClass) && t.isAssignableFrom(d.runtimeClass)
        }
      }.sortBy(_.fullName)

  private def safely(body: => Unit): Unit =
    try body
    catch case NonFatal(t) => startProblems += s"${t.getClass.getSimpleName}: ${t.getMessage}"

  // -- stop ---------------------------------------------------------------------------------------------------------------

  /** Destroys servlets and filters in reverse order of creation, then fires `contextDestroyed` in reverse order of
    * declaration (8.6), and releases every instance.
    */
  def stop(): Unit =
    if current == State.Started then
      val r = running
      r.servlets.reverseIterator.foreach(s => if s.servlet != null && s.unavailable.isEmpty then safely(s.servlet.destroy()))
      r.filters.reverseIterator.foreach(f => safely(f.filter.destroy()))
      // Session listeners hear of the end of the sessions before context listeners hear of the end of the context
      // (Spec 11.3.4).
      safely(r.sessions.stop())
      val event = new ServletContextEvent(context)
      r.listeners.contextListeners.reverseIterator.foreach(l => safely(l.contextDestroyed(event)))
      (r.servlets.flatMap(s => Option(s.handle)) ++ r.filters.map(_.handle) ++ r.handles).foreach(h => safely(h.release()))
      context.phase = ContainerContext.Phase.Stopped
      current = State.Deployed

  /** Stops the deployment if it runs and forgets it. */
  def undeploy(): Unit =
    stop()
    running = null
    current = State.Undeployed

  /** Wraps one turn of a request in the set-up actions, the first added outermost (8.1). */
  private[container] def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
    val actions = info.setupActions
    if actions.isEmpty then body
    else
      def wrap(i: Int): T = if i == actions.length then body else actions(i).turn(request, first)(wrap(i + 1))
      wrap(0)

object DeploymentManager:
  enum State:
    case Undeployed, Deployed, Started

/** The state of a started deployment. */
private[container] final class Runtime:
  val listeners                    = new Listeners
  val handles                      = mutable.ArrayBuffer.empty[InstanceHandle[Any]]
  var servlets: Seq[ServletEntry]  = Nil
  var filters: Seq[FilterEntry]    = Nil
  var mapping: Mapping             = null
  var sessions: SessionSupport     = null
