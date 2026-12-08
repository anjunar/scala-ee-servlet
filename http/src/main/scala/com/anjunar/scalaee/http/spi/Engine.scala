package com.anjunar.scalaee.http.spi

import scala.concurrent.Future

import com.anjunar.scalaee.http.{HttpHandler, HttpServerExchange, ListenerInfo, Resource, ServerOptions, SocketAddress, UpgradedConnection}

/** The engine seam of docs/ARCHITECTURE.md 6.1: what a platform implements, and nothing else. Public for the family's
  * own modules, not a compatibility promise in 1.0 (**[E]**).
  */
trait Engine:
  /** Binds every listener of `config` and starts serving; completes when every listener accepts (5.5). */
  def start(config: EngineConfig): Future[Seq[ListenerInfo]]

  /** Stops accepting and closes the connections, waiting up to the shutdown timeout for running exchanges. */
  def stop(): Future[Unit]

  /** The engine's timers and clock. */
  def scheduler: Scheduler

/** What the server gives its engine. */
final case class EngineConfig(
    listeners: Seq[ListenerConfig],
    handler: HttpHandler,
    options: ServerOptions,
    errorListener: (HttpServerExchange, Throwable) => Unit
)

/** One listener: plain HTTP/1.1, or HTTPS with `tls` (S6, docs/ARCHITECTURE.md 5.5). */
final case class ListenerConfig(port: Int, host: String, tls: Option[com.anjunar.scalaee.http.TlsConfiguration] = None)

/** Timers and the clock (6.1, "Schedules"). A task runs on the engine's timer execution, not on an exchange's: work
  * that touches an exchange goes through `HttpServerExchange.execute` (5.1, rule 4).
  */
trait Scheduler:
  /** Milliseconds since the epoch, on this scheduler's clock (the in-memory engine's is a manual one). */
  def now(): Long

  /** Runs `task` once after `delayMillis`. */
  def schedule(delayMillis: Long)(task: () => Unit): Cancellable

trait Cancellable:
  def cancel(): Unit

object Cancellable:
  val none: Cancellable = () => ()

/** One exchange's side of the seam (6.1). The core drives it; an engine implements it per request. */
trait ExchangeConnection:
  /** Delivers the request body in chunks; sends `100 Continue` first where the client asked for it and nothing was
    * answered yet. Exactly one of `onEnd` and `onError` is called.
    */
  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit

  /** The whole body, at most `limit` bytes, or a `RequestTooBigException`. An engine may override it with a faster path
    * than chunks (Node.js: one copy of the joined buffers, B-S3); this one collects the chunks into one array, sized by
    * `Content-Length` when the request declared one.
    */
  def readFully(declared: Option[Long], limit: Long, onDone: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
    ExchangeConnection.collect(this, declared, limit, onDone, onError)

  def pauseBody(): Unit
  def resumeBody(): Unit

  /** The response head; `contentLength` `None` means chunked, or close-delimited for HTTP/1.0. */
  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit

  /** One part of the body. `done` runs when the part has left (Node.js: `drain`); on the JVM the write blocks. */
  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit

  /** A part of a resource, `length` bytes from `offset`: the engine's fastest path for files (6.5). */
  def writeResource(resource: Resource, offset: Long, length: Long, done: () => Unit, error: Throwable => Unit): Unit =
    resource.read(offset, length, bytes => writeBody(bytes, done, error), error)

  /** The end of the response. The engine decides whether the connection is reused. */
  def finish(): Unit

  /** The response cannot be completed (a failure after its start): the connection is closed. */
  def abort(cause: Throwable): Unit

  /** Runs `task` later on the exchange's execution (6.1, "Schedules"; 7.5). */
  def execute(task: () => Unit): Unit

  def canBlock: Boolean

  /** The request body as a stream, where `canBlock`. */
  def blockingInput(): java.io.InputStream

  /** Where `canBlock`: starts an operation with a completion and an error callback and waits for one of them. The JVM's
    * writes block and complete inside `start`; under JSPI this suspends until a callback runs (S4).
    */
  def block(start: (() => Unit, Throwable => Unit) => Unit): Unit =
    var failure: Throwable = null
    start(() => (), t => failure = t)
    if failure != null then throw failure

  /** Hands the connection to `listener` after a 101 has been written (5.1, 10.5). */
  def upgrade(listener: UpgradedConnection => Unit): Unit =
    throw new UnsupportedOperationException("this engine has no upgrade")

  /** Watches for the client going away while the exchange is open after its root handler returned (XR-RS1 point 10):
    * `gone` runs once, on the exchange's execution, when the connection closes or the client ends its side before the
    * response ended. Called by the core at most once per exchange; the engine stops watching when the response ends.
    * An engine that cannot tell does nothing (the default).
    */
  def watchClient(gone: () => Unit): Unit = ()

  def sourceAddress: SocketAddress
  def destinationAddress: SocketAddress
  def secure: Boolean
  def scheduler: Scheduler

object ExchangeConnection:
  /** The first buffer for a body of declared length: it grows by doubling, up to the declared length, as the body
    * arrives, so that a head that declares 10 MiB and sends nothing holds 64 KiB, not 10 MiB (the parser review's F-5).
    */
  private val FirstBuffer = 64 * 1024

  /** The largest body one array holds. */
  private val MaxArray = Int.MaxValue - 8

  /** Collects the chunks of a body into one array: for a declared length, a buffer that grows with what arrived and
    * ends exact; else the chunks, copied once at the end.
    */
  def collect(c: ExchangeConnection, declared: Option[Long], limit0: Long, onDone: Array[Byte] => Unit,
              onError: Throwable => Unit): Unit =
    val limit = math.min(limit0, MaxArray.toLong)
    declared match
      case Some(n) if n > limit => onError(new com.anjunar.scalaee.http.RequestTooBigException(limit0))
      case Some(n) =>
        val length = n.toInt
        var out    = new Array[Byte](math.min(length, FirstBuffer))
        var filled = 0
        var failed = false
        c.startBody(
          chunk =>
            if !failed then
              if filled.toLong + chunk.length > length then
                failed = true
                c.pauseBody()
                onError(new com.anjunar.scalaee.http.HttpStatusException(400, "the body is longer than its Content-Length"))
              else
                if filled + chunk.length > out.length then
                  out = java.util.Arrays.copyOf(out, math.min(length.toLong, math.max(out.length * 2L, (filled + chunk.length).toLong)).toInt)
                System.arraycopy(chunk, 0, out, filled, chunk.length)
                filled += chunk.length
          ,
          () => if !failed then (if filled == out.length then onDone(out) else onDone(java.util.Arrays.copyOf(out, filled))),
          t => if !failed then { failed = true; onError(t) }
        )
      case None =>
        val chunks = scala.collection.mutable.ArrayBuffer.empty[Array[Byte]]
        var total  = 0L
        var failed = false
        c.startBody(
          chunk =>
            if !failed then
              total += chunk.length
              if total > limit then
                failed = true
                c.pauseBody()
                onError(new com.anjunar.scalaee.http.RequestTooBigException(limit0))
              else chunks += chunk
          ,
          () =>
            if !failed then
              if chunks.size == 1 then onDone(chunks(0))
              else
                val out = new Array[Byte](total.toInt)
                var at  = 0
                chunks.foreach { ch => System.arraycopy(ch, 0, out, at, ch.length); at += ch.length }
                onDone(out)
          ,
          t => if !failed then { failed = true; onError(t) }
        )
