package com.anjunar.scalaee.servlet.s0.node

import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.*
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.http.*

/** S0 experiment 3: Node's engine of ARCHITECTURE.md 6.3 as a prototype, facades over `node:http`. Node parses the
  * head and frames the bodies; the engine maps its events to the seam of 6.1.
  */

@js.native
@JSImport("node:http", JSImport.Namespace)
private[node] object NodeHttp extends js.Object:
  def createServer(options: js.Object): NodeHttpServer = js.native

@js.native
trait NodeEmitter extends js.Object:
  def on(event: String, listener: js.Function): this.type   = js.native
  def once(event: String, listener: js.Function): this.type = js.native

@js.native
private[node] trait NodeHttpServer extends NodeEmitter:
  def listen(port: Int, host: String, callback: js.Function0[Unit]): Unit = js.native
  def address(): js.Dynamic                                              = js.native
  def close(callback: js.Function1[js.Any, Unit]): Unit                  = js.native
  def closeAllConnections(): Unit                                        = js.native

@js.native
private[node] trait IncomingMessage extends NodeEmitter:
  val method: String               = js.native
  val url: String                  = js.native
  val httpVersion: String          = js.native
  val rawHeaders: js.Array[String] = js.native
  val socket: NodeSocket           = js.native
  def pause(): Unit                = js.native
  def resume(): Unit               = js.native

@js.native
private[node] trait ServerResponse extends NodeEmitter:
  def setHeader(name: String, value: js.Any): Unit = js.native
  def writeHead(status: Int, reason: String): Unit = js.native
  def write(chunk: Uint8Array): Boolean            = js.native
  def end(): Unit                                  = js.native
  def writeContinue(): Unit                        = js.native
  def destroy(): Unit                              = js.native
  val destroyed: Boolean                           = js.native

@js.native
trait NodeSocket extends NodeEmitter:
  def write(chunk: Uint8Array): Boolean      = js.native
  def end(): Unit                            = js.native
  def destroy(): Unit                        = js.native
  def pause(): Unit                          = js.native
  def resume(): Unit                         = js.native
  def setNoDelay(noDelay: Boolean): Unit     = js.native
  val remoteAddress: js.UndefOr[String]      = js.native
  val remotePort: js.UndefOr[Int]            = js.native
  val encrypted: js.UndefOr[Boolean]         = js.native

/** The one copy per chunk between a JavaScript buffer and a Scala array (5.3); what it costs is B-S3. */
object Bytes:
  def toScala(u: Uint8Array): Array[Byte] = new Int8Array(u.buffer, u.byteOffset, u.length).toArray
  def toJS(b: Array[Byte]): Uint8Array =
    val i = b.toTypedArray
    new Uint8Array(i.buffer, i.byteOffset, i.length)

/** 6.3: the limits and timeouts set on Node's server from the same options as the JVM's (14). */
final case class NodeOptions(
    maxHeaderSize: Int = 16384,
    maxEntitySize: Long = 10L * 1024 * 1024,
    headersTimeoutMillis: Int = 20000,
    requestTimeoutMillis: Int = 300000,
    keepAliveTimeoutMillis: Int = 5000,
    /** How often Node checks the two timeouts above; its default is 30 s. */
    checkIntervalMillis: Int = 1000
)

/** With `direct` (experiment 4, WebAssembly with JSPI), every request and every `execute` task runs in a turn of its own
  * and the exchange can block (7.1, third row; contract A of 7.3).
  */
final class NodeServer(handler: HttpHandler, options: NodeOptions = NodeOptions(), direct: Option[DirectStyle] = None):
  private var server: NodeHttpServer = null
  /** Sockets handed over after a 101 leave Node's connection list; stop closes them itself. */
  private val upgraded = js.Array[NodeSocket]()
  var errorListener: (HttpServerExchange, Throwable) => Unit = (_, _) => ()

  /** Completes with the bound port once Node listens (5.5: binding is asynchronous here). */
  def start(port: Int = 0, host: String = "127.0.0.1"): Future[Int] =
    val bound = Promise[Int]()
    server = NodeHttp.createServer(js.Dynamic.literal(
      maxHeaderSize = options.maxHeaderSize,
      headersTimeout = options.headersTimeoutMillis,
      requestTimeout = options.requestTimeoutMillis,
      keepAliveTimeout = options.keepAliveTimeoutMillis,
      connectionsCheckingInterval = options.checkIntervalMillis,
      requireHostHeader = true
    ))
    server.on("request", (req: IncomingMessage, res: ServerResponse) => serve(req, res, expectContinue = false))
    // With a listener, Node leaves 100 Continue to us: sent when the body is first asked for (5.3).
    server.on("checkContinue", (req: IncomingMessage, res: ServerResponse) => serve(req, res, expectContinue = true))
    server.on("upgrade", (req: IncomingMessage, socket: NodeSocket, head: Uint8Array) => upgradeRequest(req, socket, head))
    server.listen(port, host, () => bound.success(server.address().port.asInstanceOf[Int]))
    bound.future

  def stop(): Future[Unit] =
    val closed = Promise[Unit]()
    server.closeAllConnections()
    upgraded.foreach(_.destroy())
    server.close(_ => closed.trySuccess(()))
    closed.future

  private def headers(req: IncomingMessage): HeaderMap =
    val h   = new HeaderMap
    val raw = req.rawHeaders
    var i   = 0
    while i + 1 < raw.length do
      h.add(raw(i), raw(i + 1))
      i += 2
    h

  /** The path checks of 14 are the core's (`RequestTarget`); Node's parser does not make them. */
  private def target(req: IncomingMessage): Option[String] =
    try Some(RequestTarget.normalise(req.method, req.url))
    catch case _: HttpStatusException => None

  private def serve(req: IncomingMessage, res: ServerResponse, expectContinue: Boolean): Unit =
    target(req) match
      case None =>
        res.setHeader("Connection", "close")
        res.setHeader("Content-Length", "0")
        res.writeHead(400, "Bad Request")
        res.end()
      case Some(t) =>
        val c = new NodeExchangeConnection(req, res, expectContinue, direct)
        val x = new HttpServerExchange(c, req.method, t, s"HTTP/${req.httpVersion}", headers(req), if c.secure then "https" else "http")
        x.maxEntitySize = options.maxEntitySize
        x.errorListener = errorListener
        direct match
          case None    => Connectors.executeRootHandler(handler, x)
          case Some(d) => d.turn(Connectors.executeRootHandler(handler, x))

  private def upgradeRequest(req: IncomingMessage, socket: NodeSocket, head: Uint8Array): Unit =
    target(req) match
      case None => socket.destroy()
      case Some(t) =>
        upgraded.push(socket)
        val c = new NodeUpgradeConnection(req, socket, head)
        val x = new HttpServerExchange(c, req.method, t, s"HTTP/${req.httpVersion}", headers(req), "http")
        x.errorListener = errorListener
        Connectors.executeRootHandler(handler, x)

private object Later:
  /** "Run this later on this exchange's execution" (6.1): the next turn of Node's event loop. */
  def apply(task: () => Unit): Unit =
    js.Dynamic.global.setImmediate((() => task()): js.Function0[Unit])

private final class NodeExchangeConnection(req: IncomingMessage, res: ServerResponse, expectContinue: Boolean, direct: Option[DirectStyle])
    extends EngineConnection:
  private var started = false

  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit =
    if expectContinue && !started then res.writeContinue()
    // One outcome: the end, or one error; a connection that closes before the end is an error too (experiment 4: a
    // blocking read under JSPI waiting for an event that never comes would leave its stack suspended for ever).
    var settled = false
    def fail(t: Throwable): Unit = if !settled then { settled = true; onError(t) }
    req.on("data", (chunk: Uint8Array) => onData(Bytes.toScala(chunk)))
    req.on("end", () => if !settled then { settled = true; onEnd() })
    req.on("error", (e: js.Any) => fail(js.JavaScriptException(e)))
    req.on("close", () => fail(new java.io.IOException("the connection closed before the end of the request body")))

  def pauseBody(): Unit  = req.pause()
  def resumeBody(): Unit = req.resume()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    started = true
    val grouped = scala.collection.mutable.LinkedHashMap.empty[String, js.Array[String]]
    for (n, v) <- headers do grouped.getOrElseUpdate(n, js.Array[String]()).push(v)
    for (n, vs) <- grouped do res.setHeader(n, if vs.length == 1 then vs(0) else vs)
    // RFC 9110 8.6: no Content-Length in a 1xx or 204 response.
    if status >= 200 && status != 204 then contentLength.foreach(n => res.setHeader("Content-Length", n.toString))
    res.writeHead(status, StatusCodes.reason(status))

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if bytes.isEmpty then done()
    else if res.destroyed then error(new java.io.IOException("the connection is closed"))
    else
      val ok =
        try res.write(Bytes.toJS(bytes))
        catch
          case NonFatal(t) =>
            error(t)
            return
      // Backpressure (A-S7): Node buffers past its high-water mark and says so; "has left" is then `drain`, or `finish`
      // when the response ended meanwhile (Node emits no `drain` then), or an error on `close` when the client went away
      // first (experiment 4: without these a turn waiting under JSPI would never resume).
      if ok then done() else waitForDrain(done, error)

  private val waiting   = scala.collection.mutable.ArrayBuffer.empty[(() => Unit, Throwable => Unit)]
  private var listening = false

  private def waitForDrain(done: () => Unit, error: Throwable => Unit): Unit =
    waiting += ((done, error))
    if !listening then
      listening = true
      res.on("drain", () => release(None))
      res.on("finish", () => release(None))
      res.on("close", () => release(Some(new java.io.IOException("the connection closed"))))

  private def release(failure: Option[Throwable]): Unit =
    val all = waiting.toList
    waiting.clear()
    all.foreach((done, error) => failure.fold(done())(error))

  def finish(): Unit                = res.end()
  def abort(cause: Throwable): Unit = req.socket.destroy()
  def execute(task: () => Unit): Unit = direct match
    case None    => Later(task)
    case Some(d) => Later(() => d.turn(task()))
  def canBlock: Boolean = direct.isDefined
  def blockingInput(): java.io.InputStream = direct match
    case Some(d) => new AwaitingInput(this, d)
    case None    => throw new IllegalStateException("Node.js cannot block: use the receiver, or the buffered contract of 7.3")

  override def block(start: (() => Unit, Throwable => Unit) => Unit): Unit = direct match
    case None => super.block(start)
    case Some(d) =>
      var settled = false
      var failure: Throwable = null
      var wake: () => Unit   = null
      def settle(t: Throwable): Unit =
        settled = true
        failure = t
        if wake != null then wake()
      start(() => settle(null), t => settle(t))
      if !settled then d.await(new js.Promise[Unit]((resolve, _) => wake = () => resolve(())))
      if failure != null then throw failure

  def sourceAddress: String = s"${req.socket.remoteAddress.getOrElse("?")}:${req.socket.remotePort.getOrElse(0)}"
  def secure: Boolean       = req.socket.encrypted.getOrElse(false)

/** Contract A's input stream under JSPI (experiment 4): chunks are queued as Node delivers them, the socket is paused
  * above a high-water mark and resumed below a low one, and a read with nothing queued suspends the turn until the
  * next chunk, the end or an error arrives.
  */
private final class AwaitingInput(connection: NodeExchangeConnection, direct: DirectStyle) extends java.io.InputStream:
  private val HighWater = 256 * 1024
  private val LowWater  = 64 * 1024
  private val chunks    = scala.collection.mutable.Queue.empty[Array[Byte]]
  private var queued    = 0L
  private var started   = false
  private var ended     = false
  private var paused    = false
  private var failure: Throwable = null
  private var wake: () => Unit   = null
  private var current = Array.emptyByteArray
  private var pos     = 0

  private def signal(): Unit =
    if wake != null then
      val w = wake
      wake = null
      w()

  private def start(): Unit =
    started = true
    connection.startBody(
      chunk =>
        chunks.enqueue(chunk)
        queued += chunk.length
        if queued > HighWater && !paused then
          paused = true
          connection.pauseBody()
        signal()
      ,
      () => { ended = true; signal() },
      t => { failure = t; signal() }
    )

  /** `true` with bytes in `current`, `false` at the end of the body. */
  private def fill(): Boolean =
    if !started then start()
    var more = true
    while more && pos >= current.length do
      if chunks.nonEmpty then
        current = chunks.dequeue()
        pos = 0
        queued -= current.length
        if paused && queued <= LowWater then
          paused = false
          connection.resumeBody()
      else if failure != null then throw new java.io.IOException("the request body failed", failure)
      else if ended then more = false
      else direct.await(new js.Promise[Unit]((resolve, _) => wake = () => resolve(())))
    more

  def read(): Int =
    if fill() then
      val b = current(pos) & 0xff
      pos += 1
      b
    else -1

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if !fill() then -1
    else
      val n = math.min(len, current.length - pos)
      System.arraycopy(current, pos, b, off, n)
      pos += n
      n

  override def available(): Int = current.length - pos

/** A request that asked for an upgrade arrives on Node's `upgrade` event with the raw socket (10.5): its response is
  * written by hand, and a 101 hands the socket to the listener.
  */
private final class NodeUpgradeConnection(req: IncomingMessage, socket: NodeSocket, head: Uint8Array) extends EngineConnection:
  private var upgraded = false
  private def ascii(s: String): Uint8Array = Bytes.toJS(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))

  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit = onEnd()
  def pauseBody(): Unit  = ()
  def resumeBody(): Unit = ()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    val sb = new java.lang.StringBuilder
    sb.append(s"HTTP/1.1 $status ${StatusCodes.reason(status)}\r\n")
    headers.foreach((n, v) => sb.append(n).append(": ").append(v).append("\r\n"))
    if status != 101 then
      sb.append(s"Content-Length: ${contentLength.getOrElse(0L)}\r\nConnection: close\r\n")
    sb.append("\r\n")
    socket.write(ascii(sb.toString))

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if bytes.nonEmpty then socket.write(Bytes.toJS(bytes))
    done()

  def finish(): Unit                  = if !upgraded then socket.end()
  def abort(cause: Throwable): Unit   = socket.destroy()
  def execute(task: () => Unit): Unit = Later(task)
  def canBlock: Boolean               = false
  def blockingInput(): java.io.InputStream = throw new IllegalStateException("no body")

  override def upgrade(listener: RawConnection => Unit): Unit =
    upgraded = true
    listener(new RawConnection:
      def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit =
        if head.length > 0 then callback(Bytes.toScala(head))
        socket.on("data", (chunk: Uint8Array) => callback(Bytes.toScala(chunk)))
        socket.on("end", () => end())
      def write(bytes: Array[Byte]): Unit = socket.write(Bytes.toJS(bytes))
      def close(): Unit                   = socket.end()
    )

  def sourceAddress: String = s"${socket.remoteAddress.getOrElse("?")}:${socket.remotePort.getOrElse(0)}"
  def secure: Boolean       = false
