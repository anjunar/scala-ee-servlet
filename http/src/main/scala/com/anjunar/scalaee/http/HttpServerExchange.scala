package com.anjunar.scalaee.http

import java.io.{InputStream, OutputStream}
import java.nio.charset.{Charset, StandardCharsets}
import java.util.concurrent.atomic.AtomicBoolean

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.internal.{Ascii, UrlCoding}
import com.anjunar.scalaee.http.spi.ExchangeConnection

/** One request and its response (docs/ARCHITECTURE.md 5.1), after Undertow's `HttpServerExchange`.
  *
  * An exchange belongs to one execution at a time (rule 4) and is not thread-safe; code on another execution comes
  * back through `execute`. The two transitions that a completion on another thread can race with the handler's return,
  * the start of the response and the end of the exchange, are atomic, so that exactly one side commits and exactly one
  * side ends (K5, E-S5).
  */
final class HttpServerExchange private[http] (
    private[http] val connection: ExchangeConnection,
    val requestMethod: String,
    /** The path as the client sent it, without the query (Undertow's `getRequestURI`). */
    val requestURI: String,
    /** The query as sent, without `?`; empty for none. */
    val queryString: String,
    /** The path decoded and normalised (dot segments removed, 14). */
    val requestPath: String,
    val protocol: String,
    val requestHeaders: HeaderMap,
    private var scheme: String,
    options: ServerOptions,
    private[http] val errorListener: (HttpServerExchange, Throwable) => Unit
):
  /** What is left of the path for the next handler; `PathHandler` shortens it. */
  var relativePath: String = requestPath

  private var source: SocketAddress = connection.sourceAddress

  def requestScheme: String = scheme
  /** For a handler that knows better, such as one reading `X-Forwarded-Proto` from a trusted proxy (5.4). */
  def requestScheme_=(s: String): Unit = scheme = s
  def isSecure: Boolean = scheme == "https"

  def sourceAddress: SocketAddress            = source
  def sourceAddress_=(a: SocketAddress): Unit = source = a
  def destinationAddress: SocketAddress       = connection.destinationAddress

  /** The timers and the clock of the exchange's engine. A timer's task runs on the engine's timer execution: work that
    * touches the exchange goes through `execute` (rule 4).
    */
  def scheduler: com.anjunar.scalaee.http.spi.Scheduler = connection.scheduler

  def requestContentLength: Option[Long] = requestHeaders.get(Headers.ContentLength).flatMap(_.toLongOption)

  /** The host the client asked for, without the port. */
  def hostName: String =
    val h = requestHeaders.get(Headers.Host).getOrElse(destinationAddress.host)
    if h.startsWith("[") then h.substring(0, h.indexOf(']') + 1)
    else
      val c = h.lastIndexOf(':')
      if c < 0 then h else h.substring(0, c)

  private var queryCache: Map[String, Seq[String]] = null
  /** Decoded, in order of appearance per name; `+` is a space (HTML forms). */
  def queryParameters: Map[String, Seq[String]] =
    if queryCache == null then
      val b = mutable.LinkedHashMap.empty[String, mutable.ArrayBuffer[String]]
      UrlCoding.parseQuery(queryString).foreach((k, v) => b.getOrElseUpdate(k, mutable.ArrayBuffer.empty) += v)
      queryCache = b.view.mapValues(_.toSeq).toMap
    queryCache

  private var cookieCache: Map[String, String] = null
  /** The request's cookies by name; the first wins for a name sent twice (RFC 6265 5.4 orders by path length). */
  def requestCookies: Map[String, String] =
    if cookieCache == null then
      val b = mutable.LinkedHashMap.empty[String, String]
      Cookie.parseHeaders(requestHeaders.getAll(Headers.Cookie)).foreach((n, v) => if !b.contains(n) then b.update(n, v))
      cookieCache = b.toMap
    cookieCache

  def requestCookie(name: String): Option[String] = requestCookies.get(name)

  // -- the response -----------------------------------------------------------------------------------------------

  private var status                     = 200
  val responseHeaders: HeaderMap         = new HeaderMap
  private val cookies                    = mutable.LinkedHashMap.empty[String, Cookie]

  def statusCode: Int = status
  /** A final status, 200 to 599 (the parser review's F-10): a 1xx written as the final status would make the next
    * response this one's. 101 comes from [[upgrade]], 100 Continue from the engine.
    */
  def statusCode_=(code: Int): Unit =
    if started.get then throw new IllegalStateException("the status cannot change after the response started")
    if code < 200 || code > 599 then throw new IllegalArgumentException(s"illegal status code $code")
    status = code

  /** The response's cookies in the order they were set. */
  def responseCookies: Seq[Cookie] = cookies.valuesIterator.toSeq

  /** Sets a cookie of the response; one with the same name is replaced. Throws once the response has started (5.1,
    * rule 3), as headers do.
    */
  def setResponseCookie(cookie: Cookie): Unit =
    checkNotStarted()
    cookies.update(cookie.name, cookie)

  def removeResponseCookie(name: String): Option[Cookie] =
    checkNotStarted()
    cookies.remove(name)

  def responseCookie(name: String): Option[Cookie] = cookies.get(name)

  private def checkNotStarted(): Unit =
    if started.get then throw new IllegalStateException("the response has started: its headers are final")

  // -- state --------------------------------------------------------------------------------------------------------

  private val committing                = new AtomicBoolean(false)
  private val started                   = new AtomicBoolean(false)
  private val complete                  = new AtomicBoolean(false)
  private var gone                      = false
  private var dispatched                = false
  private var resumed                   = false
  private var dispatchTask: HttpHandler = null
  private var bodyStarted               = false
  private var blocking: BlockingExchange = null
  private val commitListeners           = mutable.ArrayBuffer.empty[HttpServerExchange => Unit]
  private val completeListeners         = mutable.ArrayBuffer.empty[HttpServerExchange => Unit]
  private val attachments               = mutable.HashMap.empty[AttachmentKey[?], Any]
  private var transform: BodyTransform   = null
  private var transforming               = false
  private var sent                       = 0L
  private var bodyless                   = false

  /** The largest request body the receiver and the input stream accept (5.3); from `ServerOptions.MaxEntitySize`. A
    * handler sets it for the requests it passes on, raised or lowered; the servlet container keeps a limit set so
    * (8.7).
    */
  var maxEntitySize: Long = options(ServerOptions.MaxEntitySize)

  /** A handler set `maxEntitySize` to other than the server's `MaxEntitySize`: the servlet container then keeps it, where
    * it otherwise applies the smaller of its deployment's and the server's (A-S1).
    */
  private[scalaee] def maxEntitySizeSet: Boolean = maxEntitySize != options(ServerOptions.MaxEntitySize)

  def isResponseStarted: Boolean = started.get
  def isComplete: Boolean        = complete.get
  /** The client went away before the response ended (XR-RS1 point 10): the engine saw its connection close while the
    * exchange was open after the root handler. The exchange is then complete, its connection closed, and the
    * completion listeners have run or are running; nothing was reported to the error listener.
    */
  def isClientGone: Boolean      = gone
  def isDispatched: Boolean      = dispatched
  /** Reads or writes with callbacks are under way: they keep the exchange open when the handler returns (rule 1). */
  def isResumed: Boolean         = resumed
  def isRequestBodyStarted: Boolean = bodyStarted
  def canBlock: Boolean          = connection.canBlock
  def isBlocking: Boolean        = blocking != null

  /** The bytes of the response body handed to the engine so far, after a transformation such as gzip: what an access
    * log writes (1.1, the Anjunar stack audit's A-S3; Undertow's `getResponseBytesSent`). Neither the head nor the
    * chunked framing; 0 for a response that has no body on the wire (to `HEAD`, 1xx, 204, 304) and for an upgrade.
    */
  def responseBytesSent: Long = sent

  def requestReceiver: Receiver = new Receiver(this)
  def responseSender: Sender    = new Sender(this)

  /** Runs before the head is written, in reverse order of registration; may still change status, headers and cookies. */
  def addResponseCommitListener(listener: HttpServerExchange => Unit): Unit = commitListeners += listener

  /** Runs when the exchange has ended, in reverse order of registration, as in Undertow. */
  def addExchangeCompleteListener(listener: HttpServerExchange => Unit): Unit = completeListeners += listener

  /** Sets the transformation of the response body (5.4: `EncodingHandler`), before the response starts. At the commit
    * it decides whether it applies; if it does, every part of the body passes through it. One per exchange: a second
    * replaces the first.
    */
  def setResponseTransform(t: BodyTransform): Unit =
    checkNotStarted()
    transform = t

  def getAttachment[T](key: AttachmentKey[T]): Option[T] = attachments.get(key).map(_.asInstanceOf[T])
  def putAttachment[T](key: AttachmentKey[T], value: T): Option[T] = attachments.put(key, value).map(_.asInstanceOf[T])
  def removeAttachment[T](key: AttachmentKey[T]): Option[T] = attachments.remove(key).map(_.asInstanceOf[T])

  // -- control ------------------------------------------------------------------------------------------------------

  /** The exchange stays open when the handler returns; its new owner ends it (rule 2). */
  def dispatch(): Unit = dispatched = true

  /** Runs `handler` after the current one has returned, on the same execution (Undertow's
    * `dispatch(SameThreadExecutor.INSTANCE, handler)`, K5). As there, the exchange ends when `handler` returns unless it
    * dispatches again; Undertow's dispatch of a `Runnable`, which leaves the exchange open, is
    * `dispatch { e => e.dispatch(); task }` (S7's pilot, `docs/guide.md` 9).
    */
  def dispatch(handler: HttpHandler): Unit =
    dispatched = true
    dispatchTask = handler

  /** Runs `body` later on the exchange's execution (rule 4, 7.5): the way back from a `Future`'s callback or another
    * thread. An exception fails the exchange (rule 5).
    */
  def execute(body: => Unit): Unit = connection.execute(() => guard(body))

  /** An `ExecutionContext` that runs on the exchange's execution, for `Future` combinators (5.3). */
  def executionContext: ExecutionContext = new ExecutionContext:
    def execute(runnable: Runnable): Unit   = HttpServerExchange.this.execute(runnable.run())
    def reportFailure(cause: Throwable): Unit = errorListener(HttpServerExchange.this, cause)

  /** Answers 101 and hands the connection to `listener` (10.5). Only a request that asked for `protocol` is switched
    * (RFC 9110 7.8; the parser review's F-9): an HTTP/1.1 request whose `Upgrade` lists the protocol and whose
    * `Connection` has the `upgrade` option, without content, which would otherwise reach the new protocol as its data,
    * and without `Expect: 100-continue`, which would need a 100 before the 101. Anything else throws an
    * `HttpStatusException` with 400 and is not switched.
    */
  def upgrade(protocol: String)(listener: UpgradedConnection => Unit): Unit =
    def refuse(why: String): Nothing = throw new HttpStatusException(StatusCodes.BadRequest, s"no upgrade: $why")
    if this.protocol != "HTTP/1.1" then refuse("an HTTP/1.0 request")
    val asked = Ascii.list(requestHeaders.valuesOf(Headers.Upgrade) match { case null => Nil; case v => v })
    if !asked.exists(p => Ascii.equalsIgnoreCase(p, protocol)) then refuse(s"the client did not ask for '$protocol'")
    val options = Ascii.list(requestHeaders.valuesOf(Headers.Connection) match { case null => Nil; case v => v })
    if !options.exists(o => Ascii.equalsIgnoreCase(o, "upgrade")) then refuse("Connection has no upgrade option")
    if requestHeaders.contains(Headers.TransferEncoding) || requestContentLength.exists(_ != 0L) then
      refuse("the request has content")
    // RFC 9110 7.8 asks for a 100 before the 101; this server does not switch such a request.
    val expects = Ascii.list(requestHeaders.valuesOf(Headers.Expect) match { case null => Nil; case v => v })
    if expects.exists(e => Ascii.equalsIgnoreCase(e, "100-continue")) then refuse("the request expects 100 Continue")
    if started.get then throw new IllegalStateException("the status cannot change after the response started")
    status = StatusCodes.SwitchingProtocols
    responseHeaders.put(Headers.Upgrade, protocol)
    responseHeaders.put(Headers.Connection, "Upgrade")
    commit(scala.None, upgrade = true)
    complete.set(true)
    connection.upgrade(listener)
    completed()

  /** Rule 1: sends a response without a body if none was started, lets the engine drain or close, runs the completion
    * listeners. Ending twice does nothing. Where the handler took the streams, they are closed first, which sends what
    * is buffered.
    */
  def endExchange(): Unit =
    if blocking != null && !blocking.isClosed then blocking.outputStream.close()
    else if complete.compareAndSet(false, true) then
      try
        if !started.get then commit(Some(0L))
        if transforming then
          val tail = transform.end()
          transforming = false
          if tail.length > 0 then
            counted(tail.length)
            connection.writeBody(tail, () => connection.finish(), t => abortConnection(t))
          else connection.finish()
        else connection.finish()
      catch case NonFatal(t) => abortConnection(t)
      completed()

  /** The completion listeners, in reverse order, once the exchange is complete: ended, aborted or upgraded. */
  private def completed(): Unit =
    var i = completeListeners.length - 1
    while i >= 0 do
      try completeListeners(i)(this)
      catch case NonFatal(t) => errorListener(this, t)
      i -= 1

  /** Starts the blocking streams of 7.2. Throws where the platform cannot block (7.3). */
  def startBlocking(): BlockingExchange =
    if !canBlock then
      throw new IllegalStateException("this platform cannot block: use the receiver and the sender (5.3), or contract B of 7.3")
    if blocking == null then
      markBodyStarted()
      blocking = new BlockingExchange(this)
    blocking

  override def toString: String = s"HttpServerExchange($requestMethod $requestURI)"

  // -- used by the core ---------------------------------------------------------------------------------------------

  private[http] def guard(body: => Unit): Unit =
    try body
    catch case NonFatal(t) => fail(t)

  private[http] def beginCall(): Unit =
    dispatched = false
    dispatchTask = null

  private[http] def takeDispatchTask(): HttpHandler =
    val t = dispatchTask
    dispatchTask = null
    t

  private[http] def markResumed(): Unit = resumed = true

  private[http] def markBodyStarted(): Unit =
    if bodyStarted then throw new IllegalStateException("the request body is already being read")
    bodyStarted = true

  /** A part of the body, through the transformation when one applies. */
  private[http] def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    if !transforming then
      counted(bytes.length)
      connection.writeBody(bytes, done, error)
    else
      val out = transform.part(bytes)
      if out.length == 0 then done()
      else
        counted(out.length)
        connection.writeBody(out, done, error)

  /** Counts body bytes as they are handed to the engine, on the exchange's execution (5.1, rule 4). */
  private def counted(n: Long): Unit = if !bodyless then sent += n

  private[http] def writeResource(resource: Resource, offset: Long, length: Long, done: () => Unit, error: Throwable => Unit): Unit =
    if !transforming then
      counted(length)
      connection.writeResource(resource, offset, length, done, error)
    else
      // In pieces, each read once the one before has left, so that a response costs a piece of memory and not the whole
      // resource. A loop rather than one call inside the other: where the engine writes before it returns, a large file
      // would be as many calls deep as it has pieces. Counted, since a resource may answer on another thread.
      val piece = 64L * 1024
      val end   = offset + length
      val steps = new java.util.concurrent.atomic.AtomicInteger()
      var at    = offset
      def next(): Unit =
        if steps.getAndIncrement() == 0 then
          var going = true
          while going do
            if at >= end then done()
            else
              resource.read(at, math.min(piece, end - at), bytes =>
                if bytes.length == 0 then error(new java.io.EOFException(s"${resource.path} ended at $at, before $end bytes"))
                else
                  at += bytes.length
                  writeBody(bytes, () => next(), error)
              , error)
            going = steps.decrementAndGet() != 0
      next()

  /** The response's `Content-Length` as the application set it: 1 to 18 digits, or the commit fails (F-10), so that a
    * length such as `-1` never frames a response.
    */
  private[http] def declaredLength: Option[Long] = responseHeaders.get(Headers.ContentLength).map { v =>
    if v.isEmpty || v.length > 18 || !v.forall(Ascii.isDigit) then
      throw new IllegalStateException(s"malformed Content-Length '$v' in the response")
    v.toLong
  }

  /** Commits the head once: commit listeners in reverse order (rule 3), then `Date` if absent, then the head. A commit
    * listener that throws is reported and the commit goes on: the response is already being decided.
    */
  private[http] def commit(contentLength: Option[Long], upgrade: Boolean = false): Unit =
    // A malformed length fails here, before the commit begins, so that the exchange can still answer 500 (F-10); one a
    // commit listener sets fails inside it, and the connection closes.
    if contentLength.isEmpty && !upgrade && !committing.get then declaredLength
    if committing.compareAndSet(false, true) then
      var i = commitListeners.length - 1
      while i >= 0 do
        try commitListeners(i)(this)
        catch case NonFatal(t) => errorListener(this, t)
        i -= 1
      val declared0 = if upgrade then scala.None else contentLength.orElse(declaredLength)
      transforming = transform != null && !upgrade && transform.begin(this, declared0)
      bodyless = upgrade || requestMethod == Methods.Head || status < 200 || status == 204 || status == 304
      if !responseHeaders.contains(Headers.Date) then
        responseHeaders.put(Headers.Date, HttpDate.current(connection.scheduler.now()))
      // A transformed body has a length nobody knows in advance: chunked.
      val length = if transforming then scala.None else declared0
      // A list builder: its result is the list itself, without the copy an array buffer's `toSeq` makes (B-S3).
      val head = mutable.ListBuffer.empty[(String, String)]
      responseHeaders.foreach { (n, v) =>
        if !Ascii.equalsIgnoreCase(n, Headers.ContentLength) && !Ascii.equalsIgnoreCase(n, Headers.TransferEncoding) then head += n -> v
      }
      if cookies.nonEmpty then cookies.valuesIterator.foreach(c => head += Headers.SetCookie -> c.render)
      started.set(true)
      responseHeaders.freeze("the response has started: its headers are final")
      connection.writeHead(status, head.toList, length)

  /** Reports `t` to the server's error listener without changing the exchange: for a layer above the core that
    * answers a failure itself (the servlet container's error pages, 8.7).
    */
  def reportError(t: Throwable): Unit = errorListener(this, t)

  /** Rule 5: the status of an `HttpStatusException` (413 for the entity limit) or 500 if the response has not
    * started; otherwise the connection is closed. Always reported to the error listener. Public for the layers above
    * the core (the servlet container fails an exchange whose response broke after its start).
    */
  def fail(t: Throwable): Unit =
    errorListener(this, t)
    if complete.get then ()
    else if !started.get && !committing.get then
      status = t match
        case s: HttpStatusException => s.status
        case _                      => StatusCodes.InternalServerError
      responseHeaders.clear()
      cookies.clear()
      if blocking != null then blocking.discard()
      endExchange()
    else abortQuietly(t)

  /** The engine saw the client go away (`ExchangeConnection.watchClient`): the exchange ends as aborted, with
    * `isClientGone` set before the completion listeners run. Not a failure of the server: not reported.
    */
  private[http] def clientGone(): Unit =
    if !complete.get then
      gone = true
      abortQuietly(new ClientAbortException("the client closed the connection before the response ended"))

  /** Ends the exchange by closing its connection; the completion listeners run as for an exchange that ended. */
  private def abortQuietly(t: Throwable): Unit =
    if complete.compareAndSet(false, true) then
      abortConnection(t)
      completed()

  private def abortConnection(t: Throwable): Unit =
    try connection.abort(t)
    catch case NonFatal(e) => errorListener(this, e)

/** The callbacks of 5.3, which never block. A callback runs on the exchange's execution; one that throws fails the
  * exchange (5.1, rule 5).
  */
final class Receiver private[http] (exchange: HttpServerExchange):
  /** After an error callback the exchange must still be answered: if the callback did not end or dispatch it, the
    * failure decides (413 for the limit, 400 for a broken body).
    */
  private def failed(t: Throwable, error: Throwable => Unit): Unit =
    exchange.guard(error(t))
    if !exchange.isComplete && !exchange.isDispatched then exchange.fail(t)

  /** The whole body. Refused with 413 before buffering more than `maxEntitySize` (5.3). */
  def receiveFullBytes(callback: Array[Byte] => Unit, error: Throwable => Unit): Unit =
    val limit = exchange.maxEntitySize
    exchange.markBodyStarted()
    exchange.markResumed()
    val declared = exchange.requestContentLength
    if declared.exists(_ > limit) then failed(new RequestTooBigException(limit), error)
    else exchange.connection.readFully(declared, limit, bytes => exchange.guard(callback(bytes)), t => failed(t, error))

  def receiveFullString(callback: String => Unit, error: Throwable => Unit, charset: Charset = StandardCharsets.UTF_8): Unit =
    receiveFullBytes(b => callback(new String(b, charset)), error)

  /** The whole body as a `Future`; it completes on the exchange's execution. */
  def receiveFullBytes(): Future[Array[Byte]] =
    val p = Promise[Array[Byte]]()
    receiveFullBytes(b => p.success(b), t => { p.failure(t); () })
    p.future

  def receiveFullString(charset: Charset): Future[String] =
    val p = Promise[String]()
    receiveFullString(s => p.success(s), t => { p.failure(t); () }, charset)
    p.future

  /** The body in parts as they arrive; `last` is true once, with an empty array. `pause` and `resume` apply. */
  def receivePartialBytes(callback: (Array[Byte], Boolean) => Unit, error: Throwable => Unit): Unit =
    val limit = exchange.maxEntitySize
    exchange.markBodyStarted()
    exchange.markResumed()
    if exchange.requestContentLength.exists(_ > limit) then failed(new RequestTooBigException(limit), error)
    else
      var seen = 0L
      var over = false
      exchange.connection.startBody(
        chunk =>
          if !over then
            seen += chunk.length
            if seen > limit then
              over = true
              exchange.connection.pauseBody()
              failed(new RequestTooBigException(limit), error)
            else exchange.guard(callback(chunk, false))
        ,
        () => if !over then exchange.guard(callback(Array.emptyByteArray, true)),
        t => if !over then failed(t, error)
      )

  def pause(): Unit  = exchange.connection.pauseBody()
  def resume(): Unit = exchange.connection.resumeBody()

/** Writes the body without blocking (5.3). */
final class Sender private[http] (exchange: HttpServerExchange):
  /** Sends `text` and ends the exchange (Undertow's `send(String)`, K18). */
  def send(text: String, charset: Charset = StandardCharsets.UTF_8): Unit = send(Sender.encode(text, charset))

  /** Sends `bytes` and ends the exchange. If nothing was sent yet the response gets a `Content-Length`. */
  def send(bytes: Array[Byte]): Unit =
    exchange.markResumed()
    if !exchange.isResponseStarted then exchange.commit(Some(bytes.length.toLong))
    if bytes.length == 0 then exchange.endExchange()
    else exchange.writeBody(bytes, () => exchange.endExchange(), t => exchange.fail(t))

  /** Sends a part; `whenWritten` runs when it has left (Node.js: `drain`). The caller ends the exchange. */
  def send(bytes: Array[Byte], whenWritten: () => Unit, error: Throwable => Unit): Unit =
    exchange.markResumed()
    exchange.commit(exchange.declaredLength)
    exchange.writeBody(bytes, () => exchange.guard(whenWritten()), t => exchange.guard(error(t)))

  /** Where the platform can block (`canBlock`, 7.2): sends a part and waits until it has left; a failed write throws.
    * Contract A of 7.3 writes through this. The caller ends the exchange.
    */
  def sendAndWait(bytes: Array[Byte]): Unit =
    if !exchange.canBlock then throw new IllegalStateException("this platform cannot block: use send with callbacks (5.3)")
    exchange.connection.block((done, error) => send(bytes, done, error))

  /** Sends a resource whole and ends the exchange, by the engine's fastest path (6.5). */
  def send(resource: Resource): Unit = send(resource, 0L, resource.contentLength)

  /** Sends `length` bytes of `resource` from `offset` and ends the exchange (a range, 5.4). */
  def send(resource: Resource, offset: Long, length: Long): Unit =
    exchange.markResumed()
    if !exchange.isResponseStarted then exchange.commit(Some(length))
    if length == 0 then exchange.endExchange()
    else exchange.writeResource(resource, offset, length, () => exchange.endExchange(), t => exchange.fail(t))

  /** Ends the exchange (what was sent is the body). */
  def close(): Unit = exchange.endExchange()

/** The streams of 7.2, where the platform can block. The output is buffered up to 16 kB: a response that fits is sent
  * with a `Content-Length` at the end, a larger one in parts as the buffer fills; `flush` writes through and waits
  * until the bytes have left.
  */
final class BlockingExchange private[http] (exchange: HttpServerExchange):
  private var closed = false
  private[http] def isClosed: Boolean = closed

  val inputStream: InputStream =
    val raw   = exchange.connection.blockingInput()
    val limit = exchange.maxEntitySize
    if exchange.requestContentLength.exists(_ > limit) then
      new InputStream:
        def read(): Int = throw new RequestTooBigException(limit)
    else
      new InputStream:
        private var count = 0L
        private def counted(n: Int): Int =
          if n > 0 then
            count += n
            if count > limit then throw new RequestTooBigException(limit)
          n
        def read(): Int =
          val b = raw.read()
          if b >= 0 then counted(1)
          b
        override def read(b: Array[Byte], off: Int, len: Int): Int = counted(raw.read(b, off, len))
        override def available(): Int                              = raw.available()

  private val Size   = 16 * 1024
  private var buffer = new Array[Byte](Size)
  private var filled = 0

  private def writeOut(): Unit =
    if filled > 0 then
      val bytes = java.util.Arrays.copyOf(buffer, filled)
      filled = 0
      exchange.connection.block((done, error) => exchange.responseSender.send(bytes, done, error))

  private[http] def discard(): Unit = filled = 0

  val outputStream: OutputStream = new OutputStream:
    private def check(): Unit = if closed then throw new java.io.IOException("the output stream is closed")
    def write(b: Int): Unit =
      check()
      if filled == buffer.length then writeOut()
      buffer(filled) = b.toByte
      filled += 1
    override def write(b: Array[Byte], off: Int, len: Int): Unit =
      check()
      if filled + len <= buffer.length then
        System.arraycopy(b, off, buffer, filled, len)
        filled += len
      else
        writeOut()
        if len <= buffer.length then
          System.arraycopy(b, off, buffer, 0, len)
          filled = len
        else
          val bytes = java.util.Arrays.copyOfRange(b, off, off + len)
          exchange.connection.block((done, error) => exchange.responseSender.send(bytes, done, error))
    override def flush(): Unit =
      check()
      writeOut()
    override def close(): Unit =
      if !closed then
        closed = true
        if !exchange.isResponseStarted then
          val bytes = java.util.Arrays.copyOf(buffer, filled)
          filled = 0
          buffer = Array.emptyByteArray
          exchange.commit(Some(bytes.length.toLong))
          if bytes.nonEmpty then exchange.connection.block((done, error) => exchange.writeBody(bytes, done, error))
          exchange.endExchange()
        else
          writeOut()
          exchange.endExchange()

private[http] object Sender:
  /** `text.getBytes(charset)`, with ASCII text in an ASCII-compatible charset copied by hand: Scala.js encodes through a
    * `CharsetEncoder` and its buffers for every call (B-S3).
    */
  def encode(text: String, charset: Charset): Array[Byte] =
    val ascii = charset == StandardCharsets.UTF_8 || charset == StandardCharsets.ISO_8859_1 || charset == StandardCharsets.US_ASCII
    val n     = text.length
    var i     = 0
    if ascii then while i < n && text.charAt(i) < 0x80 do i += 1
    if !ascii || i < n then text.getBytes(charset)
    else
      val out = new Array[Byte](n)
      i = 0
      while i < n do
        out(i) = text.charAt(i).toByte
        i += 1
      out
