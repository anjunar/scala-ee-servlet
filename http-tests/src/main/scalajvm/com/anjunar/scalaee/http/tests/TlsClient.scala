package com.anjunar.scalaee.http.tests

import java.io.ByteArrayInputStream
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.{ISO_8859_1, US_ASCII}
import java.nio.file.{Files, Path}
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.{SSLContext, SSLSocket, TrustManagerFactory}

import scala.util.control.NonFatal

/** The TLS check's client (S6, docs/ARCHITECTURE.md 6.2, 6.3): the JVM's `SSLSocket`, trusting only the test
  * certificate of `<dir>/cert.pem`, against the wire server listening with TLS. One line per case, the same form as the
  * wire check's, so that the engines can be compared case by case.
  */
object TlsClient:
  private def b(s: String): Array[Byte] = s.getBytes(ISO_8859_1)
  private def r(lines: String*): Array[Byte] = b(lines.mkString("\r\n") + "\r\n\r\n")

  def run(port: Int, dir: String): Unit =
    val context = trusting(Files.readString(Path.of(dir, "cert.pem")))
    def connect(): SSLSocket =
      val s = context.getSocketFactory.createSocket().asInstanceOf[SSLSocket]
      val p = s.getSSLParameters
      p.setApplicationProtocols(Array("http/1.1"))
      p.setEndpointIdentificationAlgorithm("HTTPS")
      p.setServerNames(java.util.List.of(new javax.net.ssl.SNIHostName("localhost")))
      s.setSSLParameters(p)
      s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
      s.startHandshake()
      s

    def exchange(name: String, request: Array[Byte], idleMillis: Int = 1500): Unit =
      val line =
        try
          val s = connect()
          try
            s.getOutputStream.write(request)
            s.getOutputStream.flush()
            val raw         = WireClient.readAll(s, idleMillis)
            val (rs, issue) = WireClient.parseAll(raw.bytes, headRequest = false)
            val shown       = rs.map(WireClient.show).mkString(" | ")
            s"$shown${issue.fold("")(i => s" | $i")}${if raw.closed then " | closed" else ""}"
          finally s.close()
        catch case NonFatal(t) => s"failed: ${t.getClass.getSimpleName}"
      println(s"tls/$name: $line")

    println("=== tls")
    // The handshake: TLS 1.3 by the platforms' defaults, ALPN http/1.1, the certificate checked against `localhost`.
    val handshake =
      try
        val s = connect()
        try s"${s.getSession.getProtocol} alpn=${s.getApplicationProtocol}"
        finally s.close()
      catch case NonFatal(t) => s"failed: ${t.getClass.getSimpleName}"
    println(s"tls/handshake: $handshake")
    exchange("hello", r("GET /hello HTTP/1.1", "Host: localhost"))
    exchange("scheme", r("GET /scheme HTTP/1.1", "Host: localhost"))
    exchange("keep-alive-two-requests", r("GET /hello HTTP/1.1", "Host: localhost") ++ r("GET /scheme HTTP/1.1", "Host: localhost"))
    val body = "x" * 50000
    exchange("post-50000", b(s"POST /count HTTP/1.1\r\nHost: localhost\r\nContent-Length: ${body.length}\r\n\r\n$body"))
    exchange("chunked-upload", b("POST /count HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"))
    exchange("big-200000", r("GET /big?n=200000 HTTP/1.1", "Host: localhost"))
    exchange("chunked-response", r("GET /chunks HTTP/1.1", "Host: localhost"))
    println(s"tls/gzip: ${gzip(connect)}")
    exchange("close", r("GET /close HTTP/1.1", "Host: localhost"))
    exchange("upgrade-echo", r("GET /upgrade HTTP/1.1", "Host: localhost", "Connection: Upgrade", "Upgrade: echo") ++ b("ping"))
    // An upgraded exchange knows it came over TLS (the Anjunar stack audit's A-S6: Node's said http in 1.0).
    val upgradeScheme =
      try
        val s = connect()
        try
          s.getOutputStream.write(r("GET /seam HTTP/1.1", "Host: localhost", "Connection: Upgrade", "Upgrade: seam"))
          s.getOutputStream.flush()
          val head = new String(WireClient.readAll(s, 400).bytes, ISO_8859_1)
          if !head.startsWith("HTTP/1.1 101") then s"no 101 (${head.linesIterator.nextOption().getOrElse("")})"
          else
            s.getOutputStream.write(b("scheme"))
            s.getOutputStream.flush()
            s"101 then '${new String(WireClient.readAll(s, 400).bytes, ISO_8859_1)}'"
        finally s.close()
      catch case NonFatal(t) => s"failed: ${t.getClass.getSimpleName}"
    println(s"tls/upgrade-scheme: $upgradeScheme")
    // A-S2: a client that reads none of a response; on the JVM the stuck write holds the SSL socket's write lock.
    val ask: Array[Byte] => String = q =>
      val s = connect()
      try
        s.getOutputStream.write(q)
        s.getOutputStream.flush()
        WireClient.parseAll(WireClient.readAll(s, 400).bytes, headRequest = false)._1.headOption
          .fold("no answer")(a => new String(a.body, ISO_8859_1))
      finally s.close()
    println(s"tls/write-timeout: ${WireClient.writeTimeout(() => connect(), ask)}")
    println(s"tls/upgrade-write-timeout: ${WireClient.upgradeWriteTimeout(() => connect(), ask)}")
    exchange("bad-request", r("GET /hello HTTP/1.1"))
    println(s"tls/plain-http-to-tls-port: ${plain(port)}")
    println(s"tls/untrusted-client: ${untrusted(port)}")
    exchange("shutdown", r("GET /shutdown HTTP/1.1", "Host: localhost"))

  /** A response compressed by `EncodingHandler` on the engine: its head, and its body decoded on the JVM; the bytes
    * themselves differ between `java.util.zip` and `node:zlib`.
    */
  private def gzip(connect: () => SSLSocket): String =
    try
      val s = connect()
      try
        s.getOutputStream.write(r("GET /gzip HTTP/1.1", "Host: localhost", "Accept-Encoding: gzip"))
        s.getOutputStream.flush()
        val (rs, issue) = WireClient.parseAll(WireClient.readAll(s, 1500).bytes, headRequest = false)
        rs.headOption.fold(s"no response${issue.fold("")(i => s" | $i")}") { x =>
          def h(n: String) = x.headers.find(_._1.equalsIgnoreCase(n)).fold("-")(_._2)
          val decoded = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(x.body)).readAllBytes()
          val ok      = decoded.indices.forall(i => decoded(i) == ('a' + i % 26).toByte)
          s"${x.status} Content-Encoding=${h("Content-Encoding")} Transfer-Encoding=${h("Transfer-Encoding")} Vary=${h("Vary")} " +
            s"decoded ${decoded.length} bytes ${if ok then "as sent" else "CORRUPT"}, smaller ${x.body.length < decoded.length}"
        }
      finally s.close()
    catch case NonFatal(t) => s"failed: ${t.getClass.getSimpleName}"

  /** A plain HTTP request to the TLS port: no HTTP response may come back. */
  private def plain(port: Int): String =
    val s = new Socket()
    try
      s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
      s.getOutputStream.write(r("GET /hello HTTP/1.1", "Host: localhost"))
      s.getOutputStream.flush()
      val raw = WireClient.readAll(s, 1500)
      if new String(raw.bytes, US_ASCII).startsWith("HTTP/") then s"an HTTP response: ${raw.bytes.length} bytes"
      else s"no HTTP response${if raw.closed then ", closed" else ", open"}"
    catch case NonFatal(t) => s"failed: ${t.getClass.getSimpleName}"
    finally s.close()

  /** A client that trusts nothing: the handshake fails on the client's side. */
  private def untrusted(port: Int): String =
    try
      val context = SSLContext.getInstance("TLS")
      val tmf     = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
      val store   = KeyStore.getInstance("PKCS12")
      store.load(null, null)
      tmf.init(store)
      context.init(null, tmf.getTrustManagers, null)
      val s = context.getSocketFactory.createSocket("127.0.0.1", port).asInstanceOf[SSLSocket]
      try { s.startHandshake(); "handshake succeeded" }
      finally s.close()
    catch case NonFatal(t) => s"refused by the client: ${t.getClass.getSimpleName}"

  private def trusting(pem: String): SSLContext =
    val store = KeyStore.getInstance("PKCS12")
    store.load(null, null)
    store.setCertificateEntry("test", CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem.getBytes(US_ASCII))))
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    tmf.init(store)
    val context = SSLContext.getInstance("TLS")
    context.init(null, tmf.getTrustManagers, null)
    context
