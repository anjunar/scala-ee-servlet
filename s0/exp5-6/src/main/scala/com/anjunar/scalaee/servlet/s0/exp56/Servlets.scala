package com.anjunar.scalaee.servlet.s0.exp56

import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

import com.anjunar.scalaee.annotation.{PostConstruct, PreDestroy}
import com.anjunar.scalaee.cdi.context.Contexts
import com.anjunar.scalaee.servlet.s0.servlet.*

/** A value, or the simple name of what was thrown instead. */
object Attempt:
  def apply[T](body: => T): String =
    try body.toString
    catch case NonFatal(t) => t.getClass.getSimpleName

/** Where an asynchronous servlet hands its completion to "another execution": by default kept until the scenario runs
  * it by name; the JVM's scenario hands it to a pool of platform threads instead.
  */
object Completer:
  private val pending = mutable.LinkedHashMap.empty[String, () => Unit]
  private def keep(name: String, task: () => Unit): Unit = synchronized { pending.update(name, task) }
  var submitter: (String, () => Unit) => Unit = keep
  var executionContext: ExecutionContext       = ExecutionContext.parasitic

  def submit(name: String, task: () => Unit): Unit = submitter(name, task)
  def run(name: String): Unit                      = synchronized(pending.remove(name)).foreach(_())
  def reset(): Unit =
    synchronized(pending.clear())
    submitter = keep
    executionContext = ExecutionContext.parasitic

package servlets:

  /** Experiment 6: a servlet created through `Unmanaged`, with an application-, a request- and a session-scoped bean. */
  @WebServlet("/cdi/hello")
  class HelloServlet(greeting: Greeting, info: RequestInfo, cart: Cart) extends HttpServlet:
    @PostConstruct def ready(): Unit = Log.add(s"HelloServlet @PostConstruct, injected: ${greeting.text("injection")}")
    @PreDestroy def gone(): Unit     = Log.add("HelloServlet @PreDestroy")

    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      val name = request.getParameter("name").getOrElse("world")
      if request.getParameter("start-session").isDefined then request.getSession()
      val items =
        if request.getSession(false).isDefined then Attempt { cart.add(name); cart.items.mkString(",") }
        else "no session"
      response.contentType = "text/plain"
      response.writer.write(s"${greeting.text(name)}; request bean ${info.id}; cart [$items]")

package async:

  /** Experiment 5, contract C: the request's tag is set in the first turn and read where the request completes. */
  @WebServlet("/tag", asyncSupported = true)
  class TagServlet(info: RequestInfo, cart: Cart) extends HttpServlet:
    override def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
      val tag       = request.getParameter("tag").getOrElse("?")
      val inSession = request.getSession(false).isDefined
      info.tag = tag
      if inSession then cart.add(s"$tag-first")
      Log.add(s"$tag: first turn, request bean ${info.id}")
      val ctx = request.startAsync()
      request.getParameter("way").getOrElse("snapshot") match
        case "start" =>
          // A turn of the container's: the integration binds the request's contexts around it.
          Completer.submit(tag, () => ctx.start {
            if inSession then cart.add(s"$tag-late")
            Log.add(s"$tag: AsyncContext.start, request bean ${info.id}, tag '${info.tag}'")
            response.writer.write(s"tag=${info.tag}")
            ctx.complete()
          })
        case "propagating" =>
          // CDI's propagation into Future callbacks (CDI 7.5): captured where the task is submitted.
          val ec = Contexts.propagating(Completer.executionContext)
          val result = Future {
            if inSession then cart.add(s"$tag-late")
            Log.add(s"$tag: Future on a propagating execution context, request bean ${info.id}, tag '${info.tag}'")
            s"tag=${info.tag}"
          }(using ec)
          ctx.completeWith(result.map(text => response.writer.write(text))(using ExecutionContext.parasitic))
        case _ =>
          // Plain code on another execution: the request's contexts only inside the snapshot; complete() from outside
          // a turn ends the request in a turn of its own.
          val snapshot = Contexts.snapshot()
          Completer.submit(tag, () => {
            val outside = Attempt(info.tag)
            val (seen, late) = snapshot.run((Attempt(info.tag), if inSession then Attempt { cart.add(s"$tag-late"); "ok" } else "no session"))
            Log.add(s"$tag: another execution, tag outside the snapshot: $outside, inside: $seen; cart.add: $late")
            response.writer.write(s"tag=$seen")
            ctx.complete()
          })

  /** Sessions for experiment 5: created without touching the cart, created and used at once, listed, invalidated. */
  @WebServlet("/session/*")
  class SessionServlet(cart: Cart) extends HttpServlet:
    override def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
      response.contentType = "text/plain"
      request.pathInfo.getOrElse("") match
        case "/new" => response.writer.write(s"session ${request.getSession().id}")
        case "/new-and-cart" =>
          val s = request.getSession()
          response.writer.write(s"session ${s.id}; cart.add in the request that created it: ${Attempt { cart.add("x"); "ok" }}")
        case "/cart" => response.writer.write(s"cart [${Attempt { cart.add("y"); cart.items.mkString(",") }}]")
        case "/list" => response.writer.write(s"cart [${Attempt(cart.items.mkString(","))}]")
        case "/invalidate" =>
          request.getSession(false).foreach(_.invalidate())
          response.writer.write("invalidated")
        case other => response.sendError(404)

package jspi:

  /** Experiment 5 on WebAssembly with JSPI: contract A; the read suspends the request's turn in the middle. */
  @WebServlet("/jspi")
  class JspiServlet(info: RequestInfo) extends HttpServlet:
    override def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
      val id = request.getHeader("X-Id").getOrElse("?")
      info.tag = id
      val bean      = info.id.toString
      val body      = new String(request.inputStream.readAllBytes(), UTF_8)
      val tagAfter  = Attempt(info.tag)
      val beanAfter = Attempt(info.id)
      Log.add(s"$id: read '$body' in blocking style; after the suspension: tag $tagAfter, the same bean ${beanAfter == bean}")
      response.contentType = "text/plain"
      response.writer.write(s"id=$id tag-after=$tagAfter same-bean=${beanAfter == bean}")
