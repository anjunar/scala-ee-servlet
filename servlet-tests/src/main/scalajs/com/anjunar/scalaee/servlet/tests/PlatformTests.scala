package com.anjunar.scalaee.servlet.tests

import scala.scalajs.js

import com.anjunar.scalaee.http.{HttpHandler, HttpServer}
import com.anjunar.scalaee.http.testing.{InMemoryEngine, ManualScheduler, TestRequest}

/** A Scala.js program's `main` gets no arguments: they are Node's `process.argv` after the script. */
object Args:
  def of(args: Array[String]): Seq[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toSeq.drop(2)

object PlatformTests:
  /** Whether the platform gives contract A (docs/ARCHITECTURE.md 7.3): not on Node.js before S4. */
  val canStream: Boolean = false
  val name: String       = "node"

  def announce(line: String): Unit = js.Dynamic.global.process.stdout.write(line + "\n")

  def nanoTime(): Long = System.nanoTime()

  def uptimeMillis(): Option[Long] = Some((js.Dynamic.global.process.uptime().asInstanceOf[Double] * 1000).toLong)

  def allocatedBytes(): Option[Long] = None

  /** On Node.js the probe asks through the in-memory engine: a socket client would need the event loop to turn, which
    * a synchronous probe does not give it. B-S2 is the native image's measure.
    */
  def firstResponse(handler: HttpHandler, target: String): String =
    val engine = new InMemoryEngine(new ManualScheduler(0L), blocking = false)
    HttpServer.builder.engine(engine).setHandler(handler).onError((_, _) => ()).build().start()
    val r = engine.send(TestRequest.get(target))
    s"in-memory ${r.status}; body '${r.text}'"
