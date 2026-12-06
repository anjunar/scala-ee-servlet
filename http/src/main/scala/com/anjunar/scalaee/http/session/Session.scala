package com.anjunar.scalaee.http.session

import scala.concurrent.Future

import com.anjunar.scalaee.http.*

/** A session (docs/ARCHITECTURE.md 5.6, after Undertow's `io.undertow.server.session.Session`). Safe to use from the
  * exchanges of several connections at once: a session is shared by the requests of one client, which may run at the
  * same time on the JVM.
  */
trait Session:
  def id: String
  /** Milliseconds since the epoch, on the manager's clock. */
  def creationTime: Long
  /** The end of the last request that used the session, or its creation. */
  def lastAccessedTime: Long
  /** Seconds without a request after which the session expires; 0 or less: never. */
  def maxInactiveInterval: Int
  def maxInactiveInterval_=(seconds: Int): Unit

  def getAttribute(name: String): Option[Any]
  /** Sets an attribute and returns the one it replaced. A `null` value removes the attribute. */
  def setAttribute(name: String, value: Any): Option[Any]
  def removeAttribute(name: String): Option[Any]
  def attributeNames: Set[String]

  /** Ends the session; with an exchange, the client is told to forget its id. */
  def invalidate(exchange: Option[HttpServerExchange]): Unit
  def isValid: Boolean

  /** Gives the session a new id, written to the exchange's response (against session fixation, 9.2). */
  def changeSessionId(exchange: HttpServerExchange, config: SessionConfig): String

  /** Called by the manager when an exchange that used the session ends: it counts the requests of the session that
    * are still running, which expiry waits for (XR-S2, 9.5).
    */
  def requestDone(exchange: HttpServerExchange): Unit
  /** Requests that use the session and have not ended. */
  def activeRequests: Int

  def manager: SessionManager

/** The SPI of session stores (5.6, after Undertow's `SessionManager`). */
trait SessionManager:
  /** A name for logs and for the container's deployment. */
  def name: String

  /** A new session for the exchange; its id is written through `config`. Fails with 503 where a capped store is full
    * and does not evict.
    */
  def create(exchange: HttpServerExchange, config: SessionConfig): Session

  /** The exchange's session: the one its request names through `config`, or the one created for it; `None` if there
    * is none, it expired or it was invalidated.
    */
  def find(exchange: HttpServerExchange, config: SessionConfig): Option[Session]

  /** A session by id, without counting a request. */
  def find(id: String): Option[Session]

  def addListener(listener: SessionListener): Unit
  def removeListener(listener: SessionListener): Unit

  /** Seconds; the maximum inactive interval of new sessions. */
  def defaultTimeout: Int
  def defaultTimeout_=(seconds: Int): Unit

  def sessionIds: Set[String]
  def sessionCount: Int

  def start(): Future[Unit]
  /** Ends every session with `Undeployed` and stops the timers. */
  def stop(): Future[Unit]

/** Where the id travels between client and server (5.6). One implementation, the cookie: no path parameter, no TLS
  * session, no URL rewriting (K35, 9.2).
  */
trait SessionConfig:
  def setSessionId(exchange: HttpServerExchange, id: String): Unit
  def clearSession(exchange: HttpServerExchange, id: String): Unit
  def findSessionId(exchange: HttpServerExchange): Option[String]

/** The session cookie with the defaults the application sets by hand today (E-S4 F9): `HttpOnly`, `SameSite=Lax`, and
  * `Secure` on a secure exchange (`secure = None`).
  */
final case class CookieSessionConfig(
    cookieName: String = "JSESSIONID",
    path: String = "/",
    domain: Option[String] = scala.None,
    httpOnly: Boolean = true,
    secure: Option[Boolean] = scala.None,
    sameSite: Option[SameSite] = Some(SameSite.Lax),
    /** Seconds; `None` for a cookie that ends with the browser's session. */
    maxAge: Option[Long] = scala.None
) extends SessionConfig:
  private def cookie(exchange: HttpServerExchange, value: String): Cookie =
    Cookie(
      cookieName,
      value,
      path = Some(path),
      domain = domain,
      httpOnly = httpOnly,
      secure = secure.getOrElse(exchange.isSecure),
      sameSite = sameSite
    )

  def setSessionId(exchange: HttpServerExchange, id: String): Unit =
    val c = cookie(exchange, id)
    exchange.setResponseCookie(maxAge.fold(c)(c.withMaxAge))

  def clearSession(exchange: HttpServerExchange, id: String): Unit =
    exchange.setResponseCookie(cookie(exchange, "").withMaxAge(0).copy(expires = Some(0L)))

  def findSessionId(exchange: HttpServerExchange): Option[String] =
    exchange.requestCookie(cookieName).filter(_.nonEmpty)

/** Session ids: 128 bits from the platform's cryptographic generator, behind the engine's seam (9.2). */
trait SessionIdGenerator:
  def createSessionId(): String

object SessionIdGenerator:
  /** 16 bytes from the platform's cryptographic generator, as 32 hexadecimal digits. */
  val secureRandom: SessionIdGenerator = () =>
    val bytes = com.anjunar.scalaee.http.internal.Platform.randomBytes(16)
    val b     = new java.lang.StringBuilder(32)
    var i     = 0
    while i < bytes.length do
      val v = bytes(i) & 0xff
      b.append("0123456789abcdef".charAt(v >> 4)).append("0123456789abcdef".charAt(v & 15))
      i += 1
    b.toString

/** Why a session ended. `Evicted`: a capped store made room for a new session (9.3). */
enum SessionDestroyedReason:
  case Timeout, Invalidated, Undeployed, Evicted

/** The events of a session (Undertow's `SessionListener`). Every method has an empty default. */
trait SessionListener:
  def sessionCreated(session: Session, exchange: Option[HttpServerExchange]): Unit = ()
  def sessionDestroyed(session: Session, exchange: Option[HttpServerExchange], reason: SessionDestroyedReason): Unit = ()
  def attributeAdded(session: Session, name: String, value: Any): Unit = ()
  def attributeUpdated(session: Session, name: String, newValue: Any, oldValue: Any): Unit = ()
  def attributeRemoved(session: Session, name: String, oldValue: Any): Unit = ()
  def sessionIdChanged(session: Session, oldId: String): Unit = ()

/** Puts a manager and a config on every exchange (Undertow's `SessionAttachmentHandler`), so that `Sessions.find` and
  * `Sessions.getOrCreate` work in the handlers after it.
  */
final class SessionHandler(manager: SessionManager, config: SessionConfig, next: HttpHandler) extends HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit =
    exchange.putAttachment(Sessions.ManagerKey, manager)
    exchange.putAttachment(Sessions.ConfigKey, config)
    next.handleRequest(exchange)

object SessionHandler:
  def wrapper(manager: SessionManager, config: SessionConfig = CookieSessionConfig()): HandlerWrapper =
    (next: HttpHandler) => new SessionHandler(manager, config, next)

/** Reads the manager and the config a `SessionHandler` attached. */
object Sessions:
  val ManagerKey: AttachmentKey[SessionManager] = AttachmentKey("session-manager")
  val ConfigKey: AttachmentKey[SessionConfig]   = AttachmentKey("session-config")

  private def parts(exchange: HttpServerExchange): (SessionManager, SessionConfig) =
    (exchange.getAttachment(ManagerKey), exchange.getAttachment(ConfigKey)) match
      case (Some(m), Some(c)) => (m, c)
      case _ => throw new IllegalStateException("no SessionHandler before this handler")

  def find(exchange: HttpServerExchange): Option[Session] =
    val (m, c) = parts(exchange)
    m.find(exchange, c)

  def getOrCreate(exchange: HttpServerExchange): Session =
    val (m, c) = parts(exchange)
    m.find(exchange, c).getOrElse(m.create(exchange, c))
