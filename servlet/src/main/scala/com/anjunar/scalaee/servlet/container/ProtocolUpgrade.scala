package com.anjunar.scalaee.servlet.container

import com.anjunar.scalaee.http.{HttpServerExchange, UpgradedConnection}
import com.anjunar.scalaee.servlet.{ServletRequest, ServletRequestWrapper}
import com.anjunar.scalaee.servlet.container.internal.ContainerRequest

/** The upgrade seam for a protocol on top of this container (docs/ARCHITECTURE.md 10.5; A-S5 of the Anjunar stack
  * plan, for `scala-ee-websocket`). A filter or servlet answers the handshake with what a deployment knows, the
  * headers, the session, the principal; `upgrade` then switches the request as `HttpServletRequest.upgrade` does, 101
  * when the request's turn ends, after the request listeners, but the listener gets the core's `UpgradedConnection`
  * with its 1.1 additions (F-AS10: writes that report completion, pause, read errors, an idle time-out, a shutdown
  * hook) instead of a `WebConnection`. Since 1.1.
  */
object ProtocolUpgrade:
  /** The core's exchange of `request`, through its wrappers: its scheduler, its addresses, its attachments. `None` for
    * a request of another container.
    */
  def exchange(request: ServletRequest): Option[HttpServerExchange] = container(request).map(_.exchange)

  /** Switches `request` to `protocol` when its turn ends; `listener` gets the connection after the 101, on the
    * connection's execution. Response headers set before are sent with the 101. Throws `IllegalStateException` where
    * `HttpServletRequest.upgrade` does (an asynchronous request, a committed response, a second upgrade) and for a
    * request of another container. The core checks RFC 9110 7.8 when it switches: a request that did not ask for
    * `protocol` fails with 400 then.
    */
  def upgrade(request: ServletRequest, protocol: String)(listener: UpgradedConnection => Unit): Unit =
    container(request).getOrElse(throw new IllegalStateException("not a request of this container"))
      .upgradeRaw(protocol, listener)

  private def container(request: ServletRequest): Option[ContainerRequest] = request match
    case c: ContainerRequest      => Some(c)
    case w: ServletRequestWrapper => container(w.request)
    case _                        => None
