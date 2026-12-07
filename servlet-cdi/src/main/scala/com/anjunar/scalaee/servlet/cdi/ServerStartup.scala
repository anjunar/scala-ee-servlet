package com.anjunar.scalaee.servlet.cdi

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success}
import scala.util.control.NonFatal

import com.anjunar.scalaee.cdi.spi.{BeanManager, BootstrapMode}
import com.anjunar.scalaee.http.{HttpServer, ListenerInfo}
import com.anjunar.scalaee.http.handlers.PathHandler
import com.anjunar.scalaee.servlet.cdi.internal.StartupPlatform
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, DeploymentManager, Servlets}

/** Changes the deployment that the automatic start builds from discovery (docs/ARCHITECTURE.md 12.2, Q-S10), before it
  * is deployed: adds servlets, filters, listeners, set-up actions, a context path, error pages. Every bean of this type
  * is applied, in no defined order, as Validation's `ValidatorFactoryCustomizer` beans are.
  */
trait DeploymentCustomizer:
  def customize(deployment: DeploymentInfo): Unit

/** Changes the server builder of the automatic start (12.2): listeners, options, an error listener, another engine.
  * The builder is immutable: return the changed one. Every bean of this type is applied, in no defined order.
  */
trait HttpServerCustomizer:
  def customize(builder: HttpServer.Builder): HttpServer.Builder

/** The automatic start's settings (12.2, Q-S10): produce one bean of this type to change them, or `ServerStartup.Disabled`
  * to switch the automatic start off and build the server by hand.
  *
  * @param enabled  false: no deployment, no server; the instance factory and the contexts still work for a deployment
  *                 built by hand with [[ServletCdi]]
  * @param host     the address of the HTTP listener
  * @param port     its port; 0 binds a free one (`RunningServer.listeners`)
  * @param packages where discovery looks (`Servlets.deployment.discover(packages*)`); empty for the whole registry
  */
final case class ServerStartup(
    enabled: Boolean = true,
    host: String = "0.0.0.0",
    port: Int = 8080,
    packages: Seq[String] = Nil
)

object ServerStartup:
  val Default: ServerStartup  = ServerStartup()
  val Disabled: ServerStartup = ServerStartup(enabled = false)

/** What the automatic start started (12.2): the server, the deployment, and the listeners once bound (asynchronous on
  * Node.js). Reached through `beanManager.getExtension[ServletCdiExtension].running`; stopped at CDI's `Shutdown`.
  */
final class RunningServer private[cdi] (
    val server: HttpServer,
    val deployment: DeploymentManager,
    val listening: Future[Seq[ListenerInfo]]
):
  /** The bound listeners; empty until `listening` completes. */
  def listeners: Seq[ListenerInfo] = server.listeners

  private[cdi] def stop(): Future[Unit] =
    val stopped = server.stop()
    stopped.onComplete(_ =>
      try deployment.stop()
      catch case NonFatal(t) => t.printStackTrace()
    )(using ExecutionContext.parasitic)
    stopped

/** The automatic start at CDI's `Startup` and the stop at `Shutdown` (12.2), called by [[ServletCdiExtension]]. */
private[cdi] object AutoStart:

  /** Whether `manager`'s container starts a server: not in a validation bootstrap, not in the image builder (CDI
    * ADR-C18), not with a `ServerStartup` bean that says so, not where the application produces its own `HttpServer`.
    * The settings when it does.
    */
  def settings(manager: BeanManager): Option[ServerStartup] =
    if manager.bootstrapMode == BootstrapMode.Validate || StartupPlatform.imageBuildTime then None
    else
      val beans    = manager.createInstance()
      val startup  = beans.select[ServerStartup]
      val settings = if startup.isUnsatisfied then ServerStartup.Default else startup.get
      if !settings.enabled || !beans.select[HttpServer].isUnsatisfied then None else Some(settings)

  def start(manager: BeanManager, settings: ServerStartup): RunningServer =
    val beans = manager.createInstance()
    val info  = Servlets.deployment.discover(settings.packages*)
    new ServletCdi(manager).install(info)
    beans.select[DeploymentCustomizer].foreach(_.customize(info))
    val deployment = Servlets.newContainer().addDeployment(info)
    deployment.deploy()
    val handler = deployment.start()
    val root    = if info.contextPath.isEmpty then handler else new PathHandler().addPrefixPath(info.contextPath, handler)
    var builder = HttpServer.builder
      .addHttpListener(settings.port, settings.host)
      .setHandler(root)
      .onError((_, t) => t.printStackTrace())
    beans.select[HttpServerCustomizer].foreach(c => builder = c.customize(builder))
    val server = builder.build()
    val listening =
      try server.start()
      catch
        case NonFatal(t) =>
          deployment.stop()
          throw t
    // On the JVM binding is synchronous: a port in use fails CDI's start. On Node.js it completes later; a failure
    // there is printed, as the container cannot fail a start that has returned.
    listening.value match
      case Some(Failure(t)) =>
        deployment.stop()
        throw t
      case Some(Success(_)) => ()
      case None =>
        listening.failed.foreach(_.printStackTrace())(using ExecutionContext.parasitic)
    new RunningServer(server, deployment, listening)
