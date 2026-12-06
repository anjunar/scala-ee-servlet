package com.anjunar.scalaee.servlet.s0.jvm

import java.io.{BufferedOutputStream, EOFException, IOException, InputStream}
import java.net.{InetSocketAddress, ServerSocket, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.time.{Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.{ConcurrentHashMap, LinkedBlockingQueue}
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.{SSLContext, SSLServerSocket, SSLSocket}

import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.http.*

/** S0 experiment 2: the JVM's engine of ARCHITECTURE.md 6.2 as a prototype. A `ServerSocket` (or an `SSLServerSocket`),
  * a platform thread that accepts, a virtual thread per connection that reads a request, runs the handler chain, writes
  * the response and loops. HTTP/1.1 as RFC 9112 defines it, strictly where the RFC lets a recipient choose (14).
  */
final case class EngineOptions(
    maxRequestLine: Int = 8192,
    maxHeaderSection: Int = 16384,
    maxHeaders: Int = 100,
    maxChunkLine: Int = 4096,
    maxTrailerSection: Int = 8192,
    maxEntitySize: Long = 10L * 1024 * 1024,
    /** Waiting for the first byte of a request on a kept-alive connection. */
    idleTimeoutMillis: Int = 60000,
    /** The whole head, from its first byte (slow loris). */
    headTimeoutMillis: Int = 20000,
    /** Each read of a body. */
    bodyTimeoutMillis: Int = 30000,
    /** What is read and dropped of a body nobody read, before the connection is reused; beyond it, it is closed. */
    maxDrain: Long = 64 * 1024
)

final class JvmServer(val handler: HttpHandler, val options: EngineOptions = EngineOptions(), tls: Option[SSLContext] = None):
  @volatile private[jvm] var running = false
  private var listening: ServerSocket = null
  private var acceptor: Thread        = null
  private[jvm] val connections        = ConcurrentHashMap.newKeySet[Socket]()
  private val accepted                = new AtomicLong
  @volatile var errorListener: (HttpServerExchange, Throwable) => Unit = (_, _) => ()

  /** Binds and starts accepting; returns the bound port (0 binds a free one, 5.5). */
  def start(port: Int = 0, host: String = "127.0.0.1"): Int =
    val s = tls match
      case Some(context) =>
        val ss = context.getServerSocketFactory.createServerSocket().asInstanceOf[SSLServerSocket]
        val p  = ss.getSSLParameters
        p.setApplicationProtocols(Array("http/1.1"))
        ss.setSSLParameters(p)
        ss
      case None => new ServerSocket()
    s.setReuseAddress(true)
    s.bind(new InetSocketAddress(host, port), 1024)
    listening = s
    running = true
    // A platform thread, so that a program whose main returns keeps running while the server does (5.5).
    acceptor = Thread.ofPlatform().name(s"s0-accept-${s.getLocalPort}").start(() => acceptLoop())
    s.getLocalPort

  private def acceptLoop(): Unit =
    while running do
      try
        val c = listening.accept()
        connections.add(c)
        accepted.incrementAndGet()
        Thread.ofVirtual().name("s0-connection").start(new ConnectionLoop(c, this))
      catch case NonFatal(_) => ()

  def stop(): Unit =
    running = false
    try listening.close() catch case NonFatal(_) => ()
    connections.forEach(c => try c.close() catch case NonFatal(_) => ())
    if acceptor != null then acceptor.join(5000)

  def acceptedConnections: Long = accepted.get
  def openConnections: Int      = connections.size

/** The connection's input with its own buffer: the parser reads lines from it, the body decoders bytes. */
private final class Input(in: InputStream, socket: Socket):
  private val buf = new Array[Byte](16 * 1024)
  private var pos = 0
  private var lim = 0
  /** `System.nanoTime` by which the head must have arrived; 0 for none. */
  var deadline: Long = 0L

  private def fill(): Boolean =
    if deadline != 0L then
      val left = (deadline - System.nanoTime()) / 1000000L
      if left <= 0 then throw new SocketTimeoutException("the head did not arrive in time")
      socket.setSoTimeout(left.toInt.max(1))
    val n = in.read(buf, 0, buf.length)
    if n <= 0 then false
    else
      pos = 0
      lim = n
      true

  /** Bytes already read from the socket and not yet consumed. */
  def hasBuffered: Boolean = pos < lim

  /** Waits for the first byte of the next request; false at the end of the stream. */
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
    val sb     = new java.lang.StringBuilder(64)
    var result: String = null
    var first  = true
    var done   = false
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

private final case class Head(
    method: String,
    target: String,
    version: String,
    headers: HeaderMap,
    keepAlive: Boolean,
    chunked: Boolean,
    contentLength: Long,
    expectContinue: Boolean
):
  def hasBody: Boolean = chunked || contentLength > 0

/** RFC 9112's request head, strict (14): every refusal is an `HttpStatusException` with its status. */
private object Parser:
  private def isDigit(c: Char): Boolean = c >= '0' && c <= '9'
  private def isHex(c: Char): Boolean   = isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)
  private val hostChars = "-._~!$&'()*+,;=:[]%"
  private def isHostChar(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || isDigit(c) || hostChars.indexOf(c) >= 0

  def head(input: Input, o: EngineOptions): Head =
    var line    = input.readLine(o.maxRequestLine, 414)
    var empties = 0
    // RFC 9112 2.2: a server SHOULD ignore at least one empty line before the request line.
    while line != null && line.isEmpty do
      empties += 1
      if empties > 4 then bad("empty lines before the request line")
      line = input.readLine(o.maxRequestLine, 414)
    if line == null then null
    else
      val sp1 = line.indexOf(' ')
      val sp2 = if sp1 < 0 then -1 else line.indexOf(' ', sp1 + 1)
      if sp1 <= 0 || sp2 < 0 || line.indexOf(' ', sp2 + 1) >= 0 then bad("malformed request line")
      val method  = line.substring(0, sp1)
      val target  = line.substring(sp1 + 1, sp2)
      val version = version0(line.substring(sp2 + 1))
      if !Ascii.isToken(method) then bad("illegal method")
      if target.isEmpty || target.exists(c => c <= ' ' || c >= 0x7f) then bad("illegal character in the request target")
      val headers = fields(input, o.maxHeaderSection, o.maxHeaders, 431)
      val http11  = version == "HTTP/1.1"

      val te      = headers.getAll("Transfer-Encoding")
      val cl      = headers.getAll("Content-Length")
      var chunked = false
      var length  = 0L
      if te.nonEmpty then
        // RFC 9112 6.1: Transfer-Encoding in HTTP/1.0 means faulty framing; 6.3: with Content-Length, refused here.
        if !http11 then bad("Transfer-Encoding in an HTTP/1.0 request")
        if cl.nonEmpty then bad("both Content-Length and Transfer-Encoding")
        val codings = te.flatMap(_.split(',')).map(c => Ascii.lower(c.trim)).filter(_.nonEmpty)
        if codings == Seq("chunked") then chunked = true
        else if codings.isEmpty || codings.last != "chunked" || codings.count(_ == "chunked") > 1 then
          bad("chunked must be the final transfer coding, applied once")
        else throw new HttpStatusException(501, s"unsupported transfer coding ${codings.mkString(", ")}")
      else if cl.nonEmpty then
        if cl.size > 1 then bad("more than one Content-Length")
        val s = cl.head
        if s.isEmpty || s.length > 18 || !s.forall(isDigit) then bad("malformed Content-Length")
        length = s.toLong

      val hosts = headers.getAll("Host")
      if hosts.size > 1 || (http11 && hosts.isEmpty) then bad("an HTTP/1.1 request needs exactly one Host")
      if hosts.exists(h => !h.forall(isHostChar)) then bad("malformed Host")

      var expect = false
      headers.getAll("Expect").foreach { e =>
        // RFC 9110 10.1.1: an HTTP/1.0 request's 100-continue is ignored; any other expectation fails.
        if Ascii.lower(e) == "100-continue" then expect = http11
        else throw new HttpStatusException(417, s"unsupported expectation '$e'")
      }
      val tokens    = headers.getAll("Connection").flatMap(_.split(',')).map(t => Ascii.lower(t.trim))
      // ARCHITECTURE.md 6.2: an HTTP/1.0 request is answered and its connection closed.
      val keepAlive = http11 && !tokens.contains("close")
      Head(method, RequestTarget.normalise(method, target), version, headers, keepAlive, chunked, length, expect)

  private def version0(v: String): String =
    if v == "HTTP/1.1" || v == "HTTP/1.0" then v
    else if v.length == 8 && v.startsWith("HTTP/") && isDigit(v(5)) && v(6) == '.' && isDigit(v(7)) then
      // RFC 9110 2.5: a higher minor version is treated as the highest one implemented.
      if v(5) == '1' then "HTTP/1.1" else throw new HttpStatusException(505, s"HTTP version $v")
    else bad("malformed HTTP version")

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
        if !Ascii.isToken(name) then bad(s"illegal header name")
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
  def finished: Boolean = left == 0
  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff
  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else if left == 0 then -1
    else
      val n = in.read(b, off, math.min(len.toLong, left).toInt)
      if n < 0 then throw new HttpStatusException(400, "the body is shorter than its Content-Length")
      left -= n
      n

/** A chunked body (RFC 9112 7.1): sizes in hex, extensions bounded, CRLF strict, trailers read and dropped. */
private final class ChunkedInput(in: Input, o: EngineOptions) extends InputStream:
  private var left     = 0L
  private var needCrlf = false
  private var done     = false
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)

  def finished: Boolean = done

  private def advance(): Unit =
    if needCrlf then
      if in.read() != '\r' || in.read() != '\n' then bad("chunk data not followed by CRLF")
      needCrlf = false
    val line = in.readLine(o.maxChunkLine, 400)
    if line == null then throw new HttpStatusException(400, "the connection ended before the last chunk")
    val semi = line.indexOf(';')
    var size = if semi < 0 then line else line.substring(0, semi)
    // BWS before ';' is allowed (chunk-ext); nothing else may follow the size.
    if semi >= 0 then size = size.reverse.dropWhile(c => c == ' ' || c == '\t').reverse
    if size.isEmpty || size.length > 15 || !size.forall(c => Character.digit(c, 16) >= 0) then bad("malformed chunk size")
    if semi >= 0 && line.substring(semi).exists(c => c != '\t' && (c < ' ' || c == 0x7f)) then bad("control character in a chunk extension")
    left = java.lang.Long.parseLong(size, 16)
    if left == 0 then
      Parser.fields(in, o.maxTrailerSection, o.maxTrailerSection, 400)
      done = true
    else needCrlf = true

  def read(): Int =
    val one = new Array[Byte](1)
    if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

  override def read(b: Array[Byte], off: Int, len: Int): Int =
    if len == 0 then 0
    else
      while left == 0 && !done do advance()
      if done then -1
      else
        val n = in.read(b, off, math.min(len.toLong, left).toInt)
        if n < 0 then throw new HttpStatusException(400, "the connection ended inside a chunk")
        left -= n
        n

private object Wire:
  val CRLF: Array[Byte]      = "\r\n".getBytes(ISO_8859_1)
  val LastChunk: Array[Byte] = "0\r\n\r\n".getBytes(ISO_8859_1)
  val Continue: Array[Byte]  = "HTTP/1.1 100 Continue\r\n\r\n".getBytes(ISO_8859_1)
  val Wake: () => Unit       = () => ()

  private val format = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)
  @volatile private var second = -1L
  @volatile private var text   = ""
  /** The `Date` header, formatted once a second as Undertow does. */
  def date(): String =
    val ms = System.currentTimeMillis()
    if ms / 1000 != second then
      text = format.format(Instant.ofEpochMilli(ms))
      second = ms / 1000
    text

/** One request's side of the seam (6.1). Reads block on the connection's virtual thread; writes block on whichever
  * thread writes, serialised by the connection's lock.
  */
private final class JvmExchangeConnection(conn: ConnectionLoop, val head: Head) extends EngineConnection:
  val tasks                     = new LinkedBlockingQueue[() => Unit]()
  @volatile var keep            = head.keepAlive
  @volatile var finished        = false
  @volatile var upgradeListener: RawConnection => Unit = null
  @volatile var continueSent    = false
  private var body: InputStream = null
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
      // RFC 9110 10.1.1: a server MAY omit 100 Continue when some of the body has already arrived (Undertow does).
      if head.expectContinue && head.hasBody && !started && !conn.input.hasBuffered then
        conn.writeLock.synchronized {
          conn.out.write(Wire.Continue)
          conn.out.flush()
        }
        continueSent = true
      body = if head.chunked then new ChunkedInput(conn.input, conn.options) else new FixedInput(conn.input, head.contentLength)
    body

  def startBody(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    onData = data
    onEnd = end
    onError = error
    pump()

  private def pump(): Unit =
    val buf = new Array[Byte](8192)
    try
      val in = bodyInput()
      while !paused && !bodyEnded do
        val n = in.read(buf, 0, buf.length)
        if n < 0 then
          bodyEnded = true
          onEnd()
        else onData(java.util.Arrays.copyOf(buf, n))
    catch
      case NonFatal(t) =>
        keep = false
        bodyEnded = true
        onError(t)

  def pauseBody(): Unit  = paused = true
  def resumeBody(): Unit =
    if paused then
      paused = false
      execute(() => pump())

  def blockingInput(): InputStream = bodyInput()

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    conn.writeLock.synchronized {
      started = true
      bodyless = head.method == "HEAD" || status < 200 || status == 204 || status == 304
      // RFC 9110 10.1.1: a final status without 100 Continue leaves it open whether the body comes; close after.
      if head.expectContinue && head.hasBody && !continueSent then keep = false
      val sb = new java.lang.StringBuilder(256)
      sb.append("HTTP/1.1 ").append(status).append(' ').append(StatusCodes.reason(status)).append("\r\n")
      var hasDate = false
      for (n, v) <- headers do
        if !hasDate && Ascii.lower(n) == "date" then hasDate = true
        sb.append(n).append(": ").append(v).append("\r\n")
      if !hasDate then sb.append("Date: ").append(Wire.date()).append("\r\n")
      // RFC 9110 8.6: no Content-Length in a 1xx or 204 response.
      if status < 200 || status == 204 then ()
      else
        contentLength match
          case Some(n) =>
            declared = n
            sb.append("Content-Length: ").append(n).append("\r\n")
          case None =>
            if bodyless then ()
            else if head.version == "HTTP/1.1" then
              chunkedResponse = true
              sb.append("Transfer-Encoding: chunked\r\n")
            else keep = false
      if !keep && status != 101 then sb.append("Connection: close\r\n")
      sb.append("\r\n")
      conn.out.write(sb.toString.getBytes(ISO_8859_1))
    }

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    val ok =
      try
        conn.writeLock.synchronized {
          if !bodyless && bytes.length > 0 then
            if chunkedResponse then
              conn.out.write(Integer.toHexString(bytes.length).getBytes(ISO_8859_1))
              conn.out.write(Wire.CRLF)
              conn.out.write(bytes)
              conn.out.write(Wire.CRLF)
            else
              if declared >= 0 && written + bytes.length > declared then
                throw new IllegalStateException(s"the body exceeds its Content-Length of $declared")
              conn.out.write(bytes)
            written += bytes.length
          conn.out.flush()
        }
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
  def canBlock: Boolean               = true

  override def upgrade(listener: RawConnection => Unit): Unit =
    conn.writeLock.synchronized(conn.out.flush())
    upgradeListener = listener
    finished = true
    tasks.offer(Wire.Wake)

  def sourceAddress: String = conn.remote
  def secure: Boolean       = conn.secure

/** A connection's virtual thread: request after request until the connection is closed or not reusable. */
private final class ConnectionLoop(socket: Socket, server: JvmServer) extends Runnable:
  val options             = server.options
  val secure: Boolean     = socket.isInstanceOf[SSLSocket]
  val remote: String      = String.valueOf(socket.getRemoteSocketAddress)
  val writeLock           = new Object
  var input: Input        = null
  var out: BufferedOutputStream = null

  def run(): Unit =
    try
      socket.setTcpNoDelay(true)
      socket match
        case s: SSLSocket =>
          val p = s.getSSLParameters
          p.setApplicationProtocols(Array("http/1.1"))
          s.setSSLParameters(p)
        case _ => ()
      input = new Input(socket.getInputStream, socket)
      out = new BufferedOutputStream(socket.getOutputStream, 16 * 1024)
      var again = true
      while again && server.running do again = serveOne()
    catch case NonFatal(_) => ()
    finally
      closeGracefully()
      server.connections.remove(socket)

  private def serveOne(): Boolean =
    input.deadline = 0L
    socket.setSoTimeout(options.idleTimeoutMillis)
    val hasData = try input.awaitData() catch case _: SocketTimeoutException => false
    if !hasData then false
    else
      input.deadline = System.nanoTime() + options.headTimeoutMillis * 1000000L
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
        socket.setSoTimeout(options.bodyTimeoutMillis)
        val c        = new JvmExchangeConnection(this, head)
        val exchange = new HttpServerExchange(c, head.method, head.target, head.version, head.headers, if secure then "https" else "http")
        exchange.maxEntitySize = options.maxEntitySize
        exchange.errorListener = server.errorListener
        Connectors.executeRootHandler(server.handler, exchange)
        // A dispatched exchange parks this virtual thread until whoever completes it wakes it (6.2).
        while !c.finished do
          val task = c.tasks.take()
          try task() catch case NonFatal(t) => exchange.fail(t)
        var rest = c.tasks.poll()
        while rest != null do
          try rest() catch case NonFatal(_) => ()
          rest = c.tasks.poll()
        if c.upgradeListener != null then
          raw(c.upgradeListener)
          false
        else c.keep && drain(c)

  /** Reads and drops what nobody read of the body, so that the next request can be found; false if it is too long. */
  private def drain(c: JvmExchangeConnection): Boolean =
    if !c.head.hasBody then true
    else if c.head.expectContinue && !c.continueSent then false
    else
      try
        val in    = c.bodyInput()
        val buf   = new Array[Byte](8192)
        var total = 0L
        var n     = in.read(buf, 0, buf.length)
        while n >= 0 && total <= options.maxDrain do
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

  /** After a 101 the connection belongs to the upgrade listener (10.5); this thread reads for it. */
  private def raw(listener: RawConnection => Unit): Unit =
    socket.setSoTimeout(0)
    var data: Array[Byte] => Unit = null
    var end: () => Unit           = () => ()
    val connection = new RawConnection:
      def onData(callback: Array[Byte] => Unit, onEnd: () => Unit): Unit =
        data = callback
        end = onEnd
      def write(bytes: Array[Byte]): Unit = writeLock.synchronized {
        out.write(bytes)
        out.flush()
      }
      def close(): Unit = closeQuietly()
    listener(connection)
    if data != null then
      val buf = new Array[Byte](8192)
      try
        var n = input.read(buf, 0, buf.length)
        while n >= 0 do
          data(java.util.Arrays.copyOf(buf, n))
          n = input.read(buf, 0, buf.length)
      catch case NonFatal(_) => ()
      end()

  def closeQuietly(): Unit = try socket.close() catch case NonFatal(_) => ()

  /** Closes without discarding a response the client has not read yet: output shut, unread input drained briefly. A
    * plain close with unread input would reset the connection and the client could lose the last response.
    */
  private def closeGracefully(): Unit =
    try
      if !socket.isClosed then
        if out != null then writeLock.synchronized(out.flush())
        socket match
          case _: SSLSocket => ()
          case _ =>
            socket.shutdownOutput()
            socket.setSoTimeout(200)
            val in    = socket.getInputStream
            val buf   = new Array[Byte](8192)
            var total = 0
            var n     = in.read(buf)
            while n >= 0 && total < 256 * 1024 do
              total += n
              n = in.read(buf)
    catch case NonFatal(_) => ()
    finally closeQuietly()
