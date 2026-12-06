package com.anjunar.scalaee.servlet.s0.exp56

import com.anjunar.scalaee.cdi.context.{Contexts, RequestContextController, SessionContextController, SessionState}
import com.anjunar.scalaee.cdi.se.SeContainer
import com.anjunar.scalaee.cdi.spi.Unmanaged
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiments 5 and 6: the web module's CDI integration of ARCHITECTURE.md 12.2, built only on CDI's API as it is
  * (scala-ee-cdi 1.0.0-SNAPSHOT), in the role of Weld Servlet's listener and Undertow's thread set-up action:
  *
  *  - servlets are created through `Unmanaged` (injection, `@PostConstruct`, `@PreDestroy`, disposal);
  *  - every turn of a request is wrapped: the first activates a request context through a `RequestContextController`
  *    and runs a request of the session through `SessionContextController.run`; when the request goes asynchronous,
  *    its contexts are captured with `Contexts.snapshot()` and every later turn runs inside that snapshot; the turn in
  *    which the request ends deactivates the request context;
  *  - a session's context state begins when the HTTP session is created and is invalidated with it.
  *
  * The empty snapshot [[none]], taken where no context is active, is the one device the API lacks a name for: its `run`
  * unbinds what is bound and restores it afterwards. The first turn runs inside it, so that a context activated there
  * does not stay bound after the turn when the request continues asynchronously (A-S5); way 2 of 7.4 wraps a JSPI
  * suspension in it (A-S4).
  */
final class CdiIntegration(val container: SeContainer):
  private val beanManager = container.beanManager
  private val sessions    = container.select[SessionContextController].get

  val none: Contexts.Snapshot = Contexts.snapshot()

  private val StateKey      = "cdi.session"
  private val SnapshotKey   = "cdi.snapshot"
  private val ControllerKey = "cdi.controller"

  def install(info: DeploymentInfo): DeploymentInfo =
    info.servletInstanceFactory = Some(servlets)
    info.setupActions += setup
    info.sessionListeners += listener
    info

  private def servlets(d: ClassDescriptor[?]): InstanceFactory[HttpServlet] =
    val unmanaged = Unmanaged(beanManager, d.asInstanceOf[ClassDescriptor[HttpServlet]])
    () =>
      val i = unmanaged.newInstance().produce().inject().postConstruct()
      new InstanceHandle[HttpServlet]:
        def instance: HttpServlet = i.get
        def release(): Unit       = i.preDestroy().dispose()

  def stateOf(session: HttpSession): Option[SessionState] = session match
    case m: ManagedSession => m.notes.get(StateKey).map(_.asInstanceOf[SessionState])
    case _                 => None

  private val listener = new HttpSessionListener:
    override def sessionCreated(session: HttpSession): Unit = session match
      case m: ManagedSession => m.notes.update(StateKey, sessions.begin(m.id))
      case _                 => ()
    override def sessionDestroyed(session: HttpSession): Unit = session match
      case m: ManagedSession => m.notes.remove(StateKey).foreach(s => sessions.invalidate(s.asInstanceOf[SessionState]))
      case _                 => ()

  private val setup = new RequestSetupAction:
    def turn[T](request: ContainerRequest, first: Boolean)(body: => T): T =
      if first then
        none.run {
          val controller = container.select[RequestContextController].get
          controller.activate()
          request.notes.update(ControllerKey, controller)
          def inner: T =
            val result = body
            if request.isEnded then controller.deactivate()
            else request.notes.update(SnapshotKey, Contexts.snapshot())
            result
          request.currentSession.flatMap(stateOf).filter(_.isAlive) match
            case Some(state) => sessions.run(state)(inner)
            case None        => inner
        }
      else
        request.notes.get(SnapshotKey) match
          case Some(snapshot: Contexts.Snapshot) =>
            snapshot.run {
              val result = body
              if request.isEnded then request.notes(ControllerKey).asInstanceOf[RequestContextController].deactivate()
              result
            }
          case _ => body
