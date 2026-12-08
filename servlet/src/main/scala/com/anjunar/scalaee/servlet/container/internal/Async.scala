package com.anjunar.scalaee.servlet.container.internal

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success}
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.UpgradedConnection
import com.anjunar.scalaee.http.spi.Cancellable
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The life of one request in turns (docs/ARCHITECTURE.md 7.1, 7.5, 10.1). Every turn the container starts for the
  * request (the first, an asynchronous dispatch, the body of `start`, a completion, a timeout, a listener of 10.3) runs
  * through `turn`: inside the deployment's set-up actions, on the exchange's execution, and settled when it ends. What a
  * turn asks for (`complete`, `dispatch`) takes effect when it ends, as Spec 2.3.3.3 says for the servlet's own dispatch;
  * asked for outside every turn (another thread, a callback), it is handed to the exchange's execution with `execute`.
  *
  * It is also the request's `AsyncContext`: one object for all the asynchronous cycles of the request.
  */
private[container] final class RequestLife(origin: ContainerRequest, manager: DeploymentManager) extends AsyncContext:
  import RequestLife.State
  import RequestLife.State.*

  private def exchange = origin.exchange

  private var state: State                 = Sync
  private var inTurn                       = false
  private var target: Option[String]       = None
  private var supplied: ServletRequest     = origin
  private var suppliedResponse: ServletResponse = origin.response
  private var original                     = true
  private var millis                       = AsyncContext.DefaultTimeout
  private var timer: Cancellable           = null
  private val listeners = mutable.ArrayBuffer.empty[(AsyncListener, Option[ServletRequest], Option[ServletResponse])]
  /** The attributes of the first asynchronous dispatch, kept for the later ones (Spec 9.7.2). */
  private var asyncAttributes: Map[String, Any] = null

  // XR-RS1 point 10: the core tells an exchange left open after its first turn that its client went away; the request
  // hears it as `onError` with a `ClientAbortException`, then completes.
  exchange.addExchangeCompleteListener(e => if e.isClientGone then clientGone())

  // -- the turns ---------------------------------------------------------------------------------------------------------

  def isCompleted: Boolean = state == Completed

  /** Runs `work` as a turn of the request and settles what it asked for. */
  def turn(first: Boolean)(work: => Unit): Unit =
    manager.turn(origin, first) {
      var failure: Throwable = null
      inTurn = true
      try work
      catch case NonFatal(t) => failure = t
      inTurn = false
      settle(failure)
    }

  /** A later turn, queued on the exchange's execution; nothing once the exchange has ended. The read and write
    * listeners are called this way (10.3).
    */
  private[container] def later(work: => Unit): Unit =
    exchange.execute(if !exchange.isComplete then turn(first = false)(work))

  private def settle(failure: Throwable): Unit =
    if failure != null then fail(failure)
    else
      state match
        case Sync            => syncEnd(None)
        case Started         => waitForCompletion()
        case CompletePending => completeNow()
        case DispatchPending => startDispatch()
        case Dispatching     => completeNow() // the asynchronous dispatch returned without starting a new cycle
        case Waiting | Queued | Completed => ()

  /** The end of a request that never went asynchronous: its error page, the request listeners, the response. */
  private def syncEnd(failure: Option[Throwable]): Unit =
    state = Completed
    val upgrade = origin.upgradeHandler
    val raw     = origin.rawUpgrade
    if raw != null then
      if failure.isEmpty && origin.response.pendingError.isEmpty && !exchange.isResponseStarted then rawNow(raw)
      else endSync(failure)
    else if upgrade != null then
      if failure.isEmpty && origin.response.pendingError.isEmpty && !exchange.isResponseStarted then upgradeNow(upgrade)
      else
        upgrade._2.release()
        endSync(failure)
    else endSync(failure)

  /** The 101 and the hand-over to the handler `upgrade` created (Spec 2.3.3.5, 10.5): the request ends first. */
  private def upgradeNow(upgrade: (HttpUpgradeHandler, InstanceHandle[?])): Unit =
    destroyed()
    // Only a client that asked may be switched, and only to a protocol it listed (the parser review's F-9): the one the
    // application named in the response's Upgrade, else the client's first. The core checks the rest of RFC 9110 7.8.
    val asked = origin.getHeaders("Upgrade").flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty)
    (if asked.isEmpty then None else Some(origin.response.getHeader("Upgrade").map(_.trim).getOrElse(asked.head))) match
      case Some(protocol) =>
        try
          exchange.upgrade(protocol) { connection =>
            new ContainerWebConnection(connection, exchange, upgrade._1, upgrade._2).start()
          }
        catch
          case NonFatal(t) =>
            upgrade._2.release()
            exchange.fail(t)
      case None =>
        upgrade._2.release()
        exchange.fail(new IllegalStateException("upgrade: the client did not ask for one (no Upgrade header)"))

  /** The 101 of a raw upgrade (`ProtocolUpgrade`, A-S5): the request ends first, as for `upgradeNow`; the core checks
    * RFC 9110 7.8.
    */
  private def rawNow(raw: (String, UpgradedConnection => Unit)): Unit =
    destroyed()
    try exchange.upgrade(raw._1)(raw._2)
    catch case NonFatal(t) => exchange.fail(t)

  private def endSync(failure: Option[Throwable]): Unit =
    try ErrorPages.complete(manager, origin, failure)
    catch case NonFatal(t) => exchange.reportError(t)
    destroyed()
    try origin.response.finish()
    catch case NonFatal(t) => exchange.fail(t)

  private def destroyed(): Unit =
    if origin.initialised then
      val ls = manager.runtime.listeners.requestListeners
      var i  = ls.length - 1
      while i >= 0 do
        try ls(i).requestDestroyed(new ServletRequestEvent(manager.servletContext, origin))
        catch case NonFatal(t) => exchange.reportError(t)
        i -= 1

  private def waitForCompletion(): Unit =
    state = Waiting
    // The exchange outlives the handler's return (7.2); it ends when the request completes.
    exchange.dispatch()
    if millis > 0 then
      val due = millis
      timer = exchange.scheduler.schedule(due)(() => later(timedOut()))

  private def cancelTimer(): Unit =
    if timer != null then
      timer.cancel()
      timer = null

  private def event(l: (AsyncListener, Option[ServletRequest], Option[ServletResponse]), t: Option[Throwable]): AsyncEvent =
    new AsyncEvent(this, l._2.orElse(Some(supplied)), l._3.orElse(Some(suppliedResponse)), t)

  private def tell(f: (AsyncListener, AsyncEvent) => Unit, t: Option[Throwable] = None): Unit =
    listeners.toList.foreach { l =>
      inTurn = true
      try f(l._1, event(l, t))
      catch case NonFatal(e) => exchange.reportError(e)
      finally inTurn = false
    }

  /** The end of an asynchronous request: an error `sendError` asked for, the response, `onComplete`, the request
    * listeners.
    */
  private def completeNow(): Unit =
    state = Completed
    cancelTimer()
    // An exchange that was aborted (a broken response, a client gone) takes no error page any more.
    try if !exchange.isComplete then ErrorPages.complete(manager, origin, None)
    catch case NonFatal(t) => exchange.reportError(t)
    try origin.response.finish()
    catch case NonFatal(t) => exchange.fail(t)
    tell((l, e) => l.onComplete(e))
    destroyed()

  /** A failure inside a turn of an asynchronous request: `onError`, and unless a listener completed or dispatched the
    * request, the error page and the end (Spec 2.3.3.3, as Tomcat).
    */
  private def fail(t: Throwable): Unit =
    state match
      case Sync => syncEnd(Some(t))
      case Completed => exchange.reportError(t)
      case _ if exchange.isResponseStarted =>
        // XR-RS1 point 8: the response has started and cannot carry the error. As in the first turn (ErrorPages), the
        // exchange fails: reported, and the connection closed, so that the client sees a cut response, never one that
        // ended normally. The listeners hear `onError`, then the request completes whatever they asked for.
        tell((l, e) => l.onError(e), Some(t))
        cancelTimer()
        exchange.fail(t)
        if state != Completed then completeNow()
      case _ =>
        tell((l, e) => l.onError(e), Some(t))
        state match
          case CompletePending => completeNow()
          case DispatchPending => startDispatch()
          case Queued | Completed => ()
          case _ =>
            cancelTimer()
            try ErrorPages.complete(manager, origin, Some(t))
            catch case NonFatal(e) => exchange.reportError(e)
            completeNow()

  /** The client went away while the request waited between turns (XR-RS1 point 10): the exchange is already aborted.
    * The listeners hear `onError` with a `ClientAbortException` (Tomcat's sign), then `onComplete`, then the request
    * listeners; nothing is written. Queued turns do not run any more.
    */
  private def clientGone(): Unit =
    if state == Waiting || state == Queued then
      turn(first = false) {
        cancelTimer()
        tell((l, e) => l.onError(e), Some(new com.anjunar.scalaee.http.ClientAbortException("the client went away")))
        if state != Completed then completeNow()
      }

  private def timedOut(): Unit =
    if state == Waiting then
      timer = null
      tell((l, e) => l.onTimeout(e))
      if state == Waiting then
        // No listener completed or dispatched the request: an error dispatch with 500, then the end (Spec 2.3.3.3).
        if !origin.response.isCommitted then origin.response.sendError(500, "the asynchronous request timed out")
        completeNow()
      else if state == CompletePending then completeNow()
      else if state == DispatchPending then startDispatch()

  // -- the asynchronous dispatch (Spec 9.7) ------------------------------------------------------------------------------

  private def startDispatch(): Unit =
    cancelTimer()
    state = Queued
    exchange.dispatch() // from the first turn too: the exchange outlives it (7.2)
    val path = target.getOrElse(pathOf(supplied))
    later(runDispatch(path))

  private def pathOf(request: ServletRequest): String = request match
    case h: HttpServletRequest =>
      val uri = h.requestURI
      val cp  = manager.info.contextPath
      Paths.decode(if uri.startsWith(cp) then uri.substring(cp.length) else uri)
    case _ => origin.servletPath + origin.pathInfo.getOrElse("")

  private def runDispatch(pathAndQuery: String): Unit =
    state = Dispatching
    val q     = pathAndQuery.indexOf('?')
    val raw   = if q < 0 then pathAndQuery else pathAndQuery.substring(0, q)
    val query = if q < 0 then None else Some(pathAndQuery.substring(q + 1))
    val path  = Paths.normalise(raw).getOrElse(throw new IllegalArgumentException(s"the dispatch path $raw leaves the context"))
    val m     = manager.runtime.mapping(path)
    val base  = supplied match
      case h: HttpServletRequest => h
      case _                     => origin
    if asyncAttributes == null then
      asyncAttributes = Map[String, Any](
        AsyncContext.AsyncRequestUri  -> base.requestURI,
        AsyncContext.AsyncContextPath -> base.contextPath,
        AsyncContext.AsyncServletPath -> base.servletPath,
        AsyncContext.AsyncMapping     -> base.httpServletMapping
      ) ++ base.pathInfo.map(AsyncContext.AsyncPathInfo -> _) ++ base.queryString.map(AsyncContext.AsyncQueryString -> _)
    val request  = new DispatchedRequest(base, DispatcherType.Async, Some(m -> path), query, asyncAttributes, manager)
    val chain    = m.chain(DispatcherType.Async)
    origin.asyncSupported = m.servlet.info.asyncSupported && chain.forall(_.info.asyncSupported)
    origin.dispatchServlet = m.servlet
    new ChainRun(chain, m.servlet).doFilter(request, suppliedResponse)

  // -- AsyncContext ------------------------------------------------------------------------------------------------------

  /** `startAsync` (Spec 2.3.3.3): a new cycle, with the listeners of the last one told and forgotten. */
  def begin(request: ServletRequest, response: ServletResponse): AsyncContext =
    state match
      case Sync | Dispatching =>
        if exchange.isComplete then throw new IllegalStateException("startAsync after the response was completed")
        supplied = request
        suppliedResponse = response
        original = (request eq origin) && (response eq origin.response)
        target = None
        everBegun = true
        state = Started
        if listeners.nonEmpty then
          val previous = listeners.toList
          listeners.clear()
          previous.foreach { l =>
            try l._1.onStartAsync(event(l, None))
            catch case NonFatal(e) => exchange.reportError(e)
          }
        this
      case Started | CompletePending | DispatchPending =>
        throw new IllegalStateException("startAsync was called twice in one dispatch (Spec 2.3.3.3)")
      case Waiting | Queued =>
        throw new IllegalStateException("startAsync outside a dispatch of the container: the request is already asynchronous")
      case Completed =>
        throw new IllegalStateException("startAsync after the request was completed")

  def isStarted: Boolean = state == Started || state == Waiting
  /** Whether `startAsync` was ever called: `getAsyncContext` works from then on. */
  def begun: Boolean = everBegun
  private var everBegun = false

  def request: ServletRequest                = supplied
  def response: ServletResponse              = suppliedResponse
  def hasOriginalRequestAndResponse: Boolean = original

  def complete(): Unit = state match
    case Started => state = CompletePending
    case Waiting =>
      if inTurn then state = CompletePending
      else
        state = Queued
        cancelTimer()
        exchange.execute(if state != Completed && !exchange.isComplete then turn(first = false)(completeNow()))
    case Sync         => throw new IllegalStateException("complete: the request is not asynchronous")
    case _            => throw new IllegalStateException("complete: the request was already completed or dispatched")

  def dispatch(): Unit                                  = dispatchTo(None)
  def dispatch(path: String): Unit                      = dispatchTo(Some(path))
  def dispatch(context: ServletContext, path: String): Unit =
    if context ne manager.servletContext then
      throw new UnsupportedOperationException("a dispatch to another deployment is not supported (docs/ARCHITECTURE.md 8.7)")
    dispatchTo(Some(path))

  private def dispatchTo(path: Option[String]): Unit = state match
    case Started =>
      target = path
      state = DispatchPending
    case Waiting =>
      target = path
      if inTurn then state = DispatchPending
      else
        state = Queued
        cancelTimer()
        val p = target.getOrElse(pathOf(supplied))
        later(runDispatch(p))
    case Sync => throw new IllegalStateException("dispatch: the request is not asynchronous")
    case _    => throw new IllegalStateException("dispatch: the request was already completed or dispatched (Spec 2.3.3.3)")

  def completeWith(result: Future[Unit]): Unit =
    result.onComplete { r =>
      exchange.execute(
        if !exchange.isComplete then
          turn(first = false) {
            r match
              case Success(_) => if state == Waiting || state == Started then complete()
              case Failure(t) => throw t
          }
      )
    }(using ExecutionContext.parasitic)

  def start(body: => Unit): Unit =
    val run: () => Unit = () => body
    later(run())

  def schedule(delayMillis: Long)(body: => Unit): Cancellable =
    val run: () => Unit = () => body
    exchange.scheduler.schedule(delayMillis)(() => later(run()))

  def addListener(listener: AsyncListener): Unit =
    if !isStarted then throw new IllegalStateException("addListener: the request is not asynchronous")
    listeners += ((listener, None, None))
  def addListener(listener: AsyncListener, request: ServletRequest, response: ServletResponse): Unit =
    if !isStarted then throw new IllegalStateException("addListener: the request is not asynchronous")
    listeners += ((listener, Some(request), Some(response)))

  def timeout: Long = millis
  def timeout_=(value: Long): Unit =
    if state != Started then throw new IllegalStateException("the timeout is set before the dispatch that started the request returns")
    millis = value

private[container] object RequestLife:
  enum State:
    /** Not asynchronous: the request ends when its first turn does. */
    case Sync
    /** `startAsync` in the running turn. */
    case Started
    /** Asynchronous, between turns. */
    case Waiting
    /** `complete` or `dispatch` asked for in the running turn. */
    case CompletePending, DispatchPending
    /** A completion or a dispatch queued on the exchange's execution. */
    case Queued
    /** An asynchronous dispatch running. */
    case Dispatching
    case Completed
