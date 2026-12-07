package com.anjunar.scalaee.servlet.cditests

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.{Int8Array, Uint8Array}
import scala.util.control.NonFatal

import com.anjunar.scalaee.cdi.context.{Contexts, RequestContextController}
import com.anjunar.scalaee.cdi.se.{SeContainer, SeContainerInitializer}
import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.spi.{Suspension, SuspensionInterceptor}
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

@js.native
@JSImport("node:net", JSImport.Namespace)
private object NodeNet extends js.Object:
  def createConnection(port: Int, host: String): js.Dynamic = js.native

/** S4's acceptance for request-bound state under direct style (docs/ARCHITECTURE.md 7.4, 18.2): two requests on
  * Node.js linked to WebAssembly with `ServerOptions.DirectStyle`, each with a request-scoped bean of scala-ee-cdi as
  * built. A sends half its body and suspends in its blocking read; B starts and suspends the same way; A's body is
  * completed, then B's. With way 2 (a `SuspensionInterceptor` that runs every suspension inside CDI's empty snapshot)
  * each sees its own bean after its suspension and both beans are destroyed; without it, the run shows what goes
  * wrong. The integration is the role of the web module's (12.2), written here on the container's `RequestSetupAction`.
  */
object Main:
  def main(args: Array[String]): Unit =
    val container = SeContainerInitializer().initialize()
    val none      = Contexts.snapshot()
    val way2 = new SuspensionInterceptor:
      def around[T](suspend: () => T): T = none.run(suspend())
    val run =
      for
        _ <- scenario("way 2: every suspension inside the empty snapshot", container, none) {
          Suspension.addInterceptor(way2)
        } { Suspension.removeInterceptor(way2) }
        _ <- scenario("unprotected: no interceptor", container, none)(())(())
      yield ()
    run.recover { case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}") }
      .onComplete(_ => js.Dynamic.global.process.exit(0))

  /** The integration's turn (12.2): a request context for the request's first turn, deactivated when the request ends
    * there. The first turn runs inside the empty snapshot, so that nothing it binds stays bound after it.
    */
  private def setup(container: SeContainer, none: Contexts.Snapshot): RequestSetupAction = new RequestSetupAction:
    def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
      if first then
        none.run {
          val controller = container.select[RequestContextController].get
          controller.activate()
          try body
          finally if !request.request.isAsyncStarted then controller.deactivate()
        }
      else body

  private def attempt[T](body: => T): String =
    try body.toString
    catch case NonFatal(t) => t.getClass.getSimpleName

  private def scenario(title: String, container: SeContainer, none: Contexts.Snapshot)(before: => Unit)(after: => Unit): Future[Unit] =
    println(s"=== $title")
    before
    val info    = container.select[RequestInfo].get
    val servlet = new HttpServlet:
      override protected def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
        val id = request.getHeader("X-Id").getOrElse("?")
        info.tag = id
        val bean = info.id
        Log.add(s"$id: bean $bean tagged, reading")
        val body      = new String(request.inputStream.readAllBytes(), UTF_8)
        val tagAfter  = attempt(info.tag)
        val beanAfter = attempt(info.id)
        Log.add(s"$id: read '$body'; after the suspension: tag $tagAfter, the same bean ${beanAfter == bean.toString}")
        response.contentType = "text/plain"
        response.writer.write(s"id=$id tag-after=$tagAfter same-bean=${beanAfter == bean.toString}")
    val manager = Servlets.newContainer().addDeployment(Servlets.deployment
      .addRequestSetupAction(setup(container, none))
      .addServlet(Servlets.servlet("read", servlet).addMapping("/read")))
    manager.deploy()
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.DirectStyle, true)
      .onError((_, t) => Log.add(s"error listener: ${t.getClass.getSimpleName}: ${t.getMessage}"))
      .setHandler(manager.start())
      .build()
    val before0 = Suspension.suspensions
    def head(id: String) = s"POST /read HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nX-Id: $id\r\nContent-Length: 10\r\n\r\n"
    server.start().flatMap { listeners =>
      val port = listeners.head.address.port
      val a    = new Conversation(port)
      val b    = new Conversation(port)
      for
        _  <- a.ready
        _  <- b.ready
        _   = a.send(head("A") + "aaaaa")
        _  <- sleep(100)
        _   = b.send(head("B") + "bbbbb")
        _  <- sleep(100)
        _   = a.send("AAAAA")
        ra <- a.closed
        _   = b.send("BBBBB")
        rb <- b.closed
        _  <- sleep(50)
        _  <- server.stop()
      yield
        println("A sends half its body and suspends in its read; B the same; then the rest of A's body, then of B's")
        println(s"A -> ${ra.linesIterator.toSeq.headOption.getOrElse("")} | ${ra.substring(ra.indexOf("\r\n\r\n") + 4)}")
        println(s"B -> ${rb.linesIterator.toSeq.headOption.getOrElse("")} | ${rb.substring(rb.indexOf("\r\n\r\n") + 4)}")
        Log.take().foreach(l => println(s"  $l"))
        println(s"  afterwards, outside every turn, the request-scoped bean: ${attempt(info.tag)}")
        println(s"  every request suspended at least once: ${Suspension.suspensions - before0 >= 2}")
        manager.stop()
        after
    }

  private def sleep(ms: Int): Future[Unit] =
    val p = Promise[Unit]()
    js.Dynamic.global.setTimeout((() => p.success(())): js.Function0[Unit], ms)
    p.future

  /** One connection: bytes sent when the scenario says, everything read until the server closes. */
  private final class Conversation(port: Int):
    private val socket    = NodeNet.createConnection(port, "127.0.0.1")
    private val all       = new ByteArrayOutputStream()
    private val connected = Promise[Unit]()
    private val ended     = Promise[String]()
    socket.setNoDelay(true)
    socket.on("connect", (() => connected.trySuccess(())): js.Function0[Unit])
    socket.on("data", ((chunk: Uint8Array) =>
      val b = new Int8Array(chunk.buffer, chunk.byteOffset, chunk.length).toArray
      all.write(b, 0, b.length)): js.Function1[Uint8Array, Unit])
    socket.on("close", (() => ended.trySuccess(new String(all.toByteArray, ISO_8859_1))): js.Function0[Unit])
    socket.on("error", ((_: js.Any) => ()): js.Function1[js.Any, Unit])

    def ready: Future[Unit]   = connected.future
    def closed: Future[String] = ended.future
    def send(text: String): Unit =
      val bytes = text.getBytes(UTF_8)
      val i8    = new Int8Array(bytes.length)
      var i     = 0
      while i < bytes.length do
        i8(i) = bytes(i)
        i += 1
      socket.write(new Uint8Array(i8.buffer, 0, bytes.length))
