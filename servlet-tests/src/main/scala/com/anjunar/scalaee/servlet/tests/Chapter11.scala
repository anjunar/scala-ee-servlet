package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Error pages (8.7, Spec 10.9): by exception type and by status, the attributes of the error dispatch, the plain
  * answer without a page.
  */
object ErrorPagesScenarios:
  final class Domain(message: String) extends RuntimeException(message)
  final class SpecialDomain(message: String) extends RuntimeException(message)

  def register(): Unit =
    scenario("error-pages") {
      val page = fn { (rq, rs) =>
        val a = (n: String) => rq.getAttribute(s"jakarta.servlet.error.$n").map {
          case c: Class[?] => c.getSimpleName
          case t: Throwable => s"${t.getClass.getSimpleName}(${t.getMessage})"
          case other => other.toString
        }
        say(s"error page: ${rq.dispatcherType}; method ${rq.method}; uri ${rq.requestURI}; servlet '${rq.servletPath}'")
        say(s"error page: status ${a("status_code")}; message ${a("message")}; type ${a("exception_type")}; exception ${a("exception")}")
        say(s"error page: request_uri ${a("request_uri")}; servlet_name ${a("servlet_name")}; query ${a("query_string")}; method ${a("method")}")
        rs.contentType = "text/plain"
        rs.writer.write(s"page for ${rs.status}")
      }
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("page", page).addMapping("/error/*"))
        .addServlet(Servlets.servlet("domain", fn((_, _) => throw new Domain("domain failure"))).addMapping("/domain"))
        .addServlet(Servlets.servlet("wrapped", fn((_, _) => throw new ServletException("wrapper", new Domain("inside")))).addMapping("/wrapped"))
        .addServlet(Servlets.servlet("other", fn((_, _) => throw new IllegalStateException("no page for this type"))).addMapping("/other"))
        .addServlet(Servlets.servlet("teapot", fn((_, rs) => rs.sendError(418, "short and stout"))).addMapping("/teapot"))
        .addServlet(Servlets.servlet("gone", fn((_, rs) => rs.sendError(410, "<b>gone</b>"))).addMapping("/gone"))
        .addServlet(Servlets.servlet("after-error", fn { (_, rs) =>
          rs.sendError(404)
          say(s"committed after sendError ${rs.isCommitted}")
          rs.writer.write("ignored")
          throws("a second sendError")(rs.sendError(500))
        }).addMapping("/after-error"))
        .addServlet(Servlets.servlet("page-fails", fn((_, _) => throw new SpecialDomain("special"))).addMapping("/page-fails"))
        .addServlet(Servlets.servlet("failing-page", fn((_, _) => throw new IllegalStateException("the page itself fails"))).addMapping("/failing/*"))
        .addErrorPage(Servlets.errorPage("/error/domain", classOf[Domain]))
        .addErrorPage(Servlets.errorPage("/error/teapot", 418))
        .addErrorPage(Servlets.errorPage("/error/missing", 404))
        .addErrorPage(Servlets.errorPage("/failing/page", classOf[SpecialDomain]))
      val d = deploy(info)
      Seq("/domain", "/wrapped?x=1", "/other", "/teapot", "/gone", "/after-error", "/nothing-here", "/page-fails").foreach { p =>
        say(s"-- $p")
        d.show(p)
      }
    }

/** Spec ch. 11, listeners: the context's life cycle in declaration order and in reverse, the request's. */
object Chapter11:
  final class Context(label: String) extends ServletContextListener:
    override def contextInitialized(e: ServletContextEvent): Unit =
      say(s"$label contextInitialized (${e.servletContext.servletContextName})")
      e.servletContext.setAttribute(label, true)
    override def contextDestroyed(e: ServletContextEvent): Unit = say(s"$label contextDestroyed")

  final class Request(label: String) extends ServletRequestListener:
    override def requestInitialized(e: ServletRequestEvent): Unit =
      say(s"$label requestInitialized ${e.servletRequest.asInstanceOf[HttpServletRequest].requestURI}")
    override def requestDestroyed(e: ServletRequestEvent): Unit = say(s"$label requestDestroyed")

  /** Two roles in one listener. */
  final class Both extends ServletContextListener with ServletRequestListener:
    override def contextInitialized(e: ServletContextEvent): Unit = say("both contextInitialized")
    override def requestInitialized(e: ServletRequestEvent): Unit = say("both requestInitialized")

  def register(): Unit =
    scenario("ch11-listener-order") {
      val info = Servlets.deployment.setDisplayName("listeners")
        .addListener(Servlets.listener(new Context("first")))
        .addListener(Servlets.listener(new Request("r1")))
        .addListener(Servlets.listener(new Both))
        .addListener(Servlets.listener(new Context("second")))
        .addListener(Servlets.listener(new Request("r2")))
        .addServlet(Servlets.servlet("s", fn((rq, rs) => rs.writer.write(s"attributes ${rq.servletContext.attributeNames}"))).addMapping("/s"))
        .addServlet(Servlets.servlet("fails", fn((_, _) => throw new IllegalStateException("listeners still see the end"))).addMapping("/fails"))
      val d = deploy(info)
      d.show("/s")
      d.show("/fails")
      d.manager.stop()
    }

    scenario("ch11-discovered-listener") {
      val d = deploy(Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.discovered"))
      d.show("/discovered/hello")
      d.manager.stop()
    }
