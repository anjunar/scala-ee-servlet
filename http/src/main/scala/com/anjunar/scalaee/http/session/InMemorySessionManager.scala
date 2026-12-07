package com.anjunar.scalaee.http.session

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong, AtomicReference}

import scala.concurrent.Future
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.spi.{Cancellable, Scheduler}

/** Sessions in memory (docs/ARCHITECTURE.md 5.6, 9.3), after Undertow's `InMemorySessionManager`.
  *
  * Expiry is checked twice: when a request names a session, exactly against the clock, and by a sweep that runs every
  * `sweepMillis` on the engine's scheduler and ends sessions nobody asks for any more. A session with requests still
  * running does not expire. With `maxSessions` the store is capped: a new session beyond the cap evicts the session that
  * has been inactive longest (`evictOnFull`) or fails with 503.
  *
  * Shared code, safe across threads with the atomics and the concurrent map of the platform (Scala.js provides them).
  */
final class InMemorySessionManager(
    val name: String,
    scheduler: Scheduler,
    defaultTimeoutSeconds: Int = 1800,
    maxSessions: Int = -1,
    evictOnFull: Boolean = true,
    idGenerator: SessionIdGenerator = SessionIdGenerator.secureRandom,
    sweepMillis: Long = 5000L
) extends SessionManager:
  private val sessions  = new ConcurrentHashMap[String, InMemorySession]()
  private val listeners = new AtomicReference[Vector[SessionListener]](Vector.empty)
  private val timeout   = new AtomicInteger(defaultTimeoutSeconds)
  private val running   = new AtomicBoolean(false)
  private val sweeper   = new AtomicReference[Cancellable](Cancellable.none)
  /** One key per manager: the sessions an exchange touched, so that each is counted once and found again. */
  private val touchedKey: AttachmentKey[InMemorySession] = AttachmentKey(s"session:$name")

  def defaultTimeout: Int                  = timeout.get
  def defaultTimeout_=(seconds: Int): Unit = timeout.set(seconds)

  def addListener(listener: SessionListener): Unit    = listeners.updateAndGet(_ :+ listener)
  def removeListener(listener: SessionListener): Unit = listeners.updateAndGet(_.filterNot(_ eq listener))

  private def each(f: SessionListener => Unit): Unit =
    listeners.get.foreach(l => try f(l) catch case NonFatal(_) => ())

  def sessionIds: Set[String] = sessions.keySet.asScala.toSet
  def sessionCount: Int       = sessions.size

  def start(): Future[Unit] =
    if running.compareAndSet(false, true) then scheduleSweep()
    Future.unit

  def stop(): Future[Unit] =
    if running.compareAndSet(true, false) then sweeper.get.cancel()
    sessions.values.asScala.toSeq.foreach(s => destroy(s, scala.None, SessionDestroyedReason.Undeployed))
    Future.unit

  private def scheduleSweep(): Unit =
    sweeper.set(scheduler.schedule(sweepMillis) { () =>
      if running.get then
        sweep()
        scheduleSweep()
    })

  /** Ends every session past its inactive interval that has no request running. */
  def sweep(): Unit =
    val now = scheduler.now()
    sessions.values.asScala.toSeq.foreach(s => if s.expired(now) then destroy(s, scala.None, SessionDestroyedReason.Timeout))

  def create(exchange: HttpServerExchange, config: SessionConfig): Session =
    if !running.get then start()
    if maxSessions > 0 && sessions.size >= maxSessions then
      if evictOnFull then evictOldest()
      if sessions.size >= maxSessions then
        throw new HttpStatusException(StatusCodes.ServiceUnavailable, s"the session store of $name is full")
    val id = freshId()
    val now     = scheduler.now()
    val session = new InMemorySession(this, id, now, timeout.get)
    sessions.put(id, session)
    config.setSessionId(exchange, id)
    touch(exchange, session)
    each(_.sessionCreated(session, Some(exchange)))
    session

  /** A new id; a generator that keeps repeating ids in use is a fault, not a reason to loop for ever. */
  private def freshId(): String =
    var id    = idGenerator.createSessionId()
    var tries = 1
    while sessions.containsKey(id) do
      if tries >= 100 then throw new IllegalStateException(s"the session id generator of $name repeats ids in use")
      id = idGenerator.createSessionId()
      tries += 1
    id

  private def evictOldest(): Unit =
    var oldest: InMemorySession = null
    sessions.values.forEach { s =>
      if s.activeRequests == 0 && (oldest == null || s.lastAccessedTime < oldest.lastAccessedTime) then oldest = s
    }
    if oldest != null then destroy(oldest, scala.None, SessionDestroyedReason.Evicted)

  def find(exchange: HttpServerExchange, config: SessionConfig): Option[Session] =
    exchange.getAttachment(touchedKey) match
      case Some(s) => if s.isValid then Some(s) else scala.None
      case scala.None =>
        config.findSessionId(exchange).flatMap(id => Option(sessions.get(id))) match
          case Some(s) if s.expired(scheduler.now()) && s.activeRequests == 0 =>
            destroy(s, Some(exchange), SessionDestroyedReason.Timeout)
            scala.None
          case Some(s) if s.isValid =>
            touch(exchange, s)
            Some(s)
          case _ => scala.None

  def find(id: String): Option[Session] = Option(sessions.get(id)).filter(_.isValid)

  /** The exchange uses the session: counted as running until it ends (`requestDone`). */
  private def touch(exchange: HttpServerExchange, s: InMemorySession): Unit =
    exchange.putAttachment(touchedKey, s)
    s.requestStarted()
    exchange.addExchangeCompleteListener(e => s.requestDone(e))

  /** Ends a session once. It leaves the store first, so that no new request finds it; the listeners then see it still
    * valid, with its attributes (the servlet container's `sessionDestroyed` reads them, Spec 11.3.4, as Undertow's
    * bridge does); only then is it invalid.
    */
  private[session] def destroy(s: InMemorySession, exchange: Option[HttpServerExchange], reason: SessionDestroyedReason): Unit =
    if s.claimEnd() then
      sessions.remove(s.id, s)
      each(_.sessionDestroyed(s, exchange, reason))
      s.markInvalid()

  private[session] def changeId(s: InMemorySession, exchange: HttpServerExchange, config: SessionConfig): String =
    val oldId = s.id
    val id    = freshId()
    s.rename(id)
    sessions.put(id, s)
    sessions.remove(oldId, s)
    config.setSessionId(exchange, id)
    each(_.sessionIdChanged(s, oldId))
    id

  private[session] def now(): Long = scheduler.now()

  private[session] def added(s: Session, n: String, v: Any): Unit           = each(_.attributeAdded(s, n, v))
  private[session] def updated(s: Session, n: String, v: Any, o: Any): Unit = each(_.attributeUpdated(s, n, v, o))
  private[session] def removed(s: Session, n: String, o: Any): Unit         = each(_.attributeRemoved(s, n, o))

  override def toString: String = s"InMemorySessionManager($name, ${sessions.size} sessions)"

private final class InMemorySession(owner: InMemorySessionManager, firstId: String, created: Long, timeoutSeconds: Int)
    extends Session:
  private val currentId  = new AtomicReference[String](firstId)
  private val accessed   = new AtomicLong(created)
  private val maxIdle    = new AtomicInteger(timeoutSeconds)
  private val running    = new AtomicInteger(0)
  private val valid      = new AtomicBoolean(true)
  private val ending     = new AtomicBoolean(false)
  private val attributes = new ConcurrentHashMap[String, Any]()

  def id: String                = currentId.get
  def creationTime: Long        = created
  def lastAccessedTime: Long    = accessed.get
  def maxInactiveInterval: Int  = maxIdle.get
  def maxInactiveInterval_=(seconds: Int): Unit = maxIdle.set(seconds)
  def isValid: Boolean          = valid.get
  def activeRequests: Int       = running.get
  def manager: SessionManager   = owner

  private def check(): Unit = if !valid.get then throw new IllegalStateException(s"session $id is invalid")

  def getAttribute(name: String): Option[Any] =
    check()
    Option(attributes.get(name))

  def setAttribute(name: String, value: Any): Option[Any] =
    check()
    if value == null then removeAttribute(name)
    else
      val old = Option(attributes.put(name, value))
      old match
        case Some(o) => owner.updated(this, name, value, o)
        case scala.None => owner.added(this, name, value)
      old

  def removeAttribute(name: String): Option[Any] =
    check()
    val old = Option(attributes.remove(name))
    old.foreach(o => owner.removed(this, name, o))
    old

  def attributeNames: Set[String] =
    check()
    attributes.keySet.asScala.toSet

  def invalidate(exchange: Option[HttpServerExchange]): Unit =
    val wasValid = !ending.get
    owner.destroy(this, exchange, SessionDestroyedReason.Invalidated)
    if wasValid then
      exchange.foreach { e =>
        e.getAttachment(Sessions.ConfigKey).foreach(c => if !e.isResponseStarted then c.clearSession(e, id))
      }

  def changeSessionId(exchange: HttpServerExchange, config: SessionConfig): String =
    check()
    owner.changeId(this, exchange, config)

  def requestDone(exchange: HttpServerExchange): Unit =
    accessed.set(owner.now())
    running.decrementAndGet()

  private[session] def requestStarted(): Unit =
    accessed.set(owner.now())
    running.incrementAndGet()

  private[session] def expired(now: Long): Boolean =
    val idle = maxIdle.get
    running.get == 0 && idle > 0 && now - accessed.get >= idle * 1000L

  /** True for the one caller that ends the session. */
  private[session] def claimEnd(): Boolean = ending.compareAndSet(false, true)
  private[session] def markInvalid(): Unit = valid.set(false)
  private[session] def rename(newId: String): Unit = currentId.set(newId)

  override def toString: String = s"Session($id)"
