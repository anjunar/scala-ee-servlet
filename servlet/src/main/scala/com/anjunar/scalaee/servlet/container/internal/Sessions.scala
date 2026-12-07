package com.anjunar.scalaee.servlet.container.internal

import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}

import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{AttachmentKey, HttpServerExchange}
import com.anjunar.scalaee.http.session.*
import com.anjunar.scalaee.http.spi.{Cancellable, Scheduler}
import com.anjunar.scalaee.servlet.ServletContext
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The clock and the timers of the deployment's own session store. A deployment is built before any engine runs, so
  * the store gets the scheduler of the first exchange that reaches the deployment; no session exists before that.
  */
private final class LateScheduler extends Scheduler:
  private val bound = new AtomicReference[Scheduler](null)

  def bind(scheduler: Scheduler): Unit = if bound.get == null then bound.compareAndSet(null, scheduler)

  private def get: Scheduler =
    val s = bound.get
    if s == null then throw new IllegalStateException("no request has reached the deployment yet: its sessions have no clock")
    s

  def now(): Long                                                = get.now()
  def schedule(delayMillis: Long)(task: () => Unit): Cancellable = get.schedule(delayMillis)(task)

/** What the container keeps beside a core session (docs/ARCHITECTURE.md 9.1). */
private final class SessionState:
  /** A client has sent the session's id back: the session is no longer new (Spec 7.2). */
  val joined  = new AtomicBoolean(false)
  /** Calls of the servlet API on the session that are running: a listener that throws under one of them is that
    * call's failure (Spec 11.6); under none, it is reported.
    */
  val calls   = new AtomicInteger(0)
  val failure = new AtomicReference[Throwable](null)

/** The sessions of a started deployment (9): the store, the tracking, and the bridge from the core's session events to
  * the listeners of Spec ch. 11. Shared code: the atomics and the concurrent collections of the platform.
  */
private[container] final class SessionSupport(deployment: DeploymentManager, listeners: Listeners):
  private val info  = deployment.info
  private val clock = new LateScheduler
  /** Whether the store is the deployment's own: created here, stopped with the deployment. */
  val own: Boolean  = info.sessionManager.isEmpty
  val sessionManager: SessionManager = info.sessionManager.getOrElse {
    val seconds = if info.defaultSessionTimeout <= 0 then 0 else info.defaultSessionTimeout * 60
    new InMemorySessionManager(info.deploymentName, clock, seconds, info.maxSessions)
  }
  val config: SessionConfig = info.sessionConfig.getOrElse(
    CookieSessionConfig(path = if info.contextPath.isEmpty then "/" else info.contextPath))
  /** A cookie config finds no id in a request without a `Cookie` header: such a request is not looked at further. */
  private val byCookie = config.isInstanceOf[CookieSessionConfig]
  private val states   = new ConcurrentHashMap[Session, SessionState]()
  private val report   = new ConcurrentLinkedQueue[String]()
  /** A class and a value, not an object: an object inside a class is a lazy value (4.2). */
  private val bridge   = new Bridge
  private def context: ServletContext = deployment.servletContext

  def start(): Unit = sessionManager.addListener(bridge)

  /** The deployment stops: its own store ends every session, and the listeners hear of each (Spec 11.3.4); an
    * application's store keeps its sessions and loses the bridge.
    */
  def stop(): Unit =
    if own then sessionManager.stop()
    sessionManager.removeListener(bridge)
    states.clear()

  /** What session listeners threw outside a request: at a timeout, an eviction or the deployment's stop (Spec 11.6). */
  def failures: Seq[String] =
    val b = Seq.newBuilder[String]
    report.forEach(s => b += s)
    b.result()

  private def stateOf(session: Session): SessionState =
    val existing = states.get(session)
    if existing != null then existing
    else
      val fresh = new SessionState
      val raced = states.putIfAbsent(session, fresh)
      if raced != null then raced else fresh

  private def view(session: Session, state: SessionState, exchange: Option[HttpServerExchange]): ContainerSession =
    new ContainerSession(session, state, this, context, exchange)

  // -- requests -------------------------------------------------------------------------------------------------------------

  /** A request reaches the deployment: the store and the config go on the exchange, for the handlers the deployment
    * wraps (`Sessions.find`), and the session the request names counts the request (Spec 7.6: a session is accessed
    * when a request that is part of it is first handled by the container).
    */
  def begin(exchange: HttpServerExchange): Unit =
    if own then clock.bind(exchange.scheduler)
    exchange.putAttachment(Sessions.ManagerKey, sessionManager)
    exchange.putAttachment(Sessions.ConfigKey, config)
    if !byCookie || exchange.requestHeaders.contains("Cookie") then find(exchange)

  /** The session of the request, if it names one that lives, or one was created for it. */
  def find(exchange: HttpServerExchange): Option[ContainerSession] =
    sessionManager.find(exchange, config).map { s =>
      val state = stateOf(s)
      if !state.joined.get && config.findSessionId(exchange).contains(s.id) then state.joined.set(true)
      view(s, state, Some(exchange))
    }

  def create(exchange: HttpServerExchange): ContainerSession =
    val creating = new SessionSupport.Creating
    exchange.putAttachment(SessionSupport.CreatingKey, creating)
    val session =
      try sessionManager.create(exchange, config)
      finally exchange.removeAttachment(SessionSupport.CreatingKey)
    if creating.failure != null then throw creating.failure
    view(session, stateOf(session), Some(exchange))

  def requestedId(exchange: HttpServerExchange): Option[String] = config.findSessionId(exchange)

  /** Runs a call of the servlet API on a session; a listener that threw under it throws from it (Spec 11.6). */
  def call[T](state: SessionState)(body: => T): T =
    state.calls.incrementAndGet()
    var pending: Throwable = null
    val result =
      try body
      finally
        state.calls.decrementAndGet()
        pending = state.failure.getAndSet(null)
    if pending != null then throw pending
    result

  // -- the bridge to the listeners of Spec ch. 11 ------------------------------------------------------------------------------

  private def failed(state: SessionState, exchange: Option[HttpServerExchange], what: String, t: Throwable): Unit =
    if state != null && state.calls.get > 0 then state.failure.compareAndSet(null, t)
    else
      exchange match
        case Some(e) => e.reportError(t)
        case None    => if report.size < 100 then report.add(s"$what: ${t.getClass.getSimpleName}: ${t.getMessage}")

  private final class Bridge extends SessionListener:
    override def sessionCreated(session: Session, exchange: Option[HttpServerExchange]): Unit =
      val state = stateOf(session)
      val ls    = listeners.httpSessionListeners
      if ls.nonEmpty then
        try
          val event = new HttpSessionEvent(view(session, state, exchange))
          ls.foreach(_.sessionCreated(event))
        catch
          case NonFatal(t) =>
            exchange.flatMap(_.getAttachment(SessionSupport.CreatingKey)) match
              case Some(creating) => if creating.failure == null then creating.failure = t
              case None           => failed(null, exchange, "sessionCreated", t)

    /** The session is still valid here (the core ends it after its listeners): `sessionDestroyed` reads its attributes
      * (Spec 11.3.4), then they are removed one by one, as Undertow's bridge does, so that attribute listeners hear of it.
      */
    override def sessionDestroyed(session: Session, exchange: Option[HttpServerExchange], reason: SessionDestroyedReason): Unit =
      val state = stateOf(session)
      try
        val ls = listeners.httpSessionListeners
        if ls.nonEmpty then
          val event = new HttpSessionEvent(view(session, state, exchange))
          var i     = ls.length - 1
          while i >= 0 do
            ls(i).sessionDestroyed(event)
            i -= 1
        if listeners.httpSessionAttributeListeners.nonEmpty then
          session.attributeNames.toSeq.sorted.foreach(session.removeAttribute)
      catch case NonFatal(t) => failed(state, exchange, s"sessionDestroyed ($reason)", t)
      finally states.remove(session)

    override def attributeAdded(session: Session, name: String, value: Any): Unit =
      attribute(session, "attributeAdded", name, value)(_.attributeAdded(_))
    override def attributeUpdated(session: Session, name: String, newValue: Any, oldValue: Any): Unit =
      attribute(session, "attributeReplaced", name, oldValue)(_.attributeReplaced(_))
    override def attributeRemoved(session: Session, name: String, oldValue: Any): Unit =
      attribute(session, "attributeRemoved", name, oldValue)(_.attributeRemoved(_))

    private def attribute(session: Session, what: String, name: String, value: Any)(
        f: (HttpSessionAttributeListener, HttpSessionBindingEvent) => Unit): Unit =
      val ls = listeners.httpSessionAttributeListeners
      if ls.nonEmpty then
        val state = stateOf(session)
        try
          val event = new HttpSessionBindingEvent(view(session, state, None), name, value)
          ls.foreach(f(_, event))
        catch case NonFatal(t) => failed(state, None, what, t)

    override def sessionIdChanged(session: Session, oldId: String): Unit =
      val ls = listeners.httpSessionIdListeners
      if ls.nonEmpty then
        val state = stateOf(session)
        try
          val event = new HttpSessionEvent(view(session, state, None))
          ls.foreach(_.sessionIdChanged(event, oldId))
        catch case NonFatal(t) => failed(state, None, "sessionIdChanged", t)

private[container] object SessionSupport:
  /** On the exchange while the container creates a session for it: where `sessionCreated` leaves what a listener threw. */
  final class Creating:
    var failure: Throwable = null
  val CreatingKey: AttachmentKey[Creating] = AttachmentKey[Creating]("scala-ee-servlet.session-creating")

/** A session as a servlet sees it (Spec ch. 7; 9.1): a view of the core's session. One per request and per event; two
  * views of one session are equal.
  */
private[container] final class ContainerSession(
    val core: Session,
    state: SessionState,
    support: SessionSupport,
    context: ServletContext,
    exchange: Option[HttpServerExchange]
) extends HttpSession:
  private def valid(): Unit = if !core.isValid then throw new IllegalStateException(s"the session ${core.id} is invalid (Spec 7.6)")

  def isLive: Boolean                = core.isValid
  def id: String                     = core.id
  def creationTime: Long             = { valid(); core.creationTime }
  def lastAccessedTime: Long         = { valid(); core.lastAccessedTime }
  def servletContext: ServletContext = context
  def maxInactiveInterval: Int       = core.maxInactiveInterval
  def maxInactiveInterval_=(seconds: Int): Unit = core.maxInactiveInterval = seconds

  def getAttribute(name: String): Option[Any] = { valid(); core.getAttribute(name) }
  def attributeNames: Seq[String]             = { valid(); core.attributeNames.toSeq.sorted }
  def setAttribute(name: String, value: Any): Unit =
    valid()
    if name == null then throw new IllegalArgumentException("an attribute needs a name")
    support.call(state)(core.setAttribute(name, value))
  def removeAttribute(name: String): Unit =
    valid()
    support.call(state)(core.removeAttribute(name))

  def invalidate(): Unit =
    valid()
    support.call(state)(core.invalidate(exchange))

  def isNew: Boolean = { valid(); !state.joined.get }

  def changeId(exchange: HttpServerExchange): String =
    valid()
    support.call(state)(core.changeSessionId(exchange, support.config))

  override def equals(other: Any): Boolean = other match
    case s: ContainerSession => s.core eq core
    case _                   => false
  override def hashCode: Int    = System.identityHashCode(core)
  override def toString: String = s"HttpSession(${core.id})"
