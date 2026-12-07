package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.http.{Cookie, SameSite}
import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 5, the response: buffering and the commit, headers, the content type and its charset, redirects. */
object Chapter5:
  def register(): Unit =
    scenario("ch5-buffer-and-commit") {
      val info = Servlets.deployment.setResponseBufferSize(16)
        .addServlet(Servlets.servlet("fits", fn((_, rs) => rs.outputStream.write("0123456789".getBytes(UTF_8)))).addMapping("/fits"))
        .addServlet(Servlets.servlet("exact", fn((_, rs) => rs.outputStream.write("0123456789abcdef".getBytes(UTF_8)))).addMapping("/exact"))
        .addServlet(Servlets.servlet("overflow", fn((_, rs) => rs.outputStream.write(("x" * 40).getBytes(UTF_8)))).addMapping("/overflow"))
        .addServlet(Servlets.servlet("flush", fn { (_, rs) =>
          rs.writer.write("before")
          say(s"committed before flush ${rs.isCommitted}")
          rs.flushBuffer()
          say(s"committed after flush ${rs.isCommitted}")
          rs.setHeader("X-Late", "ignored")
          rs.status = 500
          rs.writer.write(" after")
        }).addMapping("/flush"))
        .addServlet(Servlets.servlet("empty-flush", fn((_, rs) => rs.flushBuffer())).addMapping("/empty-flush"))
        .addServlet(Servlets.servlet("buffer-size", fn { (_, rs) =>
          rs.bufferSize = 4
          say(s"buffer size ${rs.bufferSize}")
          rs.outputStream.write("abcdef".getBytes(UTF_8))
          throws("buffer size after content")(rs.bufferSize = 100)
        }).addMapping("/buffer-size"))
        .addServlet(Servlets.servlet("length", fn { (_, rs) =>
          rs.contentLength = 5
          rs.outputStream.write("12345".getBytes(UTF_8))
          say(s"committed once the length is reached ${rs.isCommitted}")
          rs.outputStream.write("ignored".getBytes(UTF_8))
        }).addMapping("/length"))
        .addServlet(Servlets.servlet("close", fn { (_, rs) =>
          rs.writer.write("closed")
          rs.writer.close()
          rs.writer.write("ignored")
        }).addMapping("/close"))
      val d = deploy(info)
      Seq("/fits", "/exact", "/overflow", "/flush", "/empty-flush", "/buffer-size", "/length", "/close").foreach { p =>
        say(s"-- $p")
        d.show(p)
      }
      say("-- HEAD")
      show(d.send(TestRequest("HEAD", "/overflow")))
      show(d.send(TestRequest("HEAD", "/fits")))
    }

    scenario("ch5-reset") {
      val d = deploy(Servlets.deployment
        .addServlet(Servlets.servlet("reset", fn { (_, rs) =>
          rs.status = 201
          rs.setHeader("X-Gone", "1")
          rs.addCookie(Cookie("gone", "1"))
          rs.contentType = "text/html;charset=ISO-8859-1"
          rs.outputStream.write("gone".getBytes(UTF_8))
          rs.reset()
          say(s"after reset: status ${rs.status}, type ${rs.contentType}, header ${rs.getHeader("X-Gone")}")
          rs.writer.write("after reset")
        }).addMapping("/reset"))
        .addServlet(Servlets.servlet("reset-buffer", fn { (_, rs) =>
          rs.setHeader("X-Kept", "1")
          rs.writer.write("gone")
          rs.resetBuffer()
          rs.writer.write("kept headers")
        }).addMapping("/reset-buffer"))
        .addServlet(Servlets.servlet("late-reset", fn { (_, rs) =>
          rs.writer.write("x")
          rs.flushBuffer()
          throws("reset after the commit")(rs.reset())
          throws("resetBuffer after the commit")(rs.resetBuffer())
        }).addMapping("/late-reset")))
      Seq("/reset", "/reset-buffer", "/late-reset").foreach(d.show(_))
    }

    scenario("ch5-headers") {
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("h", fn { (_, rs) =>
        rs.setHeader("X-A", "1")
        rs.addHeader("x-a", "2")
        rs.setIntHeader("X-Int", 7)
        rs.addIntHeader("X-Int", 8)
        rs.setDateHeader("X-Date", Start)
        rs.addCookie(Cookie("c", "v", path = Some("/"), httpOnly = true, sameSite = Some(SameSite.Strict)))
        say(s"contains ${rs.containsHeader("x-A")}; get ${rs.getHeader("X-A")}; all ${rs.getHeaders("X-A")}; names ${rs.headerNames}")
        rs.setHeader("X-Removed", "1")
        rs.setHeader("X-Removed", null)
        rs.locale = LanguageTag("de-AT")
        say(s"locale ${rs.locale}")
        rs.status = 202
      }).addMapping("/h")))
      d.show("/h")
    }

    scenario("ch5-content-type-and-charset") {
      def probe(label: String)(body: HttpServletResponse => Unit) = fn { (_, rs) =>
        body(rs)
        say(s"$label: type ${rs.contentType}; encoding ${rs.characterEncoding}")
      }
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("plain", probe("type only")(rs => rs.contentType = "text/plain")).addMapping("/1"))
        .addServlet(Servlets.servlet("with-charset", probe("type with charset")(rs => rs.contentType = "text/html; charset=ISO-8859-1")).addMapping("/2"))
        .addServlet(Servlets.servlet("writer", probe("writer, then type") { rs =>
          rs.writer.write("ä")
          rs.contentType = "text/plain;charset=ISO-8859-1"
          rs.characterEncoding = "UTF-16"
        }).addMapping("/3"))
        .addServlet(Servlets.servlet("encoding-first", probe("encoding, then type, then writer") { rs =>
          rs.characterEncoding = "ISO-8859-1"
          rs.contentType = "text/plain"
          rs.writer.write("ä")
        }).addMapping("/4"))
        .addServlet(Servlets.servlet("writer-no-type", probe("writer without type")(rs => rs.writer.write("x"))).addMapping("/5"))
        .addServlet(Servlets.servlet("header", probe("type through setHeader")(rs => rs.setHeader("Content-Type", "application/json"))).addMapping("/6"))
        .addServlet(Servlets.servlet("stream-writer", fn { (_, rs) =>
          rs.outputStream
          throws("writer after stream")(rs.writer)
        }).addMapping("/7"))
        .addServlet(Servlets.servlet("writer-stream", fn { (_, rs) =>
          rs.writer
          throws("stream after writer")(rs.outputStream)
        }).addMapping("/8"))
      val d = deploy(info)
      (1 to 8).foreach(i => d.show(s"/$i"))
      say("-- a deployment whose default encoding is ISO-8859-1")
      val e = deploy(Servlets.deployment.setDefaultEncoding("ISO-8859-1")
        .addServlet(Servlets.servlet("w", fn((_, rs) => { rs.contentType = "text/plain"; rs.writer.write("ä") })).addMapping("/w")))
      val r = e.get("/w")
      show(r)
      say(s"bytes ${r.bytes.map(b => (b & 0xff).toHexString).mkString(" ")}")
    }

    scenario("ch5-writer-encodings") {
      // The writer encodes UTF-8, ISO-8859-1 and US-ASCII itself (8.8); every other charset goes through the platform's.
      val euro     = "€"
      val smile    = "😀"
      val loneHigh = "\ud83d"
      val loneLow  = "\ude00"
      def hex(r: com.anjunar.scalaee.http.testing.TestResponse): String = r.bytes.map(b => f"${b & 0xff}%02x").mkString(" ")
      def servlet(body: java.io.PrintWriter => Unit) = fn { (rq, rs) =>
        rs.characterEncoding = rq.getParameter("cs").get
        body(rs.writer)
      }
      val d = deploy(Servlets.deployment
        .addServlet(Servlets.servlet("text", servlet(_.write("aä" + euro + smile))).addMapping("/text"))
        .addServlet(Servlets.servlet("split", servlet { w =>
          w.write(smile.substring(0, 1))
          w.write(smile.substring(1))
          w.write('ä'.toInt)
          w.write(Array('x', 'y', 'z'), 1, 2)
        }).addMapping("/split"))
        .addServlet(Servlets.servlet("lone", servlet(_.write(loneHigh + "a" + loneLow + "b" + loneHigh))).addMapping("/lone"))
        .addServlet(Servlets.servlet("long", servlet(w => w.write(("0123456789" + euro) * 500))).addMapping("/long")))
      for cs <- Seq("UTF-8", "ISO-8859-1", "US-ASCII", "UTF-16BE") do
        say(s"-- $cs: a, a-umlaut, the euro sign, a pair of surrogates; the pair in two writes, a char, a part of an array; surrogates alone")
        say(s"text  ${hex(d.get(s"/text?cs=$cs"))}")
        say(s"split ${hex(d.get(s"/split?cs=$cs"))}")
        say(s"lone  ${hex(d.get(s"/lone?cs=$cs"))}")
        val long = d.get(s"/long?cs=$cs")
        say(s"long  ${long.bytes.length} bytes, events ${long.events.size}, ends ${long.bytes.takeRight(4).map(b => f"${b & 0xff}%02x").mkString(" ")}")
    }

    scenario("ch5-redirects") {
      def redirect(body: HttpServletResponse => Unit) = fn((_, rs) => body(rs))
      val info = Servlets.deployment.setContextPath("/app")
        .addServlet(Servlets.servlet("absolute", redirect(_.sendRedirect("https://example.com/x?y=1"))).addMapping("/a/absolute"))
        .addServlet(Servlets.servlet("root", redirect(_.sendRedirect("/app/other"))).addMapping("/a/root"))
        .addServlet(Servlets.servlet("relative", redirect(_.sendRedirect("../sibling?q#f"))).addMapping("/a/b/relative"))
        .addServlet(Servlets.servlet("status", redirect(_.sendRedirect("next", 303))).addMapping("/a/status"))
        .addServlet(Servlets.servlet("keep", redirect { rs =>
          rs.writer.write("moved")
          rs.sendRedirect("/elsewhere", 307, false)
          rs.writer.write(" ignored")
        }).addMapping("/a/keep"))
        .addServlet(Servlets.servlet("bad", redirect { rs =>
          throws("a status that is no redirect")(rs.sendRedirect("/x", 200, true))
          rs.flushBuffer()
          throws("a redirect after the commit")(rs.sendRedirect("/x"))
        }).addMapping("/a/bad"))
      val d = deploy(info)
      Seq("/app/a/absolute", "/app/a/root", "/app/a/b/relative", "/app/a/status", "/app/a/keep", "/app/a/bad").foreach(d.show(_))
      say("-- the context path without its slash")
      d.show("/app?x=1")
    }
