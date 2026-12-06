package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 3, the request: paths, parameters, headers, cookies, attributes, the connection, languages, the body. */
object Chapter3:
  def register(): Unit =
    scenario("ch3-paths-and-connection") {
      val probe = fn { (rq, rs) =>
        say(s"method ${rq.method}; uri ${rq.requestURI}; url ${rq.requestURL}")
        say(s"context '${rq.contextPath}'; servlet '${rq.servletPath}'; info ${rq.pathInfo}; query ${rq.queryString}")
        say(s"protocol ${rq.protocol}; scheme ${rq.scheme}; secure ${rq.isSecure}; server ${rq.serverName}:${rq.serverPort}")
        say(s"remote ${rq.remoteAddr}:${rq.remotePort}; local ${rq.localAddr}:${rq.localPort}")
        say(s"dispatcher ${rq.dispatcherType}; id ${rq.requestId}; connection ${rq.servletConnection.protocol} secure ${rq.servletConnection.isSecure}")
        rs.status = 204
      }
      val d = deploy(Servlets.deployment.setContextPath("/app").addServlet(Servlets.servlet("probe", probe).addMapping("/p/*")))
      d.show("/app/p/a%20b/c?x=1")
      show(d.send(TestRequest("GET", "/app/p", Seq("Host" -> "example.com:8443"), secure = true)))
      show(d.send(TestRequest("POST", "/app/p/", Seq("Host" -> "example.com"), protocol = "HTTP/1.0")))
    }

    scenario("ch3-parameters") {
      val probe = fn { (rq, rs) =>
        say(s"names ${rq.parameterNames.sorted}")
        say(s"a ${rq.getParameter("a")}; values ${rq.getParameterValues("a")}; missing ${rq.getParameter("zz")}")
        say(s"map ${rq.parameterMap.toSeq.sortBy(_._1)}")
      }
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("probe", probe).addMapping("/p")))
      d.show("/p?a=1&b=x+y&a=%C3%A4&c&d=")
      say("-- a form body is read in S3; in S2 the query alone gives parameters")
      show(d.send(TestRequest.post("/p?q=1", "a=2", "Content-Type" -> "application/x-www-form-urlencoded")))
    }

    scenario("ch3-headers-and-cookies") {
      val probe = fn { (rq, rs) =>
        say(s"names ${rq.headerNames}")
        say(s"x-multi ${rq.getHeaders("X-Multi")}; first ${rq.getHeader("x-multi")}; absent ${rq.getHeader("X-None")}")
        say(s"int ${rq.getIntHeader("X-Int")}; date ${rq.getDateHeader("If-Modified-Since")}")
        throws("a header that is not a number")(rq.getIntHeader("X-Multi"))
        throws("a header that is not a date")(rq.getDateHeader("X-Multi"))
        say(s"cookies ${rq.cookies.map(c => s"${c.name}=${c.value}")}")
        say(s"content type ${rq.contentType}; length ${rq.contentLength}; encoding ${rq.characterEncoding}")
      }
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("probe", probe).addMapping("/p")))
      show(d.send(TestRequest("POST", "/p", Seq("Host" -> "h", "X-Multi" -> "a", "x-multi" -> "b", "X-Int" -> " 42 ",
        "If-Modified-Since" -> "Sun, 06 Nov 1994 08:49:37 GMT", "Cookie" -> "a=1; b=2", "Content-Type" -> "text/plain; charset=ISO-8859-1",
        "Content-Length" -> "0"))))
    }

    scenario("ch3-languages") {
      val probe = fn((rq, _) => say(s"locale ${rq.locale}; locales ${rq.locales}"))
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("probe", probe).addMapping("/p")))
      d.show("/p")
      d.show("/p", "Accept-Language" -> "de-at;q=0.8, en-GB, fr;q=0.8, *;q=0.5, xx;q=0")
      d.show("/p", "Accept-Language" -> "not a tag, zh-hant-tw")
      say(s"parse ${LanguageTag.parse("EN-us")}, ${LanguageTag.parse("sr-latn-RS")}, ${LanguageTag.parse("1x")}, ${LanguageTag.parse("")}")
    }

    scenario("ch3-attributes") {
      val listener = new ServletRequestAttributeListener:
        override def attributeAdded(e: ServletRequestAttributeEvent): Unit    = say(s"added ${e.name}=${e.value}")
        override def attributeReplaced(e: ServletRequestAttributeEvent): Unit = say(s"replaced ${e.name}, old ${e.value}")
        override def attributeRemoved(e: ServletRequestAttributeEvent): Unit  = say(s"removed ${e.name}, was ${e.value}")
      val probe = fn { (rq, _) =>
        rq.setAttribute("a", 1)
        rq.setAttribute("b", "x")
        rq.setAttribute("a", 2)
        say(s"names ${rq.attributeNames}; a ${rq.getAttribute("a")}")
        rq.setAttribute("b", null)
        rq.removeAttribute("a")
        rq.removeAttribute("never")
        say(s"names after removal ${rq.attributeNames}")
      }
      val d = deploy(Servlets.deployment.addListener(Servlets.listener(listener)).addServlet(Servlets.servlet("probe", probe).addMapping("/p")))
      d.show("/p")
    }

    scenario("ch3-body") {
      val viaReader = fn { (rq, rs) =>
        say(s"buffered ${rq.isBodyBuffered}; encoding ${rq.characterEncoding}")
        val r = rq.reader
        val text = Iterator.continually(r.readLine()).takeWhile(_ != null).mkString("|")
        say(s"read '$text'")
        throws("the stream after the reader")(rq.inputStream)
      }
      val viaStream = fn { (rq, rs) =>
        val in = rq.inputStream
        val bytes = in.readAllBytes()
        say(s"buffered ${rq.isBodyBuffered}; ${bytes.length} bytes; finished ${in.isFinished}; ready ${in.isReady}")
        throws("the reader after the stream")(rq.reader)
        throws("a read listener outside asynchronous mode")(in.setReadListener(null))
      }
      val setEncoding = fn { (rq, _) =>
        throws("an unknown charset")(rq.characterEncoding = "x-unknown")
        rq.characterEncoding = "ISO-8859-1"
        say(s"set encoding ${rq.characterEncoding}; read '${rq.reader.readLine()}'")
        rq.characterEncoding = "UTF-8"
        rq.characterEncoding = "x-unknown"
        say(s"after the reader the encoding stays ${rq.characterEncoding}, even for an unknown charset")
      }
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("reader", viaReader).addMapping("/reader"))
        .addServlet(Servlets.servlet("stream", viaStream).addMapping("/stream"))
        .addServlet(Servlets.servlet("encoding", setEncoding).addMapping("/encoding"))
      val text = "zwölf\nzeilen"
      for blocking <- Seq(false, true) do
        say(s"-- contract ${if blocking then "A (an engine that blocks)" else "B (an engine that cannot block)"}")
        val d = deploy(info, blocking)
        show(d.send(TestRequest.post("/reader", text, "Content-Type" -> "text/plain; charset=UTF-8")))
        show(d.send(TestRequest.post("/reader", text)))
        show(d.send(TestRequest("POST", "/reader", Seq("Host" -> "h", "Content-Length" -> "3", "Content-Type" -> "text/plain;charset=iso-8859-1"),
          Array[Byte]('a', 0xe4.toByte, 'b'))))
        show(d.send(TestRequest.post("/stream", "0123456789")))
        show(d.send(TestRequest("POST", "/encoding", Seq("Host" -> "h", "Content-Length" -> "2"), "äö".getBytes(ISO_8859_1))))
    }
