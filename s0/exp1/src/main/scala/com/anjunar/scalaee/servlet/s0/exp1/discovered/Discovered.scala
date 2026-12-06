package com.anjunar.scalaee.servlet.s0.exp1.discovered

import com.anjunar.scalaee.servlet.s0.servlet.*

/** Found through Reflection's registry by `DeploymentInfo.discover` (8.2), as `@WebServlet` classes are. */
@WebServlet("/hello")
final class HelloServlet extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write(s"Hello, ${request.getParameter("name").getOrElse("world")}")

@WebServlet("/api/*", asyncSupported = true)
final class ApiServlet extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "application/json"
    response.writer.write(s"""{"path":"${request.pathInfo.getOrElse("")}","trail":"${request.getAttribute("trail").getOrElse("")}"}""")

@WebFilter("/api/*", asyncSupported = true)
final class TrailFilter extends Filter:
  def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    request.setAttribute("trail", "filtered")
    chain.doFilter(request, response)
