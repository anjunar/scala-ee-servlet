package com.anjunar.scalaee.http.testing

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}
import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.mutable
import scala.concurrent.Future

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.{Ascii, Connectors, HeadChecks, RequestTarget}
import com.anjunar.scalaee.http.spi.*

/** A scheduler for tests (docs/ARCHITECTURE.md 6.4): a manual clock, timers that fire when the test advances it, and a
  * queue of tasks run in the order they were posted, when the test says so.
  */
final class ManualScheduler(start: Long = 0L) extends Scheduler:
  private var clock = start
  private var seq   = 0L
  private final class Timer(val at: Long, val seq: Long, val task: () => Unit, var cancelled: Boolean)
  private val timers = mutable.ArrayBuffer.empty[Timer]
  /** Each task with the exchange it belongs to, if any (its `TestResponse`), so that a test can pick which runs next. */
  private val queue  = mutable.ArrayBuffer.empty[(Any, () => Unit)]

  def now(): Long = clock

  def schedule(delayMillis: Long)(task: () => Unit): Cancellable =
    seq += 1
    val t = new Timer(clock + math.max(0L, delayMillis), seq, task, false)
    timers += t
    () => t.cancelled = true

  /** Posts a task for `runAll` (an exchange's `execute`). */
  def post(task: () => Unit): Unit = queue += ((null, task))
  /** Posts a task of one exchange, named by `owner`, for `runOne(owner)` as well as `runAll`. */
  def post(owner: Any, task: () => Unit): Unit = queue += ((owner, task))
  def pending: Int                 = queue.size
  /** The tasks of one exchange waiting to run. */
  def pendingFor(owner: Any): Int  = queue.count(_._1 == owner)
  def pendingTimers: Int           = timers.count(!_.cancelled)

  def runOne(): Boolean = if queue.isEmpty then false else { queue.remove(0)._2(); true }

  /** Runs the oldest task of the exchange `owner`: two exchanges interleaved in an order the test chooses (18.3). */
  def runOne(owner: Any): Boolean =
    val i = queue.indexWhere(_._1 == owner)
    if i < 0 then false else { queue.remove(i)._2(); true }

  /** Runs posted tasks until none is left; returns how many ran. */
  def runAll(): Int =
    var n = 0
    while runOne() do n += 1
    n

  /** Moves the clock forward, firing due timers in order of their time, each followed by the tasks it posted. */
  def advance(millis: Long): Unit =
    val target = clock + millis
    var due    = nextDue(target)
    while due != null do
      timers -= due
      clock = math.max(clock, due.at)
      if !due.cancelled then due.task()
      runAll()
      due = nextDue(target)
    clock = target

  private def nextDue(limit: Long): Timer =
    var best: Timer = null
    timers.foreach(t => if t.at <= limit && (best == null || t.at < best.at || (t.at == best.at && t.seq < best.seq)) then best = t)
    best

/** A request as a value. `chunkSize` splits the body into the chunks the receiver sees. */
final case class TestRequest(
    method: String,
    target: String,
    headers: Seq[(String, String)] = Seq("Host" -> "localhost"),
    body: Array[Byte] = Array.emptyByteArray,
    chunkSize: Int = Int.MaxValue,
    secure: Boolean = false,
    protocol: String = "HTTP/1.1"
)

object TestRequest:
  def get(target: String, headers: (String, String)*): TestRequest =
    TestRequest(Methods.Get, target, ("Host" -> "localhost") +: headers)
  def post(target: String, body: String, headers: (String, String)*): TestRequest =
    TestRequest(Methods.Post, target, Seq("Host" -> "localhost", "Content-Length" -> body.getBytes(UTF_8).length.toString) ++ headers, body.getBytes(UTF_8))

/** A response as a value, with the engine's events in order: `100-continue`, `head …`, `body …`, `end`, `abort`. */
final class TestResponse:
  var status                         = 0
  var headers: Seq[(String, String)] = Nil
  var contentLength: Option[Long]    = None
  val body                           = new ByteArrayOutputStream()
  var complete                       = false
  var aborted: Option[String]        = None
  var upgraded                       = false
  val events                         = mutable.ArrayBuffer.empty[String]
  /** The connection after a 101, for `clientSends` and `clientEnds` (F-AS10). */
  private[testing] var raw: InMemoryRaw = null
  /** What the engine tells when the client goes away (`InMemoryEngine.disconnect`), once the core watches. */
  private[testing] var gone: () => Unit = null

  def header(name: String): Option[String] = headers.find(h => Ascii.equalsIgnoreCase(h._1, name)).map(_._2)
  def headerValues(name: String): Seq[String] = headers.filter(h => Ascii.equalsIgnoreCase(h._1, name)).map(_._2)
  def bytes: Array[Byte]                   = body.toByteArray
  def text: String                         = new String(body.toByteArray, UTF_8)
  override def toString: String            = s"TestResponse($status, ${events.mkString(" | ")})"

/** The in-memory engine (6.4): requests as values, responses as values, no socket. Shared code, so a program that runs
  * on it gives the same output on every platform. Asynchronous parts (an exchange's `execute`, resumed reads) are
  * posted on the scheduler; with `autoRun` they run before `send` returns. With `blocking` the exchange offers the
  * streams of 7.2 (contract A); without, it does not, as on Node.js.
  */
final class InMemoryEngine(
    val scheduler: ManualScheduler = new ManualScheduler(),
    blocking: Boolean = false,
    autoRun: Boolean = true
) extends Engine:
  private var config: EngineConfig = null
  val errors: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty

  def start(c: EngineConfig): Future[Seq[ListenerInfo]] =
    config = c.copy(errorListener = (e, t) =>
      errors += s"${t.getClass.getSimpleName}: ${t.getMessage}"
      c.errorListener(e, t)
    )
    Future.successful(Seq(ListenerInfo("in-memory", SocketAddress("in-memory", 0))))

  /** Runs the shutdown hooks of the upgraded connections still open (F-AS10). */
  def stop(): Future[Unit] =
    raws.toList.foreach(_.shutdown())
    if autoRun then scheduler.runAll()
    Future.unit

  private val raws = mutable.ArrayBuffer.empty[InMemoryRaw]
  private[testing] def track(r: InMemoryRaw): Unit   = raws += r
  private[testing] def untrack(r: InMemoryRaw): Unit = raws -= r
  private[testing] def options: ServerOptions        = config.options

  /** After the body of an upgraded request the client stays: the test sends more with `clientSends` and ends with
    * `clientEnds` (F-AS10). Off by default: the client ends after the body, as in 1.0.
    */
  var keepUpgradedOpen: Boolean = false

  /** The client of the upgraded connection of `response` sends `bytes` (F-AS10). */
  def clientSends(response: TestResponse, bytes: Array[Byte]): Unit =
    upgradedOf(response).receive(bytes)
    if autoRun then scheduler.runAll()

  /** The client of the upgraded connection of `response` ends its side (F-AS10). */
  def clientEnds(response: TestResponse): Unit =
    upgradedOf(response).clientEnd()
    if autoRun then scheduler.runAll()

  /** A read of the upgraded connection of `response` fails with `cause`, a reset say (F-AS10). */
  def clientFails(response: TestResponse, cause: Throwable): Unit =
    upgradedOf(response).clientFail(cause)
    if autoRun then scheduler.runAll()

  private def upgradedOf(response: TestResponse): InMemoryRaw =
    if response.raw == null then throw new IllegalStateException("the response was not upgraded")
    response.raw

  /** With `holdWrites` a written part has not "left" until the test calls `releaseWrites`: a slow client, so that
    * `isReady` of a write listener turns false (docs/ARCHITECTURE.md 10.3).
    */
  var holdWrites: Boolean = false
  private val held       = mutable.ArrayBuffer.empty[(TestResponse, () => Unit)]
  private[testing] def hold(owner: TestResponse, done: () => Unit): Unit = held += ((owner, done))
  /** The parts held so far leave: their completions are posted on the scheduler. Returns how many. */
  def releaseWrites(): Int =
    val n = held.length
    held.foreach((owner, done) => scheduler.post(owner, done))
    held.clear()
    if autoRun then scheduler.runAll()
    n

  /** The client of `response` goes away (XR-RS1 point 10): the exchange, if it is still open after its root handler,
    * is told on its execution (posted; run before this returns with `autoRun`). Records "client gone". False if the
    * response had already ended or was aborted, or nothing watches.
    */
  def disconnect(response: TestResponse): Boolean =
    if response.complete || response.aborted.nonEmpty || response.gone == null then false
    else
      response.events += "client gone"
      val g = response.gone
      response.gone = null
      scheduler.post(response, g)
      if autoRun then scheduler.runAll()
      true

  /** Serves one request; the response may still be open if the handler dispatched it. */
  def send(request: TestRequest): TestResponse =
    if config == null then throw new IllegalStateException("the server is not started")
    val response = new TestResponse
    val headers  = new HeaderMap
    request.headers.foreach((n, v) => headers.add(n, v))
    try
      val version = HeadChecks.version(request.protocol)
      HeadChecks.check(request.method, version, headers, config.options(ServerOptions.MaxHeaders))
      val target     = RequestTarget.parse(request.method, request.target, headers.get(Headers.Host), config.options(ServerOptions.AllowEncodedSlash))
      val connection = new InMemoryConnection(request, response, scheduler, blocking, this)
      val exchange   = Connectors.create(config, connection, request.method, target, version, headers)
      Connectors.serve(config, exchange)
    catch
      case e: HttpStatusException =>
        response.status = e.status
        response.contentLength = Some(0L)
        response.complete = true
        response.events += s"refused ${e.status}"
    if autoRun then scheduler.runAll()
    response

private final class InMemoryConnection(request: TestRequest, response: TestResponse, sched: ManualScheduler, blocking: Boolean, engine: InMemoryEngine)
    extends ExchangeConnection:
  private var offset      = 0
  private var paused      = false
  private var ended       = false
  private var continued   = false
  private var onData: Array[Byte] => Unit = _ => ()
  private var onEnd: () => Unit           = () => ()
  private def head: Boolean               = request.method == Methods.Head

  private def continueIfAsked(): Unit =
    if !continued && !response.events.exists(_.startsWith("head")) &&
      request.headers.exists((n, v) => Ascii.equalsIgnoreCase(n, "Expect") && Ascii.equalsIgnoreCase(v, "100-continue"))
    then
      continued = true
      response.events += "100-continue"

  def startBody(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    onData = data
    onEnd = end
    continueIfAsked()
    pump()

  private def pump(): Unit =
    while !paused && offset < request.body.length do
      val n     = math.min(request.chunkSize, request.body.length - offset)
      val chunk = java.util.Arrays.copyOfRange(request.body, offset, offset + n)
      offset += n
      onData(chunk)
    if !paused && !ended && offset >= request.body.length then
      ended = true
      onEnd()

  def pauseBody(): Unit = paused = true
  def resumeBody(): Unit =
    if paused then
      paused = false
      sched.post(response, () => pump())

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    response.status = status
    response.headers = headers
    response.contentLength = contentLength
    response.events += s"head $status${contentLength.fold(" chunked")(l => s" length=$l")}"

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    // A HEAD response's body is dropped by the engine, as Undertow's HeadStreamSinkConduit does.
    if !head then response.body.write(bytes, 0, bytes.length)
    response.events += s"body ${bytes.length}${if head then " dropped" else ""}"
    if engine.holdWrites then engine.hold(response, done) else done()

  def finish(): Unit =
    response.complete = true
    response.events += "end"

  def abort(cause: Throwable): Unit =
    response.aborted = Some(cause.getClass.getSimpleName)
    response.events += "abort"

  def execute(task: () => Unit): Unit = sched.post(response, task)
  override def watchClient(gone: () => Unit): Unit = response.gone = gone
  def canBlock: Boolean               = blocking

  def blockingInput(): InputStream =
    if !blocking then throw new IllegalStateException("this engine cannot block")
    continueIfAsked()
    new ByteArrayInputStream(request.body)

  override def upgrade(listener: UpgradedConnection => Unit): Unit =
    response.upgraded = true
    response.events += "upgrade"
    val raw = new InMemoryRaw(request, response, sched, engine)
    response.raw = raw
    listener(raw)
    raw.started()

  def sourceAddress: SocketAddress      = SocketAddress("192.0.2.1", 40000)
  def destinationAddress: SocketAddress = SocketAddress("192.0.2.2", 80)
  def secure: Boolean                   = request.secure
  def scheduler: Scheduler              = sched

/** The connection after a 101 on the in-memory engine (10.5; F-AS10 in 1.1). What the client sends after the 101 is
  * the request's body, in chunks of `chunkSize`, delivered while the listener calls `onData`; then the client ends,
  * unless the engine's `keepUpgradedOpen` keeps it: the test sends more with `clientSends` and ends with `clientEnds`.
  * Its events: `raw n` for a write, `paused`, `resumed`, `idle n` for a time-out set, `idle timeout`, `shutdown`,
  * `closed`. The idle time-out runs on the manual clock.
  */
private[testing] final class InMemoryRaw(request: TestRequest, response: TestResponse, sched: ManualScheduler, engine: InMemoryEngine)
    extends UpgradedConnection:
  private var data: Array[Byte] => Unit = null
  private var ended: () => Unit         = () => ()
  private var failed: Throwable => Unit = null
  private val pending                   = mutable.Queue.empty[Array[Byte]]
  private var clientEnded               = !engine.keepUpgradedOpen
  private var paused                    = false
  private var reported                  = false
  private var closed                    = false
  private var idle                      = engine.options(ServerOptions.UpgradeIdleTimeout).toLong
  private var last                      = sched.now()
  private var timer: Cancellable        = null
  private var hook: () => Unit          = null
  private var hookRan                   = false

  locally {
    var at = 0
    while at < request.body.length do
      val n = math.min(request.chunkSize, request.body.length - at)
      pending.enqueue(java.util.Arrays.copyOfRange(request.body, at, at + n))
      at += n
  }
  engine.track(this)
  arm()

  def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit = onData(callback, end, _ => end())
  override def onData(callback: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    data = callback
    ended = end
    failed = error
    pump()

  /** After the listener: a connection nobody reads is closed, as on the other engines. */
  def started(): Unit = if data == null then close()

  def receive(bytes: Array[Byte]): Unit =
    if !clientEnded then
      pending.enqueue(bytes)
      pump()
  def clientEnd(): Unit =
    clientEnded = true
    pump()
  def clientFail(cause: Throwable): Unit = finish(cause)

  private def pump(): Unit =
    while data != null && !paused && !reported && pending.nonEmpty do
      val chunk = pending.dequeue()
      last = sched.now()
      if !closed then
        try data(chunk)
        catch case scala.util.control.NonFatal(t) => finish(t)
    if data != null && !paused && pending.isEmpty && clientEnded then finish(null)

  /** `end` or `error`, once; the connection is closed after either. */
  private def finish(failure: Throwable): Unit =
    if !reported then
      reported = true
      if timer != null then timer.cancel()
      try
        if failure == null || closed then ended()
        else if failed != null then failed(failure)
      catch case scala.util.control.NonFatal(t) => engine.errors += s"upgraded: ${t.getClass.getSimpleName}: ${t.getMessage}"
      close()

  def write(bytes: Array[Byte]): Unit =
    if closed then throw new java.io.IOException("the upgraded connection is closed")
    response.body.write(bytes, 0, bytes.length)
    response.events += s"raw ${bytes.length}"
    last = sched.now()

  override def pause(): Unit =
    paused = true
    response.events += "paused"
  override def resume(): Unit =
    paused = false
    response.events += "resumed"
    sched.post(response, () => pump())

  override def setIdleTimeout(millis: Long): Unit =
    idle = math.max(0L, millis)
    response.events += s"idle $idle"
    arm()

  private def arm(): Unit =
    if timer != null then timer.cancel()
    timer = null
    if idle > 0 && !reported then
      timer = sched.schedule(math.max(1L, idle - (sched.now() - last))) { () =>
        timer = null
        if !reported then
          if sched.now() - last < idle then arm()
          else
            response.events += "idle timeout"
            finish(new UpgradeIdleTimeoutException(idle))
      }

  override def onShutdown(h: () => Unit): Unit = hook = h

  def shutdown(): Unit =
    if hook != null && !closed && !hookRan then
      hookRan = true
      response.events += "shutdown"
      hook()

  /** Closed once; the end follows on the scheduler, as the other engines report it once the client is done. */
  def close(): Unit =
    if !closed then
      closed = true
      response.events += "closed"
      engine.untrack(this)
      if !reported then sched.post(response, () => finish(null))

