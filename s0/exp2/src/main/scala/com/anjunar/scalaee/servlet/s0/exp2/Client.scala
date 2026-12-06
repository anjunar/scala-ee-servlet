package com.anjunar.scalaee.servlet.s0.exp2

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, InputStream, OutputStream}
import java.net.{InetSocketAddress, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.security.KeyStore
import javax.net.SocketFactory
import javax.net.ssl.{SSLContext, SSLSocket, SSLSocketFactory, TrustManagerFactory, KeyManagerFactory}

import scala.collection.mutable

/** A raw HTTP/1.1 client for the experiments: bytes out, bytes in, responses parsed without trusting the server. */
object Client:
  final case class Response(status: Int, reason: String, headers: Seq[(String, String)], body: Array[Byte], chunked: Boolean):
    def header(name: String): Option[String] = headers.find(_._1.equalsIgnoreCase(name)).map(_._2)
    def text: String                         = new String(body, UTF_8)

  /** What came back on one connection: every byte until the server closed or was silent for `idleMillis`. */
  final case class Raw(bytes: Array[Byte], closed: Boolean, reset: Boolean)

  def crlf(lines: String*): Array[Byte] = (lines.mkString("\r\n") + "\r\n\r\n").getBytes(ISO_8859_1)

  def connect(port: Int, factory: SocketFactory = SocketFactory.getDefault): Socket =
    val s = factory.createSocket()
    s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
    s.setTcpNoDelay(true)
    s

  /** Sends `request` in one write, then reads until the server closes or is silent for `idleMillis`. */
  def talk(port: Int, request: Array[Byte], idleMillis: Int = 400, halfClose: Boolean = false,
           factory: SocketFactory = SocketFactory.getDefault): Raw =
    val s = connect(port, factory)
    try
      val out = s.getOutputStream
      out.write(request)
      out.flush()
      if halfClose && !s.isInstanceOf[SSLSocket] then s.shutdownOutput()
      readAll(s, idleMillis)
    finally s.close()

  def readAll(s: Socket, idleMillis: Int): Raw =
    s.setSoTimeout(idleMillis)
    val in     = s.getInputStream
    val all    = new ByteArrayOutputStream()
    val buf    = new Array[Byte](8192)
    var closed = false
    var reset  = false
    var going  = true
    while going do
      try
        val n = in.read(buf)
        if n < 0 then
          closed = true
          going = false
        else all.write(buf, 0, n)
      catch
        case _: SocketTimeoutException => going = false
        case _: java.io.IOException =>
          reset = true
          closed = true
          going = false
    Raw(all.toByteArray, closed, reset)

  /** Every complete response in `bytes`; a trailing fragment is described, not parsed. */
  def parseAll(bytes: Array[Byte], headRequest: Boolean = false): (Seq[Response], Option[String]) =
    val in  = new ByteArrayInputStream(bytes)
    val out = mutable.ArrayBuffer.empty[Response]
    var problem: Option[String] = None
    while in.available() > 0 && problem.isEmpty do
      try out += read(in, headRequest, untilEnd = true)
      catch case e: Exception => problem = Some(s"${e.getClass.getSimpleName}: ${e.getMessage}")
    (out.toSeq, problem)

  /** One response from `in`: the head, then the body by its framing (RFC 9112 6.3). */
  def read(in: InputStream, headRequest: Boolean, untilEnd: Boolean = false): Response =
    val head = readHead(in)
    val lines = head.split("\r\n").toSeq
    val statusLine = lines.head
    if !statusLine.startsWith("HTTP/1.1 ") && !statusLine.startsWith("HTTP/1.0 ") then
      throw new IllegalStateException(s"not a status line: '${statusLine.take(60)}'")
    val code    = statusLine.substring(9, 12).toInt
    val reason  = if statusLine.length > 13 then statusLine.substring(13) else ""
    val headers = lines.tail.map { l =>
      val i = l.indexOf(':')
      l.substring(0, i) -> l.substring(i + 1).trim
    }
    def h(n: String) = headers.find(_._1.equalsIgnoreCase(n)).map(_._2)
    val chunked = h("Transfer-Encoding").exists(_.equalsIgnoreCase("chunked"))
    val body =
      if headRequest || code < 200 || code == 204 || code == 304 then Array.emptyByteArray
      else if chunked then readChunked(in)
      else
        h("Content-Length") match
          case Some(n) => readN(in, n.toInt)
          case None    => if untilEnd then in.readAllBytes() else Array.emptyByteArray
    Response(code, reason, headers, body, chunked)

  private def readHead(in: InputStream): String =
    val b     = new ByteArrayOutputStream()
    var state = 0
    while state < 4 do
      val c = in.read()
      if c < 0 then throw new EOFException(s"the connection ended inside a response head (${b.size()} bytes)")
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
    if c < 0 then throw new EOFException("the connection ended inside a chunk line")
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

  /** A response as one line for a log: status, headers without `Date`, the body escaped. */
  def show(r: Response): String =
    val hs = r.headers.filterNot(_._1.equalsIgnoreCase("Date")).map((n, v) => s"$n: $v").mkString("; ")
    val body = if r.body.length > 120 then s"${r.body.length} bytes" else esc(new String(r.body, ISO_8859_1))
    s"${r.status} ${r.reason}${if hs.isEmpty then "" else s" [$hs]"}${if r.body.isEmpty then "" else s" body '$body'"}"

  def esc(s: String): String = s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  // -- TLS --------------------------------------------------------------------------------------------------------------

  def keyStore(path: String, password: String): KeyStore =
    val ks = KeyStore.getInstance("PKCS12")
    val in = new java.io.FileInputStream(path)
    try ks.load(in, password.toCharArray) finally in.close()
    ks

  def serverContext(ks: KeyStore, password: String): SSLContext =
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    kmf.init(ks, password.toCharArray)
    val ctx = SSLContext.getInstance("TLS")
    ctx.init(kmf.getKeyManagers, null, null)
    ctx

  /** A client that trusts exactly the certificate in `ks`, and offers ALPN `http/1.1`. */
  def clientFactory(ks: KeyStore): SSLSocketFactory =
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    tmf.init(ks)
    val ctx = SSLContext.getInstance("TLS")
    ctx.init(null, tmf.getTrustManagers, null)
    val base = ctx.getSocketFactory
    new SSLSocketFactory:
      private def alpn(s: java.net.Socket): java.net.Socket =
        s match
          case ssl: SSLSocket =>
            val p = ssl.getSSLParameters
            p.setApplicationProtocols(Array("http/1.1"))
            ssl.setSSLParameters(p)
          case _ => ()
        s
      def getDefaultCipherSuites: Array[String] = base.getDefaultCipherSuites
      def getSupportedCipherSuites: Array[String] = base.getSupportedCipherSuites
      def createSocket(s: java.net.Socket, host: String, port: Int, autoClose: Boolean) = alpn(base.createSocket(s, host, port, autoClose))
      override def createSocket(): java.net.Socket = alpn(base.createSocket())
      def createSocket(host: String, port: Int) = alpn(base.createSocket(host, port))
      def createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int) = alpn(base.createSocket(host, port, localHost, localPort))
      def createSocket(host: java.net.InetAddress, port: Int) = alpn(base.createSocket(host, port))
      def createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int) = alpn(base.createSocket(address, port, localAddress, localPort))
