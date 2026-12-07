package com.anjunar.scalaee.servlet.tests

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** The two contracts of docs/ARCHITECTURE.md 7.3: A, blocking streams where the exchange can block; B, the body buffered
  * before `service` and writes that do not wait, where it cannot (Node.js before S4). `@Streaming` needs A.
  */
object Contracts:
  /** Reads the body in reads of at most 4 bytes and tells how. */
  private val reading = fn { (rq, rs) =>
    val in    = rq.inputStream
    val chunk = new Array[Byte](4)
    val all   = new java.io.ByteArrayOutputStream()
    var reads = 0
    var n     = in.read(chunk)
    while n >= 0 do
      reads += 1
      all.write(chunk, 0, n)
      n = in.read(chunk)
    rs.contentType = "text/plain"
    rs.writer.write(s"buffered ${rq.isBodyBuffered}; length ${rq.contentLength}; ${all.size} bytes in $reads reads; " +
      s"finished ${in.isFinished}; ready ${in.isReady}; '${new String(all.toByteArray, UTF_8)}'")
  }

  private val readingText = fn { (rq, rs) =>
    val text = Iterator.continually(rq.reader.read()).takeWhile(_ >= 0).map(_.toChar).mkString
    rs.writer.write(s"encoding ${rq.characterEncoding}; text '$text'")
  }

  private def post(target: String, body: Array[Byte], headers: (String, String)*): TestRequest =
    TestRequest("POST", target, Seq("Host" -> "localhost", "Content-Length" -> body.length.toString) ++ headers, body, chunkSize = 3)

  private def large(n: Int) = fn((_, rs) => rs.outputStream.write(Array.fill[Byte](n)('x'.toByte)))

  def register(): Unit =
    scenario("contract-b-on-an-exchange-that-cannot-block") {
      val info = Servlets.deployment.setMaxEntitySize(16).setResponseBufferSize(8)
        .addServlet(Servlets.servlet("read", reading).addMapping("/read"))
        .addServlet(Servlets.servlet("text", readingText).addMapping("/text"))
        .addServlet(Servlets.servlet("large", large(20)).addMapping("/large"))
        .addServlet(Servlets.servlet("never", fn((_, _) => say("FAIL: service ran for a body over the limit"))).addMapping("/never"))
        .addErrorPage(Servlets.errorPage("/large", 413))
      val d = deploy(info, blocking = false)
      show(d.send(post("/read", "hello body".getBytes(UTF_8))))
      show(d.send(TestRequest.get("/read")))
      show(d.send(post("/text", "äö".getBytes(ISO_8859_1), "Content-Type" -> "text/plain; charset=ISO-8859-1")))
      say("-- a body over the deployment's limit: 413 before the servlet runs, without an error page")
      show(d.send(post("/never", ("x" * 17).getBytes(UTF_8))))
      say("-- writes do not wait")
      show(d.send(TestRequest.get("/large")))
    }

    scenario("contract-a-on-an-exchange-that-can-block") {
      val info = Servlets.deployment.setMaxEntitySize(16)
        .addServlet(Servlets.servlet("read", reading).addMapping("/read"))
        .addServlet(Servlets.servlet("buffered", reading).addMapping("/buffered").setBufferRequestBody(true))
        .addServlet(Servlets.servlet("text", readingText).addMapping("/text"))
        .addServlet(Servlets.servlet("limit", fn { (rq, rs) =>
          throws("a read beyond the limit")(Iterator.continually(rq.inputStream.read()).takeWhile(_ >= 0).size)
          rs.writer.write("answered")
        }).addMapping("/limit"))
      val d = deploy(info, blocking = true)
      show(d.send(post("/read", "hello body".getBytes(UTF_8))))
      show(d.send(post("/buffered", "hello body".getBytes(UTF_8))))
      show(d.send(post("/text", "äö".getBytes(ISO_8859_1), "Content-Type" -> "text/plain; charset=ISO-8859-1")))
      show(d.send(post("/limit", ("x" * 17).getBytes(UTF_8))))
      say("-- a deployment that buffers every body")
      val e = deploy(Servlets.deployment.setBufferRequestBodies(true).addServlet(Servlets.servlet("read", reading).addMapping("/read")), blocking = true)
      show(e.send(post("/read", "abc".getBytes(UTF_8))))
    }

    scenario("contract-a-streaming") {
      // Platform-dependent by design: Node.js linked to JavaScript cannot give contract A, so a @Streaming servlet is W106
      // there; linked to WebAssembly it deploys, and an exchange that cannot block (no direct style) refuses it.
      // The marker makes servletConformanceCheck compare it with a golden file per platform.
      println("[per-platform]")
      try
        val d = deploy(Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.streaming"), blocking = true)
        show(d.send(post("/stream", "0123456789".getBytes(UTF_8))))
      catch case e: DeploymentException => e.problems.foreach(p => say(s"deploy: $p"))
      say("-- a @Streaming servlet on an exchange that cannot block")
      try
        val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("s", reading).addMapping("/s").setStreaming(true)), blocking = false)
        show(d.send(post("/s", "abc".getBytes(UTF_8))))
      catch case e: DeploymentException => e.problems.foreach(p => say(s"deploy: $p"))
    }
