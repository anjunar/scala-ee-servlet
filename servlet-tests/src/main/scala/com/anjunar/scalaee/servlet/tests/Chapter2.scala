package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 2, the servlet interface: the life cycle, `HttpServlet`'s dispatch by method, unavailability. */
object Chapter2:
  /** Logs its life cycle. */
  final class Logged(label: String) extends HttpServlet:
    private var count = 0
    override def init(): Unit =
      say(s"$label init: name $servletName, param ${getInitParameter("p")}, params ${initParameterNames.mkString(",")}")
    override def destroy(): Unit = say(s"$label destroy after $count requests")
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      count += 1
      response.writer.write(s"$label $count")

  /** Overrides some methods only. */
  final class Methods extends HttpServlet:
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      response.contentType = "text/plain"
      response.writer.write(s"get via ${request.method}")
    override protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit =
      response.writer.write("post")
    override protected def doPatch(request: HttpServletRequest, response: HttpServletResponse): Unit =
      response.writer.write("patch")
    override protected def allowedMethods: Seq[String] = Seq("GET", "HEAD", "POST", "PATCH", "OPTIONS")

  def register(): Unit =
    scenario("ch2-lifecycle-and-load-on-startup") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("lazy", new Logged("lazy")).addMapping("/lazy").addInitParam("p", "1"))
        .addServlet(Servlets.servlet("second", new Logged("second")).addMapping("/second").setLoadOnStartup(5))
        .addServlet(Servlets.servlet("first", new Logged("first")).addMapping("/first").setLoadOnStartup(0))
      val d = deploy(info)
      d.show("/lazy")
      d.show("/lazy")
      d.show("/first")
      say(s"state ${d.manager.state}")
      d.manager.stop()
      say(s"state after stop ${d.manager.state}")
    }

    scenario("ch2-http-servlet-methods") {
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("m", new Methods).addMapping("/m")))
      for m <- Seq("GET", "HEAD", "POST", "PATCH", "PUT", "DELETE", "OPTIONS", "TRACE", "BREW") do
        say(s"-- $m")
        show(d.send(TestRequest(m, "/m")))
      say("-- a servlet that overrides nothing")
      val e = deploy(Servlets.deployment.addServlet(Servlets.servlet("none", new HttpServlet {}).addMapping("/none")))
      e.show("/none")
      show(e.send(TestRequest("OPTIONS", "/none")))
    }

    scenario("ch2-one-instance-many-requests") {
      var instances = 0
      final class Counting extends HttpServlet:
        instances += 1
        private var n = 0
        override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
          n += 1
          response.writer.print(n)
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("c", InstanceFactory.immediate[Servlet](new Counting)).addMapping("/c")))
      (1 to 3).foreach(_ => d.show("/c"))
      check("one instance served every request", instances == 1)
    }

    scenario("ch2-unavailable") {
      final class Fails(t: Throwable) extends HttpServlet:
        override def init(): Unit = throw t
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("permanent", new Fails(new UnavailableException("gone for good"))).addMapping("/permanent"))
        .addServlet(Servlets.servlet("temporary", new Fails(new UnavailableException("back soon", 30))).addMapping("/temporary"))
        .addServlet(Servlets.servlet("broken", new Fails(new IllegalStateException("init broke"))).addMapping("/broken"))
        .addServlet(Servlets.servlet("runtime", fn((_, _) => throw new UnavailableException("busy", 10))).addMapping("/runtime"))
      val d = deploy(info)
      d.manager.startReport.foreach(say)
      Seq("/permanent", "/temporary", "/broken", "/runtime").foreach(d.show(_))
    }

    scenario("ch2-exceptions-from-service") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("servlet-exception", fn((_, _) => throw new ServletException("wrapped", new IllegalArgumentException("cause")))).addMapping("/se"))
        .addServlet(Servlets.servlet("runtime", fn((_, _) => throw new RuntimeException("plain"))).addMapping("/rt"))
        .addServlet(Servlets.servlet("after-commit", fn { (_, rs) =>
          rs.writer.write("partial")
          rs.flushBuffer()
          throw new RuntimeException("after the commit")
        }).addMapping("/late"))
      val d = deploy(info)
      Seq("/se", "/rt", "/late").foreach(d.show(_))
    }
