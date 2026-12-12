package com.anjunar.scalaee.servlet.container.internal

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{HttpServerExchange, UpgradedConnection}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** An upgraded connection as the specification's `WebConnection` (Spec 2.3.3.5, docs/ARCHITECTURE.md 10.5): the
  * handler's `init` gets it after the 101, `destroy` runs once when it is closed, by the handler or by the client.
  *
  * The request has ended by then, so the handler's calls are no turns of it: an integration's request context is not
  * active in them. The input is read through a `ReadListener`, on every platform: what the client sends arrives on the
  * engine's own execution (the JVM's connection thread reads for it, 6.2), so a blocking read in `init` could never be
  * answered. A failed read reaches the listener's `onError` (1.1). The output writes straight to the connection;
  * `isReady` is always true.
  */
private[container] final class ContainerWebConnection(
    connection: UpgradedConnection,
    exchange: HttpServerExchange,
    handler: HttpUpgradeHandler,
    handle: InstanceHandle[?]
) extends WebConnection:
  private var closed = false
  private val input  = new UpgradedInput(this)
  private val output = new UpgradedOutput(this, connection)

  def inputStream: ServletInputStream  = input
  def outputStream: ServletOutputStream = output

  /** Starts the handler, then delivers what the client sends. */
  def start(): Unit =
    try handler.init(this)
    catch
      case NonFatal(t) =>
        report(t)
        close()
    // A failed read, the idle time-out among them, reaches the read listener's onError (1.1, F-AS10).
    if !closed then connection.onData(bytes => input.arrived(bytes), () => input.ended(), t => input.failed(t))

  /** Holds the client back, or lets it go on: the input has more than its listener has read. */
  private[internal] def hold(on: Boolean): Unit = if on then connection.pause() else connection.resume()

  def close(): Unit =
    if !closed then
      closed = true
      try connection.close()
      catch case NonFatal(t) => report(t)
      try handler.destroy()
      catch case NonFatal(t) => report(t)
      finally handle.release()

  def isClosed: Boolean = closed

  private[internal] def report(t: Throwable): Unit = exchange.reportError(t)

/** What the client sends after the 101, in the order it arrives. Above 64 KiB that the listener has not read the client
  * is held back by the transport's flow control until it has read half of them, so that a client that sends faster
  * than the handler reads does not fill the memory.
  */
private final class UpgradedInput(connection: ContainerWebConnection) extends ServletInputStream:
  private val parts                  = mutable.Queue.empty[Array[Byte]]
  private var queued                 = 0 // bytes in `parts` that are not read
  private var held                   = false
  private var at                     = 0
  private var end                    = false
  private var finished               = false
  private var listener: ReadListener = null
  private var waiting                = true
  private var allRead                = false

  private def hasData: Boolean = parts.nonEmpty

  def arrived(bytes: Array[Byte]): Unit =
    if bytes.nonEmpty then
      parts.enqueue(bytes)
      queued += bytes.length
    tell()
    if !held && queued > UpgradedInput.Most then
      held = true
      connection.hold(true)

  /** The client ended its side: the listener reads what is left, then the connection closes. */
  def ended(): Unit =
    end = true
    tell()
    connection.close()

  /** A read failed (a reset, the idle time-out): the listener hears it, then the connection closes. */
  def failed(t: Throwable): Unit =
    end = true
    if listener != null then onError(t)
    connection.close()

  private def tell(): Unit =
    if listener != null && waiting && (hasData || end) then
      waiting = false
      try
        if hasData then listener.onDataAvailable()
        if end && !hasData && !allRead then
          allRead = true
          listener.onAllDataRead()
      catch case NonFatal(t) => onError(t)

  private def onError(t: Throwable): Unit =
    try listener.onError(t)
    catch case NonFatal(e) => connection.report(e)

  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if hasData then
      val part = parts.head
      val n    = math.min(len, part.length - at)
      System.arraycopy(part, at, b, off, n)
      at += n
      if at == part.length then
        parts.dequeue()
        at = 0
      queued -= n
      if held && queued <= UpgradedInput.Most / 2 then
        held = false
        connection.hold(false)
      n
    else if end then
      finished = true
      -1
    else if listener == null then
      throw new IllegalStateException("an upgraded connection is read through a ReadListener (docs/ARCHITECTURE.md 10.5)")
    else throw new IllegalStateException("read while isReady is false (non-blocking I/O)")

  override def available(): Int = if hasData then parts.head.length - at else 0
  def isFinished: Boolean       = end && !hasData
  def isReady: Boolean =
    if hasData || end then true
    else
      waiting = true
      false

  def setReadListener(l: ReadListener): Unit =
    if l == null then throw new NullPointerException("setReadListener(null)")
    if listener != null then throw new IllegalStateException("setReadListener was already called (non-blocking I/O)")
    listener = l
    tell()

private object UpgradedInput:
  final val Most = 64 * 1024

/** Writes straight to the upgraded connection. */
private final class UpgradedOutput(connection: ContainerWebConnection, raw: UpgradedConnection) extends ServletOutputStream:
  private var listener: WriteListener = null

  def write(b: Int): Unit = write(Array(b.toByte), 0, 1)
  override def write(b: Array[Byte], off: Int, len: Int): Unit =
    if connection.isClosed then throw new java.io.IOException("the upgraded connection is closed")
    if len > 0 then raw.write(java.util.Arrays.copyOfRange(b, off, off + len))
  override def close(): Unit = connection.close()
  def isReady: Boolean       = !connection.isClosed

  def setWriteListener(l: WriteListener): Unit =
    if l == null then throw new NullPointerException("setWriteListener(null)")
    if listener != null then throw new IllegalStateException("setWriteListener was already called (non-blocking I/O)")
    listener = l
    try l.onWritePossible()
    catch
      case NonFatal(t) =>
        try l.onError(t)
        catch case NonFatal(e) => connection.report(e)
