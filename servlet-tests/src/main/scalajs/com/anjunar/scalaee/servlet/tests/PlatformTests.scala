package com.anjunar.scalaee.servlet.tests

import scala.scalajs.js

import com.anjunar.scalaee.http.{HttpHandler, HttpServer}
import com.anjunar.scalaee.http.testing.{InMemoryEngine, ManualScheduler, TestRequest}

/** A Scala.js program's `main` gets no arguments: they are Node's `process.argv` after the script. */
object Args:
  def of(args: Array[String]): Seq[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toSeq.drop(2)

object PlatformTests:
  /** Whether the platform can give contract A (docs/ARCHITECTURE.md 7.3): linked to WebAssembly, with direct style. */
  val canStream: Boolean = scala.scalajs.LinkingInfo.isWebAssembly
  val name: String       = "node"

  def announce(line: String): Unit = js.Dynamic.global.process.stdout.write(line + "\n")

  /** One suspension of the running turn under direct style (B-S5, 15.2): an orphan `js.await` on a settled promise, as
    * S0's experiment 4 measured it, inside the interceptors of `Suspension` (7.4). Linked to JavaScript it does nothing.
    */
  def suspendOnce(): Unit =
    scala.scalajs.LinkingInfo.linkTimeIf(scala.scalajs.LinkingInfo.isWebAssembly) {
      import scala.scalajs.js.wasm.JSPI.allowOrphanJSAwait
      com.anjunar.scalaee.http.spi.Suspension.run(() => js.await(js.Promise.resolve[Unit](())))
    } { () }

  def nanoTime(): Long = System.nanoTime()

  private def node(module: String): js.Dynamic = js.Dynamic.global.process.getBuiltinModule(module)

  /** A path under the platform's temporary directory, where a relative multipart location is (Spec 3.2). */
  def tempPath(parts: String*): String =
    parts.foldLeft(node("node:os").tmpdir().asInstanceOf[String])((a, b) => node("node:path").join(a, b).asInstanceOf[String])

  def slurp(path: String): Array[Byte] =
    val data  = node("node:fs").readFileSync(path).asInstanceOf[js.typedarray.Uint8Array]
    val bytes = new Array[Byte](data.length)
    var i     = 0
    while i < bytes.length do
      bytes(i) = data(i).toByte
      i += 1
    bytes

  def remove(path: String): Unit = node("node:fs").rmSync(path, js.Dynamic.literal(force = true))

  /** The number of entries of a directory; 0 for one that does not exist. */
  def fileCount(directory: String): Int =
    val fs = node("node:fs")
    if fs.existsSync(directory).asInstanceOf[Boolean] then fs.readdirSync(directory).asInstanceOf[js.Array[String]].length else 0

  /** The servlet wire tests' client is the JVM's. */
  def wireClient(port: Int): Unit = throw new UnsupportedOperationException("the wire client runs on the JVM")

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
