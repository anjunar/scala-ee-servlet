package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 9, dispatching: forward and include with their paths, attributes and parameters; named dispatchers. */
object Chapter9:
  private val names = Seq("request_uri", "context_path", "servlet_path", "path_info", "query_string", "mapping")

  /** Prints what the target sees. */
  private def target(label: String) = fn { (rq, rs) =>
    say(s"$label: ${rq.dispatcherType}; uri ${rq.requestURI}; servlet '${rq.servletPath}'; info ${rq.pathInfo}; query ${rq.queryString}")
    say(s"$label: mapping ${rq.httpServletMapping}")
    say(s"$label: parameters ${rq.parameterMap.toSeq.sortBy(_._1)}")
    for kind <- Seq("forward", "include"); n <- names do
      rq.getAttribute(s"jakarta.servlet.$kind.$n").foreach(v => say(s"$label: $kind.$n = $v"))
    rs.setHeader(s"X-$label", "set by the target")
    rs.status = 299
    rs.writer.write(s"<$label>")
  }

  def register(): Unit =
    scenario("ch9-forward") {
      val info = Servlets.deployment.setContextPath("/app")
        .addServlet(Servlets.servlet("front", fn { (rq, rs) =>
          rs.writer.write("discarded by the forward")
          rs.setHeader("X-Front", "kept")
          rq.getRequestDispatcher("/t/info?b=2&a=first").get.forward(rq, rs)
          say(s"after the forward: committed ${rs.isCommitted}")
          rs.writer.write("ignored after the forward")
        }).addMapping("/front/*"))
        .addServlet(Servlets.servlet("relay", fn((rq, rs) => rq.getRequestDispatcher("../t/x").get.forward(rq, rs))).addMapping("/r/relay"))
        .addServlet(Servlets.servlet("target", target("target")).addMapping("/t/*"))
        .addServlet(Servlets.servlet("late", fn { (rq, rs) =>
          rs.writer.write("committed")
          rs.flushBuffer()
          throws("forward after the commit")(rq.getRequestDispatcher("/t").get.forward(rq, rs))
        }).addMapping("/late"))
      val d = deploy(info)
      d.show("/app/front/p?a=orig")
      say("-- a relative path, through a second forward")
      d.show("/app/r/relay?z=1")
      d.show("/app/late")
    }

    scenario("ch9-include") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("page", fn { (rq, rs) =>
          rs.contentType = "text/plain"
          rs.writer.write("head ")
          rq.getRequestDispatcher("/part/x?p=1").get.include(rq, rs)
          rs.writer.write(" middle ")
          rq.servletContext.getNamedDispatcher("named").get.include(rq, rs)
          rs.writer.write(s" tail; status ${rs.status}; X-target ${rs.getHeader("X-target")}")
        }).addMapping("/page"))
        .addServlet(Servlets.servlet("target", target("target")).addMapping("/part/*"))
        .addServlet(Servlets.servlet("named", target("named")))
      deploy(info).show("/page?q=0")
    }

    scenario("ch9-named-forward-and-wrapped-requests") {
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("front", fn { (rq, rs) =>
          val wrapped = new HttpServletRequestWrapper(rq):
            override def getHeader(name: String): Option[String] = if name == "X-Who" then Some("wrapper") else super.getHeader(name)
          rq.servletContext.getNamedDispatcher("named").get.forward(wrapped, rs)
        }).addMapping("/front"))
        .addServlet(Servlets.servlet("named", fn { (rq, rs) =>
          say(s"named: ${rq.dispatcherType}; servlet '${rq.servletPath}'; X-Who ${rq.getHeader("X-Who")}; forward attribute ${rq.getAttribute("jakarta.servlet.forward.request_uri")}")
          rs.writer.write("named")
        }))
        .addServlet(Servlets.servlet("foreign", fn { (rq, rs) =>
          val foreign = new HttpServletRequestWrapper(rq)
          throws("a dispatch of an unrelated request")(
            rq.getRequestDispatcher("/front").get.forward(new ServletRequest {
              def getAttribute(name: String) = None; def attributeNames = Nil; def setAttribute(name: String, value: Any) = ()
              def removeAttribute(name: String) = (); def characterEncoding = None; def setCharacterEncoding(e: String) = ()
              def contentLength = None; def contentType = None; def inputStream = foreign.inputStream; def reader = foreign.reader
              def getParameter(name: String) = None; def parameterNames = Nil; def getParameterValues(name: String) = Nil
              def parameterMap = Map.empty; def protocol = ""; def scheme = ""; def serverName = ""; def serverPort = 0
              def remoteAddr = ""; def remotePort = 0; def localAddr = ""; def localPort = 0; def locale = LanguageTag.English
              def locales = Nil; def isSecure = false; def getRequestDispatcher(path: String) = None
              def servletContext = foreign.servletContext; def startAsync() = foreign.startAsync()
              def startAsync(a: ServletRequest, b: ServletResponse) = foreign.startAsync(); def isAsyncStarted = false
              def isAsyncSupported = false; def asyncContext = foreign.asyncContext; def dispatcherType = DispatcherType.Request
              def requestId = ""; def protocolRequestId = ""; def servletConnection = foreign.servletConnection; def isBodyBuffered = false
              def scheduler = foreign.scheduler
            }, rs))
          rs.writer.write("foreign checked")
        }).addMapping("/foreign"))
      val d = deploy(info)
      d.show("/front", "X-Who" -> "client")
      d.show("/foreign")
    }
