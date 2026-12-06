package com.anjunar.scalaee.servlet.s0.http

import java.io.{ByteArrayOutputStream, InputStream, OutputStream}
import java.nio.charset.{Charset, StandardCharsets}

import scala.collection.mutable
import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal

trait HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit

object HttpHandler:
  def apply(f: HttpServerExchange => Unit): HttpHandler = (exchange: HttpServerExchange) => f(exchange)

/** A connection after a 101, owned by the upgrade listener (5.1, 10.5). */
trait RawConnection:
  def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit
  def write(bytes: Array[Byte]): Unit
  def close(): Unit

/** The engine seam (6.1): what an engine implements, and nothing else. */
trait EngineConnection:
  /** Delivers the request body; sends `100 Continue` first where the client asked for it and nothing was answered. */
  def startBody(onData: Array[Byte] => Unit, onEnd: () => Unit, onError: Throwable => Unit): Unit
  def pauseBody(): Unit
  def resumeBody(): Unit
  /** The response head; `contentLength` None means chunked (or close-delimited for HTTP/1.0). */
  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit
  /** One part of the body. `done` runs when the part has left (Node: `drain`); on the JVM the write blocks. */
  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit
  /** The end of the response. The engine decides whether the connection is kept. */
  def finish(): Unit
  /** The response cannot be completed (an exception after the start): the connection is closed. */
  def abort(cause: Throwable): Unit
  /** Runs `task` on the exchange's execution (6.1, "Schedules"; F10 of MATERIAL.md). */
  def execute(task: () => Unit): Unit
  def canBlock: Boolean
  def blockingInput(): InputStream
  /** Where `canBlock`: starts an operation with a completion and an error callback and waits for one of them. The
    * JVM's writes block and complete inside `start`; under JSPI (experiment 4) this suspends until the callback runs.
    */
  def block(start: (() => Unit, Throwable => Unit) => Unit): Unit = start(() => (), t => throw t)
  def upgrade(listener: RawConnection => Unit): Unit =
    throw new UnsupportedOperationException("this engine has no upgrade")
  def sourceAddress: String
  def secure: Boolean

/** 5.1. The exchange belongs to one execution at a time; its state changes are synchronized so that a completion on
  * another JVM thread and the connection's thread agree on who ends it (K5: the race Undertow's deprecated
  * `dispatch()` has).
  */
final class HttpServerExchange(
    val connection: EngineConnection,
    val requestMethod: String,
    val requestURI: String,
    val protocol: String,
    val requestHeaders: HeaderMap,
    val requestScheme: String
):
  private val queryAt                 = requestURI.indexOf('?')
  private val rawPath                 = if queryAt < 0 then requestURI else requestURI.substring(0, queryAt)
  val queryString: String             = if queryAt < 0 then "" else requestURI.substring(queryAt + 1)
  val requestPath: String             = UrlCoding.decode(rawPath, plusAsSpace = false)
  var relativePath: String            = requestPath
  def queryParameters: Seq[(String, String)] = UrlCoding.parseQuery(queryString)
  def sourceAddress: String           = connection.sourceAddress
  def requestContentLength: Option[Long] = requestHeaders.get("Content-Length").flatMap(_.toLongOption)

  private var status                  = 200
  val responseHeaders: HeaderMap      = new HeaderMap
  val responseCookies: mutable.LinkedHashMap[String, Cookie] = mutable.LinkedHashMap.empty

  private var dispatched               = false
  private var resumed                  = false
  private var dispatchTask: HttpHandler = null
  private var started                  = false
  private var complete                 = false
  private var bodyStarted              = false
  private val commitListeners          = mutable.ArrayBuffer.empty[HttpServerExchange => Unit]
  private val completeListeners        = mutable.ArrayBuffer.empty[HttpServerExchange => Unit]
  private val attachments              = mutable.HashMap.empty[AttachmentKey[?], Any]
  var maxEntitySize: Long              = Long.MaxValue
  var errorListener: (HttpServerExchange, Throwable) => Unit = (_, _) => ()

  def statusCode: Int = status
  def statusCode_=(code: Int): Unit = synchronized {
    if started then throw new IllegalStateException("status changed after the response started")
    status = code
  }

  def isResponseStarted: Boolean = synchronized(started)
  def isComplete: Boolean        = synchronized(complete)
  def isDispatched: Boolean      = synchronized(dispatched)
  /** Reads or writes with a callback are under way: Undertow's "resumed" channels keep the exchange open when the
    * handler returns (MATERIAL.md, correction 2; found again on Node.js in experiment 3, where the body arrives later).
    */
  def isResumed: Boolean         = synchronized(resumed)
  private[http] def markResumed(): Unit = synchronized { resumed = true }
  def canBlock: Boolean          = connection.canBlock

  def requestReceiver: Receiver = new Receiver(this)
  def responseSender: Sender    = new Sender(this)

  def addResponseCommitListener(listener: HttpServerExchange => Unit): Unit = commitListeners += listener
  def addExchangeCompleteListener(listener: HttpServerExchange => Unit): Unit = completeListeners += listener

  def getAttachment[T](key: AttachmentKey[T]): Option[T] = attachments.get(key).map(_.asInstanceOf[T])
  def putAttachment[T](key: AttachmentKey[T], value: T): Option[T] =
    attachments.put(key, value).map(_.asInstanceOf[T])
  def removeAttachment[T](key: AttachmentKey[T]): Option[T] = attachments.remove(key).map(_.asInstanceOf[T])

  /** The exchange stays open when the handler returns. */
  def dispatch(): Unit = synchronized { dispatched = true }

  /** Runs `handler` after the current one has returned, on the same execution (Undertow's
    * `dispatch(SameThreadExecutor.INSTANCE, task)`, K5).
    */
  def dispatch(handler: HttpHandler): Unit = synchronized {
    dispatched = true
    dispatchTask = handler
  }

  /** Runs `body` on the exchange's execution (proposed for draft 0.3, F10). */
  def execute(body: => Unit): Unit =
    connection.execute(() => try body catch case NonFatal(t) => fail(t))

  def upgrade(protocol: String)(listener: RawConnection => Unit): Unit =
    statusCode = 101
    responseHeaders.put("Upgrade", protocol)
    responseHeaders.put("Connection", "Upgrade")
    commit(None, upgrade = true)
    synchronized { complete = true }
    connection.upgrade(listener)

  // -- used by the core ---------------------------------------------------------------------------------------------

  private[http] def beginCall(): Unit = synchronized {
    dispatched = false
    dispatchTask = null
  }

  private[http] def takeDispatchTask(): HttpHandler = synchronized {
    val t = dispatchTask
    dispatchTask = null
    t
  }

  private[http] def markBodyStarted(): Unit =
    if bodyStarted then throw new IllegalStateException("the request body is already being read")
    bodyStarted = true

  def isRequestBodyStarted: Boolean = bodyStarted

  private[http] def declaredLength: Option[Long] = responseHeaders.get("Content-Length").flatMap(_.toLongOption)

  /** Commits the response head once: commit listeners in reverse order of registration (K15), then the head. */
  private[http] def commit(contentLength: Option[Long], upgrade: Boolean = false): Unit =
    val first = synchronized { if started then false else { started = true; true } }
    if first then
      var i = commitListeners.length - 1
      while i >= 0 do
        commitListeners(i)(this)
        i -= 1
      val head = responseHeaders.toSeq.filterNot((n, _) =>
        val l = Ascii.lower(n)
        l == "content-length" || l == "transfer-encoding"
      ) ++ responseCookies.valuesIterator.map(c => "Set-Cookie" -> c.render)
      responseHeaders.freeze("the response started")
      connection.writeHead(status, head, if upgrade then None else contentLength.orElse(declaredLength))

  /** 5.1 rule 1: ending sends a head without body if none was started, then completion listeners. */
  def endExchange(): Unit =
    val first = synchronized { if complete then false else { complete = true; true } }
    if first then
      if !isResponseStarted then commit(Some(0L))
      connection.finish()
      completeListeners.foreach(l => try l(this) catch case NonFatal(t) => errorListener(this, t))

  /** 5.1 rule 5: 500, or 413 for a body beyond the limit, if the response has not started; else the connection closes. */
  def fail(t: Throwable): Unit =
    errorListener(this, t)
    if isComplete then ()
    else if !isResponseStarted then
      statusCode = t match
        case s: HttpStatusException => s.status
        case _                      => 500
      endExchange()
    else
      synchronized { complete = true }
      connection.abort(t)

  def startBlocking(): BlockingExchange =
    if !canBlock then
      throw new IllegalStateException(
        "this platform cannot block: use the receiver and the sender, or the buffered contract of 7.3"
      )
    markBodyStarted()
    new BlockingExchange(this)

/** The callbacks of 5.3. A callback runs on the exchange's execution. */
final class Receiver(exchange: HttpServerExchange):
  /** A callback that throws fails the exchange (5.1 rule 5) instead of escaping into the engine's event. */
  private def guard(body: => Unit): Unit = try body catch case NonFatal(t) => exchange.fail(t)

  def receiveFullBytes(callback: Array[Byte] => Unit, error: Throwable => Unit): Unit =
    val limit = exchange.maxEntitySize
    if exchange.requestContentLength.exists(_ > limit) then
      tooBig(limit, error)
    else
      exchange.markBodyStarted()
      exchange.markResumed()
      val buffer = new ByteArrayOutputStream()
      var failed = false
      exchange.connection.startBody(
        chunk =>
          if !failed then
            if buffer.size().toLong + chunk.length > limit then
              failed = true
              exchange.connection.pauseBody()
              tooBig(limit, error)
            else buffer.write(chunk, 0, chunk.length)
        ,
        () => if !failed then guard(callback(buffer.toByteArray)),
        t => if !failed then { failed = true; guard(error(t)) }
      )

  def receiveFullString(callback: String => Unit, error: Throwable => Unit, charset: Charset = StandardCharsets.UTF_8): Unit =
    receiveFullBytes(b => callback(new String(b, charset)), error)

  def receiveFullBytes(): Future[Array[Byte]] =
    val p = Promise[Array[Byte]]()
    receiveFullBytes(b => p.success(b), t => p.failure(t))
    p.future

  def receivePartialBytes(callback: (Array[Byte], Boolean) => Unit, error: Throwable => Unit): Unit =
    exchange.markBodyStarted()
    exchange.markResumed()
    var seen = 0L
    val limit = exchange.maxEntitySize
    exchange.connection.startBody(
      chunk =>
        seen += chunk.length
        if seen > limit then { exchange.connection.pauseBody(); tooBig(limit, error) } else guard(callback(chunk, false))
      ,
      () => guard(callback(Array.emptyByteArray, true)),
      t => guard(error(t))
    )

  def pause(): Unit  = exchange.connection.pauseBody()
  def resume(): Unit = exchange.connection.resumeBody()

  private def tooBig(limit: Long, error: Throwable => Unit): Unit =
    val e = new RequestTooBigException(limit)
    if !exchange.isResponseStarted then
      exchange.statusCode = 413
      exchange.endExchange()
    error(e)

final class Sender(exchange: HttpServerExchange):
  /** Sends and ends the exchange (Undertow's `send(String)`, K18). */
  def send(text: String, charset: Charset = StandardCharsets.UTF_8): Unit = send(text.getBytes(charset))

  def send(bytes: Array[Byte]): Unit =
    val whole = !exchange.isResponseStarted
    exchange.markResumed()
    exchange.commit(if whole then Some(bytes.length.toLong) else None)
    exchange.connection.writeBody(bytes, () => exchange.endExchange(), t => exchange.fail(t))

  /** A part; the caller ends the exchange. */
  def send(bytes: Array[Byte], whenWritten: () => Unit, error: Throwable => Unit): Unit =
    exchange.markResumed()
    exchange.commit(exchange.declaredLength)
    exchange.connection.writeBody(bytes, whenWritten, error)

  def close(): Unit = exchange.endExchange()

/** The streams of 7.2, where the platform can block. Output is written through on flush and at close. */
final class BlockingExchange(exchange: HttpServerExchange):
  val inputStream: InputStream =
    val raw   = exchange.connection.blockingInput()
    val limit = exchange.maxEntitySize
    new InputStream:
      private var count = 0L
      private def counted(n: Int): Int =
        if n > 0 then
          count += n
          if count > limit then throw new RequestTooBigException(limit)
        n
      def read(): Int = { val b = raw.read(); if b >= 0 then counted(1); b }
      override def read(b: Array[Byte], off: Int, len: Int): Int = counted(raw.read(b, off, len))

  val outputStream: OutputStream = new OutputStream:
    private val buffer = new ByteArrayOutputStream()
    def write(b: Int): Unit                                  = buffer.write(b)
    override def write(b: Array[Byte], off: Int, len: Int): Unit = buffer.write(b, off, len)
    override def flush(): Unit =
      if buffer.size() > 0 then
        val bytes = buffer.toByteArray
        buffer.reset()
        // Contract A: `flush` waits until the bytes have left (7.3), which under JSPI is Node's `drain`.
        exchange.connection.block((done, error) => exchange.responseSender.send(bytes, done, error))
    override def close(): Unit =
      if !exchange.isResponseStarted then exchange.responseSender.send(buffer.toByteArray)
      else
        flush()
        exchange.endExchange()

/** Undertow's `Connectors.executeRootHandler` (K4, K17): call the handler, run a dispatched handler after it, end
  * what nobody dispatched, answer an exception.
  */
object Connectors:
  def executeRootHandler(handler: HttpHandler, exchange: HttpServerExchange): Unit =
    var next = handler
    while next != null do
      exchange.beginCall()
      try next.handleRequest(exchange)
      catch case NonFatal(t) => exchange.fail(t)
      next = exchange.takeDispatchTask()
    if !exchange.isDispatched && !exchange.isResumed && !exchange.isComplete then exchange.endExchange()

/** 5.4: longest prefix or exact path to a handler; sets `relativePath`. */
final class PathHandler(default: HttpHandler):
  private val exact    = mutable.LinkedHashMap.empty[String, HttpHandler]
  private val prefixes = mutable.ArrayBuffer.empty[(String, HttpHandler)]

  def addExactPath(path: String, handler: HttpHandler): PathHandler = { exact.update(path, handler); this }
  def addPrefixPath(prefix: String, handler: HttpHandler): PathHandler =
    val p = if prefix.endsWith("/") && prefix.length > 1 then prefix.dropRight(1) else prefix
    prefixes += p -> handler
    prefixes.sortInPlaceBy(-_._1.length)
    this

  val handler: HttpHandler = exchange =>
    val path = exchange.relativePath
    exact.get(path) match
      case Some(h) =>
        exchange.relativePath = ""
        h.handleRequest(exchange)
      case None =>
        prefixes.find((p, _) => p == "/" || path == p || path.startsWith(p + "/")) match
          case Some((p, h)) =>
            exchange.relativePath = if p == "/" then path else path.substring(p.length)
            h.handleRequest(exchange)
          case None => default.handleRequest(exchange)

object Handlers:
  val notFound: HttpHandler = exchange =>
    exchange.statusCode = 404
    exchange.endExchange()
