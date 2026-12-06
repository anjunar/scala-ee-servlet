package com.anjunar.scalaee.servlet.s0.exp3

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, InputStream}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.collection.mutable
import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.Uint8Array

import com.anjunar.scalaee.servlet.s0.node.{Bytes, NodeSocket}

@js.native
@JSImport("node:net", JSImport.Namespace)
private object NodeNet extends js.Object:
  def createConnection(port: Int, host: String): NodeSocket = js.native

/** A raw HTTP/1.1 client on `node:net` for experiment 3; the parsing is the JVM client's of experiment 2. */
object NodeClient:
  final case class Response(status: Int, reason: String, headers: Seq[(String, String)], body: Array[Byte]):
    def header(name: String): Option[String] = headers.find(_._1.equalsIgnoreCase(name)).map(_._2)

  final case class Raw(bytes: Array[Byte], closed: Boolean)

  def crlf(lines: String*): Array[Byte] = (lines.mkString("\r\n") + "\r\n\r\n").getBytes(ISO_8859_1)

  def setTimeout(ms: Int)(body: => Unit): js.Dynamic =
    js.Dynamic.global.setTimeout((() => body): js.Function0[Unit], ms)
  def clearTimeout(handle: js.Dynamic): Unit = js.Dynamic.global.clearTimeout(handle)

  def sleep(ms: Int): Future[Unit] =
    val p = Promise[Unit]()
    setTimeout(ms)(p.success(()))
    p.future

  /** One connection: `request` written at once, then everything until the server closes or is silent for `idleMillis`. */
  def talk(port: Int, request: Array[Byte], idleMillis: Int = 400, halfClose: Boolean = false): Future[Raw] =
    val p      = Promise[Raw]()
    val all    = new ByteArrayOutputStream()
    val socket = NodeClient.connect(port)
    var timer: js.Dynamic = null
    def finish(closed: Boolean): Unit =
      if !p.isCompleted then
        if timer != null then clearTimeout(timer)
        p.success(Raw(all.toByteArray, closed))
        socket.destroy()
    def arm(): Unit =
      if timer != null then clearTimeout(timer)
      timer = setTimeout(idleMillis)(finish(closed = false))
    socket.on("connect", () =>
      if request.nonEmpty then socket.write(Bytes.toJS(request))
      if halfClose then socket.end()
      arm())
    socket.on("data", (chunk: Uint8Array) =>
      val b = Bytes.toScala(chunk)
      all.write(b, 0, b.length)
      arm())
    socket.on("close", () => finish(closed = true))
    socket.on("error", (_: js.Any) => finish(closed = true))
    p.future

  def connect(port: Int): NodeSocket =
    val s = NodeNet.createConnection(port, "127.0.0.1")
    s.setNoDelay(true)
    s

  /** A kept-alive connection whose bytes are collected; `next` waits until a whole response is there. */
  final class Conversation(port: Int):
    val socket                    = connect(port)
    private val buffer            = new ByteArrayOutputStream()
    private var consumed          = 0
    private var waiting: Option[() => Unit] = None
    private val connected         = Promise[Unit]()
    var closed                    = false
    socket.on("connect", () => connected.success(()))
    socket.on("data", (chunk: Uint8Array) =>
      val b = Bytes.toScala(chunk)
      buffer.write(b, 0, b.length)
      waiting.foreach(_()))
    socket.on("close", () =>
      closed = true
      waiting.foreach(_()))
    socket.on("error", (_: js.Any) => ())

    def ready: Future[Unit] = connected.future
    def send(bytes: Array[Byte]): Boolean = socket.write(Bytes.toJS(bytes))

    /** The next whole response (a 1xx included), or a failure if the connection closes first. */
    def next(head: Boolean = false): Future[Response] =
      val p = Promise[Response]()
      def attempt(): Unit =
        val all = buffer.toByteArray
        val in  = new ByteArrayInputStream(all, consumed, all.length - consumed)
        val before = in.available()
        try
          val r = read(in, head)
          consumed += before - in.available()
          waiting = None
          p.success(r)
        catch
          case _: EOFException =>
            if closed then
              waiting = None
              p.failure(new EOFException("closed before a whole response"))
      waiting = Some(() => attempt())
      attempt()
      p.future

    /** The bytes received after the last whole response. */
    def rest(): Array[Byte] =
      val all = buffer.toByteArray
      java.util.Arrays.copyOfRange(all, consumed, all.length)

    def close(): Unit = socket.destroy()

  def parseAll(bytes: Array[Byte], head: Boolean = false): (Seq[Response], Option[String]) =
    val in  = new ByteArrayInputStream(bytes)
    val out = mutable.ArrayBuffer.empty[Response]
    var problem: Option[String] = None
    while in.available() > 0 && problem.isEmpty do
      try out += read(in, head, untilEnd = true)
      catch case e: Exception => problem = Some(s"${e.getClass.getSimpleName}: ${e.getMessage}")
    (out.toSeq, problem)

  def read(in: InputStream, head: Boolean, untilEnd: Boolean = false): Response =
    val text  = readHead(in)
    val lines = text.split("\r\n").toSeq
    val sl    = lines.head
    if !sl.startsWith("HTTP/1.1 ") && !sl.startsWith("HTTP/1.0 ") then throw new IllegalStateException(s"not a status line: '${sl.take(60)}'")
    val code    = sl.substring(9, 12).toInt
    val reason  = if sl.length > 13 then sl.substring(13) else ""
    val headers = lines.tail.map { l =>
      val i = l.indexOf(':')
      l.substring(0, i) -> l.substring(i + 1).trim
    }
    def h(n: String) = headers.find(_._1.equalsIgnoreCase(n)).map(_._2)
    val body =
      if head || code < 200 || code == 204 || code == 304 then Array.emptyByteArray
      else if h("Transfer-Encoding").exists(_.equalsIgnoreCase("chunked")) then readChunked(in)
      else h("Content-Length") match
        case Some(n) => readN(in, n.toInt)
        case None    => if untilEnd then in.readAllBytes() else Array.emptyByteArray
    Response(code, reason, headers, body)

  private def readHead(in: InputStream): String =
    val b     = new ByteArrayOutputStream()
    var state = 0
    while state < 4 do
      val c = in.read()
      if c < 0 then throw new EOFException("inside a response head")
      b.write(c)
      state =
        if c == 13 then (if state == 0 || state == 2 then state + 1 else 1)
        else if c == 10 && (state == 1 || state == 3) then state + 1
        else 0
    val s = new String(b.toByteArray, ISO_8859_1)
    s.substring(0, s.length - 4)

  private def readN(in: InputStream, n: Int): Array[Byte] =
    val a = in.readNBytes(n)
    if a.length < n then throw new EOFException(s"body ended after ${a.length} of $n bytes")
    a

  private def readLine(in: InputStream): String =
    val b = new ByteArrayOutputStream()
    var c = in.read()
    while c >= 0 && c != '\n' do
      if c != '\r' then b.write(c)
      c = in.read()
    if c < 0 then throw new EOFException("inside a chunk line")
    new String(b.toByteArray, ISO_8859_1)

  private def readChunked(in: InputStream): Array[Byte] =
    val out  = new ByteArrayOutputStream()
    var size = Integer.parseInt(readLine(in).takeWhile(_ != ';'), 16)
    while size > 0 do
      out.write(readN(in, size))
      readLine(in)
      size = Integer.parseInt(readLine(in).takeWhile(_ != ';'), 16)
    var trailer = readLine(in)
    while trailer.nonEmpty do trailer = readLine(in)
    out.toByteArray

  /** Node adds `Date`, `Connection: keep-alive` and `Keep-Alive` on its own; the log leaves them out. */
  private val engineHeaders = Set("date", "connection", "keep-alive")

  def show(r: Response): String =
    val hs   = r.headers.filterNot(h => engineHeaders.contains(h._1.toLowerCase)).map((n, v) => s"$n: $v").mkString("; ")
    val body = if r.body.length > 120 then s"${r.body.length} bytes" else esc(new String(r.body, ISO_8859_1))
    val conn = r.header("Connection").filter(_.equalsIgnoreCase("close")).fold("")(_ => " {Connection: close}")
    s"${r.status} ${r.reason}${if hs.isEmpty then "" else s" [$hs]"}$conn${if r.body.isEmpty then "" else s" body '$body'"}"

  def esc(s: String): String = s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")
