package com.anjunar.scalaee.servlet.tests.discovered

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.annotation.*
import com.anjunar.scalaee.servlet.http.*
import com.anjunar.scalaee.servlet.tests.Program.say

/** Classes found by `discover` (docs/ARCHITECTURE.md 8.2). */
trait Marker

@WebServlet(urlPatterns = Array("/discovered/hello", "/discovered/hi"), name = "hello", loadOnStartup = 1,
  initParams = Array(new WebInitParam("greeting", "Hello")))
final class Hello extends HttpServlet with Marker:
  override def init(): Unit = say(s"Hello init: ${servletName}, greeting ${getInitParameter("greeting")}")
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write(s"${getInitParameter("greeting").getOrElse("?")} from ${request.httpServletMapping.servletName}")

@WebServlet("/discovered/second")
final class Second extends HttpServlet with Marker

@WebFilter(value = "/discovered/*", filterName = "tag", initParams = Array(new WebInitParam("tag", "discovered")))
final class Tag extends HttpFilter:
  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    response.setHeader("X-Tag", getInitParameter("tag").getOrElse("?"))
    chain.doFilter(request, response)

@WebListener
final class Lifecycle extends ServletContextListener with ServletRequestListener:
  override def contextInitialized(e: ServletContextEvent): Unit = say("discovered listener: contextInitialized")
  override def contextDestroyed(e: ServletContextEvent): Unit   = say("discovered listener: contextDestroyed")
  override def requestInitialized(e: ServletRequestEvent): Unit = say("discovered listener: requestInitialized")

@HandlesTypes(classOf[Marker])
final class Initializer extends ServletContainerInitializer:
  def onStartup(classes: Seq[ClassDescriptor[?]], context: ServletContext): Unit =
    say(s"discovered initializer: handles ${classes.map(_.name)}")
