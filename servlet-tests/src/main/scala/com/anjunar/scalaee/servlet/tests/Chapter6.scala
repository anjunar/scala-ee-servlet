package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.HttpHandler
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 6, filters: order, URL and servlet-name mappings, wrappers, dispatcher types; and the handler chain's
  * wrapper points and set-up actions (8.1).
  */
object Chapter6:
  /** Logs around the chain. */
  final class Tracing(label: String) extends GenericFilter:
    override def init(): Unit    = say(s"$label init: name $filterName, param ${getInitParameter("p")}")
    override def destroy(): Unit = say(s"$label destroy")
    def doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain): Unit =
      say(s"$label before (${request.dispatcherType})")
      chain.doFilter(request, response)
      say(s"$label after")

  /** Upper-cases the parameter `name` and adds a header after the chain while the response is still open. */
  final class Wrapping extends HttpFilter:
    override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
      val wrapped = new HttpServletRequestWrapper(request):
        override def getParameter(name: String): Option[String] = super.getParameter(name).map(_.toUpperCase)
      say(s"wrapper for the original ${wrapped.isWrapperFor(request)}; for another ${wrapped.isWrapperFor(wrapped)}")
      val counting = new HttpServletResponseWrapper(response):
        override def setHeader(name: String, value: String): Unit = super.setHeader(name, s"[$value]")
      chain.doFilter(wrapped, counting)
      response.setHeader("X-After", "set after the chain")

  def register(): Unit =
    scenario("ch6-order-and-mappings") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("s", fn((rq, rs) => rs.writer.write(s"servlet ${rq.servletPath}"))).addMapping("/a/*").addMapping("*.do"))
        .addServlet(Servlets.servlet("other", fn((_, rs) => rs.writer.write("other"))).addMapping("/other"))
        .addFilter(Servlets.filter("by-name", new Tracing("by-name")))
        .addFilter(Servlets.filter("prefix", new Tracing("prefix")).addInitParam("p", "1"))
        .addFilter(Servlets.filter("extension", new Tracing("extension")))
        .addFilter(Servlets.filter("all", new Tracing("all")))
        .addFilter(Servlets.filter("exact", new Tracing("exact")))
        .addFilterServletNameMapping("by-name", "s")
        .addFilterUrlMapping("prefix", "/a/*")
        .addFilterUrlMapping("extension", "*.do")
        .addFilterUrlMapping("all", "/*")
        .addFilterUrlMapping("exact", "/other")
        .addFilterUrlMapping("all", "/a/*")
      val d = deploy(info)
      Seq("/a/x", "/b/y.do", "/a/z.do", "/other").foreach { p =>
        say(s"-- $p")
        d.show(p)
      }
      d.manager.stop()
    }

    scenario("ch6-wrappers-and-ending-the-chain") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("s", fn { (rq, rs) =>
          rs.setHeader("X-Servlet", "1")
          rs.writer.write(s"name ${rq.getParameter("name")}")
        }).addMapping("/s"))
        .addFilter(Servlets.filter("wrap", new Wrapping))
        .addFilter(Servlets.filter("guard", filterOf { (rq, rs, chain) =>
          if rq.getParameter("deny").isDefined then rs.sendError(403, "denied by the filter") else chain.doFilter(rq, rs)
        }))
        .addFilterUrlMapping("guard", "/*")
        .addFilterUrlMapping("wrap", "/*")
      val d = deploy(info)
      d.show("/s?name=ada")
      d.show("/s?deny=1")
    }

    scenario("ch6-dispatcher-types") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("front", fn((rq, rs) => rq.getRequestDispatcher("/back").get.forward(rq, rs))).addMapping("/front"))
        .addServlet(Servlets.servlet("back", fn((rq, rs) => rs.writer.write(s"back via ${rq.dispatcherType}"))).addMapping("/back"))
        .addServlet(Servlets.servlet("includer", fn { (rq, rs) =>
          rs.writer.write("[")
          rq.getRequestDispatcher("/back").get.include(rq, rs)
          rs.writer.write("]")
        }).addMapping("/includer"))
        .addFilter(Servlets.filter("request-only", new Tracing("request-only")))
        .addFilter(Servlets.filter("forward-only", new Tracing("forward-only")))
        .addFilter(Servlets.filter("include-and-request", new Tracing("include-and-request")))
        .addFilterUrlMapping("request-only", "/*")
        .addFilterUrlMapping("forward-only", "/*", DispatcherType.Forward)
        .addFilterUrlMapping("include-and-request", "/back", DispatcherType.Include, DispatcherType.Request)
      val d = deploy(info)
      Seq("/front", "/includer", "/back").foreach { p =>
        say(s"-- $p")
        d.show(p)
      }
    }

    scenario("ch6-async-support-of-the-chain") {
      val probe = fn((rq, _) => say(s"async supported ${rq.isAsyncSupported}; started ${rq.isAsyncStarted}"))
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("async", probe).addMapping("/async/*").setAsyncSupported(true))
        .addServlet(Servlets.servlet("sync", fn((rq, _) => throws("startAsync without support")(rq.startAsync()))).addMapping("/sync"))
        .addFilter(Servlets.filter("sync-filter", filterOf((rq, rs, c) => c.doFilter(rq, rs))))
        .addFilterUrlMapping("sync-filter", "/async/filtered")
      val d = deploy(info)
      d.show("/async/plain")
      d.show("/async/filtered")
      d.show("/sync")
    }

    scenario("handler-chain-wrappers-and-setup-actions") {
      def wrapper(label: String) = new com.anjunar.scalaee.http.HandlerWrapper:
        def wrap(next: HttpHandler): HttpHandler = exchange =>
          say(s"$label wrapper")
          next.handleRequest(exchange)
      val action = new RequestSetupAction:
        def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
          request.notes.update("bound", true)
          say(s"setup action: bind (first turn $first) for ${request.request.requestURI}")
          try body
          finally say("setup action: unbind")
      val listener = new ServletRequestListener:
        override def requestInitialized(e: ServletRequestEvent): Unit = say("requestInitialized")
        override def requestDestroyed(e: ServletRequestEvent): Unit   = say("requestDestroyed")
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("s", fn((_, rs) => { say("servlet"); rs.writer.write("ok") })).addMapping("/s"))
        .addFilter(Servlets.filter("f", filterOf((rq, rs, c) => { say("filter"); c.doFilter(rq, rs) })))
        .addFilterUrlMapping("f", "/*")
        .addListener(Servlets.listener(listener))
        .addInitialHandlerChainWrapper(wrapper("initial"))
        .addOuterHandlerChainWrapper(wrapper("outer"))
        .addInnerHandlerChainWrapper(wrapper("inner"))
        .addRequestSetupAction(action)
      deploy(info).show("/s")
    }
