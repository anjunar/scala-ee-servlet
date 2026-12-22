package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.http.ResourceManager
import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** The default servlet and welcome files (Spec 12.2, 10.10; docs/ARCHITECTURE.md 8.4), on resources in memory. */
object Chapter10:
  private def resources = ResourceManager.inMemory(Map(
    "/index.html"          -> "<h1>root</h1>",
    "/css/site.css"        -> "body { margin: 0 }",
    "/docs/index.html"     -> "<h1>docs</h1>",
    "/docs/guide.txt"      -> "0123456789",
    "/empty/readme.md"     -> "nothing to list",
    "/app/placeholder.txt" -> "x",
    "/errors/404.html"     -> "<h1>not here</h1>",
    "/WEB-INF/secret.txt"  -> "hidden"
  ).view.mapValues(_.getBytes(UTF_8)).toMap, Start - 86400000L)

  def register(): Unit =
    scenario("ch10-default-servlet") {
      val d = deploy(Servlets.deployment.setContextPath("/ctx").setResourceManager(resources))
      say("a file: type by extension, validators, HEAD, a conditional request, a range")
      val first = d.get("/ctx/docs/guide.txt")
      show(first)
      show(d.send(TestRequest("HEAD", "/ctx/docs/guide.txt")))
      d.show("/ctx/docs/guide.txt", "If-None-Match" -> first.header("ETag").get)
      d.show("/ctx/docs/guide.txt", "If-Modified-Since" -> first.header("Last-Modified").get)
      d.show("/ctx/docs/guide.txt", "Range" -> "bytes=2-5")
      d.show("/ctx/css/site.css")
      say("only GET and HEAD; nothing at the path; no listing; nothing from WEB-INF")
      show(d.send(TestRequest.post("/ctx/docs/guide.txt", "x")))
      d.show("/ctx/docs/none.txt")
      d.show("/ctx/empty/")
      d.show("/ctx/WEB-INF/secret.txt")
      d.show("/ctx/web-inf/secret.txt")
      say("a directory without its slash is redirected; with it, the welcome file answers")
      d.show("/ctx/docs?x=1")
      d.show("/ctx/docs/")
      d.show("/ctx/")
      say("a path that names another host: the redirect has one slash in front (the security review's SV-2)")
      d.show("//evil.example/../ctx/docs?x=1")
      d.show("//evil.example/../ctx")
      d.show("//ctx")
    }

    scenario("ch10-precompressed") {
      val files = ResourceManager.inMemory(Map(
        "/index.html"    -> "<h1>root</h1>",
        "/index.html.gz" -> "gz of the page",
        "/js/main.js"    -> "the program",
        "/js/main.js.br" -> "br of the program"
      ).view.mapValues(_.getBytes(UTF_8)).toMap, Start - 86400000L)
      val d = deploy(Servlets.deployment.setResourceManager(files.precompressed)
        .addServlet(Servlets.servlet("forward", fn((rq, rs) => rq.getRequestDispatcher("/js/main.js").get.forward(rq, rs))).addMapping("/forward")))
      say("the default servlet sends the compressed file that lies beside the one asked for")
      d.show("/js/main.js", "Accept-Encoding" -> "gzip, br")
      d.show("/js/main.js", "Accept-Encoding" -> "gzip")
      d.show("/js/main.js")
      d.show("/", "Accept-Encoding" -> "gzip, br")
      say("and into a forward")
      d.show("/forward", "Accept-Encoding" -> "br")
    }

    scenario("ch10-welcome-files") {
      val welcome = fn { (rq, rs) =>
        say(s"welcome servlet: ${rq.dispatcherType}; servlet path ${rq.servletPath}; forwarded from ${rq.getAttribute(RequestDispatcher.ForwardRequestUri)}")
        rs.writer.print("from the servlet")
      }
      val info = Servlets.deployment.setResourceManager(resources).setWelcomePages("start.html", "index.do", "index.html")
        .addServlet(Servlets.servlet("welcome", welcome).addMapping("*.do"))
      val d = deploy(info)
      say("the names in order; a resource of the directory before a servlet mapped to a name")
      d.show("/docs/")
      say("no resource of any name: the first name a servlet is mapped to")
      d.show("/empty/")
      show(d.send(TestRequest.post("/empty/", "x")))
      say("W112: a welcome page is a name")
      problems("names", Servlets.deployment.setWelcomePages("/index.html", "dir/", ""))
      problems("a path below the directory", Servlets.deployment.setWelcomePages("sub/index.html"))
    }

    scenario("ch10-default-servlet-in-dispatches") {
      val forward = fn((rq, rs) => rq.getRequestDispatcher(rq.getParameter("to").get).get.forward(rq, rs))
      val include = fn { (rq, rs) =>
        rs.contentType = "text/html"
        val out = rs.writer
        out.print("[before]")
        rq.getRequestDispatcher(rq.getParameter("to").get).get.include(rq, rs)
        out.print("[after]")
      }
      val named = fn((rq, rs) => rq.servletContext.getNamedDispatcher("default").get.forward(rq, rs))
      val missing = fn((rq, rs) => rs.sendError(404))
      val wrapping = filterOf { (rq, rs, chain) =>
        chain.doFilter(rq, new HttpServletResponseWrapper(rs))
        say(s"filter: after the chain the response is committed ${rs.isCommitted}; type ${rs.contentType}")
      }
      val info = Servlets.deployment.setResourceManager(resources)
        .addServlet(Servlets.servlet("forward", forward).addMapping("/forward"))
        .addServlet(Servlets.servlet("include", include).addMapping("/include"))
        .addServlet(Servlets.servlet("named", named).addMapping("/app/*"))
        .addServlet(Servlets.servlet("missing", missing).addMapping("/missing"))
        .addFilter(Servlets.filter("wrapping", wrapping)).addFilterUrlMapping("wrapping", "/css/*")
        .addErrorPage(Servlets.errorPage("/errors/404.html", 404))
      val d = deploy(info)
      say("a forward: any method, WEB-INF too, the client's validators count")
      show(d.send(TestRequest.post("/forward?to=/docs/guide.txt", "x")))
      d.show("/forward?to=/WEB-INF/secret.txt")
      d.show("/forward?to=/docs/guide.txt", "Range" -> "bytes=0-0")
      d.show("/forward?to=/docs")
      d.show("/forward?to=/none.txt")
      say("an include writes the file into the response; a resource that is not there fails it")
      d.show("/include?to=/docs/guide.txt")
      d.show("/include?to=/none.txt")
      say("the default servlet by name serves the path of the request")
      d.show("/app/placeholder.txt")
      say(s"no dispatcher of another name: ${d.manager.servletContext.getNamedDispatcher("none")}")
      say("a static error page keeps the status of the error")
      d.show("/missing")
      d.show("/nowhere", "If-None-Match" -> "*")
      say("through the wrapper of a filter the file is written through the response")
      d.show("/css/site.css")
      say("without a resource manager the default servlet answers 404")
      deploy(Servlets.deployment).show("/index.html")
    }
