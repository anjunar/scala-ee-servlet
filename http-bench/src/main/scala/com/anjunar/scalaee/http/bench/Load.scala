package com.anjunar.scalaee.http.bench

import java.io.{EOFException, InputStream}
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicInteger, AtomicLong}

/** B-S1's and B-S3's load (copied from S0's experiment 2): `connections` kept-alive connections, each on its own platform thread, sending one request, reading
  * one response, again; a warm-up, then a measured period. Latency in a histogram of 1 µs buckets up to 200 ms.
  */
object Load:
  final case class Result(connections: Int, requests: Long, seconds: Double, errors: Long, p50: Double, p90: Double, p99: Double, p999: Double, max: Double):
    def rps: Double = requests / seconds
    def show: String =
      f"$connections%4d conns  ${rps}%,10.0f req/s  p50 ${p50}%7.1f µs  p90 ${p90}%7.1f µs  p99 ${p99}%8.1f µs  p99.9 ${p999}%8.1f µs  max ${max / 1000}%7.1f ms  errors $errors"

  private val Buckets = 200000

  def run(port: Int, path: String, connections: Int, warmupSeconds: Int, seconds: Int): Result =
    val request = s"GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(ISO_8859_1)
    val phase   = new AtomicInteger(0)
    val errors  = new AtomicLong
    val hists   = Array.fill(connections)(new Array[Long](Buckets + 1))
    val maxes   = new Array[Long](connections)
    val counts  = new Array[Long](connections)
    val ready   = new CountDownLatch(connections)
    val done    = new CountDownLatch(connections)
    for i <- 0 until connections do
      Thread.ofPlatform().daemon(true).start(() =>
        val hist = hists(i)
        var s: Socket = null
        try
          s = new Socket()
          s.connect(new InetSocketAddress("127.0.0.1", port))
          s.setTcpNoDelay(true)
          val out = s.getOutputStream
          val in  = new Reader(s.getInputStream)
          ready.countDown()
          while phase.get < 2 do
            val t0 = System.nanoTime()
            out.write(request)
            out.flush()
            val ok = in.response()
            val t  = (System.nanoTime() - t0) / 1000
            if !ok then errors.incrementAndGet()
            if phase.get == 1 then
              hist(if t >= Buckets then Buckets else t.toInt) += 1
              counts(i) += 1
              if t > maxes(i) then maxes(i) = t
        catch
          case _: Throwable =>
            errors.incrementAndGet()
            ready.countDown()
        finally
          if s != null then s.close()
          done.countDown())
    ready.await()
    Thread.sleep(warmupSeconds * 1000L)
    phase.set(1)
    val t0 = System.nanoTime()
    Thread.sleep(seconds * 1000L)
    phase.set(2)
    val elapsed = (System.nanoTime() - t0) / 1e9
    done.await()
    val merged = new Array[Long](Buckets + 1)
    for h <- hists; j <- 0 to Buckets do merged(j) += h(j)
    val total = counts.sum
    def pct(p: Double): Double =
      val target = math.ceil(total * p).toLong
      var acc    = 0L
      var j      = 0
      while j <= Buckets && acc < target do
        acc += merged(j)
        j += 1
      (j - 1).toDouble
    Result(connections, total, elapsed, errors.get, pct(0.5), pct(0.9), pct(0.99), pct(0.999), maxes.max.toDouble)

  /** Reads one response: the head up to CRLF CRLF, then `Content-Length` bytes or chunks. */
  private final class Reader(in: InputStream):
    private val buf = new Array[Byte](64 * 1024)
    private var pos = 0
    private var lim = 0

    private def fill(): Unit =
      if pos == lim then
        val n = in.read(buf, 0, buf.length)
        if n < 0 then throw new EOFException
        pos = 0
        lim = n

    private def byte(): Int =
      fill()
      val b = buf(pos)
      pos += 1
      b

    private def line(): String =
      val sb = new java.lang.StringBuilder
      var c  = byte()
      while c != '\n' do
        if c != '\r' then sb.append(c.toChar)
        c = byte()
      sb.toString

    private def skip(n0: Long): Unit =
      var n = n0
      while n > 0 do
        fill()
        val k = math.min(n, (lim - pos).toLong).toInt
        pos += k
        n -= k

    def response(): Boolean =
      val status  = line()
      var length  = -1L
      var chunked = false
      var l       = line()
      while l.nonEmpty do
        val i = l.indexOf(':')
        val n = l.substring(0, i)
        if n.equalsIgnoreCase("Content-Length") then length = l.substring(i + 1).trim.toLong
        else if n.equalsIgnoreCase("Transfer-Encoding") then chunked = true
        l = line()
      if chunked then
        var size = java.lang.Long.parseLong(line().takeWhile(_ != ';'), 16)
        while size > 0 do
          skip(size)
          line()
          size = java.lang.Long.parseLong(line().takeWhile(_ != ';'), 16)
        line()
      else if length > 0 then skip(length)
      status.startsWith("HTTP/1.1 200")
