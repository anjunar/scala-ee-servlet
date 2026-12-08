package com.anjunar.scalaee.servlet.tests

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.PathHandler
import com.anjunar.scalaee.http.testing.*
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The container's conformance program (docs/ARCHITECTURE.md 18.2 S2, 18.3): scenarios on the in-memory engine,
  * organised by chapter of the Servlet 6.1 specification, each printing one section (`=== name`) that
  * `servletConformanceCheck` compares with `servlet-tests/golden/` on HotSpot, a native image and Node.js linked to
  * JavaScript and to WebAssembly. A line with `FAIL` is an expectation of the scenario not met.
  */
object Program:
  /** 2026-12-06 00:00:00 GMT: the manual clock of every scenario starts here. */
  val Start = 1796515200000L

  def esc(s: String): String =
    s.flatMap(c => if c >= 32 && c < 127 then c.toString else "<" + Integer.toHexString(c.toInt) + ">")

  /** Session ids are random: the log names them `<id1>`, `<id2>`, … in the order a scenario shows them. */
  private val ids       = mutable.LinkedHashMap.empty[String, String]
  private val idPattern = "[0-9a-f]{32}".r
  private def maskIds(s: String): String =
    idPattern.replaceAllIn(s, m => ids.getOrElseUpdate(m.matched, s"<id${ids.size + 1}>"))

  def say(s: String): Unit = println("  " + esc(maskIds(s)))
  def check(label: String, ok: Boolean): Unit = say(s"$label: ${if ok then "ok" else "FAIL"}")

  def throws(label: String)(body: => Any): Unit =
    try
      body
      say(s"$label: FAIL (no exception)")
    catch
      case e: DeploymentException => say(s"$label: throws DeploymentException"); e.problems.foreach(p => say(s"  $p"))
      case NonFatal(e) => say(s"$label: throws ${e.getClass.getSimpleName} (${e.getMessage})")

  def show(r: TestResponse): Unit =
    say(s"status ${r.status}; events ${r.events.mkString(" | ")}")
    val headers = r.headers.filterNot(_._1 == "Date")
    if headers.nonEmpty then say(s"headers ${headers.map((n, v) => s"$n: $v").mkString("; ")}")
    if r.body.size > 0 then
      val t = r.text
      say(if t.length > 160 then s"body ${r.body.size} bytes" else s"body '$t'")
    if !r.complete && r.aborted.isEmpty then say("open")

  /** A servlet from a function of the request and the response. */
  final class Fn(body: (HttpServletRequest, HttpServletResponse) => Unit) extends HttpServlet:
    override protected def service(request: HttpServletRequest, response: HttpServletResponse): Unit = body(request, response)

  def fn(body: (HttpServletRequest, HttpServletResponse) => Unit): Servlet = new Fn(body)

  /** An `EventListener` of none of the types of 8.6. Named, so that its class name is the same on every platform. */
  final class NoListener extends com.anjunar.scalaee.servlet.EventListener

  /** A filter from a function. */
  def filterOf(body: (HttpServletRequest, HttpServletResponse, FilterChain) => Unit): Filter = new Filter:
    def doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain): Unit =
      body(request.asInstanceOf[HttpServletRequest], response.asInstanceOf[HttpServletResponse], chain)

  /** Deploys and starts `info` on an in-memory engine, under its context path; `blocking` gives contract A. */
  final class Deployed(val engine: InMemoryEngine, val manager: DeploymentManager):
    def send(r: TestRequest): TestResponse = engine.send(r)
    def get(target: String, headers: (String, String)*): TestResponse = engine.send(TestRequest.get(target, headers*))
    def show(target: String, headers: (String, String)*): Unit = Program.show(get(target, headers*))

  def deploy(info: DeploymentInfo, blocking: Boolean = false, errors: Boolean = true, autoRun: Boolean = true,
             configure: HttpServer.Builder => HttpServer.Builder = b => b,
             front: HttpHandler => HttpHandler = h => h): Deployed =
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val handler = manager.start()
    val root    = front(if info.contextPath.isEmpty then handler else new PathHandler().addPrefixPath(info.contextPath, handler))
    val engine  = new InMemoryEngine(new ManualScheduler(Start), blocking, autoRun)
    configure(HttpServer.builder).engine(engine).setHandler(root)
      .onError((_, t) => if errors then say(s"error listener: ${t.getClass.getSimpleName}: ${t.getMessage}"))
      .build().start()
    new Deployed(engine, manager)

  /** Deploys `info` and prints the problems; nothing is started. */
  def problems(label: String, info: DeploymentInfo): Unit =
    val manager = Servlets.newContainer().addDeployment(info)
    try
      manager.deploy()
      say(s"$label: deployed without problems")
    catch case e: DeploymentException => say(s"$label: ${e.problems.map(_.toString).mkString("; ")}")

  private val scenarios = mutable.ArrayBuffer.empty[(String, () => Unit)]
  def scenario(name: String)(body: => Unit): Unit = scenarios += name -> (() => body)

  def run(): Unit =
    Chapter2.register()
    Chapter3.register()
    Bodies.register()
    Chapter4.register()
    Chapter5.register()
    Chapter6.register()
    Chapter7.register()
    Chapter9.register()
    ErrorPagesScenarios.register()
    Chapter10.register()
    Chapter11.register()
    Chapter12.register()
    DeploymentScenarios.register()
    Contracts.register()
    Asynchronous.register()
    NonBlocking.register()
    Modules.register()
    XrRs1.register()
    for (name, body) <- scenarios do
      println(s"=== $name")
      ids.clear()
      try body()
      catch case NonFatal(t) => say(s"FAIL: unexpected ${t.getClass.getSimpleName}: ${t.getMessage}")

object Main:
  def main(args: Array[String]): Unit =
    Args.of(args) match
      case Seq()               => Program.run()
      case Seq("alloc-probe")  => AllocationProbe.run()
      case Seq("start-probe")  => StartProbe.run()
      case Seq("wire-server")  => ServletWireServer.run()
      case Seq("wire-server", "direct") => ServletWireServer.run(direct = true)
      case Seq("bench-server") => ServletBenchServer.run()
      case Seq("bench-server", mode @ ("turn" | "direct")) => ServletBenchServer.run(mode)
      case Seq("wire-client", port) => PlatformTests.wireClient(port.toInt)
      case other               => throw new IllegalArgumentException(s"unknown arguments ${other.mkString(" ")}")
