package com.anjunar.scalaee.servlet.cdi.tests

import com.anjunar.scalaee.annotation.PreDestroy
import com.anjunar.scalaee.cdi.event.{Observes, Shutdown, Startup}
import com.anjunar.scalaee.cdi.inject.{Produces, Singleton}
import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.cdi.spi.BeanManager
import com.anjunar.scalaee.http.{HandlerWrapper, HttpHandler, HttpServer}
import com.anjunar.scalaee.http.testing.{InMemoryEngine, TestRequest, TestResponse}
import com.anjunar.scalaee.servlet.annotation.WebServlet
import com.anjunar.scalaee.servlet.cdi.{DeploymentCustomizer, HttpServerCustomizer, ServerStartup, ServletCdiExtension}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

/** What the automatic start of this program's containers does (XR-RS1 point 7): off unless a scenario switches it on.
  * The program's other scenarios build their deployments by hand, as an application that switches it off does.
  */
object StartupSwitch:
  var settings: ServerStartup = ServerStartup.Disabled
  /** The engine the server customizer gives the builder: the in-memory one, so that the program opens no socket. */
  var engine: InMemoryEngine = null

/** The off switch, and the settings of the automatic start (12.2). */
@Singleton class StartupSettings:
  @Produces def startup: ServerStartup = StartupSwitch.settings

/** Adds a servlet that discovery does not find. */
@Singleton class AddsAServlet extends DeploymentCustomizer:
  def customize(deployment: DeploymentInfo): Unit =
    Log.add(s"DeploymentCustomizer: ${deployment.servlets.size} discovered servlet(s); adds /added")
    deployment.addServlet(Servlets.servlet("added", new HttpServlet:
      override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
        response.writer.write("added by a DeploymentCustomizer")
    ).addMapping("/added"))

/** Runs before every other customizer, although its name sorts last (1.1, A-S2: customizers run by `priority`). */
@Singleton class ZRunsFirst extends DeploymentCustomizer:
  override def priority: Int = -10
  def customize(deployment: DeploymentInfo): Unit = Log.add("DeploymentCustomizer priority -10: runs first")

/** The same priority as `AddsAServlet`: after it, by the names of their classes. */
@Singleton class AnotherAtZero extends DeploymentCustomizer:
  def customize(deployment: DeploymentInfo): Unit = Log.add("DeploymentCustomizer priority 0, after AddsAServlet by name")

/** Gives the server builder the in-memory engine. */
@Singleton class InMemoryServer extends HttpServerCustomizer:
  def customize(builder: HttpServer.Builder): HttpServer.Builder =
    if StartupSwitch.engine == null then builder
    else
      Log.add("HttpServerCustomizer: the in-memory engine")
      builder.engine(StartupSwitch.engine)

/** Two handlers in front of the deployment (1.1, A-S2: `wrapHandler`): each notes in `X-Seen` that it saw the request.
  * The one applied later, with the larger priority, is outermost and sees it first.
  */
private def seen(name: String): HandlerWrapper = next => HttpHandler { x =>
  x.responseHeaders.put("X-Seen", x.responseHeaders.get("X-Seen").fold(name)(s => s"$s,$name"))
  next.handleRequest(x)
}

@Singleton class OuterWrapper extends HttpServerCustomizer:
  override def priority: Int = 20
  def customize(builder: HttpServer.Builder): HttpServer.Builder =
    Log.add("HttpServerCustomizer priority 20: wraps the root")
    builder.wrapHandler(seen("outer"))

@Singleton class InnerWrapper extends HttpServerCustomizer:
  override def priority: Int = 10
  def customize(builder: HttpServer.Builder): HttpServer.Builder =
    Log.add("HttpServerCustomizer priority 10: wraps the root")
    builder.wrapHandler(seen("inner"))

/** An observer of the application: it runs before the automatic start, and its `Shutdown` after the server stopped. */
@Singleton class LifecycleWatcher:
  def started(@Observes event: Startup, manager: BeanManager): Unit =
    if StartupSwitch.settings.enabled then
      Log.add(s"application's Startup observer: server running ${manager.getExtension[ServletCdiExtension].running.isDefined}")
  def stopping(@Observes event: Shutdown, manager: BeanManager): Unit =
    if StartupSwitch.settings.enabled then
      Log.add(s"application's Shutdown observer: server running ${manager.getExtension[ServletCdiExtension].running.isDefined}")

package autostart:

  /** Found by discovery in this package only (`ServerStartup.packages`), created as a bean with an injected bean. */
  @WebServlet("/discovered")
  @Singleton
  class DiscoveredServlet(greeting: com.anjunar.scalaee.servlet.cdi.tests.Greeting) extends HttpServlet:
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      response.writer.write(greeting.text("the automatic start"))
    @PreDestroy def gone(): Unit = Log.add("DiscoveredServlet @PreDestroy")

object AutoStart:
  private def say(s: String): Unit = println(s)
  private def log(): Unit          = Log.take().foreach(l => say(s"  log: $l"))
  private def show(label: String, r: TestResponse): Unit =
    say(s"$label -> ${r.status}${if r.body.size() > 0 then s" '${r.text.trim}'" else ""}")

  /** A container with the automatic start on: `initialize` deploys and serves; `close` stops. */
  def on(): Unit =
    val engine = new InMemoryEngine()
    StartupSwitch.engine = engine
    StartupSwitch.settings = ServerStartup(port = 0, packages = Seq("com.anjunar.scalaee.servlet.cdi.tests.autostart"))
    try
      val container = SeContainerInitializer().initialize()
      say("initialize() returned")
      log()
      val running = container.beanManager.getExtension[ServletCdiExtension].running
      say(s"running: ${running.isDefined}; listeners ${running.map(_.listeners.map(_.protocol).mkString(",")).getOrElse("")}")
      say(s"deployment: ${running.map(_.deployment.servletContext.contextPath).map(p => s"context path '$p'").getOrElse("")}")
      show("GET /discovered", engine.send(TestRequest.get("/discovered")))
      val added = engine.send(TestRequest.get("/added"))
      show("GET /added", added)
      say(s"  X-Seen: ${added.header("X-Seen").getOrElse("none")}")
      show("GET /hello (another package: not discovered)", engine.send(TestRequest.get("/hello")))
      log()
      container.close()
      say("close() returned")
      log()
      say(s"running after close: ${container.beanManager.getExtension[ServletCdiExtension].running.isDefined}")
    finally
      StartupSwitch.settings = ServerStartup.Disabled
      StartupSwitch.engine = null

  /** In a container with the automatic start off (`ServerStartup.Disabled`), nothing was deployed or bound. */
  def off(manager: BeanManager): Unit =
    say(s"ServerStartup bean: enabled ${StartupSwitch.settings.enabled}")
    say(s"running: ${manager.getExtension[ServletCdiExtension].running.isDefined}")
