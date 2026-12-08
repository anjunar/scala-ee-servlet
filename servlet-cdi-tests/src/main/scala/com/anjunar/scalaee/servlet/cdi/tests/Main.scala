package com.anjunar.scalaee.servlet.cdi.tests

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.http.testing.TestResponse
import com.anjunar.scalaee.servlet.cdi.ServletCdi
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.testkit.{ServletTestKit, TestClient, TestServer}

/** The CDI integration's conformance program (docs/ARCHITECTURE.md 12.2, 18.2 S5): S0's scenarios of experiments 5 and
  * 6 (E-S9) on `scala-ee-servlet-cdi` and CDI as built, run through the test kit on the in-memory engine. The same log
  * on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly; `servletCdiConformanceCheck`
  * compares it with servlet-cdi-tests/golden/.
  */
object Main:
  def main(args: Array[String]): Unit =
    // XR-RS1 point 7: a container of its own with the automatic start on, before the one of the other scenarios.
    println("=== cdi-auto-start")
    Log.take()
    try AutoStart.on()
    catch case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}")
    val container = SeContainerInitializer().initialize()
    val cdi       = new ServletCdi(container)
    val scenarios = Seq[(String, ServletCdi => Unit)](
      "cdi-instances"                -> Scenarios.instances,
      "cdi-contract-c"               -> Scenarios.contractC,
      "cdi-session-ends-during-async" -> Scenarios.sessionEndsDuringAsync,
      "cdi-session-created-in-request" -> Scenarios.sessionCreatedInRequest,
      "cdi-built-in-beans"             -> Scenarios.builtInBeans,
      "cdi-auto-start-off"             -> (c => AutoStart.off(c.beanManager))
    )
    for (name, body) <- scenarios do
      println(s"=== $name")
      Log.take()
      Elsewhere.reset()
      try body(cdi)
      catch case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}")
    container.close()

object Scenarios:
  /** Session ids are random: the log names them `<s1>`, `<s2>`, … in the order it shows them. */
  private val ids       = mutable.LinkedHashMap.empty[String, String]
  private val idPattern = "[0-9a-f]{32}".r
  private def mask(s: String): String = idPattern.replaceAllIn(s, m => ids.getOrElseUpdate(m.matched, s"<s${ids.size + 1}>"))

  private def say(s: String): Unit = println(mask(s))

  private def deploy(cdi: ServletCdi, pkg: String, name: String = ""): TestServer =
    val info = Servlets.deployment.discover(s"com.anjunar.scalaee.servlet.cdi.tests.$pkg")
    if name.nonEmpty then info.setDisplayName(name)
    ServletTestKit.deploy(cdi.install(info), autoRun = false)

  private def show(label: String, r: TestResponse): Unit =
    say(s"$label -> ${if r.complete then r.status.toString else "still open"}${if r.body.size() > 0 then s" '${r.text}'" else ""}")

  private def log(): Unit = Log.take().foreach(l => say(s"  log: $l"))

  /** Experiment 6: discovery, creation through `Unmanaged` and as a bean, the three scopes, a filter and a listener. */
  def instances(cdi: ServletCdi): Unit =
    val server = deploy(cdi, "instances")
    def get(c: TestClient, target: String): TestResponse =
      val r = c.get(target)
      server.runAll()
      r
    val anonymous = server.client()
    val r1 = get(anonymous, "/hello?name=Ada")
    show("GET /hello?name=Ada, no session", r1)
    say(s"  X-Request-Bean ${r1.header("X-Request-Bean").getOrElse("-")}")
    log()
    val browser = server.client()
    show("GET /hello?name=Bob&start-session", get(browser, "/hello?name=Bob&start-session"))
    log()
    show("GET /hello?name=Cy, in the session", get(browser, "/hello?name=Cy"))
    log()
    show("GET /hello?name=Di, in the session", get(browser, "/hello?name=Di"))
    log()
    show("GET /counter", get(anonymous, "/counter"))
    show("GET /counter", get(anonymous, "/counter"))
    log()
    server.stop()
    say("deployment stopped")
    log()

  /** Experiment 5, contract C: three asynchronous requests of one session, interleaved, each completed differently. */
  def contractC(cdi: ServletCdi): Unit =
    val server  = deploy(cdi, "async")
    val browser = server.client()
    show("GET /session/new", browser.get("/session/new"))
    log()
    val a = browser.get("/tag?tag=A&way=start")
    val b = browser.get("/tag?tag=B&way=snapshot")
    val c = browser.get("/tag?tag=C&way=propagating")
    show("A, completed by AsyncContext.start", a)
    show("B, completed by plain code with a snapshot", b)
    show("C, completed by a Future on a propagating execution context", c)
    log()
    say(s"  between the turns, a request-scoped bean from outside: ${Attempt(cdi.beanManager.createInstance().select[RequestInfo].get.tag)}")
    say(s"  elsewhere ran ${Elsewhere.runQueued()} tasks, the server ${server.runAll()} turns: C completes")
    show("C", c)
    log()
    Elsewhere.run("B")
    say(s"  B's task ran elsewhere; the server ran ${server.runAll()} turns")
    show("B", b)
    log()
    Elsewhere.run("A")
    say(s"  the server ran ${server.runAll()} turns")
    show("A", a)
    log()
    show("GET /session/list", browser.get("/session/list"))
    server.stop()
    log()

  /** XR-S2 (1): a session invalidated while one of its requests is still asynchronous is destroyed when that request
    * ends, not under it.
    */
  def sessionEndsDuringAsync(cdi: ServletCdi): Unit =
    val server  = deploy(cdi, "async")
    val browser = server.client()
    show("GET /session/new", browser.get("/session/new"))
    log()
    val r1 = browser.get("/tag?tag=R1&way=snapshot")
    show("R1, asynchronous, in the session", r1)
    log()
    show("R2: GET /session/invalidate, in the session", browser.get("/session/invalidate"))
    log()
    Elsewhere.run("R1")
    say(s"  the server ran ${server.runAll()} turns")
    show("R1", r1)
    log()
    server.stop()
    log()

  /** XR-S2 (2): a session created inside a request is active for the rest of that request. */
  def sessionCreatedInRequest(cdi: ServletCdi): Unit =
    val server  = deploy(cdi, "async")
    val browser = server.client()
    show("GET /session/new-and-cart", browser.get("/session/new-and-cart"))
    log()
    show("GET /session/cart, in the session", browser.get("/session/cart"))
    log()
    server.stop()
    log()

  /** 12.2: the built-in beans `HttpServletRequest`, `HttpSession` and `ServletContext`, injected into a servlet created
    * before any request and into a request-scoped bean; across an asynchronous request; in a second deployment.
    */
  def builtInBeans(cdi: ServletCdi): Unit =
    def round(name: String): Unit =
      val server  = deploy(cdi, "builtin", name)
      say(s"deployment '$name' started")
      log()
      val browser = server.client()
      def get(target: String): TestResponse =
        val r = browser.get(target)
        server.runAll()
        r
      show("GET /who?first", get("/who?first"))
      log()
      show("GET /who?second", get("/who?second"))
      log()
      val r = get("/who?async")
      show("GET /who?async", r)
      Elsewhere.run("who")
      say(s"  the task ran elsewhere; the server ran ${server.runAll()} turns")
      show("GET /who?async", r)
      log()
      server.stop()
      say(s"deployment '$name' stopped")
      log()
    round("first")
    round("second")
    say(s"  the request bean outside a request: ${Attempt(cdi.beanManager.createInstance().select[com.anjunar.scalaee.servlet.http.HttpServletRequest].get.method)}")
    say(s"  the context bean with no deployment: ${Attempt(cdi.beanManager.createInstance().select[com.anjunar.scalaee.servlet.ServletContext].get.servletContextName)}")
