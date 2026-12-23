package com.anjunar.scalaee.http.internal.jvm

import java.io.{EOFException, InputStream}
import java.net.{InetSocketAddress, ServerSocket, Socket, SocketTimeoutException}
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.{Path, StandardOpenOption}
import java.util.concurrent.{ConcurrentHashMap, Executors, LinkedBlockingQueue, ScheduledExecutorService, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.{SSLServerSocket, SSLSocket}

import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.internal.{Ascii, Connectors, Framing, HeadChecks, RequestTarget, RequestTimeoutException}
import com.anjunar.scalaee.http.spi.*

/** The JVM's timers: one daemon platform thread; the clock is the system's. */
final class JvmScheduler extends Scheduler:
  private val executor = new java.util.concurrent.ScheduledThreadPoolExecutor(1, { (r: Runnable) =>
    val t = new Thread(r, "scala-ee-http-timer")
    t.setDaemon(true)
    t
  })
  // A cancelled timer leaves the queue at once, not at its deadline.
  executor.setRemoveOnCancelPolicy(true)
  def now(): Long = System.currentTimeMillis()
  def schedule(delayMillis: Long)(task: () => Unit): Cancellable =
    val f = executor.schedule((() => try task() catch case NonFatal(_) => ()): Runnable, delayMillis, TimeUnit.MILLISECONDS)
    () => { f.cancel(false); () }

/** The threads that read connections: virtual ones, but on Windows platform threads. Windows does not always tell the JDK
  * that a socket can be written again while a virtual thread waits to read from it, and a virtual thread that waits to
  * write then waits for ever (JDK-8334574, open in JDK 25). One of the two on a platform thread is enough, and the
  * engine cannot choose who writes: a handler may write on any thread. What a platform thread does there while it waits
  * on a socket: closing the socket wakes it, shutting the socket's input or output on another thread does not.
  */
private object ReadingThreads:
  val virtual: Boolean = !System.getProperty("os.name", "").startsWith("Windows")

  /** The thread that runs `task`, or null if the system has none left. */
  def start(name: String)(task: => Unit): Thread =
    // A daemon as every virtual thread is, whatever thread starts it.
    val threads = if virtual then Thread.ofVirtual() else Thread.ofPlatform().daemon()
    try threads.name(name).start(() => task)
    catch case _: OutOfMemoryError if !virtual => null

/** The JVM's engine (docs/ARCHITECTURE.md 6.2): `ServerSocket` and `Socket`, a platform thread that accepts per
  * listener, a virtual thread per connection (on Windows a platform thread, `ReadingThreads`) that reads a request, runs
  * the handler chain, writes the response and loops. HTTP/1.1 as RFC 9112 defines it, strictly where the RFC lets a
  * recipient choose (14). Ported from S0's experiment 2 onto the seam of `scala-ee-http`.
  */
final class JvmEngine extends Engine:
  val scheduler: Scheduler                  = new JvmScheduler
  @volatile private[jvm] var running        = false
  @volatile private[jvm] var config: EngineConfig = null
  private var sockets: Seq[ServerSocket]    = Nil
  private var acceptors: Seq[Thread]        = Nil
  private[jvm] val connections              = ConcurrentHashMap.newKeySet[ConnectionLoop]()
  private[jvm] val activeExchanges          = new AtomicInteger

  def start(c: EngineConfig): Future[Seq[ListenerInfo]] =
    try
      config = c
      sockets = c.listeners.map { l =>
        val s = l.tls match
          case None => new ServerSocket()
          case Some(tls) =>
            val ss = JvmTls.context(tls).getServerSocketFactory.createServerSocket().asInstanceOf[SSLServerSocket]
            val p  = ss.getSSLParameters
            p.setApplicationProtocols(Array("http/1.1"))
            ss.setSSLParameters(p)
            ss
        s.setReuseAddress(true)
        s.bind(new InetSocketAddress(l.host, l.port), 1024)
        s
      }
      running = true
      val writeTimeout = c.options(ServerOptions.WriteTimeout)
      if writeTimeout > 0 then watchWrites(writeTimeout)
      // Platform threads, so that a program whose main returns keeps running while the server does (5.5).
      acceptors = sockets.map(s => Thread.ofPlatform().name(s"scala-ee-http-accept-${s.getLocalPort}").start(() => acceptLoop(s)))
      Future.successful(sockets.map { s =>
        val a = s.getLocalSocketAddress.asInstanceOf[InetSocketAddress]
        ListenerInfo(if s.isInstanceOf[SSLServerSocket] then "https" else "http", SocketAddress(a.getAddress.getHostAddress, a.getPort))
      })
    catch case NonFatal(t) => Future.failed(t)

  private def acceptLoop(listening: ServerSocket): Unit =
    // ServerOptions.MaxConnections, per listener as Node's `server.maxConnections` (F-11): one more is closed at once.
    val max  = config.options(ServerOptions.MaxConnections)
    val open = new AtomicInteger
    while running do
      try
        val s = listening.accept()
        if max > 0 && open.get >= max then
          try s.close() catch case NonFatal(_) => ()
        else
          open.incrementAndGet()
          val loop = new ConnectionLoop(s, this)
          connections.add(loop)
          if ReadingThreads.start("scala-ee-http-connection")(try loop.run() finally open.decrementAndGet()) == null then
            // As one more than MaxConnections: closed at once, and the next one is accepted.
            open.decrementAndGet()
            connections.remove(loop)
            loop.closeQuietly()
      catch case NonFatal(_) => ()

  /** Stops accepting, closes idle connections at once and waits up to the shutdown timeout for running exchanges. */
  def stop(): Future[Unit] =
    val p = Promise[Unit]()
    running = false
    // A thread that keeps the JVM alive until the server stopped, started before the listening sockets close: their
    // accepting threads may be the last that do, and once they end the JVM exits. Not a daemon, explicitly: a thread
    // inherits that from its creator, and `stop` called by a handler runs on a virtual thread, which always is one.
    // Before, the JVM could exit at once, without waiting for the running exchanges (found with F-AS10's shutdown hook).
    Thread.ofPlatform().daemon(false).name("scala-ee-http-stop").start { () =>
      sockets.foreach(s => try s.close() catch case NonFatal(_) => ())
      connections.forEach(c => if !c.busy then c.closeQuietly())
      // Upgraded connections with a shutdown hook say goodbye and are waited for with the running exchanges (F-AS10).
      connections.forEach(c => { c.shutdown(); () })
      val until = System.nanoTime() + config.options(ServerOptions.ShutdownTimeout) * 1000000L
      def waiting = activeExchanges.get > 0 || connections.stream().anyMatch(_.awaited)
      while waiting && System.nanoTime() < until do Thread.sleep(5)
      connections.forEach(_.closeQuietly())
      acceptors.foreach(_.join(5000))
      p.success(())
    }
    p.future

  def openConnections: Int = connections.size

  /** `ServerOptions.WriteTimeout`'s watchdog (A-S2): one timer for all connections, none per write. Every quarter of
    * the time-out, at most every second, it closes the connections whose write has waited longer; it ends when the
    * server stopped and its connections are closed.
    */
  private def watchWrites(timeout: Int): Unit =
    val period = math.max(10, math.min(1000, timeout / 4)).toLong
    def round(): Unit =
      if running || !connections.isEmpty then
        val now = System.nanoTime()
        connections.forEach(_.expireWrite(now, timeout))
        val _ = scheduler.schedule(period)(() => round())
    val _ = scheduler.schedule(period)(() => round())

private object Connections:
  /** Milliseconds a connection waits idle with its buffers before it gives them up. */
  val IdleRelease = 1000
  /** Milliseconds a client watcher (XR-RS1 point 10) reads at a time before it looks whether the exchange ended: what the
    * connection may wait after an open exchange ended before it reads the next request, if none came.
    */
  val WatchPoll = 100
  /** Milliseconds an upgraded connection without an idle time-out reads at a time where nothing but its end wakes the
    * thread that reads (`ReadingThreads` on Windows), before it looks whether it has one meanwhile.
    */
  val IdleLook = 1000
  /** Milliseconds an upgraded connection that this side closed keeps reading and dropping what the client still sends
    * (F-AS10), so that closing does not reset what the client has not read yet.
    */
  val RawLinger = 1000
  /** A closing connection keeps reading and dropping what the client still sends (a lingering close, as nginx's): until
    * the client ends, nothing came for `LingerIdle` milliseconds, or `LingerTotal` passed. A close with unread input
    * resets the connection, and a client that is still sending a body the server refused (413) then loses the answer
    * it has not read yet (the Anjunar stack audit's A-S4). Until 1.1 it stopped after 256 KiB or 200 ms.
    */
  val LingerIdle  = 2000
  val LingerTotal = 10000
  /** The pieces a write goes out in under `ServerOptions.WriteTimeout` (A-S2): each may wait for the client that long. */
  val WritePiece = 64 * 1024

/** The socket's output under `ServerOptions.WriteTimeout` (A-S2): when the write under way began, for the engine's
  * watchdog, and a long write cut into pieces of `Connections.WritePiece`, each timed on its own. A write ended by the
  * watchdog, and every one after it, fails with a `WriteTimeoutException`.
  */
private final class TimedOutput(out: java.io.OutputStream, timeout: Int) extends java.io.OutputStream:
  /** `System.nanoTime()` when the write under way began, never 0; 0 while none is. */
  @volatile var since: Long      = 0L
  @volatile var expired: Boolean = false

  private inline def timed(inline write: Unit): Unit =
    if expired then throw new WriteTimeoutException(timeout)
    since = System.nanoTime() | 1L
    try write
    catch case _: java.io.IOException if expired => throw new WriteTimeoutException(timeout)
    finally since = 0L

  def write(b: Int): Unit = timed(out.write(b))
  override def write(b: Array[Byte], off: Int, len: Int): Unit =
    var at  = off
    val end = off + len
    while at < end do
      val n = math.min(end - at, Connections.WritePiece)
      timed(out.write(b, at, n))
      at += n
  override def flush(): Unit = timed(out.flush())
  override def close(): Unit = out.close()

/** The connection's output, buffered as `BufferedOutputStream` is, with a buffer that an idle connection gives up
  * (B-S6). Written under the connection's write lock.
  */
private final class Output(out: java.io.OutputStream) extends java.io.OutputStream:
  private var buf: Array[Byte] = null
  private var count            = 0

  private def buffer(): Array[Byte] =
    if buf == null then buf = new Array[Byte](16 * 1024)
    buf

  private def flushBuffer(): Unit =
    if count > 0 then
      out.write(buf, 0, count)
      count = 0

  def write(b: Int): Unit =
    val a = buffer()
    if count == a.length then flushBuffer()
    a(count) = b.toByte
    count += 1

  override def write(b: Array[Byte], off: Int, len: Int): Unit =
    val a = buffer()
    if len >= a.length then
      flushBuffer()
      out.write(b, off, len)
    else
      if len > a.length - count then flushBuffer()
      System.arraycopy(b, off, a, count, len)
      count += len

  override def flush(): Unit =
    flushBuffer()
    out.flush()

  override def close(): Unit = out.close()

  /** Drops the buffer when it is empty. */
  def release(): Unit = if count == 0 then buf = null

/** The connection's input with its own buffer: the parser reads lines from it, the body decoders bytes. */
private final class Input(in: InputStream, socket: Socket):
  private var buf = new Array[Byte](16 * 1024)
  private var pos = 0
  private var lim = 0
  /** `System.nanoTime` by which the head must have arrived; 0 for none. */
  var deadline: Long = 0L

  /** Drops the buffer of a connection that waits idle, when nothing is buffered (B-S6): it is allocated again by the
    * first byte that comes.
    */
  def release(): Unit = if pos == lim then buf = null

  /** Waits for the first byte without a buffer of 16 KiB, after `release`. */
  def awaitFirst(): Boolean =
    if pos < lim || buf != null then awaitData()
    else
      val one = new Array[Byte](1)
      val n   = in.read(one, 0, 1)
      if n <= 0 then false
      else
        buf = new Array[Byte](16 * 1024)
        buf(0) = one(0)
        pos = 0
        lim = 1
        true

  private def fill(): Boolean =
    if deadline != 0L then
      val left = (deadline - System.nanoTime()) / 1000000L
      if left <= 0 then throw new SocketTimeoutException("the head did not arrive in time")
      socket.setSoTimeout(left.toInt.max(1))
    if buf == null then buf = new Array[Byte](16 * 1024)
    val n = in.read(buf, 0, buf.length)
    if n <= 0 then false
    else
      pos = 0
      lim = n
      true

  def hasBuffered: Boolean = pos < lim
  def awaitData(): Boolean = pos < lim || fill()

  def read(): Int =
    if pos == lim && !fill() then -1
    else
      val b = buf(pos) & 0xff
      pos += 1
      b

  def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if pos == lim && !fill() then -1
    else
      val n = math.min(len, lim - pos)
      System.arraycopy(buf, pos, b, off, n)
      pos += n
      n

  /** One line ending in CRLF, as ISO-8859-1 without its CRLF; null at the end of the stream before its first byte. A
    * bare LF or a CR without LF is refused with 400, more than `max` bytes with `tooLong`.
    */
  def readLine(max: Int, tooLong: Int): String =
    val sb             = new java.lang.StringBuilder(64)
    var result: String = null
    var first          = true
    var done           = false
    while !done do
      val c = read()
      if c < 0 then
        if first then done = true
        else throw new EOFException("the connection ended inside a line")
      else
        first = false
        if c == '\r' then
          if read() != '\n' then throw new HttpStatusException(400, "CR without LF")
          result = sb.toString
          done = true
        else if c == '\n' then throw new HttpStatusException(400, "bare LF")
        else if sb.length >= max then throw new HttpStatusException(tooLong, "line too long")
        else sb.append(c.toChar)
    result

private final case class Head(method: String, target: RequestTarget, headers: HeaderMap, framing: Framing):
  def hasBody: Boolean = framing.hasBody

/** The lines of RFC 9112's request head, strict (14); the checks that do not depend on the lines are `HeadChecks`,
  * shared with Node's engine. Every refusal is an `HttpStatusException` with its status.
  */
private object Parser:
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)

  def head(input: Input, o: ServerOptions): Head =
    val maxLine = o(ServerOptions.MaxRequestLine)
    var line    = input.readLine(maxLine, 414)
    var empties = 0
    // RFC 9112 2.2: a server SHOULD ignore at least one empty line before the request line.
    while line != null && line.isEmpty do
      empties += 1
      if empties > 4 then bad("empty lines before the request line")
      line = input.readLine(maxLine, 414)
    if line == null then null
    else
      val sp1 = line.indexOf(' ')
      val sp2 = if sp1 < 0 then -1 else line.indexOf(' ', sp1 + 1)
      if sp1 <= 0 || sp2 < 0 || line.indexOf(' ', sp2 + 1) >= 0 then bad("malformed request line")
      val method  = line.substring(0, sp1)
      val target  = line.substring(sp1 + 1, sp2)
      val version = HeadChecks.version(line.substring(sp2 + 1))
      if target.isEmpty then bad("empty request target")
      val headers = fields(input, o(ServerOptions.MaxHeaderSize), o(ServerOptions.MaxHeaders), 431)
      val framing = HeadChecks.check(method, version, headers, o(ServerOptions.MaxHeaders))
      Head(method, RequestTarget.parse(method, target, headers.get(Headers.Host), o(ServerOptions.AllowEncodedSlash)), headers, framing)

  /** Header or trailer fields: name, colon, optional white space, value; no folding, no control characters. */
  def fields(input: Input, maxBytes: Int, maxCount: Int, tooLarge: Int): HeaderMap =
    val headers = new HeaderMap
    var total   = 0
    var count   = 0
    var done    = false
    while !done do
      val l = input.readLine(maxBytes, tooLarge)
      if l == null then throw new EOFException("the connection ended inside the head")
      if l.isEmpty then done = true
      else
        total += l.length + 2
        count += 1
        if total > maxBytes || count > maxCount then throw new HttpStatusException(tooLarge, "header section too large")
        val c0 = l.charAt(0)
        if c0 == ' ' || c0 == '\t' then bad("obsolete line folding")
        val colon = l.indexOf(':')
        if colon <= 0 then bad("header line without a name")
        val name = l.substring(0, colon)
        if !Ascii.isToken(name) then bad("illegal header name")
        var s = colon + 1
        var e = l.length
        while s < e && (l.charAt(s) == ' ' || l.charAt(s) == '\t') do s += 1
        while e > s && (l.charAt(e - 1) == ' ' || l.charAt(e - 1) == '\t') do e -= 1
        var i = s
        while i < e do
          val ch = l.charAt(i)
          if ch != '\t' && (ch < ' ' || ch == 0x7f) then bad("control character in a header value")
          i += 1
        headers.add(name, l.substring(s, e))
    headers

/** A body of `Content-Length` bytes. */
private final class FixedInput(in: Input, length: Long) extends InputStream:
  private var left = length
  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff
  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if left == 0 then -1
    else
      val n = Wire.timed(in.read(b, off, math.min(len.toLong, left).toInt))
      if n < 0 then throw new HttpStatusException(400, "the body is shorter than its Content-Length")
      left -= n
      n

/** A chunked body (RFC 9112 7.1): sizes in hex, extensions bounded per line and per body, CRLF strict, trailers read
  * and dropped. Once it refused something it refuses every later read (the parser review's F-1): where the next chunk
  * starts is no longer known.
  */
private final class ChunkedInput(in: Input, o: ServerOptions) extends InputStream:
  private var left       = 0L
  private var needCrlf   = false
  private var done       = false
  private var broken     = false
  private var extensions = 0L
  private def bad(message: String): Nothing =
    broken = true
    throw new HttpStatusException(400, message)

  private def advance(): Unit =
    if broken then throw new HttpStatusException(400, "the chunked body is broken")
    if needCrlf then
      if in.read() != '\r' || in.read() != '\n' then bad("chunk data not followed by CRLF")
      needCrlf = false
    val line = in.readLine(o(ServerOptions.MaxChunkLine), 400)
    if line == null then throw new HttpStatusException(400, "the connection ended before the last chunk")
    val semi = line.indexOf(';')
    var size = if semi < 0 then line else line.substring(0, semi)
    // BWS before ';' is allowed (chunk-ext); nothing else may follow the size.
    if semi >= 0 then size = size.reverse.dropWhile(c => c == ' ' || c == '\t').reverse
    if size.isEmpty || size.length > 15 || !size.forall(Ascii.isHex) then bad("malformed chunk size")
    if semi >= 0 && line.substring(semi).exists(c => c != '\t' && (c < ' ' || c == 0x7f)) then bad("control character in a chunk extension")
    // RFC 9112 7.1.1: a server ought to limit the total length of the chunk extensions it receives (F-8).
    if semi >= 0 then
      extensions += line.length - semi
      if extensions > ChunkedInput.MaxExtensions then bad(s"the chunk extensions exceed ${ChunkedInput.MaxExtensions} bytes")
    left = java.lang.Long.parseLong(size, 16)
    if left == 0 then
      val max = o(ServerOptions.MaxTrailerSize)
      Parser.fields(in, max, max, 400)
      done = true
    else needCrlf = true

  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else
      while left == 0 && !done do
        try Wire.timed(advance())
        catch case _: EOFException => throw new HttpStatusException(400, "the connection ended inside the chunked body")
      if done then -1
      else
        val n = Wire.timed(in.read(b, off, math.min(len.toLong, left).toInt))
        if n < 0 then throw new HttpStatusException(400, "the connection ended inside a chunk")
        left -= n
        n

private object ChunkedInput:
  /** The chunk extensions one body may carry in all, 64 KiB: a body of many tiny chunks with long extensions would cost
    * bandwidth and parsing out of proportion to its data (the parser review's F-8; Go limits the same since
    * CVE-2023-39326).
    */
  val MaxExtensions = 64L * 1024

/** The body as the exchange reads it, through the receiver or the blocking stream (the parser review's F-1). A read that
  * fails, for a malformed or cut-off body, a late one or an I/O error, fails the body for good: the connection is marked
  * not to be kept, so that the answer carries `Connection: close` and nothing after the broken framing is read as the
  * next request (RFC 9112 6.3, 11.2), and every later read throws the same failure again without reading the
  * connection. A body still arriving when `deadline` (the request timeout, counted from the head) has passed fails with
  * 408 (F-11): `BodyTimeout` bounds each read, this the whole body; a read waits at most until the deadline.
  */
private final class GuardedInput(in: InputStream, c: JvmExchangeConnection, deadline: Long, bodyTimeout: Int,
                                 readTimeout: Int => Unit) extends InputStream:
  private var failure: Throwable = null
  private var ended              = false

  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if failure != null then throw failure
    if ended then -1
    else
      try
        if deadline != 0L then
          val left = (deadline - System.nanoTime()) / 1000000L
          if left <= 0 then throw new HttpStatusException(408, "the body did not arrive within the request timeout")
          if bodyTimeout == 0 || left < bodyTimeout then readTimeout(left.toInt.max(1))
        val n = in.read(b, off, len)
        if n < 0 then ended = true
        n
      catch
        case t: Throwable =>
          failure = t
          c.bodyFailed()
          throw t

private object Wire:
  /** A read of the body that waits longer than `BodyTimeout` is the client's failure: 408, not a failure of the server
    * (found by the fuzzing of S6, which saw 500).
    */
  def timed[T](read: => T): T =
    try read
    catch case _: SocketTimeoutException => throw new HttpStatusException(408, "the body did not arrive in time")
  val CRLF: Array[Byte]      = "\r\n".getBytes(ISO_8859_1)
  val LastChunk: Array[Byte] = "0\r\n\r\n".getBytes(ISO_8859_1)
  val Continue: Array[Byte]  = "HTTP/1.1 100 Continue\r\n\r\n".getBytes(ISO_8859_1)
  val Wake: () => Unit       = () => ()

/** One request's side of the seam (6.1). Reads block on the connection's thread; writes block on whichever
  * thread writes, serialised by the connection's lock.
  */
private final class JvmExchangeConnection(conn: ConnectionLoop, val head: Head) extends ExchangeConnection:
  val tasks                     = new LinkedBlockingQueue[() => Unit]()
  @volatile var keep            = head.framing.keepAlive
  @volatile var finished        = false
  @volatile var upgradeListener: UpgradedConnection => Unit = null
  @volatile var continueSent    = false
  @volatile var bodyRead        = false
  /** The body failed (F-1): its framing is lost, the connection is not kept and not drained. */
  @volatile var bodyBroken      = false
  private var body: InputStream = null
  private val bodyDeadline: Long =
    val timeout = conn.options(ServerOptions.RequestTimeout)
    if timeout > 0 then System.nanoTime() + timeout * 1000000L else 0L

  /** Called by the body's stream when a read fails: before any answer is written, so that it says `Connection: close`. */
  def bodyFailed(): Unit =
    bodyBroken = true
    keep = false
  private var paused            = false
  private var bodyEnded         = false
  private var onData: Array[Byte] => Unit = _ => ()
  private var onEnd: () => Unit           = () => ()
  private var onError: Throwable => Unit  = _ => ()
  private var started           = false
  private var bodyless          = false
  private var chunkedResponse   = false
  private var declared          = -1L
  private var written           = 0L

  def bodyInput(): InputStream =
    if body == null then
      // RFC 9110 10.1.1 lets a server omit 100 Continue when some of the body has already arrived (Undertow does); this
      // engine sends it all the same, as Node's does, so that both answer alike and the connection stays open.
      if head.framing.expectContinue && head.hasBody && !started then
        conn.writeLock.synchronized {
          conn.out.write(Wire.Continue)
          conn.out.flush()
        }
        continueSent = true
      val framed = if head.framing.chunked then new ChunkedInput(conn.input, conn.options) else new FixedInput(conn.input, head.framing.contentLength)
      body = new GuardedInput(framed, this, bodyDeadline, conn.options(ServerOptions.BodyTimeout), conn.readTimeout)
    body

  def startBody(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    onData = data
    onEnd = end
    onError = error
    pump()

  private def pump(): Unit =
    val buf = new Array[Byte](16 * 1024)
    try
      val in = bodyInput()
      while !paused && !bodyEnded do
        val n = in.read(buf, 0, buf.length)
        if n < 0 then
          bodyEnded = true
          bodyRead = true
          // On the connection thread, which alone starts a watcher and joins it.
          if gone != null then execute(() => startWatcher())
          onEnd()
        else onData(java.util.Arrays.copyOf(buf, n))
    catch
      case NonFatal(t) =>
        keep = false
        bodyEnded = true
        onError(t)

  def pauseBody(): Unit = paused = true
  def resumeBody(): Unit =
    if paused then
      paused = false
      execute(() => pump())

  def blockingInput(): InputStream = bodyInput()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    conn.writeLock.synchronized {
      started = true
      bodyless = head.method == Methods.Head || status < 200 || status == 204 || status == 304
      // RFC 9110 10.1.1: a final status without 100 Continue leaves it open whether the body comes; close after.
      if head.framing.expectContinue && head.hasBody && !continueSent then keep = false
      val sb = new java.lang.StringBuilder(256)
      sb.append("HTTP/1.1 ").append(status).append(' ').append(StatusCodes.reason(status)).append("\r\n")
      for (n, v) <- headers do
        if Ascii.equalsIgnoreCase(n, Headers.Connection) && Ascii.list(Seq(v)).exists(t => Ascii.equalsIgnoreCase(t, "close")) then
          keep = false
        sb.append(n).append(": ").append(v).append("\r\n")
      // RFC 9110 8.6: no Content-Length in a 1xx or 204 response; none in a 304, which has no body here (8.6, 15.4.5).
      if status < 200 || status == 204 || status == 304 then ()
      else
        contentLength match
          case Some(n) =>
            declared = n
            sb.append("Content-Length: ").append(n).append("\r\n")
          case None =>
            if bodyless then ()
            else if head.framing.version == "HTTP/1.1" then
              chunkedResponse = true
              sb.append("Transfer-Encoding: chunked\r\n")
            else keep = false
      if !keep && status != 101 && !headers.exists((n, _) => Ascii.equalsIgnoreCase(n, Headers.Connection)) then
        sb.append("Connection: close\r\n")
      sb.append("\r\n")
      conn.out.write(sb.toString.getBytes(ISO_8859_1))
    }

  private def writeFramed(bytes: Array[Byte], off: Int, len: Int): Unit =
    if !bodyless && len > 0 then
      if chunkedResponse then
        conn.out.write(Integer.toHexString(len).getBytes(ISO_8859_1))
        conn.out.write(Wire.CRLF)
        conn.out.write(bytes, off, len)
        conn.out.write(Wire.CRLF)
      else
        if declared >= 0 && written + len > declared then
          throw new IllegalStateException(s"the body exceeds its Content-Length of $declared")
        conn.out.write(bytes, off, len)
      written += len

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    val ok =
      try
        conn.writeLock.synchronized {
          writeFramed(bytes, 0, bytes.length)
          conn.out.flush()
        }
        true
      catch
        case NonFatal(t) =>
          keep = false
          error(t)
          false
    if ok then done()

  /** A file is copied from its channel in 64 kB pieces, never as one array (6.5). `transferTo` would need a
    * `SocketChannel`; the engine's sockets are streams.
    */
  override def writeResource(resource: Resource, offset: Long, length: Long, done: () => Unit, error: Throwable => Unit): Unit =
    resource.filePath match
      case None => super.writeResource(resource, offset, length, done, error)
      case Some(file) =>
        val ok =
          try
            val ch = FileChannel.open(Path.of(file), StandardOpenOption.READ)
            try
              val buf  = ByteBuffer.allocate(64 * 1024)
              var pos  = offset
              val end  = offset + length
              conn.writeLock.synchronized {
                while pos < end do
                  buf.clear()
                  buf.limit(math.min(buf.capacity.toLong, end - pos).toInt)
                  val n = ch.read(buf, pos)
                  if n < 0 then throw new EOFException(s"$file ended before $end bytes")
                  writeFramed(buf.array, 0, n)
                  pos += n
                conn.out.flush()
              }
            finally ch.close()
            true
          catch
            case NonFatal(t) =>
              keep = false
              error(t)
              false
        if ok then done()

  def finish(): Unit =
    try
      conn.writeLock.synchronized {
        if chunkedResponse then conn.out.write(Wire.LastChunk)
        // A body shorter than its Content-Length: the client cannot find the next response.
        if declared >= 0 && !bodyless && written < declared then keep = false
        conn.out.flush()
      }
    catch case NonFatal(_) => keep = false
    finally
      finished = true
      tasks.offer(Wire.Wake)

  def abort(cause: Throwable): Unit =
    keep = false
    conn.closeQuietly()
    finished = true
    tasks.offer(Wire.Wake)

  def execute(task: () => Unit): Unit = tasks.offer(task)

  // XR-RS1 point 10: a thread of its own (`ReadingThreads`) reads ahead on the idle connection of an open exchange whose
  // body was read. Data (the next request) ends the watch and stays in the input; the end of the stream or an error is
  // the client gone.
  @volatile var gone: () => Unit = null
  @volatile var watcher: Thread  = null

  override def watchClient(onGone: () => Unit): Unit =
    gone = onGone
    startWatcher()

  /** Without a thread for it nobody watches: the handler hears that the client is gone when it writes. */
  private def startWatcher(): Unit =
    if gone != null && watcher == null && !finished && (!head.hasBody || bodyRead) && !conn.input.hasBuffered then
      watcher = ReadingThreads.start("scala-ee-http-client-watch")(conn.watch(this))

  def canBlock: Boolean               = true

  /** XR-RS1 point 4, the part this repository takes (docs/s7/report.md): the engine's own writes complete inside `start`,
    * but an operation of a layer above may complete later, from another thread; `block` then waits for it, where the
    * default returned at once. It does not run the exchange's queue while it waits (7.5), so a completion that needs
    * the exchange's execution never comes, and neither the request timeout nor the client watcher, both turns or
    * watches of their own, runs meanwhile. The wait therefore ends by itself: with a `ClientAbortException` when the
    * exchange was ended or aborted elsewhere, and with the request timeout's `RequestTimeoutException` (503 unless the
    * response started) after `ServerOptions.RequestTimeout`.
    */
  override def block(start: (() => Unit, Throwable => Unit) => Unit): Unit =
    val latch    = new java.util.concurrent.CountDownLatch(1)
    val failure  = new java.util.concurrent.atomic.AtomicReference[Throwable]()
    val timeout  = conn.options(ServerOptions.RequestTimeout)
    val deadline = System.nanoTime() + timeout * 1000000L
    start(() => latch.countDown(), t => { failure.compareAndSet(null, t); latch.countDown() })
    while !latch.await(100, TimeUnit.MILLISECONDS) do
      if finished then throw new ClientAbortException("the connection ended while a blocking operation waited")
      if timeout > 0 && System.nanoTime() - deadline > 0 then throw new RequestTimeoutException(timeout)
    val t = failure.get
    if t != null then throw t

  override def upgrade(listener: UpgradedConnection => Unit): Unit =
    conn.writeLock.synchronized(conn.out.flush())
    upgradeListener = listener
    finished = true
    tasks.offer(Wire.Wake)

  def sourceAddress: SocketAddress      = conn.remote
  def destinationAddress: SocketAddress = conn.local
  def secure: Boolean                   = conn.secure
  def scheduler: Scheduler              = conn.engine.scheduler

/** A connection's thread: request after request until the connection is closed or not reusable. */
private final class ConnectionLoop(socket: Socket, val engine: JvmEngine) extends Runnable:
  val config: EngineConfig      = engine.config
  val options: ServerOptions    = config.options
  val remote: SocketAddress     = address(socket.getRemoteSocketAddress)
  val local: SocketAddress      = address(socket.getLocalSocketAddress)
  val secure: Boolean           = socket.isInstanceOf[SSLSocket]
  val writeLock                 = new Object
  var input: Input              = null
  var out: Output               = null
  @volatile var busy            = false

  /** The socket's read timeout, for the body's stream (F-11). */
  def readTimeout(millis: Int): Unit = socket.setSoTimeout(millis)

  private def address(a: java.net.SocketAddress): SocketAddress = a match
    case i: InetSocketAddress => SocketAddress(if i.getAddress != null then i.getAddress.getHostAddress else i.getHostString, i.getPort)
    case other                => SocketAddress(String.valueOf(other), 0)

  /** The socket's output under `ServerOptions.WriteTimeout`; null without one, and before the connection runs. */
  @volatile private var timed: TimedOutput = null

  /** Called by the write time-out's watchdog (A-S2): a write that has waited longer than `timeout` ends the connection,
    * abortively, since the client takes nothing. Closed on a thread of its own, so that the watchdog never waits.
    */
  def expireWrite(now: Long, timeout: Int): Unit =
    val t = timed
    if t != null && !t.expired then
      val since = t.since
      if since != 0L && now - since > timeout * 1000000L then
        t.expired = true
        // Linger 0: the close resets, and an SSL socket does not wait for the lock that the stuck write holds. No read
        // time-out: with one, an SSL socket that closes waits that long for a last byte from the client, and on Windows
        // a stuck write on a platform thread (`ReadingThreads`) ends only when the socket is closed after that.
        try
          socket.setSoLinger(true, 0)
          socket.setSoTimeout(0)
        catch case NonFatal(_) => ()
        val _ = Thread.ofVirtual().name("scala-ee-http-write-timeout").start(() => closeQuietly())

  /** The write time-out ended this connection. */
  def writeExpired: Boolean =
    val t = timed
    t != null && t.expired

  def run(): Unit =
    try
      socket.setTcpNoDelay(true)
      input = new Input(socket.getInputStream, socket)
      val writeTimeout = options(ServerOptions.WriteTimeout)
      out = new Output(
        if writeTimeout <= 0 then socket.getOutputStream
        else
          timed = new TimedOutput(socket.getOutputStream, writeTimeout)
          timed
      )
      var again = true
      while again && engine.running do again = serveOne()
    catch case NonFatal(_) => ()
    finally
      closeGracefully()
      engine.connections.remove(this)

  private def serveOne(): Boolean =
    input.deadline = 0L
    val idle = options(ServerOptions.IdleTimeout)
    // A connection that stays idle for a second gives up its two buffers of 16 KiB and waits for the first byte of
    // the next request without them: 10,000 idle connections cost about a tenth of their memory then (B-S6). Under
    // load the next request comes sooner and nothing changes.
    val first = math.min(idle, Connections.IdleRelease)
    socket.setSoTimeout(first)
    val hasData =
      try input.awaitData()
      catch
        case _: SocketTimeoutException if idle > first =>
          input.release()
          writeLock.synchronized(out.release())
          socket.setSoTimeout(idle - first)
          try input.awaitFirst() catch case _: SocketTimeoutException => false
        case _: SocketTimeoutException => false
    if !hasData || !engine.running then false
    else
      busy = true
      try
        input.deadline = System.nanoTime() + options(ServerOptions.HeadTimeout) * 1000000L
        val head =
          try Parser.head(input, options)
          catch
            case b: HttpStatusException =>
              refuse(b.status)
              null
            case _: SocketTimeoutException =>
              refuse(408)
              null
            case _: EOFException => null
        if head == null then false
        else
          input.deadline = 0L
          socket.setSoTimeout(options(ServerOptions.BodyTimeout))
          val c        = new JvmExchangeConnection(this, head)
          val exchange = Connectors.create(config, c, head.method, head.target, head.framing.version, head.headers)
          engine.activeExchanges.incrementAndGet()
          try
            Connectors.serve(config, exchange)
            // A dispatched exchange parks this thread until whoever completes it wakes it (6.2).
            while !c.finished do
              val task = c.tasks.take()
              exchange.guard(task())
            // The watcher returns once the next request arrives, the client is gone or a poll ends (WatchPoll).
            if c.watcher != null then c.watcher.join()
            var rest = c.tasks.poll()
            while rest != null do
              try rest() catch case NonFatal(_) => ()
              rest = c.tasks.poll()
          finally engine.activeExchanges.decrementAndGet()
          if c.upgradeListener != null then
            raw(c.upgradeListener)
            false
          else c.keep && drain(c)
      finally busy = false

  /** Reads and drops what nobody read of the body, so that the next request can be found; false if it is too long. */
  private def drain(c: JvmExchangeConnection): Boolean =
    if c.bodyBroken then false
    else if !c.head.hasBody || c.bodyRead then true
    else if c.head.framing.expectContinue && !c.continueSent then false
    else
      try
        val in    = c.bodyInput()
        val buf   = new Array[Byte](8192)
        var total = 0L
        val max   = options(ServerOptions.MaxDrain)
        var n     = in.read(buf, 0, buf.length)
        while n >= 0 && total <= max do
          total += n
          n = in.read(buf, 0, buf.length)
        n < 0
      catch case NonFatal(_) => false

  private def refuse(status: Int): Unit =
    try
      writeLock.synchronized {
        out.write(s"HTTP/1.1 $status ${StatusCodes.reason(status)}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1))
        out.flush()
      }
    catch case NonFatal(_) => ()

  /** The upgraded connection while this thread reads for it, for `stop` (F-AS10). */
  @volatile private var upgraded: Raw = null

  /** Runs the shutdown hook of an upgraded connection; true if it has one and the server should wait for it. */
  def shutdown(): Boolean =
    val r = upgraded
    r != null && r.shutdown()

  /** An upgraded connection with a shutdown hook that is still open: `stop` waits for it. */
  def awaited: Boolean =
    val r = upgraded
    r != null && r.hooked

  /** After a 101 the connection belongs to the upgrade listener (10.5); this thread reads for it. */
  private def raw(listener: UpgradedConnection => Unit): Unit =
    val r = new Raw
    upgraded = r
    try
      listener(r)
      r.read()
    finally upgraded = null

  /** The connection after a 101 (10.5; F-AS10 in 1.1). Reading happens on this connection's thread, in `read`; writes
    * block on the caller's thread under the write lock. The idle time-out is the socket's read time-out, measured from
    * the last byte read or written; a time-out set while the thread waits without one wakes it by a timer.
    */
  private final class Raw extends UpgradedConnection:
    private var data: Array[Byte] => Unit   = null
    private var ended: () => Unit           = () => ()
    private var failed: Throwable => Unit   = null
    private val pauseLock                   = new Object
    @volatile private var idle: Long        = options(ServerOptions.UpgradeIdleTimeout).toLong
    @volatile private var last: Long        = System.nanoTime()
    @volatile private var paused            = false
    @volatile private var closed            = false
    /** The thread reads without a time-out; a timer that sees the idle time-out pass wakes it (`expired`). */
    @volatile private var unbounded         = false
    @volatile private var expired           = false
    @volatile private var hook: () => Unit  = null
    @volatile private var hookRan           = false
    /** Reading has ended: the client is gone or the linger is over. */
    @volatile private var done              = false

    def onData(callback: Array[Byte] => Unit, end: () => Unit): Unit = onData(callback, end, _ => end())
    override def onData(callback: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
      data = callback
      ended = end
      failed = error

    def write(bytes: Array[Byte]): Unit =
      writeLock.synchronized {
        out.write(bytes)
        out.flush()
      }
      last = System.nanoTime()

    override def pause(): Unit = paused = true
    override def resume(): Unit =
      paused = false
      pauseLock.synchronized(pauseLock.notifyAll())

    override def setIdleTimeout(millis: Long): Unit =
      idle = math.max(0L, millis)
      if idle > 0 && unbounded then nudgeAfter(remaining())

    override def onShutdown(h: () => Unit): Unit = hook = h

    override def writeBlocks: Boolean = true

    /** Output shut after what was written (TLS: close_notify), so that the client reads everything; the thread then
      * drops what still comes until the client ends, for `Connections.RawLinger` at most (a timer closes after). Both on
      * threads of their own: shutting the output waits for a write under way, which a client that does not read holds
      * up, and `close` is called by timers. One such client kept the engine's only timer thread, and with it every
      * time-out of the server, the write time-out that would have ended it among them (the security review's WS-4).
      */
    def close(): Unit =
      if !closed then
        closed = true
        pauseLock.synchronized(pauseLock.notifyAll())
        aside {
          if secure then socket.close()
          else
            writeLock.synchronized(out.flush())
            socket.shutdownOutput()
        }
        engine.scheduler.schedule(Connections.RawLinger) { () =>
          // Linger 0: an SSL socket does not wait for the lock that a stuck write holds.
          if secure then try socket.setSoLinger(true, 0) catch case NonFatal(_) => ()
          aside(socket.close())
        }

    private def aside(body: => Unit): Unit =
      val _ = Thread.ofVirtual().name("scala-ee-http-close").start(() => try body catch case NonFatal(_) => closeQuietly())

    /** A connection with a shutdown hook that is still read: `stop` waits for it, its goodbye included. */
    def hooked: Boolean = hook != null && !done

    def shutdown(): Boolean =
      val h = hook
      if h == null || closed || hookRan then false
      else
        hookRan = true
        try h() catch case NonFatal(_) => ()
        true

    /** Milliseconds until the idle time-out; `Long.MaxValue` without one. */
    private def remaining(): Long =
      val i = idle
      if i <= 0 then Long.MaxValue else i - (System.nanoTime() - last) / 1000000L

    /** A timer for a thread that reads without a time-out: once the idle time-out has passed, reading is ended. Plain
      * TCP shuts the input, so that the listener can still say goodbye; TLS has no half close and closes.
      */
    private def nudgeAfter(millis: Long): Unit =
      engine.scheduler.schedule(math.max(1L, millis)) { () =>
        if unbounded && !closed then
          val left = remaining()
          if left == Long.MaxValue then ()
          else if left > 0 then nudgeAfter(left)
          else
            expired = true
            if secure then aside(socket.close())
            else
              try socket.shutdownInput()
              catch case NonFatal(_) => closeQuietly()
      }

    /** Reads until the client ends, a read fails, the idle time-out passes or this side closed; then `end` or `error`,
      * once. After an error the connection is closed when the callback returns, so that it can write a goodbye first.
      */
    def read(): Unit =
      if data == null then
        done = true
        return
      val buf                = new Array[Byte](8192)
      var failure: Throwable = null
      var going              = true
      // `nudgeAfter` ends a read by shutting the input, or by closing the socket (TLS).
      val look               = if ReadingThreads.virtual || secure then 0 else Connections.IdleLook
      while going do
        try
          pauseLock.synchronized {
            while paused && !closed && remaining() > 0 do
              val left = remaining()
              pauseLock.wait(if left == Long.MaxValue then 0L else math.max(1L, left))
          }
          val left = remaining()
          if closed then socket.setSoTimeout(Connections.RawLinger)
          else if left <= 0 then throw new UpgradeIdleTimeoutException(idle)
          else socket.setSoTimeout(if left == Long.MaxValue then look else math.min(left, Int.MaxValue.toLong).toInt)
          unbounded = !closed && left == Long.MaxValue && look == 0
          val n =
            try input.read(buf, 0, buf.length)
            finally unbounded = false
          if n < 0 then
            going = false
            if expired && !closed then failure = new UpgradeIdleTimeoutException(idle)
          else
            last = System.nanoTime()
            if !closed then data(java.util.Arrays.copyOf(buf, n))
        catch
          case _: SocketTimeoutException if !closed => () // the loop looks at the idle time-out again
          case NonFatal(t) =>
            going = false
            if !closed then
              failure =
                if expired then new UpgradeIdleTimeoutException(idle)
                else if writeExpired then new WriteTimeoutException(options(ServerOptions.WriteTimeout).toLong)
                else t
      try
        if failure == null then ended()
        else
          try failed(failure)
          finally close()
      finally done = true

  /** The client watcher of `c` (XR-RS1 point 10), on its own thread while the connection thread is parked: reads
    * ahead until data comes, the stream ends or fails, or the exchange ended. The connection thread joins it before it
    * reads again; it sets its own timeouts then. The end of the stream is the client gone unless
    * `ServerOptions.AllowHalfOpen` (XR-RS1 point 6): then it is a half-close, the response is still written, and the
    * connection closes after it.
    */
  def watch(c: JvmExchangeConnection): Unit =
    try
      socket.setSoTimeout(Connections.WatchPoll)
      var watching = true
      while watching && !c.finished do
        try
          watching = false
          if !input.awaitData() && !c.finished then
            if options(ServerOptions.AllowHalfOpen) then c.keep = false
            else c.execute(c.gone)
        catch case _: SocketTimeoutException => watching = true
    catch case NonFatal(_) => if !c.finished then c.execute(c.gone)

  def closeQuietly(): Unit = try socket.close() catch case NonFatal(_) => ()

  /** Closes without discarding a response the client has not read yet: output shut, unread input drained briefly. A
    * plain close with unread input would reset the connection and the client could lose the last response.
    */
  private def closeGracefully(): Unit =
    try
      if !socket.isClosed then
        if out != null then writeLock.synchronized(out.flush())
      // TLS has no half close: closing sends close_notify after what was flushed.
      if !socket.isClosed && !secure then
        socket.shutdownOutput()
        socket.setSoTimeout(Connections.LingerIdle)
        val in    = socket.getInputStream
        val buf   = new Array[Byte](8192)
        val until = System.nanoTime() + Connections.LingerTotal * 1000000L
        var n     = in.read(buf)
        while n >= 0 && System.nanoTime() < until do n = in.read(buf)
    catch case NonFatal(_) => ()
    finally closeQuietly()
