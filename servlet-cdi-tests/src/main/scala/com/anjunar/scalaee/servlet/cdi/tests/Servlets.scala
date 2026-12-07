package com.anjunar.scalaee.servlet.cdi.tests

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

import com.anjunar.scalaee.annotation.{PostConstruct, PreDestroy}
import com.anjunar.scalaee.cdi.context.{ApplicationScoped, Contexts, RequestScoped}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.annotation.*
import com.anjunar.scalaee.servlet.http.*

/** A value, or the simple name of what was thrown instead. */
object Attempt:
  def apply[T](body: => T): String =
    try body.toString
    catch case NonFatal(t) => t.getClass.getSimpleName

/** "Another execution" for the asynchronous servlets: tasks kept until the scenario runs them, by name or in order. */
object Elsewhere extends ExecutionContext:
  private val named = mutable.LinkedHashMap.empty[String, () => Unit]
  private val queue = mutable.Queue.empty[Runnable]
  def submit(name: String, task: () => Unit): Unit = named.update(name, task)
  def run(name: String): Unit                      = named.remove(name).foreach(_())
  def execute(runnable: Runnable): Unit            = queue.enqueue(runnable)
  def reportFailure(cause: Throwable): Unit        = Log.add(s"failure elsewhere: ${cause.getMessage}")
  def runQueued(): Int =
    var n = 0
    while queue.nonEmpty do
      queue.dequeue().run()
      n += 1
    n
  def reset(): Unit =
    named.clear()
    queue.clear()

package instances:

  /** Not a bean: created through `Unmanaged`, with an application-, a request- and a session-scoped bean injected. */
  @WebServlet("/hello")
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

  /** A bean: an application-scoped servlet is created as that bean, once, through its client proxy's instance. */
  @ApplicationScoped @WebServlet("/counter")
  class CounterServlet(greeting: Greeting) extends HttpServlet:
    private var n = 0
    @PostConstruct def ready(): Unit = Log.add("CounterServlet created as a bean")
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      n += 1
      response.writer.write(s"${greeting.text("counter")} $n")

  /** A filter and a listener get injection as well. */
  @WebFilter("/*")
  class StampFilter(info: RequestInfo) extends HttpFilter:
    override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
      response.setHeader("X-Request-Bean", info.id.toString)
      chain.doFilter(request, response)

  @WebListener
  class Requests(info: RequestInfo) extends ServletRequestListener:
    override def requestDestroyed(event: ServletRequestEvent): Unit =
      Log.add(s"requestDestroyed sees request bean ${Attempt(info.id)}")

package async:

  /** Contract C: the request's tag is set in the first turn and read where the request completes. */
  @WebServlet(value = "/tag", asyncSupported = true)
  class TagServlet(info: RequestInfo, cart: Cart) extends HttpServlet:
    override def service(request: HttpServletRequest, response: HttpServletResponse): Unit =
      val tag       = request.getParameter("tag").getOrElse("?")
      val inSession = request.getSession(false).isDefined
      info.tag = tag
      if inSession then cart.add(s"$tag-first")
      Log.add(s"$tag: first turn, request bean ${info.id}")
      val ctx = request.startAsync()
      ctx.timeout = 0L
      request.getParameter("way").getOrElse("snapshot") match
        case "start" =>
          // A turn of the container's: the integration binds the request's contexts around it.
          Elsewhere.submit(tag, () => ctx.start {
            if inSession then cart.add(s"$tag-late")
            Log.add(s"$tag: AsyncContext.start, request bean ${info.id}, tag '${info.tag}'")
            response.writer.write(s"tag=${info.tag}")
            ctx.complete()
          })
        case "propagating" =>
          // CDI's propagation into Future callbacks: captured where the task is submitted.
          val result = Future {
            if inSession then cart.add(s"$tag-late")
            Log.add(s"$tag: Future on a propagating execution context, request bean ${info.id}, tag '${info.tag}'")
            s"tag=${info.tag}"
          }(using Contexts.propagating(Elsewhere))
          ctx.completeWith(result.map(text => response.writer.write(text))(using ExecutionContext.parasitic))
        case _ =>
          // Plain code on another execution: the request's contexts only inside the snapshot; complete() from outside
          // a turn ends the request in a turn of its own.
          val snapshot = Contexts.snapshot()
          Elsewhere.submit(tag, () => {
            val outside      = Attempt(info.tag)
            val (seen, late) = snapshot.run((Attempt(info.tag), if inSession then Attempt { cart.add(s"$tag-late"); "ok" } else "no session"))
            Log.add(s"$tag: another execution, tag outside the snapshot: $outside, inside: $seen; cart.add: $late")
            response.writer.write(s"tag=$seen")
            ctx.complete()
          })

  /** Sessions: created without touching the cart, created and used at once, listed, invalidated. */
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
        case _ => response.sendError(404)

package builtin:

  /** A request-scoped bean that sees the request and its session through the built-in beans. */
  trait Visitor:
    def describe: String

  @RequestScoped class VisitorBean(request: HttpServletRequest, session: HttpSession, context: ServletContext) extends Visitor:
    def describe: String =
      val visits = session.getAttribute("visits").map(_.asInstanceOf[Int]).getOrElse(0) + 1
      session.setAttribute("visits", visits)
      s"${request.method} ${request.requestURI} in ${context.servletContextName}, visit $visits"

  /** Created through `Unmanaged` while the deployment starts, when no request exists: the built-in beans are proxies,
    * resolved in every request again.
    */
  @WebServlet(value = "/who", asyncSupported = true)
  class WhoServlet(request: HttpServletRequest, context: ServletContext, visitor: Visitor) extends HttpServlet:
    @PostConstruct def ready(): Unit = Log.add(s"WhoServlet created; the context is ${context.servletContextName}")
    override def service(req: HttpServletRequest, response: HttpServletResponse): Unit =
      response.contentType = "text/plain"
      Log.add(s"the injected request is this request: ${request.requestURI == req.requestURI && request.queryString == req.queryString}")
      if req.getParameter("async").isDefined then
        val ctx = req.startAsync()
        ctx.timeout = 0L
        // Plain code on another execution, inside the request's snapshot: the built-in beans resolve there as well.
        val snapshot = Contexts.snapshot()
        Elsewhere.submit("who", () => {
          response.writer.write(snapshot.run(s"later: ${request.queryString.getOrElse("")}; ${visitor.describe}"))
          ctx.complete()
        })
      else response.writer.write(visitor.describe)
