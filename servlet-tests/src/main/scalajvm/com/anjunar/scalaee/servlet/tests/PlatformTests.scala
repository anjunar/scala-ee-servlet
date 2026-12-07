package com.anjunar.scalaee.servlet.tests

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.{HttpHandler, HttpServer}

object Args:
  def of(args: Array[String]): Seq[String] = args.toSeq

object PlatformTests:
  /** Whether the platform gives contract A (docs/ARCHITECTURE.md 7.3). */
  val canStream: Boolean = true
  val name: String       = "jvm"

  def announce(line: String): Unit =
    System.out.println(line)
    System.out.flush()

  /** B-S5's suspension (15.2) exists on Node.js linked to WebAssembly only; a thread blocks instead. */
  def suspendOnce(): Unit = ()

  def nanoTime(): Long = System.nanoTime()

  /** A path under the platform's temporary directory, where a relative multipart location is (Spec 3.2). */
  def tempPath(parts: String*): String =
    parts.foldLeft(java.nio.file.Path.of(System.getProperty("java.io.tmpdir")))(_.resolve(_)).toString

  def slurp(path: String): Array[Byte] = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(path))

  def remove(path: String): Unit = java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(path))

  /** The number of entries of a directory; 0 for one that does not exist. */
  def fileCount(directory: String): Int =
    val names = new java.io.File(directory).list()
    if names == null then 0 else names.length

  /** The servlet wire tests against a running `ServletWireServer`: the client is the JVM's. */
  def wireClient(port: Int): Unit = ServletWireClient.run(port)

  /** Milliseconds since the process started, where the platform tells. */
  def uptimeMillis(): Option[Long] =
    val start = ProcessHandle.current().info().startInstant()
    if start.isPresent then Some(java.time.Duration.between(start.get, java.time.Instant.now()).toMillis) else None

  /** Bytes the current thread has allocated (HotSpot's `com.sun.management.ThreadMXBean`), where the platform tells. */
  def allocatedBytes(): Option[Long] =
    java.lang.management.ManagementFactory.getThreadMXBean match
      case b: com.sun.management.ThreadMXBean if b.isThreadAllocatedMemorySupported =>
        if !b.isThreadAllocatedMemoryEnabled then b.setThreadAllocatedMemoryEnabled(true)
        Some(b.getCurrentThreadAllocatedBytes)
      case _ => None

  /** Starts `handler` on the platform's engine on a free port, asks `GET target` over a socket and returns the status
    * line and the body; stops the server again.
    */
  def firstResponse(handler: HttpHandler, target: String): String =
    val server = HttpServer.builder.addHttpListener(0, "127.0.0.1").onError((_, _) => ()).setHandler(handler).build()
    val port   = Await.result(server.start(), 30.seconds).head.address.port
    val socket = new java.net.Socket("127.0.0.1", port)
    try
      socket.getOutputStream.write(s"GET $target HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(UTF_8))
      socket.getOutputStream.flush()
      val in  = socket.getInputStream
      val out = new ByteArrayOutputStream()
      val buf = new Array[Byte](4096)
      var n   = in.read(buf)
      while n >= 0 do
        out.write(buf, 0, n)
        n = in.read(buf)
      val text = new String(out.toByteArray, UTF_8)
      val head = text.takeWhile(_ != '\r')
      val body = text.indexOf("\r\n\r\n") match
        case -1 => ""
        case i  => text.substring(i + 4)
      s"$head; body '$body'"
    finally
      socket.close()
      Await.result(server.stop(), 30.seconds)
