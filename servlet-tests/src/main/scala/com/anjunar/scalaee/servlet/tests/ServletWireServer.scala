package com.anjunar.scalaee.servlet.tests

import java.io.InputStream
import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.ExecutionContext.Implicits.global
import scala.util.{Failure, Success}

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The deployment the servlet wire check talks to over sockets (docs/ARCHITECTURE.md 18.2 S3): uploads within and
  * beyond the limits, forms, sessions and the default servlet on the platform's engine, the JVM's or Node's. One program
  * for both, so that what differs between them is the engine and the contract of 7.3: the JVM reads a body as it
  * arrives and keeps large file parts in temporary files, Node.js buffers it. It prints `listening <port>` once bound
  * and stops on `GET /shutdown`.
  */
object ServletWireServer:
  /** The multipart location, under the platform's temporary directory. */
  val Location = "scala-ee-s3-wire"

  /** What the listener of `/gone` heard (XR-RS1 point 10). */
  val heard = new java.util.concurrent.atomic.AtomicReference[String]("")

  /** What the listener of `/half` heard, per run of the client (XR-RS1 point 6). */
  val halfHeard = new java.util.concurrent.atomic.AtomicReference[String]("")

  /** The port of the second server, the one with `AllowHalfOpen` and `AllowEncodedSlash` (XR-RS1 points 5 and 6). */
  val secondPort = new java.util.concurrent.atomic.AtomicInteger(-1)

  /** FNV-1a over the bytes, as eight hexadecimal digits. */
  def hash(bytes: Array[Byte], length: Int, seed: Int): Int =
    var h = seed
    var i = 0
    while i < length do
      h = (h ^ (bytes(i) & 0xff)) * 16777619
      i += 1
    h

  def describe(in: InputStream): String =
    val buffer = new Array[Byte](8192)
    var h      = 0x811c9dc5
    var total  = 0L
    var n      = in.read(buffer)
    while n >= 0 do
      h = hash(buffer, n, h)
      total += n
      n = in.read(buffer)
    in.close()
    s"$total/${Integer.toHexString(h)}"

  def describe(bytes: Array[Byte]): String = s"${bytes.length}/${Integer.toHexString(hash(bytes, bytes.length, 0x811c9dc5))}"

  /** `streaming`: where the exchange can block (the JVM, or Node.js linked to WebAssembly with direct style), the
    * deployment has a servlet that reads its body as it arrives (contract A, S4). Every platform has one that writes a
    * large response with flushes: backpressure under contract A, written through under B.
    */
  def deployment(stop: () => Unit, streaming: Boolean = false): DeploymentInfo =
    val upload = Program.fn { (rq, rs) =>
      val out = new StringBuilder
      rq.parts.foreach(p => out ++= s"${p.name}${p.submittedFileName.fold("")(f => s"($f)")}=${describe(p.inputStream)} ")
      // What the container keeps in the location while the request runs: the JVM's temporary files, none on Node.js.
      out ++= s"temporary=${PlatformTests.fileCount(PlatformTests.tempPath(Location))} "
      rq.getParameter("write").foreach { name =>
        rq.getPart("file").get.write(name)
        val path = PlatformTests.tempPath(Location, name)
        out ++= s"written=${describe(PlatformTests.slurp(path))} "
        PlatformTests.remove(path)
      }
      out ++= s"title=${rq.getParameter("title").getOrElse("-")}"
      rs.contentType = "text/plain"
      rs.writer.print(out.toString)
    }
    val form = Program.fn { (rq, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(rq.parameterMap.toSeq.sortBy(_._1).map((k, v) => s"$k=${v.mkString(",")}").mkString("&"))
    }
    val session = Program.fn { (rq, rs) =>
      val s = rq.getSession()
      val n = s.getAttribute("n").fold(1)(_.asInstanceOf[Int] + 1)
      s.setAttribute("n", n)
      if rq.getParameter("change").isDefined then rq.changeSessionId()
      if rq.getParameter("end").isDefined then s.invalidate()
      rs.contentType = "text/plain"
      rs.writer.print(s"n=$n new=${rq.getParameter("end").isEmpty && s.isNew}")
    }
    val temp = Program.fn { (rq, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(s"files=${PlatformTests.fileCount(PlatformTests.tempPath(Location))}")
    }
    val shutdown = Program.fn { (rq, rs) =>
      rs.writer.print("bye")
      rs.flushBuffer()
      stop()
    }
    val resources = ResourceManager.inMemory(Map(
      "/index.html"      -> "<h1>home</h1>".getBytes(UTF_8),
      "/files/data.bin"  -> Array.tabulate[Byte](1000)(i => (i % 256).toByte),
      "/files/index.html" -> "<h1>files</h1>".getBytes(UTF_8),
      "/WEB-INF/web.xml"  -> "<web-app/>".getBytes(UTF_8)
    ), Program.Start)
    val stream = Program.fn { (rq, rs) =>
      val in     = rq.inputStream
      val buffer = new Array[Byte](1000)
      var h      = 0x811c9dc5
      var total  = 0
      var reads  = 0
      var n      = in.read(buffer)
      while n >= 0 do
        h = hash(buffer, n, h)
        total += n
        reads += 1
        n = in.read(buffer)
      rs.contentType = "text/plain"
      rs.writer.print(s"buffered ${rq.isBodyBuffered}; $total/${Integer.toHexString(h)}; read in parts ${reads > 1}")
    }
    val large = Program.fn { (_, rs) =>
      rs.contentType = "application/octet-stream"
      val out   = rs.outputStream
      val block = Array.tabulate[Byte](65536)(i => (i * 7 % 251).toByte)
      for _ <- 1 to 32 do
        out.write(block)
        out.flush()
    }
    // XR-RS1 point 10: an asynchronous request the client leaves; what its listener heard, asked for by the next request.
    val gone = Program.fn { (rq, rs) =>
      val ctx = rq.startAsync()
      ctx.timeout = 10000
      ctx.addListener(new AsyncListener:
        override def onError(event: AsyncEvent): Unit =
          heard.set(heard.get + s"onError ${event.throwable.map(_.getClass.getSimpleName).getOrElse("")}; ")
        override def onComplete(event: AsyncEvent): Unit = heard.set(heard.get + "onComplete")
        override def onTimeout(event: AsyncEvent): Unit  = heard.set(heard.get + "onTimeout; ")
      )
    }
    val goneReport = Program.fn { (_, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(heard.get)
    }
    // XR-RS1 point 6: an asynchronous request that answers 300 ms after its first turn; the client half-closes before.
    val half = Program.fn { (rq, rs) =>
      halfHeard.set("")
      val ctx = rq.startAsync()
      ctx.timeout = 10000
      ctx.addListener(new AsyncListener:
        override def onError(event: AsyncEvent): Unit =
          halfHeard.set(halfHeard.get + s"onError ${event.throwable.map(_.getClass.getSimpleName).getOrElse("")}; ")
        override def onComplete(event: AsyncEvent): Unit = halfHeard.set(halfHeard.get + "onComplete")
        override def onTimeout(event: AsyncEvent): Unit  = halfHeard.set(halfHeard.get + "onTimeout; ")
      )
      ctx.schedule(300) {
        halfHeard.set(halfHeard.get + "answered; ")
        rs.contentType = "text/plain"
        rs.writer.print("answered after the client's half-close")
        ctx.complete()
      }
    }
    val halfReport = Program.fn { (_, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(halfHeard.get)
    }
    // XR-RS1 point 5: what the container makes of a path with an encoded slash.
    val paths = Program.fn { (rq, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(s"uri ${rq.requestURI}; servlet path ${rq.servletPath}; path info ${rq.pathInfo.getOrElse("-")}")
    }
    // The parser review's F-1: a servlet that reads its body through getInputStream, catching a failure and answering,
    // or letting it escape. Where the exchange can block the body arrives through the engine's stream; elsewhere the
    // container buffers it before the servlet runs.
    val readCatch = Program.fn { (rq, rs) =>
      val text = try s"read ${describe(rq.inputStream)}" catch case scala.util.control.NonFatal(t) => s"read failed: ${t.getMessage}"
      rs.contentType = "text/plain"
      rs.writer.print(text)
    }
    val readEscape = Program.fn { (rq, rs) =>
      val text = s"read ${describe(rq.inputStream)}"
      rs.contentType = "text/plain"
      rs.writer.print(text)
    }
    val second = Program.fn { (_, rs) =>
      rs.contentType = "text/plain"
      rs.writer.print(secondPort.get.toString)
    }
    // The parser review's F-4 and F-2: an authorisation filter on a sub-path of a servlet's mapping, as one on
    // `/api/admin/*` in front of a JAX-RS servlet on `/api/*`. The container maps the path without its parameters and
    // its empty segments, so the filter applies to every spelling that the servlet is given as the admin path.
    val guard = Program.filterOf((_, rs, _) => rs.sendError(403))
    val info =
      Servlets.deployment.setContextPath("/app").setMaxEntitySize(500000).setResourceManager(resources)
        .addServlet(Servlets.servlet("upload", upload).addMapping("/upload")
          .setMultipartConfig(MultipartConfigElement(Location, maxFileSize = 200000, maxRequestSize = 300000, fileSizeThreshold = 1024)))
        .addServlet(Servlets.servlet("form", form).addMapping("/form"))
        .addServlet(Servlets.servlet("session", session).addMapping("/session"))
        .addServlet(Servlets.servlet("temp", temp).addMapping("/temp"))
        .addServlet(Servlets.servlet("shutdown", shutdown).addMapping("/shutdown"))
        .addServlet(Servlets.servlet("large", large).addMapping("/large"))
        .addServlet(Servlets.servlet("gone", gone).addMapping("/gone").setAsyncSupported(true))
        .addServlet(Servlets.servlet("gone-report", goneReport).addMapping("/gone-report"))
        .addServlet(Servlets.servlet("half", half).addMapping("/half").setAsyncSupported(true))
        .addServlet(Servlets.servlet("half-report", halfReport).addMapping("/half-report"))
        .addServlet(Servlets.servlet("paths", paths).addMapping("/paths/*"))
        .addServlet(Servlets.servlet("second-port", second).addMapping("/second-port"))
        .addServlet(Servlets.servlet("read-catch", readCatch).addMapping("/read-catch"))
        .addServlet(Servlets.servlet("read-escape", readEscape).addMapping("/read-escape"))
        .addServlet(Servlets.servlet("api", paths).addMapping("/api/*"))
        .addFilter(Servlets.filter("admin-guard", guard)).addFilterUrlMapping("admin-guard", "/api/admin/*")
    if streaming then info.addServlet(Servlets.servlet("stream", stream).addMapping("/stream").setStreaming(true))
    else info

  /** `direct`: `ServerOptions.DirectStyle`, for Node.js linked to WebAssembly (7.1). */
  def run(direct: Boolean = false): Unit =
    var server: HttpServer = null
    var other: HttpServer  = null
    val manager = Servlets.newContainer().addDeployment(deployment(() => { other.stop(); server.stop() }, streaming = direct || PlatformTests.name == "jvm"))
    manager.deploy()
    val root = new handlers.PathHandler().addPrefixPath("/app", manager.start())
    def builder = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.RequestTimeout, 10000)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .setOption(ServerOptions.ShutdownTimeout, 2000)
      .setOption(ServerOptions.DirectStyle, direct)
      .onError((_, _) => ())
      .setHandler(root)
    server = builder.build()
    // XR-RS1 points 5 and 6: the same deployment behind a second server with both options on; `/app/second-port` names it.
    other = builder.setOption(ServerOptions.AllowHalfOpen, true).setOption(ServerOptions.AllowEncodedSlash, true).build()
    other.start().flatMap { l =>
      secondPort.set(l.head.address.port)
      server.start()
    }.onComplete {
      case Success(listeners) => PlatformTests.announce(s"listening ${listeners.head.address.port}")
      case Failure(t)         => PlatformTests.announce(s"failed ${t.getMessage}")
    }

/** B-S3's servlet path (docs/ARCHITECTURE.md 15.2): the smallest servlet, what `servlet-bench`'s `Hello` is on the JVM,
  * on the platform's engine. `GET /hello` answers 13 bytes of `text/plain`; it prints `listening <port>` and stops on
  * `GET /shutdown`.
  */
object ServletBenchServer:
  /** `suspend`: one suspension per request (B-S5, 15.2), under direct style only. */
  final class Hello(suspend: Boolean) extends HttpServlet:
    def this() = this(false)
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      if suspend then PlatformTests.suspendOnce()
      response.contentType = "text/plain"
      response.writer.write("Hello, World!")

  /** `mode`: `"b"`, the default contract where the exchange cannot block (B on Node.js); `"turn"`, direct style with a
    * turn per request and no suspension; `"direct"`, the same with one suspension per request (7.1, B-S5).
    */
  def run(mode: String = "b"): Unit =
    var server: HttpServer = null
    val shutdown = Program.fn { (rq, rs) =>
      rs.writer.print("bye")
      rs.flushBuffer()
      server.stop()
    }
    val manager = Servlets.newContainer().addDeployment(Servlets.deployment
      .addServlet(Servlets.servlet("hello", new Hello(mode == "direct")).addMapping("/hello"))
      .addServlet(Servlets.servlet("shutdown", shutdown).addMapping("/shutdown")))
    manager.deploy()
    server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.RequestTimeout, 300000)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .setOption(ServerOptions.DirectStyle, mode != "b")
      .onError((_, _) => ())
      .setHandler(manager.start())
      .build()
    server.start().onComplete {
      case Success(listeners) => PlatformTests.announce(s"listening ${listeners.head.address.port}")
      case Failure(t)         => PlatformTests.announce(s"failed ${t.getMessage}")
    }
