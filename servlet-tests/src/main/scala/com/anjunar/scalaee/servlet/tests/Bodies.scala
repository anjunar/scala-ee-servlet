package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec 3.1 and 3.2, the bodies a request is read from as parameters and as parts (docs/ARCHITECTURE.md 8.8): forms,
  * their encodings, `multipart/form-data` with its limits, under both contracts of 7.3.
  */
object Bodies:
  val Form = "Content-Type" -> "application/x-www-form-urlencoded"

  def post(target: String, body: Array[Byte], headers: (String, String)*): TestRequest =
    TestRequest("POST", target, Seq("Host" -> "localhost", "Content-Length" -> body.length.toString) ++ headers, body)

  /** A multipart body from the header lines and the content of each part. */
  def multipart(boundary: String, parts: (String, String)*): String =
    parts.map((head, content) => s"--$boundary\r\n$head\r\n\r\n$content\r\n").mkString + s"--$boundary--\r\n"

  def field(name: String, value: String): (String, String) = s"Content-Disposition: form-data; name=\"$name\"" -> value
  def file(name: String, fileName: String, mediaType: String, content: String): (String, String) =
    s"Content-Disposition: form-data; name=\"$name\"; filename=\"$fileName\"\r\nContent-Type: $mediaType" -> content

  def upload(target: String, body: String, boundary: String = "XyZ"): TestRequest =
    TestRequest.post(target, body, "Content-Type" -> s"multipart/form-data; boundary=$boundary")

  private def contracts(info: => DeploymentInfo)(body: Deployed => Unit): Unit =
    for blocking <- Seq(false, true) do
      say(s"-- contract ${if blocking then "A (the body is read as it arrives)" else "B (the body is buffered)"}")
      body(deploy(info, blocking))

  def register(): Unit =
    scenario("ch3-form-parameters") {
      val probe = fn { (rq, rs) =>
        rq.getParameter("charset").foreach(c => rq.setCharacterEncoding(c))
        say(s"map ${rq.parameterMap.toSeq.sortBy(_._1)}; a ${rq.getParameter("a")}; encoding ${rq.characterEncoding}")
        say(s"the stream after the parameters holds ${rq.inputStream.readAllBytes().length} bytes")
      }
      val streamFirst = fn { (rq, rs) =>
        val n = rq.inputStream.readAllBytes().length
        say(s"read $n bytes first; then the parameters are the query's: ${rq.parameterMap.toSeq.sortBy(_._1)}")
      }
      val caught = fn { (rq, rs) =>
        throws("getParameter")(rq.getParameter("a"))
        throws("and again")(rq.parameterNames)
        rs.status = 204
      }
      contracts(Servlets.deployment.setMaxParameters(7)
        .addServlet(Servlets.servlet("probe", probe).addMapping("/p"))
        .addServlet(Servlets.servlet("stream", streamFirst).addMapping("/stream"))
        .addServlet(Servlets.servlet("caught", caught).addMapping("/caught"))) { d =>
        say("the query comes before the body; + is a space; a name without a value")
        show(d.send(TestRequest.post("/p?a=query&q=1", "a=body&b=x+y&c&d=&&e=%C3%A4=", Form)))
        say("UTF-8 where the client names no charset; the charset of the Content-Type; the one set before the first read")
        show(d.send(post("/p", "a=ä".getBytes(UTF_8), Form)))
        show(d.send(post("/p", "a=%E4&b=".getBytes(ISO_8859_1) ++ Array(0xe4.toByte), "Content-Type" -> "application/x-www-form-urlencoded; charset=ISO-8859-1")))
        show(d.send(post("/p?charset=ISO-8859-1", "a=%E4".getBytes(ISO_8859_1), Form)))
        say("only POST with the form's type is read as parameters")
        show(d.send(TestRequest("PUT", "/p?q=1", Seq("Host" -> "h", "Content-Length" -> "3", Form), "a=1".getBytes(UTF_8))))
        show(d.send(TestRequest.post("/p?q=1", "a=1", "Content-Type" -> "text/plain")))
        show(d.send(TestRequest.post("/stream?q=1", "a=1", Form)))
        say("a body that is no form: 400, or an IllegalStateException for a servlet that catches it")
        show(d.send(TestRequest.post("/p", "a=%zz", Form)))
        show(d.send(TestRequest.post("/p", "a=%E4", Form)))
        show(d.send(TestRequest.post("/p", "=1", Form)))
        show(d.send(TestRequest.post("/p?a=1&b=2", "c=3&d=4&e=5&f=6&g=7&h=8", Form)))
        show(d.send(TestRequest.get("/p?a=1&b=2&c=3&d=4&e=5&f=6&g=7&h=8")))
        show(d.send(TestRequest.post("/caught", "a=%4", Form)))
      }
    }

    scenario("ch3-multipart") {
      val probe = fn { (rq, rs) =>
        rq.parts.foreach { p =>
          say(s"part ${p.name}; file ${p.submittedFileName}; type ${p.contentType}; size ${p.size}; headers ${p.headerNames}")
          val text = new String(p.inputStream.readAllBytes(), UTF_8)
          say(s"  content '${if text.length > 40 then text.take(20) + "… " + text.length + " characters" else text}'")
        }
        say(s"getPart ${rq.getPart("file").map(_.submittedFileName)}; missing ${rq.getPart("zz")}")
        say(s"parameters ${rq.parameterMap.toSeq.sortBy(_._1)}")
        say(s"the stream after the parts holds ${rq.inputStream.readAllBytes().length} bytes")
      }
      val plain = fn { (rq, rs) =>
        throws("parts without a multipart configuration")(rq.parts)
        say(s"and no parameters from the body: ${rq.parameterMap.toSeq.sortBy(_._1)}")
      }
      val forwarder = fn((rq, rs) => rq.getRequestDispatcher("/upload").get.forward(rq, rs))
      val stores = fn { (rq, rs) =>
        rq.parts.foreach { p =>
          for name <- Seq("../escaped.txt", "a/../../escaped.txt", "..", ".") do
            say(s"${p.name} written to '$name': ${try { p.write(name); "written" } catch case e: java.io.IOException => e.getMessage}")
          p.write("kept.txt")
        }
        say("both stay below the location")
      }
      contracts(Servlets.deployment
        .addServlet(Servlets.servlet("stores", stores).addMapping("/stores").setMultipartConfig(MultipartConfigElement(location = "scala-ee-servlet-tests", fileSizeThreshold = 16)))
        .addServlet(Servlets.servlet("upload", probe).addMapping("/upload").setMultipartConfig(MultipartConfigElement(fileSizeThreshold = 16)))
        .addServlet(Servlets.servlet("plain", plain).addMapping("/plain"))
        .addServlet(Servlets.servlet("forwarder", forwarder).addMapping("/forwarder"))) { d =>
        val body = multipart("XyZ",
          field("title", "zwölf"),
          file("file", "a \\\"b\\\" c:\\dir\\x.txt", "text/plain", "line one\r\n--Xy is no boundary\r\n-\r\n--Xyline three"),
          "content-disposition: form-data; name=\"latin\"\r\nContent-Type: text/plain; charset=ISO-8859-1\r\nX-Extra: 1" -> "x",
          field("title", "after the file"),
          file("big", "big.bin", "application/octet-stream", "0123456789" * 2000),
          file("empty", "", "application/octet-stream", ""))
        show(d.send(upload("/upload?title=query", body)))
        say("a preamble, an epilogue, padding after the boundary, a quoted boundary, a body in small chunks")
        val loose = "ignored\r\n--a b\t \r\nContent-Disposition: form-data; name=x\r\n\r\n1\r\n--a b--\r\nignored too"
        show(d.send(TestRequest.post("/upload", loose, "Content-Type" -> "multipart/form-data; boundary=\"a b\"").copy(chunkSize = 7)))
        say("a servlet without a configuration; a request that is not multipart; a forward to the servlet with one")
        show(d.send(upload("/plain?q=1", body)))
        show(d.send(TestRequest.post("/upload", "a=1", Form)))
        show(d.send(upload("/forwarder", multipart("XyZ", field("a", "1")))))
        say("Part.write below the location only (the security review's SV-5)")
        show(d.send(upload("/stores", multipart("XyZ", file("small", "s", "text/plain", "x"), file("spilled", "s", "text/plain", "x" * 100)))))
      }
    }

    scenario("ch3-multipart-limits-and-malformed-bodies") {
      val probe = fn((rq, rs) => say(s"parts ${rq.parts.map(p => s"${p.name}:${p.size}")}"))
      val caught = fn { (rq, rs) =>
        throws("parts")(rq.parts)
        throws("and again")(rq.getPart("a"))
        throws("getParameter")(rq.getParameter("a"))
        rs.status = 204
      }
      val config = MultipartConfigElement(maxFileSize = 100, maxRequestSize = 1000)
      contracts(Servlets.deployment.setMaxParts(3).setMaxPartHeaderSize(120)
        .addServlet(Servlets.servlet("upload", probe).addMapping("/upload").setMultipartConfig(config))
        .addServlet(Servlets.servlet("caught", caught).addMapping("/caught").setMultipartConfig(config))) { d =>
        say("within the limits: a part of 100 bytes, three parts")
        show(d.send(upload("/upload", multipart("XyZ", file("a", "a", "text/plain", "x" * 100), field("b", "1"), field("c", "2")))))
        say("beyond them: 413")
        show(d.send(upload("/upload", multipart("XyZ", file("a", "a", "text/plain", "x" * 101)))))
        show(d.send(upload("/upload", multipart("XyZ", field("a", "x" * 101)))))
        show(d.send(upload("/upload", multipart("XyZ", (1 to 11).map(i => field(s"f$i", "x" * 90))*))))
        show(d.send(upload("/upload", multipart("XyZ", field("a", "1"), field("b", "2"), field("c", "3"), field("d", "4")))))
        show(d.send(upload("/upload", multipart("XyZ", s"Content-Disposition: form-data; name=\"a\"\r\nX-Long: ${"h" * 120}" -> "1"))))
        show(d.send(upload("/caught", multipart("XyZ", field("a", "x" * 101)))))
        say("malformed: 400")
        show(d.send(TestRequest.post("/upload", "x", "Content-Type" -> "multipart/form-data")))
        show(d.send(upload("/upload", "no boundary line at all")))
        show(d.send(upload("/upload", "--XyZ\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\ncut off")))
        show(d.send(upload("/upload", "--XyZ\r\nContent-Disposition: form-data; name=\"a\"\r\n")))
        show(d.send(upload("/upload", multipart("XyZ", "Content-Disposition: form-data" -> "1"))))
        show(d.send(upload("/upload", multipart("XyZ", "Content-Type: text/plain" -> "1"))))
        show(d.send(upload("/upload", "--XyZ\nContent-Disposition: form-data; name=\"a\"\n\n1\n--XyZ--\n")))
        show(d.send(upload("/upload", "--XyZ\r\nContent-Disposition: form-data; name=\"a\"\r\n folded\r\n\r\n1\r\n--XyZ--\r\n")))
        show(d.send(upload("/upload", "--XyZ\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\n1\r\n--XyZ-x\r\n")))
        show(d.send(upload("/caught", "--XyZ\r\nbroken")))
      }
    }
