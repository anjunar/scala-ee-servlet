package com.anjunar.scalaee.http.internal.node

import scala.collection.mutable
import scala.scalajs.LinkingInfo
import scala.scalajs.js
import scala.scalajs.js.wasm.JSPI.allowOrphanJSAwait
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.spi.Suspension

/** Direct style on Node.js (docs/ARCHITECTURE.md 7.1, third row; built from S0's experiment 4): a turn is a `js.async`
  * block, and a blocking call is an orphan `js.await` below it, which suspends the turn while the event loop goes on.
  * Only the WebAssembly backend with JSPI can link an orphan `js.await`; `linkTimeIf` leaves it out of a program linked
  * to JavaScript, where `available` is false and the engine refuses `ServerOptions.DirectStyle`.
  */
private[node] object DirectStyle:
  def available: Boolean = LinkingInfo.isWebAssembly

  /** Runs `body` in a block of its own that may suspend; returns at its first suspension or at its end. A failure that
    * escapes it goes to `failed`: a rejected block would otherwise end Node with an unhandled rejection.
    */
  def turn(body: () => Unit, failed: Throwable => Unit): Unit =
    LinkingInfo.linkTimeIf(LinkingInfo.isWebAssembly) {
      // A closure, not the by-name parameter: Scala.js 1.23's compiler crashes when js.async is given one directly
      // (S0, experiment 4).
      val p = js.async {
        try body()
        catch case NonFatal(t) => failed(t)
      }
      val rejected: js.Function1[Any, Unit | js.Thenable[Unit]] = e => failed(js.JavaScriptException(e))
      p.`catch`[Unit](rejected)
      ()
    } {
      body()
    }

  /** Suspends the running turn until `promise` settles, inside the interceptors of `Suspension` (7.4, way 2). */
  def await[T](promise: js.Promise[T]): T =
    LinkingInfo.linkTimeIf[T](LinkingInfo.isWebAssembly) {
      Suspension.run(() => js.await(promise))
    } {
      throw new IllegalStateException("direct style needs the WebAssembly backend with JSPI (docs/ARCHITECTURE.md 7.1)")
    }

  /** Waits until `start` calls one of its callbacks; returns at once if it called one already. */
  def block(start: (() => Unit, Throwable => Unit) => Unit): Unit =
    var done               = false
    var failure: Throwable = null
    var wake: () => Unit   = () => ()
    start(() => { done = true; wake() }, t => { failure = t; done = true; wake() })
    if !done then await(new js.Promise[Unit]((resolve, _) => wake = () => resolve(())))
    if failure != null then throw failure

/** The request body as a blocking stream under direct style (contract A, 7.3): a read without a chunk at hand resumes
  * the request and suspends the turn until the next chunk, the end or an error. One chunk is held at a time; the
  * request is paused while it waits to be read, which is the backpressure toward the client.
  */
private[node] final class BlockingInput(req: IncomingMessage, beforeFirstRead: () => Unit) extends java.io.InputStream:
  private val parts              = mutable.Queue.empty[Array[Byte]]
  private var at                 = 0
  private var started            = false
  private var ended              = false
  private var failure: Throwable = null
  private var wake: () => Unit   = () => ()

  private def arrived(): Unit =
    val w = wake
    wake = () => ()
    w()

  private def start(): Unit =
    if !started then
      started = true
      beforeFirstRead()
      req.on("data", (chunk: js.typedarray.Uint8Array) =>
        req.pause()
        if chunk.length > 0 then parts.enqueue(Bytes.toScala(chunk))
        arrived()
      )
      req.on("end", () => { ended = true; arrived() })
      req.on("error", (e: js.Any) => { if failure == null then failure = js.JavaScriptException(e); arrived() })
      req.on("close", () =>
        if !ended && failure == null then failure = new java.io.IOException("the connection closed before the end of the request body")
        arrived()
      )

  /** True if a chunk is at hand, false at the end; suspends while neither. */
  private def fill(): Boolean =
    start()
    while parts.isEmpty && !ended && failure == null do
      req.resume()
      DirectStyle.await(new js.Promise[Unit]((resolve, _) => wake = () => resolve(())))
    if parts.isEmpty && failure != null then throw failure
    parts.nonEmpty

  def read(): Int =
    if !fill() then -1
    else
      val part = parts.head
      val b    = part(at) & 0xff
      advance(part, 1)
      b

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if !fill() then -1
    else
      val part = parts.head
      val n    = math.min(len, part.length - at)
      System.arraycopy(part, at, b, off, n)
      advance(part, n)
      n

  private def advance(part: Array[Byte], n: Int): Unit =
    at += n
    if at == part.length then
      parts.dequeue()
      at = 0

  override def available(): Int = if parts.isEmpty then 0 else parts.head.length - at
