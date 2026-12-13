package com.anjunar.scalaee.http.internal.node

import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.*
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.{Ascii, Connectors, HeadChecks, RequestTarget}
import com.anjunar.scalaee.http.spi.*

@js.native
@JSImport("node:http", JSImport.Namespace)
private[internal] object NodeHttp extends js.Object:
  def createServer(options: js.Object): NodeHttpServer = js.native

@js.native
@JSImport("node:https", JSImport.Namespace)
private[internal] object NodeHttps extends js.Object:
  def createServer(options: js.Object): NodeHttpServer = js.native

@js.native
@JSImport("node:fs", JSImport.Namespace)
private[internal] object NodeFs extends js.Object:
  def statSync(path: String): js.Dynamic                                = js.native
  def realpathSync(path: String): String                                = js.native
  def existsSync(path: String): Boolean                                 = js.native
  def createReadStream(path: String, options: js.Object): NodeReadable  = js.native
  def open(path: String, flags: String, callback: js.Function2[js.Any, Int, Unit]): Unit = js.native
  def read(fd: Int, buffer: Uint8Array, offset: Int, length: Int, position: Double, callback: js.Function3[js.Any, Int, js.Any, Unit]): Unit = js.native
  def close(fd: Int, callback: js.Function1[js.Any, Unit]): Unit = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
private[internal] object NodePath extends js.Object:
  def resolve(paths: String*): String = js.native
  def relative(from: String, to: String): String = js.native
  val sep: String                     = js.native

@js.native
@JSImport("node:buffer", "Buffer")
private[internal] object NodeBuffer extends js.Object:
  def concat(list: js.Array[Uint8Array], totalLength: Double): Uint8Array = js.native

@js.native
trait NodeEmitter extends js.Object:
  def on(event: String, listener: js.Function): this.type   = js.native
  def once(event: String, listener: js.Function): this.type = js.native
  def removeAllListeners(event: String): this.type           = js.native

@js.native
private[internal] trait NodeReadable extends NodeEmitter:
  def pause(): Unit   = js.native
  def resume(): Unit  = js.native
  def destroy(): Unit = js.native

@js.native
private[internal] trait NodeHttpServer extends NodeEmitter:
  def listen(port: Int, host: String, callback: js.Function0[Unit]): Unit = js.native
  def address(): js.Dynamic                                              = js.native
  def close(callback: js.Function1[js.Any, Unit]): Unit                  = js.native
  def closeAllConnections(): Unit                                        = js.native
  def closeIdleConnections(): Unit                                       = js.native

@js.native
private[internal] trait IncomingMessage extends NodeReadable:
  val method: String               = js.native
  val url: String                  = js.native
  val httpVersion: String          = js.native
  val rawHeaders: js.Array[String] = js.native
  val socket: NodeSocket           = js.native
  /** True once the whole message arrived, its body included. */
  val complete: Boolean            = js.native

@js.native
private[internal] trait ServerResponse extends NodeEmitter:
  def setHeader(name: String, value: js.Any): Unit = js.native
  def writeHead(status: Int, reason: String): Unit = js.native
  def writeHead(status: Int, reason: String, headers: js.Array[String]): Unit = js.native
  def write(chunk: Uint8Array): Boolean            = js.native
  def end(): Unit                                  = js.native
  def end(chunk: Uint8Array): Unit                 = js.native
  def writeContinue(): Unit                        = js.native
  def flushHeaders(): Unit                         = js.native
  /** The socket's time-out; Node emits `timeout` on the response, and leaves the socket to its listener then. */
  def setTimeout(millis: Double): Unit             = js.native
  def destroy(): Unit                              = js.native
  val destroyed: Boolean                           = js.native
  val writableEnded: Boolean                       = js.native
  val headersSent: Boolean                         = js.native
  /** How often the response is corked: what is written meanwhile stays in it. */
  val writableCorked: Int                          = js.native
  def uncork(): Unit                               = js.native

@js.native
trait NodeSocket extends NodeEmitter:
  def write(chunk: Uint8Array): Boolean  = js.native
  def write(chunk: Uint8Array, callback: js.Function1[js.UndefOr[js.Any], Unit]): Boolean = js.native
  def end(): Unit                        = js.native
  def destroy(): Unit                    = js.native
  def pause(): Unit                      = js.native
  def resume(): Unit                     = js.native
  def setTimeout(millis: Double): Unit   = js.native
  def setNoDelay(noDelay: Boolean): Unit = js.native
  val remoteAddress: js.UndefOr[String]  = js.native
  val remotePort: js.UndefOr[Int]        = js.native
  val localAddress: js.UndefOr[String]   = js.native
  val localPort: js.UndefOr[Int]         = js.native
  val encrypted: js.UndefOr[Boolean]     = js.native

/** The one copy per chunk between a JavaScript buffer and a Scala array (docs/ARCHITECTURE.md 5.3, B-S3). */
object Bytes:
  def toScala(u: Uint8Array): Array[Byte] = new Int8Array(u.buffer, u.byteOffset, u.length).toArray
  def toJS(b: Array[Byte]): Uint8Array =
    val i = b.toTypedArray
    new Uint8Array(i.buffer, i.byteOffset, i.length)

/** Node's timers; the clock is `Date.now()`. */
final class NodeScheduler extends Scheduler:
  def now(): Long = js.Date.now().toLong
  def schedule(delayMillis: Long)(task: () => Unit): Cancellable =
    val handle = js.Dynamic.global.setTimeout((() => try task() catch case NonFatal(_) => ()): js.Function0[Unit], delayMillis.toDouble)
    // A timer of the core does not keep the process alive; the listening socket does (5.5).
    if !js.isUndefined(handle.unref) then handle.unref()
    () => { js.Dynamic.global.clearTimeout(handle); () }

/** A closing connection keeps reading what the client still sends (A-S4), as the JVM's engine: until the client ends,
  * nothing came for `Idle` milliseconds, or `Total` passed.
  */
private object Linger:
  val Idle  = 2000L
  val Total = 10000L

private object Later:
  /** "Run this later on this exchange's execution" (6.1): the next turn of Node's event loop. */
  def apply(task: () => Unit): Unit =
    js.Dynamic.global.setImmediate((() => task()): js.Function0[Unit])

/** Node's engine (docs/ARCHITECTURE.md 6.3): facades over `node:http`. Node parses the head and frames the bodies; the
  * core's `HeadChecks` and `RequestTarget` run after Node's parser, so that the two engines refuse the same heads
  * wherever Node exposes what they look at (E-S7). Ported from S0's experiment 3.
  */
final class NodeEngine extends Engine:
  val scheduler: Scheduler             = new NodeScheduler
  private var servers                  = Seq.empty[NodeHttpServer]
  private var config: EngineConfig     = null
  private[node] var active             = 0
  /** Responses not yet handed to the system (their `finish`) or closed: `stop` waits for them as for running exchanges. An
    * exchange ends when `res.end` is called, and Node corks a response until its next tick (TLS may hold it longer), so
    * closing the connections then lost what it had just written (the TLS check's `shutdown` after an upgrade, 1.1).
    */
  private var responding               = 0
  /** Sockets handed over after a 101 leave Node's connection list; `stop` closes them itself. */
  private val upgraded                 = scala.collection.mutable.HashSet.empty[NodeSocket]
  /** The upgraded connections still open, for their shutdown hooks (F-AS10). */
  private val raws                     = js.Array[NodeRaw]()
  private[node] def track(r: NodeRaw): Unit   = raws.push(r)
  private[node] def untrack(r: NodeRaw): Unit =
    val i = raws.indexOf(r)
    if i >= 0 then raws.splice(i, 1)
  private[node] def options: ServerOptions = config.options

  /** `ServerOptions.DirectStyle`: every turn in a block that may suspend (7.1). */
  private[node] var directStyle        = false
  /** A failure that escaped a later turn under direct style; a turn of an exchange reports through it (rule 5). */
  private[node] def report(t: Throwable): Unit = js.Dynamic.global.console.error(s"a turn failed: $t")

  def start(c: EngineConfig): Future[Seq[ListenerInfo]] =
    config = c
    val o = c.options
    directStyle = o(ServerOptions.DirectStyle)
    if directStyle && !DirectStyle.available then
      return Future.failed(new IllegalStateException(
        "ServerOptions.DirectStyle needs a program linked to WebAssembly with JSPI; this one is linked to JavaScript (docs/ARCHITECTURE.md 7.1)"))
    val all = c.listeners.map { l =>
      val bound = Promise[ListenerInfo]()
      val options = js.Dynamic.literal(
        maxHeaderSize = o(ServerOptions.MaxHeaderSize): Int,
        headersTimeout = o(ServerOptions.HeadTimeout): Int,
        // Off: the exchange's RequestTimeout is the core's timer (Connectors.serve), the same on both engines; Node's own
        // requestTimeout would time the receipt of the request and answer 408 itself.
        requestTimeout = 0,
        keepAliveTimeout = o(ServerOptions.IdleTimeout): Int,
        // How often Node checks headersTimeout; its default is 30 s.
        connectionsCheckingInterval = math.min(1000, o(ServerOptions.HeadTimeout)),
        // The core's HeadChecks refuse a missing Host, as the JVM's engine does; Node's own refusal is framed differently.
        requireHostHeader = false
      )
      l.tls.foreach { tls =>
        if tls.platform.isDefined then throw new IllegalArgumentException("Node's engine takes PEM text, not a platform context (TlsConfiguration.pem)")
        options.cert = tls.certificateChain
        options.key = tls.privateKey
        options.ALPNProtocols = js.Array("http/1.1")
      }
      val s = if l.tls.isDefined then NodeHttps.createServer(options) else NodeHttp.createServer(options)
      // XR-RS1 point 6: with it Node keeps answering a client that ended its side; without it (Node's default) the
      // client's end aborts the open requests, which the core hears as the client gone.
      if o(ServerOptions.AllowHalfOpen) then s.asInstanceOf[js.Dynamic].httpAllowHalfOpen = true
      // The parser review's F-11: Node closes a connection beyond the limit as soon as it is accepted.
      val maxConnections: Int = o(ServerOptions.MaxConnections)
      if maxConnections > 0 then s.asInstanceOf[js.Dynamic].maxConnections = maxConnections
      s.on("request", (req: IncomingMessage, res: ServerResponse) => serve(req, res, expectContinue = false))
      // With a listener Node leaves 100 Continue to the engine: sent when the body is first asked for (5.3).
      s.on("checkContinue", (req: IncomingMessage, res: ServerResponse) => serve(req, res, expectContinue = true))
      s.on("upgrade", (req: IncomingMessage, socket: NodeSocket, head: Uint8Array) => {
        heard(socket)
        upgradeRequest(req, socket, head)
      })
      // An expectation other than 100-continue: the core's HeadChecks answer 417, as on the JVM.
      s.on("checkExpectation", (req: IncomingMessage, res: ServerResponse) => serve(req, res, expectContinue = false))
      // CONNECT (the authority form): refused as RequestTarget refuses it on the JVM.
      s.on("connect", (req: IncomingMessage, socket: js.Dynamic, head: Uint8Array) => {
        heard(socket.asInstanceOf[NodeSocket])
        socket.end(refusal(400), "latin1")
      })
      s.on("clientError", (e: js.Dynamic, socket: js.Dynamic) => clientError(e, socket))
      s.on("error", (e: js.Any) => bound.tryFailure(js.JavaScriptException(e)))
      s.listen(l.port, l.host, () => {
        val a = s.address()
        bound.trySuccess(ListenerInfo(if l.tls.isDefined then "https" else "http", SocketAddress(a.address.asInstanceOf[String], a.port.asInstanceOf[Int])))
      })
      servers = servers :+ s
      bound.future
    }
    Future.sequence(all)(using implicitly, scala.concurrent.ExecutionContext.parasitic)

  /** Node gives the socket of an `upgrade` or `connect` event away without a listener for its errors, and an `error`
    * event that nobody hears ends the process. So a client that sent such a request and reset the connection ended the
    * whole server, with one connection and whatever the answer was (the security review's SV-7). What the error means
    * is heard elsewhere: `close` follows it, and a connection after a 101 has its own listener ([[NodeRaw]]).
    */
  private def heard(socket: NodeSocket): Unit = socket.on("error", (_: js.Any) => ())

  /** Stops accepting, closes idle connections, waits up to the shutdown timeout for running exchanges. */
  def stop(): Future[Unit] =
    val closed = Promise[Unit]()
    var open   = servers.size
    if open == 0 then closed.success(())
    servers.foreach { s =>
      s.close(_ => { open -= 1; if open == 0 then closed.trySuccess(()) })
      s.closeIdleConnections()
    }
    // Upgraded connections with a shutdown hook say goodbye and are waited for with the running exchanges (F-AS10).
    raws.toSeq.foreach(_.shutdown())
    val until = js.Date.now() + config.options(ServerOptions.ShutdownTimeout)
    def check(): Unit =
      if (active > 0 || responding > 0 || raws.exists(_.awaited)) && js.Date.now() < until then js.Dynamic.global.setTimeout((() => check()): js.Function0[Unit], 5)
      else
        servers.foreach(_.closeAllConnections())
        upgraded.foreach(_.destroy())
    check()
    closed.future

  /** Refuses more fields than `ServerOptions.MaxHeaders` before it adds them, as the JVM's parser does: Node passes up to
    * 2,000, and the map searches linearly.
    */
  private def headers(req: IncomingMessage): HeaderMap =
    val h   = new HeaderMap
    val raw = req.rawHeaders
    if raw.length / 2 > config.options(ServerOptions.MaxHeaders) then throw new HttpStatusException(431, "too many header fields")
    var i   = 0
    while i + 1 < raw.length do
      h.add(raw(i), raw(i + 1))
      i += 2
    h

  /** What Node's parser refuses, answered as the JVM's engine refuses it (`Content-Length: 0`, `Connection: close`) where
    * nothing was sent yet; Node's default answer has no `Content-Length`. A request head too large is 431, a timeout 408.
    */
  private def clientError(e: js.Dynamic, socket: js.Dynamic): Unit =
    val code    = e.code.asInstanceOf[js.UndefOr[String]].getOrElse("")
    val message = socket._httpMessage
    val inRequest = !js.isUndefined(message) && message != null
    val started   = inRequest && message.headersSent.asInstanceOf[Boolean]
    // A connection that ended inside a head is closed without an answer, as the JVM's engine closes it; one that ended
    // inside a body is answered 400.
    val endedInHead = code == "HPE_INVALID_EOF_STATE" && !inRequest
    if !endedInHead && socket.writable.asInstanceOf[Boolean] && !started then
      val status = code match
        case "HPE_HEADER_OVERFLOW"      => 431
        case "ERR_HTTP_REQUEST_TIMEOUT" => 408
        case _                          => 400
      socket.end(refusal(status), "latin1")
    else socket.destroy()

  /** A refusal written to the socket as the JVM's engine writes it. */
  private def refusal(status: Int): String =
    s"HTTP/1.1 $status ${StatusCodes.reason(status)}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"

  private def refuse(res: ServerResponse, status: Int): Unit =
    // In the order of the JVM's engine.
    res.setHeader("Content-Length", "0")
    res.setHeader("Connection", "close")
    res.writeHead(status, StatusCodes.reason(status))
    res.end()

  /** The head checks of the JVM's parser that Node lets through (E-S7), and the path checks of 14. */
  private def checked(req: IncomingMessage): (String, HeaderMap, RequestTarget) =
    val version = if req.httpVersion == "1.1" then "HTTP/1.1" else HeadChecks.version(s"HTTP/${req.httpVersion}")
    val h       = headers(req)
    HeadChecks.check(req.method, version, h, config.options(ServerOptions.MaxHeaders))
    (version, h, RequestTarget.parse(req.method, req.url, h.get(Headers.Host), config.options(ServerOptions.AllowEncodedSlash)))

  private def serve(req: IncomingMessage, res: ServerResponse, expectContinue: Boolean): Unit =
    responding += 1
    var counted = true
    val handedOff: js.Function0[Unit] = () => if counted then { counted = false; responding -= 1 }
    res.once("finish", handedOff)
    res.once("close", handedOff)
    try
      val (version, h, target) = checked(req)
      val c = new NodeExchangeConnection(this, req, res, expectContinue)
      val x = Connectors.create(config, c, req.method, target, version, h)
      active += 1
      x.addExchangeCompleteListener(_ => active -= 1)
      if directStyle then DirectStyle.turn(() => Connectors.serve(config, x), t => x.fail(t))
      else Connectors.serve(config, x)
    catch
      case e: HttpStatusException => refuse(res, e.status)
      // Whatever else escapes is answered too: thrown out of Node's event it would end the process.
      case NonFatal(t) =>
        report(t)
        if res.headersSent then res.destroy() else refuse(res, 500)

  private def upgradeRequest(req: IncomingMessage, socket: NodeSocket, head: Uint8Array): Unit =
    try
      val (version, h, target) = checked(req)
      upgraded += socket
      socket.on("close", () => upgraded -= socket)
      val c = new NodeUpgradeConnection(this, req, socket, head)
      Connectors.serve(config, Connectors.create(config, c, req.method, target, version, h))
    catch
      case e: HttpStatusException => refused(socket, e.status)
      case NonFatal(t) =>
        report(t)
        refused(socket, 500)

  private def refused(socket: NodeSocket, status: Int): Unit =
    socket.write(Bytes.toJS(refusal(status).getBytes("ISO-8859-1")))
    socket.end()

private[node] def socketAddress(host: js.UndefOr[String], port: js.UndefOr[Int]): SocketAddress =
  SocketAddress(host.getOrElse("unknown"), port.getOrElse(0))

private final class NodeExchangeConnection(engine: NodeEngine, req: IncomingMessage, res: ServerResponse, expectContinue: Boolean)
    extends ExchangeConnection:
  private var started   = false
  /** The declared length of the response, the bytes accepted so far, and a last write kept for `res.end`. */
  private var declared  = -1L
  private var accepted  = 0L
  private var last: Uint8Array = null
  private var continued = false

  private def continueIfAsked(): Unit =
    if expectContinue && !started && !continued then
      continued = true
      res.writeContinue()

  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit =
    continueIfAsked()
    // One outcome: the end, or one error; a connection that closes before the end is an error too.
    var settled = false
    def fail(t: Throwable): Unit = if !settled then { settled = true; onError(t) }
    req.on("data", (chunk: Uint8Array) => if !settled then onData(Bytes.toScala(chunk)))
    req.on("end", () => if !settled then { settled = true; onEnd() })
    req.on("error", (e: js.Any) => fail(js.JavaScriptException(e)))
    req.on("close", () => fail(new java.io.IOException("the connection closed before the end of the request body")))

  /** B-S3: the chunks stay JavaScript buffers until the end; then one `Buffer.concat` and one copy into Scala. */
  override def readFully(declared: Option[Long], limit: Long, onDone: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
    continueIfAsked()
    val chunks  = js.Array[Uint8Array]()
    var total   = 0.0
    var settled = false
    def fail(t: Throwable): Unit = if !settled then { settled = true; onError(t) }
    req.on("data", (chunk: Uint8Array) =>
      if !settled then
        total += chunk.length
        if total > limit then
          req.pause()
          fail(new RequestTooBigException(limit))
        else chunks.push(chunk)
    )
    req.on("end", () =>
      if !settled then
        settled = true
        val joined = if chunks.length == 1 then chunks(0) else NodeBuffer.concat(chunks, total)
        onDone(Bytes.toScala(joined))
    )
    req.on("error", (e: js.Any) => fail(js.JavaScriptException(e)))
    req.on("close", () => fail(new java.io.IOException("the connection closed before the end of the request body")))

  def pauseBody(): Unit  = req.pause()
  def resumeBody(): Unit = req.resume()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    started = true
    declared = contentLength.getOrElse(-1L)
    // One flat array of names and values to `writeHead`, which Node writes as it comes: no `setHeader` per name, no map
    // (B-S3, docs/s3/report.md 8.1). Node validates names and values here as `setHeader` would.
    val flat = js.Array[String]()
    headers.foreach((n, v) => { flat.push(n); flat.push(v) })
    // RFC 9110 8.6: no Content-Length in a 1xx or 204 response.
    if status >= 200 && status != 204 && status != 304 then contentLength.foreach(n => { flat.push("Content-Length"); flat.push(n.toString) })
    // RFC 9110 10.1.1: a final status without 100 Continue leaves it open whether the body comes; close after.
    if expectContinue && !continued then { flat.push("Connection"); flat.push("close") }
    res.writeHead(status, StatusCodes.reason(status), flat)

  private def writeJs(chunk: Uint8Array, done: () => Unit, error: Throwable => Unit): Unit =
    if res.destroyed then error(new java.io.IOException("the connection is closed"))
    else
      val ok =
        try res.write(chunk)
        catch
          case NonFatal(t) =>
            error(t)
            return
      // Backpressure (A-S7): "has left" is `drain`, or `finish` when the response ended meanwhile (Node emits no
      // `drain` then), or an error on `close` when the client went away first (S0, experiment 4).
      if ok then done() else waitForDrain(done, error)

  /** The write that completes a declared length is kept and sent with `res.end` at `finish`: one write to the socket
    * for a small response instead of a write and an end, which Node corks into two (B-S3).
    */
  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if bytes.isEmpty then done()
    else if declared >= 0 && last == null && accepted + bytes.length == declared && !res.destroyed then
      accepted += bytes.length
      last = Bytes.toJS(bytes)
      done()
    else
      accepted += bytes.length
      writeJs(Bytes.toJS(bytes), done, error)

  /** A file through a read stream, its chunks written as they come with `drain` as backpressure (6.5). */
  override def writeResource(resource: Resource, offset: Long, length: Long, done: () => Unit, error: Throwable => Unit): Unit =
    resource.filePath match
      case None => super.writeResource(resource, offset, length, done, error)
      case Some(file) =>
        val stream  = NodeFs.createReadStream(file, js.Dynamic.literal(start = offset.toDouble, end = (offset + length - 1).toDouble))
        var settled = false
        def fail(t: Throwable): Unit = if !settled then { settled = true; stream.destroy(); error(t) }
        stream.on("data", (chunk: Uint8Array) =>
          stream.pause()
          writeJs(chunk, () => if !settled then stream.resume(), fail)
        )
        stream.on("end", () => if !settled then { settled = true; done() })
        stream.on("error", (e: js.Any) => fail(js.JavaScriptException(e)))

  private val waiting   = scala.collection.mutable.ArrayBuffer.empty[(() => Unit, Throwable => Unit)]
  private var listening = false
  /** `ServerOptions.WriteTimeout` (A-S2): the socket's time-out while a write waits for `drain`. Node counts a write
    * that makes progress as activity, so only a client that takes nothing for that long is cut off. Not after
    * `finish`, where Node's keep-alive time-out takes the socket's time-out over.
    */
  private val writeTimeout = engine.options(ServerOptions.WriteTimeout)
  private var timedOut     = false

  private def waitForDrain(done: () => Unit, error: Throwable => Unit): Unit =
    if waiting.isEmpty && writeTimeout > 0 then res.setTimeout(writeTimeout.toDouble)
    waiting += ((done, error))
    if !listening then
      listening = true
      res.on("drain", () => {
        if writeTimeout > 0 then res.setTimeout(0)
        release(None)
      })
      res.on("finish", () => release(None))
      res.on("close", () => release(Some(
        if timedOut then new WriteTimeoutException(writeTimeout) else new java.io.IOException("the connection closed"))))
      if writeTimeout > 0 then
        res.on("timeout", () =>
          if waiting.nonEmpty && !res.destroyed then
            timedOut = true
            res.destroy()
        )

  private def release(failure: Option[Throwable]): Unit =
    val all = waiting.toList
    waiting.clear()
    all.foreach((done, error) => failure.fold(done())(error))

  def finish(): Unit =
    if !req.complete && !(expectContinue && !continued) && !res.destroyed then linger()
    else if last != null then
      val l = last
      last = null
      res.end(l)
    else res.end()

  /** A body nobody read to its end, a refused one (413) above all (the Anjunar stack audit's A-S4): the response is
    * sent now and ended once the client has sent the rest, which is dropped, or when nothing came for
    * `Linger.Idle` or `Linger.Total` passed. Node closes a connection right after the end of a response that
    * closes it, and a close with unread input resets it: a client still sending then lost the answer it had not read
    * yet. The JVM's engine lingers the same way when it closes. A response with chunks ends late as well.
    */
  private def linger(): Unit =
    if last != null then
      val l = last
      last = null
      res.write(l)
    else res.flushHeaders()
    var ended                   = false
    var idle: Cancellable       = null
    var total: Cancellable      = null
    def end(): Unit =
      if !ended then
        ended = true
        if idle != null then idle.cancel()
        if total != null then total.cancel()
        res.end()
    def arm(): Unit =
      if idle != null then idle.cancel()
      idle = engine.scheduler.schedule(Linger.Idle)(() => end())
    total = engine.scheduler.schedule(Linger.Total)(() => end())
    arm()
    req.on("data", (_: Uint8Array) => if !ended then arm())
    req.on("end", () => end())
    req.on("close", () => end())
    req.resume()
  // What was written leaves first, then the connection closes (FIN), as on the JVM: the client sees a cut response.
  // Since 26.9 Node keeps the chunks of one turn in the response, corked, until the turn ends; before, in the socket,
  // whose end sends them. Without `uncork` a handler that fails in the turn it wrote in would close without a byte.
  def abort(cause: Throwable): Unit =
    try while res.writableCorked > 0 do res.uncork()
    finally req.socket.asInstanceOf[js.Dynamic].destroySoon()
  /** Under direct style every later turn may suspend as well (7.1). */
  def execute(task: () => Unit): Unit =
    if engine.directStyle then Later(() => DirectStyle.turn(task, t => engine.report(t)))
    else Later(task)
  /** XR-RS1 point 10: the response closes before `end` was called only when its connection went away. */
  override def watchClient(gone: () => Unit): Unit =
    if res.destroyed && !res.writableEnded then execute(gone)
    else res.on("close", () => if !res.writableEnded then execute(gone))
  def canBlock: Boolean = engine.directStyle
  def blockingInput(): java.io.InputStream =
    if engine.directStyle then new BlockingInput(req, () => continueIfAsked())
    else throw new IllegalStateException(
      "Node.js cannot block here: use the receiver (5.3), contract B of 7.3, or ServerOptions.DirectStyle on WebAssembly (7.1)")
  override def block(start: (() => Unit, Throwable => Unit) => Unit): Unit =
    if engine.directStyle then DirectStyle.block(start) else super.block(start)

  def sourceAddress: SocketAddress      = socketAddress(req.socket.remoteAddress, req.socket.remotePort)
  def destinationAddress: SocketAddress = socketAddress(req.socket.localAddress, req.socket.localPort)
  def secure: Boolean                   = req.socket.encrypted.getOrElse(false)
  def scheduler: Scheduler              = engine.scheduler

/** A request that asked for an upgrade arrives on Node's `upgrade` event with the raw socket (10.5): its response is
  * written by hand, and a 101 hands the socket to the listener.
  */
private final class NodeUpgradeConnection(engine: NodeEngine, req: IncomingMessage, socket: NodeSocket, head: Uint8Array)
    extends ExchangeConnection:
  private var upgraded = false
  private def ascii(s: String): Uint8Array = Bytes.toJS(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))

  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit = onEnd()
  def pauseBody(): Unit  = ()
  def resumeBody(): Unit = ()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    val sb = new java.lang.StringBuilder
    sb.append(s"HTTP/1.1 $status ${StatusCodes.reason(status)}\r\n")
    headers.foreach((n, v) => if !Ascii.equalsIgnoreCase(n, Headers.Connection) || status == 101 then sb.append(n).append(": ").append(v).append("\r\n"))
    if status != 101 then sb.append(s"Content-Length: ${contentLength.getOrElse(0L)}\r\nConnection: close\r\n")
    sb.append("\r\n")
    socket.write(ascii(sb.toString))

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if bytes.nonEmpty then socket.write(Bytes.toJS(bytes))
    done()

  def finish(): Unit                  = if !upgraded then socket.end()
  def abort(cause: Throwable): Unit   = socket.destroy()
  def execute(task: () => Unit): Unit = Later(task)
  def canBlock: Boolean               = false
  def blockingInput(): java.io.InputStream = throw new IllegalStateException("an upgrade request has no body")

  override def upgrade(listener: UpgradedConnection => Unit): Unit =
    upgraded = true
    val raw = new NodeRaw(engine, socket, head)
    engine.track(raw)
    listener(raw)
    raw.start()

  def sourceAddress: SocketAddress      = socketAddress(socket.remoteAddress, socket.remotePort)
  def destinationAddress: SocketAddress = socketAddress(socket.localAddress, socket.localPort)
  // The Anjunar stack audit's A-S6: 1.0 reported false for an upgrade over TLS.
  def secure: Boolean                   = socket.encrypted.getOrElse(false)
  def scheduler: Scheduler              = engine.scheduler

/** The socket after a 101 (10.5; F-AS10 in 1.1): Node's events in the listener's terms. Node counts reads and writes
  * for `setTimeout`, as the JVM's engine does for the idle time-out.
  */
private final class NodeRaw(engine: NodeEngine, socket: NodeSocket, head: Uint8Array) extends UpgradedConnection:
  private var data: Array[Byte] => Unit = null
  private var ended: () => Unit         = () => ()
  private var failed: Throwable => Unit = null
  private var idle                      = engine.options(ServerOptions.UpgradeIdleTimeout).toLong
  private var reported                  = false
  private var closed                    = false
  private var gone                      = false
  private var hook: () => Unit          = null
  private var hookRan                   = false

  /** `ServerOptions.WriteTimeout` (XR-W2 from Scala EE WebSocket, 1.1), as the JVM's watchdog applies it (6.3): a write
    * goes to the socket in pieces of 64 KiB, and when none of the pieces written has left for this long the writes
    * fail with `WriteTimeoutException`, the reader hears it in `error`, and the socket is destroyed. One timer while
    * pieces are out, none otherwise. The idle time-out stays apart: it also ends a connection that is only quiet.
    */
  private val writeTimeout = engine.options(ServerOptions.WriteTimeout).toLong
  private final class Out(val done: () => Unit, val error: Throwable => Unit, var left: Int):
    var over = false
  private val outs     = scala.collection.mutable.LinkedHashSet.empty[Out]
  private var pieces   = 0
  private var progress = 0L
  private var watching = false
  private var timedOut = false

  /** Bytes given to the socket that have not left. Node takes them all, so a client that sends and does not read would
    * have its answers (a WebSocket's pongs and echoes) pile up here until `WriteTimeout`: above `NodeRaw.MostUnsent`
    * nothing more is read from it until half of them are gone. The JVM's engine writes on the reading thread, which
    * waits by itself.
    */
  private var unsent = 0L
  private var held   = false // by the bytes above
  private var paused = false // by the protocol on top

  socket.on("timeout", () => if !closed && !reported then finish(new UpgradeIdleTimeoutException(idle)))
  socket.on("close", () => { gone = true; engine.untrack(this); finish(null) })
  if idle > 0 then socket.setTimeout(idle.toDouble)

  def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit = onData(callback, end, _ => end())
  override def onData(callback: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    data = callback
    ended = end
    failed = error

  /** After the listener: what came with the request first, then the socket's data. A connection nobody reads is closed,
    * as on the JVM.
    */
  def start(): Unit =
    if data == null then close()
    else
      if head.length > 0 then deliver(head)
      socket.on("data", (chunk: Uint8Array) => deliver(chunk))
      socket.on("end", () => finish(null))
      socket.on("error", (e: js.Any) => finish(js.JavaScriptException(e)))

  private def deliver(chunk: Uint8Array): Unit =
    if !closed && !reported then
      try data(Bytes.toScala(chunk))
      catch case NonFatal(t) => finish(t)

  /** `end` or `error`, once; after `error` the connection closes, after `end` too: the client is done. */
  private def finish(failure: Throwable): Unit =
    if !reported then
      reported = true
      if failure == null || closed then
        try ended() catch case NonFatal(_) => ()
      else
        try failed(failure) catch case NonFatal(_) => ()
      close()

  def write(bytes: Array[Byte]): Unit = write(bytes, () => (), _ => ())
  override def write(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if timedOut then error(new WriteTimeoutException(writeTimeout))
    else
      val all   = Bytes.toJS(bytes)
      val count = math.max(1, (all.length + NodeRaw.Piece - 1) / NodeRaw.Piece)
      val out   = new Out(done, error, count)
      outs += out
      if pieces == 0 then progress = engine.scheduler.now()
      unsent += all.length
      var i = 0
      while i < count do
        val piece = if count == 1 then all else all.subarray(i * NodeRaw.Piece, math.min((i + 1) * NodeRaw.Piece, all.length))
        pieces += 1
        socket.write(piece, (e: js.UndefOr[js.Any]) => left(out, piece.length, e))
        i += 1
      if !held && unsent > NodeRaw.MostUnsent && !closed then
        held = true
        socket.pause()
      watch()

  /** A piece has left, or failed. */
  private def left(out: Out, size: Int, e: js.UndefOr[js.Any]): Unit =
    pieces -= 1
    unsent -= size
    if held && unsent <= NodeRaw.MostUnsent / 2 then
      held = false
      if !paused then socket.resume()
    progress = engine.scheduler.now()
    if !out.over then
      if js.isUndefined(e) || e == null then
        out.left -= 1
        if out.left == 0 then
          out.over = true
          outs -= out
          out.done()
      else
        out.over = true
        outs -= out
        out.error(if timedOut then new WriteTimeoutException(writeTimeout) else js.JavaScriptException(e))

  private def watch(): Unit =
    if writeTimeout > 0 && !watching && pieces > 0 && !timedOut then
      watching = true
      engine.scheduler.schedule(writeTimeout)(() => check())

  private def check(): Unit =
    watching = false
    if pieces > 0 && !timedOut && !gone then
      val waited = engine.scheduler.now() - progress
      if waited >= writeTimeout then expire()
      else
        watching = true
        engine.scheduler.schedule(writeTimeout - waited)(() => check())

  /** No piece left for `WriteTimeout`: every waiting write fails, the reader hears it, the socket is destroyed. */
  private def expire(): Unit =
    timedOut = true
    val stuck = outs.toList
    outs.clear()
    stuck.foreach { o =>
      o.over = true
      try o.error(new WriteTimeoutException(writeTimeout)) catch case NonFatal(_) => ()
    }
    finish(new WriteTimeoutException(writeTimeout))
    socket.destroy()


  override def pause(): Unit =
    paused = true
    socket.pause()
  override def resume(): Unit =
    paused = false
    if !held then socket.resume()

  override def setIdleTimeout(millis: Long): Unit =
    idle = math.max(0L, millis)
    socket.setTimeout(idle.toDouble)

  override def onShutdown(h: () => Unit): Unit = hook = h

  /** Ends the output after what was written; Node keeps reading (the server's sockets are half-open) and drops what
    * still comes until the client ends, for a second at most.
    */
  def close(): Unit =
    if !closed then
      closed = true
      socket.end()
      engine.scheduler.schedule(1000)(() => socket.destroy())

  def shutdown(): Unit =
    if hook != null && !closed && !hookRan then
      hookRan = true
      try hook() catch case NonFatal(_) => ()

  /** Open with a shutdown hook: `stop` waits for it. */
  def awaited: Boolean = hook != null && !gone

  def destroy(): Unit = socket.destroy()

private object NodeRaw:
  /** The size of the pieces a write goes out in, as on the JVM (`Connections.WritePiece`). */
  val Piece: Int = 64 * 1024

  /** The bytes that may wait in the socket before reading stops. */
  val MostUnsent: Long = 1024L * 1024

