package com.anjunar.scalaee.servlet.cdi

import java.util.concurrent.ConcurrentHashMap

import com.anjunar.scalaee.cdi.context.{ApplicationScoped, Contexts, RequestContextController, SessionContextController, SessionState}
import com.anjunar.scalaee.cdi.se.SeContainer
import com.anjunar.scalaee.cdi.spi.{AlterableContext, Bean, BeanManager, Unmanaged}
import com.anjunar.scalaee.http.spi.{Suspension, SuspensionInterceptor}
import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection, Type}
import com.anjunar.scalaee.servlet.{ServletContext, ServletContextEvent, ServletContextListener}
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.{HttpSessionEvent, HttpSessionIdListener, HttpSessionListener}

/** The container's CDI integration (docs/ARCHITECTURE.md 12.2), in the role of Weld Servlet, on CDI's API as built:
  *
  *  - '''instances''': a servlet, filter or listener class that is a bean is created as that bean; any other class
  *    through `Unmanaged` (injection, `@PostConstruct`, `@PreDestroy`), released when the deployment stops;
  *  - '''the request context''': activated in the request's first turn and deactivated at the end of the turn in which
  *    the request ends, after the request listeners. When the request goes asynchronous, its contexts are captured with
  *    `Contexts.snapshot()` and every later turn (a dispatch, `AsyncContext.start`, a completion, a listener of 10.3)
  *    runs inside that snapshot;
  *  - '''the session context''': begun when an HTTP session is created, active in every request of the session that
  *    exists when the request starts, invalidated with the session;
  *  - '''suspensions''' (7.4, way 2): [[installSuspensions]] runs every suspension of direct style inside the empty
  *    snapshot, so that a suspended request's contexts are unbound while it waits;
  *  - '''the built-in beans''' of [[ServletCdiExtension]]: the request is bound to its request context in the first turn,
  *    and the deployment's context is recorded while it runs; when it stops, the application-scoped `ServletContext`
  *    instance is destroyed, so that the next deployment on the same CDI container gets its own.
  *
  * Two gaps of CDI as built (XR-S2), shown by the conformance program: a session created in the middle of a request is
  * not active for the rest of that request, and invalidating a session while one of its requests is asynchronous
  * destroys its session-scoped beans under that request.
  *
  * Create it where no context is active, after the container has started: the empty snapshot is taken then. The
  * automatic start (12.2) creates one from the `BeanManager` in its `Startup` observer, before `initialize` returns.
  */
final class ServletCdi(val beanManager: BeanManager):
  def this(container: SeContainer) = this(container.beanManager)

  private val beans            = beanManager.createInstance()
  private val sessions         = beans.select[SessionContextController].get
  private val extension        = beanManager.getExtension[ServletCdiExtension]
  private val current          = beans.select[CurrentRequest].get

  /** The empty snapshot: its `run` unbinds what is bound and restores it afterwards. */
  val none: Contexts.Snapshot = Contexts.snapshot()

  private val states = new ConcurrentHashMap[String, SessionState]

  import ServletCdi.ApplicationScope

  private val ControllerKey = "com.anjunar.scalaee.servlet.cdi.controller"
  private val SnapshotKey   = "com.anjunar.scalaee.servlet.cdi.snapshot"

  /** Adds the integration to a deployment: its class instance factory, its set-up action and its session listener. */
  def install(info: DeploymentInfo): DeploymentInfo =
    info
      .setClassInstanceFactory(instances)
      .addRequestSetupAction(setup)
      .addListener(Servlets.listener(sessionListener))
      .addListener(Servlets.listener(contextListener))

  /** The interceptor of way 2 (7.4): every suspension runs inside the empty snapshot. */
  val suspensions: SuspensionInterceptor = new SuspensionInterceptor:
    def around[T](suspend: () => T): T = none.run(suspend())

  /** Adds [[suspensions]] to the process's suspension primitive; needed only with direct style on WebAssembly (7.1). */
  def installSuspensions(): Unit   = Suspension.addInterceptor(suspensions)
  def uninstallSuspensions(): Unit = Suspension.removeInterceptor(suspensions)

  /** The session context's state of an HTTP session, while both live. */
  def sessionState(sessionId: String): Option[SessionState] = Option(states.get(sessionId))

  private val instances = ServletCdi.instanceFactory(beanManager)

  // -- the contexts -----------------------------------------------------------------------------------------------------

  /** Records the running deployment's context for the built-in `ServletContext` bean; when the deployment stops, its
    * application-scoped instance is destroyed, so that a later deployment on the same CDI container gets its own.
    */
  private val contextListener = new ServletContextListener:
    override def contextInitialized(event: ServletContextEvent): Unit = extension.started(event.servletContext)
    override def contextDestroyed(event: ServletContextEvent): Unit =
      extension.stopped(event.servletContext)
      beanManager.resolve(beanManager.getBeans(Reflection.typeOf[ServletContext]).asInstanceOf[Set[Bean[? <: Any]]]).foreach { bean =>
        beanManager.getContext(ApplicationScope) match
          case alterable: AlterableContext => alterable.destroy(bean)
          case _                           => ()
      }

  private val sessionListener = new HttpSessionListener with HttpSessionIdListener:
    override def sessionCreated(event: HttpSessionEvent): Unit =
      states.put(event.session.id, sessions.begin(event.session.id))
    override def sessionDestroyed(event: HttpSessionEvent): Unit =
      Option(states.remove(event.session.id)).foreach(sessions.invalidate)
    def sessionIdChanged(event: HttpSessionEvent, oldSessionId: String): Unit =
      Option(states.remove(oldSessionId)).foreach(s => states.put(event.session.id, s))

  private val setup = new RequestSetupAction:
    def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
      if first then
        // Inside the empty snapshot, so that nothing activated here stays bound after the turn when the request
        // continues asynchronously.
        none.run {
          val controller = beans.select[RequestContextController].get
          controller.activate()
          current.request = request.request
          request.notes.update(ControllerKey, controller)
          def inner: T =
            try body
            finally
              if request.ended then controller.deactivate()
              else request.notes.update(SnapshotKey, Contexts.snapshot())
          request.request.getSession(false).flatMap(s => Option(states.get(s.id))).filter(_.isAlive) match
            case Some(state) => sessions.run(state)(inner)
            case None        => inner
        }
      else
        request.notes.get(SnapshotKey) match
          case Some(snapshot: Contexts.Snapshot) =>
            snapshot.run {
              try body
              finally
                if request.ended then
                  request.notes.remove(SnapshotKey)
                  request.notes.remove(ControllerKey).foreach(_.asInstanceOf[RequestContextController].deactivate())
            }
          case _ => body

object ServletCdi:
  private val ApplicationScope = Reflection.typeOf[ApplicationScoped].classSymbol.get

  /** The class instance factory of the integration (12.2): a class that is a bean is created as that bean, any other
    * through `Unmanaged`. Its injection points are resolved when the factory is made, at `deploy()`: a dependency CDI
    * cannot satisfy is the deployment's problem W104.
    */
  def instanceFactory(beanManager: BeanManager): ClassDescriptor[?] => InstanceFactory[Any] = descriptor =>
    val tpe   = Type.Class(descriptor.id)
    val beans = beanManager.getBeans(tpe).asInstanceOf[Set[Bean[? <: Any]]]
    beanManager.resolve(beans) match
      case Some(bean) =>
        () =>
          val context = beanManager.createCreationalContext(Some(bean.asInstanceOf[Bean[Any]]))
          val value   = beanManager.getReference(bean, tpe, context)
          new InstanceHandle[Any]:
            def instance: Any   = value
            def release(): Unit = context.release()
      case None =>
        val unmanaged = Unmanaged(beanManager, descriptor.asInstanceOf[ClassDescriptor[Any]])
        () =>
          val created = unmanaged.newInstance().produce().inject().postConstruct()
          new InstanceHandle[Any]:
            def instance: Any   = created.get
            def release(): Unit = created.preDestroy().dispose()
