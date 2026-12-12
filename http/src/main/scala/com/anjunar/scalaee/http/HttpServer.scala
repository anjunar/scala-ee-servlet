package com.anjunar.scalaee.http

import scala.concurrent.Future

import com.anjunar.scalaee.http.internal.Platform
import com.anjunar.scalaee.http.spi.{Engine, EngineConfig, ListenerConfig}

/** A handler of exchanges (docs/ARCHITECTURE.md 5.1). */
trait HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit

object HttpHandler:
  def apply(f: HttpServerExchange => Unit): HttpHandler = (exchange: HttpServerExchange) => f(exchange)

/** Wraps a handler in another: the shape of every handler that acts before or after the next one. */
trait HandlerWrapper:
  def wrap(next: HttpHandler): HttpHandler

/** A connection after a 101, owned by the upgrade listener (5.1, 10.5). The listener calls `onData` before it returns;
  * a connection nobody reads is closed then.
  *
  * 1.1 adds what a protocol on top of it needs (10.5; the Anjunar stack audit's F-AS10, for the WebSocket module):
  * writes that report their completion and failure, reading that can pause and that reports read errors, an idle
  * time-out, and a hook for the server's shutdown. They have defaults here, so that an engine written against 1.0
  * still compiles and links; the engines of this repository override them all.
  */
trait UpgradedConnection:
  /** Delivers what the client sends, from the first byte after the request, and the end of the stream. A failed read
    * counts as the end here; the three-argument form reports it.
    */
  def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit
  def write(bytes: Array[Byte]): Unit
  /** Closes the connection after what was written: the output is shut, what the client still sends is dropped for a
    * moment, then the socket closes. Reading ends with `end`. It never waits, not even for a write of another thread
    * that the client does not take, which fails when the moment is over: a timer may call it.
    */
  def close(): Unit

  /** Whether a write waits until the client reads, on the thread that calls it: the JVM's engine. A protocol whose
    * senders must not wait for one client then writes on a thread of its own (1.1).
    */
  def writeBlocks: Boolean = false

  /** As the two-argument `onData`, with a failed read reported to `error`: a reset, a TLS failure, the idle time-out
    * ([[UpgradeIdleTimeoutException]]). Exactly one of `end` and `error` is called, once: `end` when the client ended
    * its side or this side closed the connection. The callbacks run one at a time on the connection's execution: its
    * thread on the JVM, the event loop on Node.js. A callback that throws ends the reading with `error` (1.1).
    */
  def onData(callback: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit = onData(callback, end)

  /** Writes `bytes`, then calls `done`, or `error` if they could not be written. Where the engine can block (the JVM's)
    * the write blocks and the callback runs before this returns; on Node.js it runs later on the event loop, once the
    * bytes are handed to the system. Writes from several threads are not interleaved: each goes out whole (1.1).
    */
  def write(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    val failure =
      try
        write(bytes)
        null
      catch case scala.util.control.NonFatal(t) => t
    if failure == null then done() else error(failure)

  /** Stops delivering what the client sends until `resume`; the transport's flow control holds the client back. A
    * chunk being delivered when it is called is still delivered. The idle time-out keeps counting (1.1).
    */
  def pause(): Unit = ()
  def resume(): Unit = ()

  /** After `millis` without a byte read or written, `error` of the three-argument `onData` is told an
    * [[UpgradeIdleTimeoutException]] and the connection is closed when it returns: a protocol can say goodbye there. 0
    * switches it off. It starts as `ServerOptions.UpgradeIdleTimeout`; a change counts from the last byte (1.1).
    */
  def setIdleTimeout(millis: Long): Unit = ()

  /** `hook` runs once when the server stops while this connection is open: a protocol says goodbye there (a
    * WebSocket's close frame). The server then waits up to `ServerOptions.ShutdownTimeout` for the connection to close
    * and closes it after. A connection without a hook is closed once the running exchanges are done, as in 1.0. The
    * hook runs on the thread that stops the server on the JVM, on the event loop on Node.js (1.1).
    */
  def onShutdown(hook: () => Unit): Unit = ()

/** A bound listener: which address it accepts on, for tests with port 0 (5.5). */
final case class ListenerInfo(protocol: String, address: SocketAddress)

/** A typed server option with its default (5.5; Undertow's `UndertowOptions` in spirit). */
final class ServerOption[T] private[http] (val name: String, val default: T):
  override def toString: String = s"ServerOption($name)"

/** The options of a server, immutable; every option has a default (14: "limits, all with defaults"). */
final class ServerOptions private (values: Map[ServerOption[?], Any]):
  def apply[T](option: ServerOption[T]): T = values.getOrElse(option, option.default).asInstanceOf[T]
  def set[T](option: ServerOption[T], value: T): ServerOptions = new ServerOptions(values.updated(option, value))
  override def toString: String = values.map((k, v) => s"${k.name}=$v").mkString("ServerOptions(", ", ", ")")

object ServerOptions:
  val defaults: ServerOptions = new ServerOptions(Map.empty)

  /** The largest request body the receiver and the streams accept; beyond it 413 (5.3). */
  val MaxEntitySize = new ServerOption[Long]("max-entity-size", 10L * 1024 * 1024)
  /** The request line, in bytes; beyond it 414 (JVM engine). */
  val MaxRequestLine = new ServerOption[Int]("max-request-line", 8192)
  /** The header section, in bytes; beyond it 431. */
  val MaxHeaderSize = new ServerOption[Int]("max-header-size", 16384)
  /** The number of header fields; beyond it 431. */
  val MaxHeaders = new ServerOption[Int]("max-headers", 100)
  /** A chunk-size line with its extensions, in bytes (JVM engine). */
  val MaxChunkLine = new ServerOption[Int]("max-chunk-line", 4096)
  /** The trailer section of a chunked body, in bytes (JVM engine). */
  val MaxTrailerSize = new ServerOption[Int]("max-trailer-size", 8192)
  /** Waiting for the next request on a kept-alive connection. */
  val IdleTimeout = new ServerOption[Int]("idle-timeout-millis", 60000)
  /** The whole request head, from its first byte (slow loris). */
  val HeadTimeout = new ServerOption[Int]("head-timeout-millis", 20000)
  /** Each read of a request body (JVM engine). */
  val BodyTimeout = new ServerOption[Int]("body-timeout-millis", 30000)
  /** A request as a whole: an exchange nobody ends is ended after it (5.1, rule 2). On the JVM it also bounds the
    * reading of the body, from the head on, for a blocking handler as for the receiver: a body still arriving after it
    * is answered with 408 and its connection closed.
    */
  val RequestTimeout = new ServerOption[Int]("request-timeout-millis", 300000)
  /** What `stop()` waits for running exchanges. */
  val ShutdownTimeout = new ServerOption[Int]("shutdown-timeout-millis", 30000)
  /** What is read and dropped of an unread request body before its connection is reused (JVM engine). */
  val MaxDrain = new ServerOption[Long]("max-drain", 64L * 1024)
  /** Direct style on Node.js linked to WebAssembly with JSPI (7.1, 7.3): every turn of an exchange runs in a block that
    * may suspend, so that `canBlock` is true and a handler or a servlet may block (contract A). Off by default: a turn
    * that may suspend costs about a tenth of the throughput of a small response (B-S5). Refused at `start` where the
    * program is linked to JavaScript; on the JVM blocking needs no option and it is ignored.
    */
  val DirectStyle = new ServerOption[Boolean]("direct-style", false)
  /** An encoded `/` (`%2F`) in the path (XR-RS1 point 5). Off by default: such a request is refused with 400 before any
    * handler sees it, as Servlet 6.1 3.5.2 (step 10) requires by default. On: it is let through, and the decoded path
    * (`requestPath`, the servlet path, the path info) keeps it as `%2F`, with every `%` there written `%25` (step 8),
    * so that it never separates segments; `requestURI` has it as sent. An encoded `\` is refused either way.
    */
  val AllowEncodedSlash = new ServerOption[Boolean]("allow-encoded-slash", false)
  /** A client that ends its side of the connection (a half-close) after its request (XR-RS1 point 6). Off by default:
    * it counts as gone, as with Node's `node:http` by default: an exchange still open is aborted and a waiting request
    * hears `onError` with a `ClientAbortException`. On: both engines answer it, as Undertow does, and close after the
    * response; a client that went away entirely is then noticed only when a write fails.
    */
  val AllowHalfOpen = new ServerOption[Boolean]("allow-half-open", false)
  /** The connections each listener keeps open at once; one more is closed as soon as it is accepted (Node's
    * `server.maxConnections`). 0, the default, sets no limit beyond the process's file descriptors (the parser review's
    * F-11). A proxy in front usually has its own.
    */
  val MaxConnections = new ServerOption[Int]("max-connections", 0)
  /** An upgraded connection without a byte read or written for this long is closed (`UpgradedConnection
    * .setIdleTimeout`, F-AS10). 0, the default, sets none, as in 1.0: a WebSocket may stay quiet for long (1.1).
    */
  val UpgradeIdleTimeout = new ServerOption[Int]("upgrade-idle-timeout-millis", 0)
  /** A write of a response that the client does not take for this long closes the connection (the Anjunar stack
    * audit's A-S2): the write fails with a [[WriteTimeoutException]], which the handler hears in the sender's `error`.
    * Without it a client that stops reading holds a writing thread on the JVM for ever. On the JVM a write goes out in
    * pieces of 64 KiB and each piece may wait this long, so that a slow client that keeps reading is not cut off; on
    * Node.js a write waiting for the client (`drain`) may go this long without progress. On the JVM it bounds the writes
    * of an upgraded connection as well, which block the writing thread too; on Node.js those block nothing, and
    * `UpgradeIdleTimeout` bounds them. 0 sets none, as in 1.0 (1.1).
    */
  val WriteTimeout = new ServerOption[Int]("write-timeout-millis", 30000)

/** The server (5.5), after Undertow's `Undertow.builder()` (K19): listeners, a root handler, options. `start` and
  * `stop` return futures because binding is asynchronous on Node.js; on the JVM `start` returns a completed one.
  */
final class HttpServer private (config: EngineConfig, val engine: Engine):
  private val bound = new java.util.concurrent.atomic.AtomicReference[Seq[ListenerInfo]](Nil)

  def start(): Future[Seq[ListenerInfo]] =
    val f = engine.start(config)
    f.foreach(l => bound.set(l))(using scala.concurrent.ExecutionContext.parasitic)
    f

  def stop(): Future[Unit] = engine.stop()

  /** The listeners once started. */
  def listeners: Seq[ListenerInfo] = bound.get

object HttpServer:
  def builder: Builder = new Builder(Vector.empty, null, ServerOptions.defaults, (_, _) => (), None)

  final class Builder private[HttpServer] (
      listeners: Vector[ListenerConfig],
      handler: HttpHandler,
      options: ServerOptions,
      errorListener: (HttpServerExchange, Throwable) => Unit,
      engine: Option[Engine]
  ):
    private def copy(
        listeners: Vector[ListenerConfig] = listeners,
        handler: HttpHandler = handler,
        options: ServerOptions = options,
        errorListener: (HttpServerExchange, Throwable) => Unit = errorListener,
        engine: Option[Engine] = engine
    ) = new Builder(listeners, handler, options, errorListener, engine)

    /** A plain HTTP/1.1 listener; port 0 binds a free port. */
    def addHttpListener(port: Int, host: String): Builder = copy(listeners = listeners :+ ListenerConfig(port, host))
    /** An HTTPS listener (S6): HTTP/1.1 over TLS with `tls`'s key material; port 0 binds a free port. */
    def addHttpsListener(port: Int, host: String, tls: TlsConfiguration): Builder =
      copy(listeners = listeners :+ ListenerConfig(port, host, Some(tls)))
    def setHandler(h: HttpHandler): Builder               = copy(handler = h)
    /** Puts a handler in front of the root handler set so far: `wrapper` gets it and returns the new root (1.1; the
      * Anjunar stack audit's A-S2). For code that adjusts a builder it did not fill, such as Servlet CDI's
      * `HttpServerCustomizer`. Of two wrappers the later is outermost: it sees a request first.
      * Throws `IllegalStateException` if no handler was set yet.
      */
    def wrapHandler(wrapper: HandlerWrapper): Builder =
      if handler == null then throw new IllegalStateException("no handler to wrap: call setHandler first")
      copy(handler = wrapper.wrap(handler))
    def setOption[T](option: ServerOption[T], value: T): Builder = copy(options = options.set(option, value))
    /** Told of every failure of an exchange (5.1, rule 5): exceptions are reported, never swallowed. */
    def onError(listener: (HttpServerExchange, Throwable) => Unit): Builder = copy(errorListener = listener)
    /** Another engine than the platform's (6.4: the in-memory engine for tests). */
    def engine(e: Engine): Builder = copy(engine = Some(e))

    def build(): HttpServer =
      if handler == null then throw new IllegalStateException("no handler: call setHandler")
      if listeners.isEmpty && engine.isEmpty then throw new IllegalStateException("no listener: call addHttpListener or addHttpsListener")
      new HttpServer(EngineConfig(listeners, handler, options, errorListener), engine.getOrElse(Platform.defaultEngine()))
