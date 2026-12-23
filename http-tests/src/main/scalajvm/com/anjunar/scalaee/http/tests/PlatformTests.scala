package com.anjunar.scalaee.http.tests

object Args:
  def of(args: Array[String]): Seq[String] = args.toSeq

object PlatformTests:
  def wireClient(port: Int): Unit = WireClient.run(port)
  def tlsClient(port: Int, dir: String): Unit = TlsClient.run(port, dir)
  def fuzz(cases: Int, seed: Long, out: String): Unit = Fuzz.run(cases, seed, out)
  def readText(path: String): String = java.nio.file.Files.readString(java.nio.file.Path.of(path))
  def gunzip(bytes: Array[Byte]): Array[Byte] =
    new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(bytes)).readAllBytes()

  /** Runs the task on a virtual thread of its own; on Node.js in a later turn. */
  def elsewhere(task: () => Unit): Unit =
    val _ = Thread.ofVirtual().start(() => task())

  /** Prints and flushes at once: the wire check waits for the line that names the port. */
  def announce(line: String): Unit =
    System.out.println(line)
    System.out.flush()
