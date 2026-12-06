package com.anjunar.scalaee.servlet.s0.exp56

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.servlet.s0.http.*
import com.anjunar.scalaee.servlet.s0.servlet.*

/** S0 experiments 5 and 6 (docs/ARCHITECTURE.md 18.1): request-bound state and CDI, with scala-ee-cdi as built. One
  * program on HotSpot, in a native image, on Node.js linked to JavaScript and linked to WebAssembly with JSPI; the
  * scenarios a platform cannot run print `[per-platform]` and say why. Scenarios `exp6-*` are experiment 6, `exp5-*`
  * experiment 5.
  */
object Main:
  type Scenario = CdiIntegration => Future[Unit]

  private def notHere(why: String): Scenario = _ =>
    println("[per-platform]")
    println(s"  not on this platform: $why")
    Future.unit

  /** Replaced by WasmMain on WebAssembly with JSPI. The unprotected run comes last: it leaves a context bound. */
  var jspi: Seq[(String, Scenario)] = Seq(
    "exp5-jspi-way2"        -> notHere("JSPI is the WebAssembly backend's"),
    "exp5-jspi-way1-als"    -> notHere("JSPI is the WebAssembly backend's"),
    "exp5-jspi-unprotected" -> notHere("JSPI is the WebAssembly backend's")
  )

  def main(args: Array[String]): Unit = run()

  def run(): Unit =
    val container = SeContainerInitializer().initialize()
    val cdi       = new CdiIntegration(container)
    val all: Seq[(String, Scenario)] = Seq(
      "exp6-servlets"                   -> sync(Scenarios.servlets),
      "exp5-contract-c"                 -> sync(Scenarios.contractC),
      "exp5-session-ends-during-async"  -> sync(Scenarios.sessionEndsDuringAsync),
      "exp5-session-created-in-request" -> sync(Scenarios.sessionCreatedInRequest)
    ) ++ Platform56.scenarios ++ jspi
    given ExecutionContext = ExecutionContext.parasitic
    all.foldLeft(Future.unit) { case (acc, (name, body)) =>
      acc.flatMap { _ =>
        println(s"=== $name")
        Log.take()
        Completer.reset()
        (try body(cdi) catch case NonFatal(t) => Future.failed(t))
          .recover { case NonFatal(t) => println(s"FAIL ${t.getClass.getSimpleName}: ${t.getMessage}") }
      }
    }.onComplete { _ =>
      container.close()
      Platform56.exit()
    }

  private def sync(body: CdiIntegration => Unit): Scenario = cdi => { body(cdi); Future.unit }

object Scenarios:
  private def counter(prefix: String): () => String =
    var n = 0
    () => { n += 1; s"$prefix$n" }

  def deploy(cdi: CdiIntegration, pkg: String, sessionPrefix: String): (DeploymentManager, HttpHandler) =
    val info = cdi.install(new DeploymentInfo)
    info.sessionIds = counter(sessionPrefix)
    info.discover(s"com.anjunar.scalaee.servlet.s0.exp56.$pkg")
    val m = new DeploymentManager(info)
    m.deploy()
    (m, m.start())

  private def get(target: String, cookie: Option[String] = None) =
    TestRequest("GET", target, cookie.map(c => "Cookie" -> s"JSESSIONID=$c").toSeq)

  private def show(label: String, r: TestResponse): Unit =
    println(s"$label -> ${if r.complete then r.status.toString else "still open"}${if r.body.size() > 0 then s" '${r.text}'" else ""}")

  def log(): Unit = Log.take().foreach(l => println(s"  log: $l"))

  /** Experiment 6: discovery, creation through Unmanaged, the three scopes, @PostConstruct and @PreDestroy. */
  def servlets(cdi: CdiIntegration): Unit =
    val (m, h) = deploy(cdi, "servlets", "s6-")
    val engine = new InMemoryEngine(h, new Scheduler, blocking = false)
    show("GET /cdi/hello?name=Ada, no session", engine.send(get("/cdi/hello?name=Ada")))
    log()
    show("GET /cdi/hello?name=Bob&start-session", engine.send(get("/cdi/hello?name=Bob&start-session")))
    log()
    show("GET /cdi/hello?name=Cy, in the session", engine.send(get("/cdi/hello?name=Cy", Some("s6-1"))))
    log()
    show("GET /cdi/hello?name=Di, in the session", engine.send(get("/cdi/hello?name=Di", Some("s6-1"))))
    log()
    m.stop()
    println("deployment stopped")
    log()

  /** Experiment 5, contract C: three asynchronous requests of one session, interleaved, each completed differently. */
  def contractC(cdi: CdiIntegration): Unit =
    val (m, h)    = deploy(cdi, "async", "c-")
    val scheduler = new Scheduler
    Completer.executionContext = scheduler
    val engine = new InMemoryEngine(h, scheduler, blocking = false)
    show("GET /session/new", engine.send(get("/session/new")))
    log()
    val a = engine.send(get("/tag?tag=A&way=start", Some("c-1")))
    val b = engine.send(get("/tag?tag=B&way=snapshot", Some("c-1")))
    val c = engine.send(get("/tag?tag=C&way=propagating", Some("c-1")))
    show("A, completed by AsyncContext.start", a)
    show("B, completed by plain code with a snapshot", b)
    show("C, completed by a Future on a propagating execution context", c)
    log()
    println(s"  between the turns, a request-scoped bean from outside: ${Attempt(cdi.container.select[RequestInfo].get.tag)}")
    println(s"  scheduler ran ${scheduler.runAll()} tasks: C completes")
    show("C", c)
    log()
    Completer.run("B")
    println(s"  B's task ran on the scenario's execution; scheduler ran ${scheduler.runAll()} tasks")
    show("B", b)
    log()
    Completer.run("A")
    println(s"  scheduler ran ${scheduler.runAll()} tasks")
    show("A", a)
    log()
    show("GET /session/list", engine.send(get("/session/list", Some("c-1"))))
    m.stop()
    log()

  /** XR-S2: a session invalidated while one of its requests is still asynchronous. */
  def sessionEndsDuringAsync(cdi: CdiIntegration): Unit =
    val (m, h)    = deploy(cdi, "async", "x-")
    val scheduler = new Scheduler
    val engine    = new InMemoryEngine(h, scheduler, blocking = false)
    show("GET /session/new", engine.send(get("/session/new")))
    log()
    val r1 = engine.send(get("/tag?tag=R1&way=snapshot", Some("x-1")))
    show("R1, asynchronous, in the session", r1)
    log()
    show("R2: GET /session/invalidate, in the session", engine.send(get("/session/invalidate", Some("x-1"))))
    log()
    Completer.run("R1")
    println(s"  scheduler ran ${scheduler.runAll()} tasks")
    show("R1", r1)
    log()
    m.stop()
    log()

  /** A session created inside a request: its context cannot be active for the rest of that request. */
  def sessionCreatedInRequest(cdi: CdiIntegration): Unit =
    val (m, h) = deploy(cdi, "async", "n-")
    val engine = new InMemoryEngine(h, new Scheduler, blocking = false)
    show("GET /session/new-and-cart", engine.send(get("/session/new-and-cart")))
    log()
    show("GET /session/cart, in the session", engine.send(get("/session/cart", Some("n-1"))))
    log()
    m.stop()
    log()
