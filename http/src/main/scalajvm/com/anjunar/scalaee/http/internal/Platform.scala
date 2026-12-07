package com.anjunar.scalaee.http.internal

import java.nio.file.Path

import com.anjunar.scalaee.http.ResourceManager
import com.anjunar.scalaee.http.spi.Engine

/** The JVM's side of the few platform services the core needs (docs/ARCHITECTURE.md 6.1). */
object Platform:
  val name: String = "jvm"
  private val random = new java.security.SecureRandom()

  /** From the platform's cryptographic generator (9.2). */
  def randomBytes(n: Int): Array[Byte] =
    val bytes = new Array[Byte](n)
    random.nextBytes(bytes)
    bytes

  def defaultEngine(): Engine = new jvm.JvmEngine

  /** gzip for `EncodingHandler` (5.4). */
  private[http] def gzip(): Compressor = new JvmGzip

  /** A directory on the file system (5.4), served by `jvm.PathResourceManager`. */
  def directoryResources(root: String): ResourceManager = new jvm.PathResourceManager(Path.of(root).toAbsolutePath.normalize)

/** gzip through `java.util.zip.Deflater` (raw deflate with the gzip header and trailer written here), one stream for the
  * whole body, each part flushed with `SYNC_FLUSH`.
  */
private[http] final class JvmGzip extends Compressor:
  private val deflater = new java.util.zip.Deflater(6, true)
  private val crc      = new java.util.zip.CRC32
  private var size     = 0L
  private var header   = true
  private val buf      = new Array[Byte](16 * 1024)

  private def drain(out: java.io.ByteArrayOutputStream, flush: Int): Unit =
    var n = deflater.deflate(buf, 0, buf.length, flush)
    while n > 0 do
      out.write(buf, 0, n)
      n = if n == buf.length || flush == java.util.zip.Deflater.FULL_FLUSH then deflater.deflate(buf, 0, buf.length, flush) else 0

  private def start(out: java.io.ByteArrayOutputStream): Unit =
    if header then
      header = false
      out.write(Array[Byte](0x1f, 0x8b.toByte, 8, 0, 0, 0, 0, 0, 0, 0xff.toByte))

  def part(bytes: Array[Byte]): Array[Byte] =
    val out = new java.io.ByteArrayOutputStream(bytes.length / 2 + 32)
    start(out)
    crc.update(bytes)
    size += bytes.length
    deflater.setInput(bytes)
    while !deflater.needsInput do drain(out, java.util.zip.Deflater.NO_FLUSH)
    drain(out, java.util.zip.Deflater.SYNC_FLUSH)
    out.toByteArray

  def end(): Array[Byte] =
    val out = new java.io.ByteArrayOutputStream(64)
    start(out)
    deflater.finish()
    while !deflater.finished do
      val n = deflater.deflate(buf)
      out.write(buf, 0, n)
    deflater.end()
    val c = crc.getValue
    val s = size & 0xffffffffL
    for v <- Seq(c, s); i <- 0 until 4 do out.write(((v >>> (8 * i)) & 0xff).toInt)
    out.toByteArray
