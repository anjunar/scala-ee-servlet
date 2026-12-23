package com.anjunar.scalaee.http.tests

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("node:fs", JSImport.Namespace)
private object TestFs extends js.Object:
  def readFileSync(path: String, encoding: String): String = js.native

@js.native
@JSImport("node:zlib", JSImport.Namespace)
private object TestZlib extends js.Object:
  def gunzipSync(buffer: js.typedarray.Uint8Array): js.typedarray.Uint8Array = js.native

/** A Scala.js program's `main` gets no arguments: they are Node's `process.argv` after the script. */
object Args:
  def of(args: Array[String]): Seq[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toSeq.drop(2)

object PlatformTests:
  def wireClient(port: Int): Unit = throw new UnsupportedOperationException("the wire client runs on the JVM")
  def tlsClient(port: Int, dir: String): Unit = throw new UnsupportedOperationException("the TLS client runs on the JVM")
  def fuzz(cases: Int, seed: Long, out: String): Unit = throw new UnsupportedOperationException("the fuzzer runs on the JVM")
  def readText(path: String): String =
    TestFs.readFileSync(path, "utf8")
  def gunzip(bytes: Array[Byte]): Array[Byte] =
    import scala.scalajs.js.typedarray.*
    val out = TestZlib.gunzipSync(new Uint8Array(bytes.toTypedArray.buffer))
    new Int8Array(out.buffer, out.byteOffset, out.length).toArray

  /** Runs the task in a later turn; on the JVM on a virtual thread of its own. */
  def elsewhere(task: () => Unit): Unit =
    val _ = js.timers.setTimeout(0)(task())

  /** Prints and flushes at once: the wire check waits for the line that names the port. */
  def announce(line: String): Unit = js.Dynamic.global.process.stdout.write(line + "\n")
