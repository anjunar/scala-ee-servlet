package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 12, mapping requests to servlets: the rules of 12.2 in their order, `HttpServletMapping`, the bounded cache. */
object Chapter12:
  private def probe(name: String) = fn { (rq, rs) =>
    val m = rq.httpServletMapping
    rs.writer.write(s"$name servlet='${rq.servletPath}' info=${rq.pathInfo.getOrElse("-")} match=${m.mappingMatch} value='${m.matchValue}' pattern='${m.pattern}'")
  }

  def register(): Unit =
    scenario("ch12-mapping-rules") {
      val info = Servlets.deployment.setContextPath("/c")
        .addServlet(Servlets.servlet("root", probe("root")).addMapping(""))
        .addServlet(Servlets.servlet("default", probe("default")).addMapping("/"))
        .addServlet(Servlets.servlet("exact", probe("exact")).addMapping("/catalog"))
        .addServlet(Servlets.servlet("foo", probe("foo")).addMapping("/foo/bar/*"))
        .addServlet(Servlets.servlet("baz", probe("baz")).addMapping("/baz/*"))
        .addServlet(Servlets.servlet("all", probe("all")).addMapping("/everything/*").addMapping("/catalog/index.html"))
        .addServlet(Servlets.servlet("bop", probe("bop")).addMapping("*.bop"))
      val d = deploy(info)
      // The examples of Spec 12.2.2, and some edges.
      Seq("/c/", "/c/foo/bar/index.html", "/c/foo/bar/index.bop", "/c/baz", "/c/baz/index.html", "/c/catalog",
          "/c/catalog/racecar.bop", "/c/catalog/index.html", "/c/index.bop", "/c/foo/barn", "/c/everything", "/c/everything/",
          "/c/x.bop/y", "/c/a.b.bop", "/c/nothing/else").foreach { p =>
        val r = d.get(p)
        say(s"$p -> ${r.status} ${r.text}")
      }
    }

    scenario("ch12-without-default-or-root") {
      val d = deploy(Servlets.deployment
        .addServlet(Servlets.servlet("prefix-all", probe("prefix-all")).addMapping("/*"))
        .addServlet(Servlets.servlet("exact", probe("exact")).addMapping("/x")))
      Seq("/", "/x", "/x/y", "/anything.html").foreach(p => say(s"$p -> ${d.get(p).text}"))
      say("-- nothing mapped: the built-in default answers 404")
      val e = deploy(Servlets.deployment.addServlet(Servlets.servlet("only", probe("only")).addMapping("/only")))
      e.show("/")
      e.show("/other")
    }

    scenario("ch12-mapping-cache-is-bounded") {
      val info = Servlets.deployment.addServlet(Servlets.servlet("p", probe("p")).addMapping("/p/*"))
      info.mappingCacheSize = 4
      val d = deploy(info)
      val answers = (1 to 20).map(i => d.get(s"/p/$i").text)
      check("every path mapped the same way with a cache of 4 entries", answers.zipWithIndex.forall((t, i) => t.contains(s"info=/${i + 1} ")))
      say(answers.last)
    }
