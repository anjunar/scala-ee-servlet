package com.anjunar.scalaee.http.tests

object Args:
  def of(args: Array[String]): Seq[String] = args.toSeq

object PlatformTests:
  def wireClient(port: Int): Unit = WireClient.run(port)

  /** Prints and flushes at once: the wire check waits for the line that names the port. */
  def announce(line: String): Unit =
    System.out.println(line)
    System.out.flush()
