package com.anjunar.scalaee.servlet.s0.bench

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{Executors, LinkedBlockingQueue}

import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.jvm.JvmServer
import com.anjunar.scalaee.servlet.s0.servlet.{DeploymentInfo, DeploymentManager, HttpServlet, HttpServletRequest, HttpServletResponse, InstanceFactory, ServletInfo}

/** Undertow's servlet for the comparison: what the application's servlets do, in the smallest form. */
final class JakartaHello extends jakarta.servlet.http.HttpServlet:
  override def doGet(req: jakarta.servlet.http.HttpServletRequest, resp: jakarta.servlet.http.HttpServletResponse): Unit =
    resp.setContentType("text/plain")
    resp.getWriter.write(Servers.hello)

/** The servers S0 compares (18.1, experiment 2): ours on the JVM engine, Undertow, and the JDK's HTTP server. */
object Servers:
  val hello = "Hello, World!"

  final case class Running(kind: String, port: Int, stop: () => Unit)

  val kinds: Seq[String] = Seq("s0-core", "undertow-core", "s0-servlet", "undertow-servlet", "s0-servlet-on-jdk-httpserver", "jdk-httpserver")

  // -- handlers ---------------------------------------------------------------------------------------------------------

  /** The benchmark's handler on our core: `/hello`, as Undertow's `Sender.send` would do it. */
  val s0Hello: HttpHandler = new PathHandler(Handlers.notFound)
    .addExactPath("/hello", HttpHandler { x =>
      x.responseHeaders.put("Content-Type", "text/plain")
      x.responseSender.send(hello)
    })
    .handler

  /** The corpus's handler on our core: any path, the body read whole, its length answered. */
  val s0Echo: HttpHandler = HttpHandler { x =>
    x.requestReceiver.receiveFullBytes(b => x.responseSender.send(s"len=${b.length}"), t => x.fail(t))
  }

  def s0Servlet(): HttpHandler =
    val info = new DeploymentInfo
    info.addServlet(ServletInfo("hello", InstanceFactory.immediate(new HttpServlet:
      override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
        response.contentType = "text/plain"
        response.writer.write(hello)
    ), Seq("/hello")))
    val m = new DeploymentManager(info)
    m.deploy()
    m.start()

  // -- servers ----------------------------------------------------------------------------------------------------------

  def start(kind: String, corpus: Boolean = false): Running = kind match
    case "s0-core" =>
      val s = new JvmServer(if corpus then s0Echo else s0Hello)
      Running(kind, s.start(), () => s.stop())
    case "s0-servlet" =>
      val s = new JvmServer(s0Servlet())
      Running(kind, s.start(), () => s.stop())
    case "undertow-core" =>
      val handler: io.undertow.server.HttpHandler =
        if corpus then
          new io.undertow.server.handlers.BlockingHandler(x =>
            val b = x.getInputStream.readAllBytes()
            x.getResponseSender.send(s"len=${b.length}"))
        else
          new io.undertow.server.handlers.PathHandler().addExactPath("/hello", x =>
            x.getResponseHeaders.put(io.undertow.util.Headers.CONTENT_TYPE, "text/plain")
            x.getResponseSender.send(hello))
      undertow(kind, handler)
    case "undertow-servlet" =>
      import io.undertow.servlet.Servlets
      val info = Servlets.deployment()
        .setClassLoader(getClass.getClassLoader)
        .setContextPath("/")
        .setDeploymentName("s0-bench.war")
        .addServlets(Servlets.servlet("hello", classOf[JakartaHello]).addMapping("/hello"))
      val manager = Servlets.defaultContainer().addDeployment(info)
      manager.deploy()
      undertow(kind, manager.start())
    case "s0-servlet-on-jdk-httpserver" =>
      val s = new JdkEngineServer(s0Servlet())
      Running(kind, s.start(), () => s.stop())
    case "jdk-httpserver" =>
      val server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1024)
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor())
      server.createContext("/", ex =>
        val b = ex.getRequestBody.readAllBytes()
        val body = (if corpus then s"len=${b.length}" else hello).getBytes(UTF_8)
        ex.getResponseHeaders.add("Content-Type", "text/plain")
        ex.sendResponseHeaders(200, body.length.toLong)
        ex.getResponseBody.write(body)
        ex.close())
      server.start()
      Running(kind, server.getAddress.getPort, () => server.stop(0))
    case other => throw new IllegalArgumentException(s"unknown server $other")

  private def undertow(kind: String, handler: io.undertow.server.HttpHandler): Running =
    val u = io.undertow.Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(handler).build()
    u.start()
    val port = u.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort
    Running(kind, port, () => u.stop())

/** ARCHITECTURE.md 6.2: "a jdk.httpserver engine in a hundred lines", our core over the JDK's server, as a baseline. */
final class JdkEngineServer(handler: HttpHandler):
  private var server: com.sun.net.httpserver.HttpServer = null

  def start(): Int =
    server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1024)
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor())
    server.createContext("/", ex => serve(ex))
    server.start()
    server.getAddress.getPort

  def stop(): Unit = server.stop(0)

  private def serve(ex: com.sun.net.httpserver.HttpExchange): Unit =
    val headers = new HeaderMap
    ex.getRequestHeaders.forEach((n, vs) => vs.forEach(v => headers.add(n, v)))
    val uri    = ex.getRequestURI
    val target = uri.getRawPath + Option(uri.getRawQuery).fold("")("?" + _)
    val c      = new JdkConnection(ex)
    val x      = new HttpServerExchange(c, ex.getRequestMethod, target, ex.getProtocol, headers, "http")
    Connectors.executeRootHandler(handler, x)
    while !c.finished do
      val task = c.tasks.take()
      try task() catch case NonFatal(t) => x.fail(t)

private final class JdkConnection(ex: com.sun.net.httpserver.HttpExchange) extends EngineConnection:
  val tasks              = new LinkedBlockingQueue[() => Unit]()
  @volatile var finished = false
  private var paused     = false
  private var ended      = false
  private var onData: Array[Byte] => Unit = _ => ()
  private var onEnd: () => Unit           = () => ()
  private var onError: Throwable => Unit  = _ => ()

  def startBody(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    onData = data
    onEnd = end
    onError = error
    pump()

  private def pump(): Unit =
    val buf = new Array[Byte](8192)
    try
      while !paused && !ended do
        val n = ex.getRequestBody.read(buf)
        if n < 0 then
          ended = true
          onEnd()
        else onData(java.util.Arrays.copyOf(buf, n))
    catch case NonFatal(t) => onError(t)

  def pauseBody(): Unit  = paused = true
  def resumeBody(): Unit = if paused then { paused = false; execute(() => pump()) }

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    val h = ex.getResponseHeaders
    headers.foreach((n, v) => h.add(n, v))
    // The JDK's convention: -1 no body, 0 chunked.
    ex.sendResponseHeaders(status, contentLength match
      case Some(0L) => -1L
      case Some(n)  => n
      case None     => 0L)

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    val ok =
      try
        if bytes.length > 0 then ex.getResponseBody.write(bytes)
        ex.getResponseBody.flush()
        true
      catch case NonFatal(t) => { error(t); false }
    if ok then done()

  def finish(): Unit =
    try ex.close()
    finally
      finished = true
      tasks.offer(() => ())

  def abort(cause: Throwable): Unit =
    // The JDK's server has no abort; closing an exchange whose body is short of its length closes the connection.
    try ex.close() catch case NonFatal(_) => ()
    finished = true
    tasks.offer(() => ())

  def execute(task: () => Unit): Unit = tasks.offer(task)
  def canBlock: Boolean               = true
  def blockingInput(): java.io.InputStream = ex.getRequestBody
  def sourceAddress: String           = String.valueOf(ex.getRemoteAddress)
  def secure: Boolean                 = false
