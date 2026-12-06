package com.anjunar.scalaee.http.tests

import scala.scalajs.js

/** A Scala.js program's `main` gets no arguments: they are Node's `process.argv` after the script. */
object Args:
  def of(args: Array[String]): Seq[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toSeq.drop(2)

object PlatformTests:
  def wireClient(port: Int): Unit = throw new UnsupportedOperationException("the wire client runs on the JVM")

  /** Prints and flushes at once: the wire check waits for the line that names the port. */
  def announce(line: String): Unit = js.Dynamic.global.process.stdout.write(line + "\n")
