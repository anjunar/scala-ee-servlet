package com.anjunar.scalaee.servlet.cdi

import java.util.concurrent.ConcurrentHashMap

import com.anjunar.scalaee.cdi.context.{
  ApplicationScoped,
  Contexts,
  RequestContextController,
  RequestScoped,
  SessionContextController,
  SessionRequest,
  SessionState
}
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
  *    the request ends, after the request listeners. At the end of every other turn the request's contexts are captured
  *    with `Contexts.snapshot()`, and the next turn (a dispatch, `AsyncContext.start`, a completion, a listener of 10.3)
  *    runs inside that snapshot. Every first turn runs inside `Contexts.unbound`, so that nothing it activates stays
  *    bound on the thread when the request goes on asynchronously;
  *  - '''the session context''' (9.5): begun when an HTTP session is created. A request of a session that exists when
  *    the request starts enters it with `SessionContextController.enter` and leaves it in the turn in which the request
  *    ends, so that an invalidation in between waits for the request (XR-S2 (1)); each of its turns runs inside the
  *    entered request's `run`. A session created inside a request is attached to that request with
  *    `SessionContextController.attach`, so that it is active for the rest of the request (XR-S2 (2), a login). The
  *    session context is invalidated with the session;
  *  - '''suspensions''' (7.4, way 2): [[installSuspensions]] runs every suspension of direct style inside
  *    `Contexts.unbound`, so that a suspended request's contexts are unbound while it waits (XR-S1);
  *  - '''the built-in beans''' of [[ServletCdiExtension]]: the request is bound to its request context in the first turn,
  *    and the deployment's context is recorded while it runs; when it stops, the application-scoped `ServletContext`
  *    instance is destroyed, so that the next deployment on the same CDI container gets its own.
  *
  * The automatic start (12.2) creates one from the `BeanManager` in its `Startup` observer, before `initialize` returns.
  */
final class ServletCdi(val beanManager: BeanManager):
  def this(container: SeContainer) = this(container.beanManager)

  private val beans            = beanManager.createInstance()
  private val sessions         = beans.select[SessionContextController].get
  private val extension        = beanManager.getExtension[ServletCdiExtension]
  private val current          = beans.select[CurrentRequest].get

  private val states = new ConcurrentHashMap[String, SessionState]

  import ServletCdi.{ApplicationScope, RequestScope}

  private val ControllerKey = "com.anjunar.scalaee.servlet.cdi.controller"
  private val SnapshotKey   = "com.anjunar.scalaee.servlet.cdi.snapshot"
  private val SessionKey    = "com.anjunar.scalaee.servlet.cdi.session"

  /** Adds the integration to a deployment: its class instance factory, its set-up action and its session listener. */
  def install(info: DeploymentInfo): DeploymentInfo =
    info
      .setClassInstanceFactory(instances)
      .addRequestSetupAction(setup)
      .addListener(Servlets.listener(sessionListener))
      .addListener(Servlets.listener(contextListener))

  /** The interceptor of way 2 (7.4): every suspension runs inside `Contexts.unbound`. */
  val suspensions: SuspensionInterceptor = new SuspensionInterceptor:
    def around[T](suspend: () => T): T = Contexts.unbound(suspend())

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

  /** A session created inside a request is attached to it (XR-S2 (2)): the request context active here is the one of
    * the request that called `getSession(true)`. A session created outside a request is only begun.
    */
  private val sessionListener = new HttpSessionListener with HttpSessionIdListener:
    override def sessionCreated(event: HttpSessionEvent): Unit =
      val state = sessions.begin(event.session.id)
      states.put(event.session.id, state)
      if beanManager.getContexts(RequestScope).exists(_.isActive) then sessions.attach(state)
    override def sessionDestroyed(event: HttpSessionEvent): Unit =
      Option(states.remove(event.session.id)).foreach(sessions.invalidate)
    def sessionIdChanged(event: HttpSessionEvent, oldSessionId: String): Unit =
      Option(states.remove(oldSessionId)).foreach(s => states.put(event.session.id, s))

  /** The session request a request enters in its first turn: none when it has no session, or when the session was
    * invalidated in the meantime.
    */
  private def enter(request: HttpServletRequestHandle): Option[SessionRequest] =
    request.request.getSession(false).flatMap(s => Option(states.get(s.id))).filter(_.isAlive).flatMap { state =>
      try Some(sessions.enter(state))
      catch case _: IllegalStateException => None
    }

  /** The end of a turn: where the request has ended, its request context is deactivated and its session left (a leave
    * inside the session request's turn takes effect when the turn ends); otherwise the contexts are captured for the
    * next turn.
    */
  private def endTurn(request: HttpServletRequestHandle): Unit =
    if request.ended then
      request.notes.remove(SnapshotKey)
      try
        request.notes.remove(ControllerKey).foreach { key =>
          val controller = key.asInstanceOf[RequestContextController]
          // It is a dependent instance: `beans` holds it until it is destroyed.
          try controller.deactivate()
          finally beans.select[RequestContextController].destroy(controller)
        }
      finally request.notes.remove(SessionKey).foreach(_.asInstanceOf[SessionRequest].leave())
    else request.notes.update(SnapshotKey, Contexts.snapshot())

  private def inSession[T](request: HttpServletRequestHandle)(body: => T): T =
    request.notes.get(SessionKey) match
      case Some(session: SessionRequest) => session.run(body)
      case _                             => body

  private val setup = new RequestSetupAction:
    def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
      if first then
        Contexts.unbound {
          val controller = beans.select[RequestContextController].get
          controller.activate()
          current.request = request.request
          request.notes.update(ControllerKey, controller)
          enter(request).foreach(session => request.notes.update(SessionKey, session))
          inSession(request) {
            try body
            finally endTurn(request)
          }
        }
      else
        request.notes.get(SnapshotKey) match
          case Some(snapshot: Contexts.Snapshot) =>
            // The session request binds its session, the snapshot then binds what the last turn left bound: the same
            // session, or the one attached to the request since.
            inSession(request) {
              snapshot.run {
                try body
                finally endTurn(request)
              }
            }
          case _ => body

object ServletCdi:
  private val ApplicationScope = Reflection.typeOf[ApplicationScoped].classSymbol.get
  private val RequestScope     = Reflection.typeOf[RequestScoped].classSymbol.get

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
