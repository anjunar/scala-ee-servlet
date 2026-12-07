# Scala EE Servlet — Report of XR-RS1: points 7 to 10 of Scala EE JAX-RS's request

| | |
|---|---|
| Date | 2026-12-08 |
| Phase | Not a phase of 18.2: points 7 to 10 of XR-RS1, the request of Scala EE JAX-RS after its RS4 (its `docs/ARCHITECTURE.md` 17.4, "XR-RS1, to Servlet"), built at the owner's approval passed on by the coordinator |
| Result | **All four points built** on every host: the automatic start with its customizers and off switch (7); a failure after the commit ends the response unfinished in every turn (8); the scheduler and the clock of a request (9); the principal, roles and the sign that the client went away (10) |
| Code | New: `servlet-cdi/.../cdi/ServerStartup.scala` (`DeploymentCustomizer`, `HttpServerCustomizer`, `ServerStartup`, `RunningServer`, the start itself), `servlet-cdi/src/main/scalajvm` and `scalajs` `.../cdi/internal/StartupPlatform.scala`, `servlet-tests/.../XrRs1.scala`, `servlet-cdi-tests/.../AutoStart.scala`. Changed: the core's seam (`watchClient`), exchange (`isClientGone`), `Connectors.serve`, the three engines, `ClientAbortException`; the API (`ServletRequest.scheduler`, `AsyncContext.schedule`, `Authentication`, `UserPrincipal.apply`, `HttpServletRequest.isUserInRole`, `authentication`, `setAuthentication`, `logout`); the container's `RequestLife` and `ContainerRequest`; `ServletCdi` (from a `BeanManager`) and `ServletCdiExtension`; `TestServer.disconnect`; the servlet wire server and client; `build.sbt` (the forbidden-API scan skips the CDI module's one piece of platform code) |
| Evidence | The golden files `servlet-tests/golden/xr-rs1-*.log`, `servlet-cdi-tests/golden/cdi-auto-start*.log` and the case `client-gone` in `servlet-tests/wire/*.log` |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25); Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0 with JSPI; Node.js v26.4.0 |
| Commits | Committed locally; nothing is pushed |

## 1. What was built

### Point 7: `Startup` and `DeploymentCustomizer` (`ARCHITECTURE.md` 12.2, Q-S10)

The extension of `scala-ee-servlet-cdi` adds two synthetic observers in `AfterBeanDiscovery`: `Startup` at priority 5000, after the application's own observers (default 2500), and `Shutdown` at priority 0, before them. At `Startup`, unless the start is off, it discovers the deployment, installs `ServletCdi`, applies every `DeploymentCustomizer` bean, deploys and starts it, builds the server (one HTTP listener; a `PathHandler` for a context path; an error listener that prints), applies every `HttpServerCustomizer` bean and starts the server. A bind that fails at once (the JVM) fails CDI's start; one that fails later (Node.js) is printed. At `Shutdown` it stops the server, waiting for the stop on the JVM, and then the deployment.

```scala
package com.anjunar.scalaee.servlet.cdi

trait DeploymentCustomizer:
  def customize(deployment: DeploymentInfo): Unit

trait HttpServerCustomizer:
  def customize(builder: HttpServer.Builder): HttpServer.Builder   // the builder is immutable: return the changed one

final case class ServerStartup(enabled: Boolean = true, host: String = "0.0.0.0", port: Int = 8080, packages: Seq[String] = Nil)
object ServerStartup:
  val Default: ServerStartup
  val Disabled: ServerStartup

final class RunningServer:
  val server: HttpServer
  val deployment: DeploymentManager
  val listening: Future[Seq[ListenerInfo]]
  def listeners: Seq[ListenerInfo]

final class ServletCdiExtension extends Extension:
  def running: Option[RunningServer]          // from Startup to Shutdown
object ServletCdiExtension:
  val StartupPriority  = 5000
  val ShutdownPriority = 0

final class ServletCdi(val beanManager: BeanManager):   // the primary constructor now
  def this(container: SeContainer)
```

Usage:

```scala
object Main:
  def main(args: Array[String]): Unit = SeContainerInitializer().initialize()   // serves on 0.0.0.0:8080

@Singleton class Settings:                                   // optional: other settings, or the off switch
  @Produces def startup: ServerStartup = ServerStartup(port = 9000)       // or ServerStartup.Disabled

@Singleton class RestInstaller extends DeploymentCustomizer:   // how JAX-RS's CDI module adds its servlet
  def customize(deployment: DeploymentInfo): Unit =
    deployment.addServlet(Servlets.servlet("rest", restServlet).addMapping("/api/*").setAsyncSupported(true))

@Singleton class Https extends HttpServerCustomizer:
  def customize(builder: HttpServer.Builder): HttpServer.Builder = builder.addHttpsListener(8443, "0.0.0.0", tls)

beanManager.getExtension[ServletCdiExtension].running      // the server, the deployment, the bound listeners
```

The start is off in a validation bootstrap (`BootstrapMode.Validate`), in the image builder (`org.graalvm.nativeimage.imagecode=buildtime`, CDI ADR-C18), with a `ServerStartup` bean whose `enabled` is false, and where the application produces an `HttpServer` bean. A server built by hand works as before: `new ServletCdi(container).install(info)` and the builder.

### Point 8: a failure after the commit (`ARCHITECTURE.md` 10.7)

`RequestLife.fail` in an asynchronous state with a started response now tells the listeners `onError`, fails the exchange (`exchange.fail(t)`: reported to the error listener, the exchange complete, its connection closed) and completes the request (`onComplete`, `requestDestroyed`) whatever a listener asked for. `completeNow` gives no error page to an exchange that is already complete. Before the commit nothing changed: `onError`, then the error page unless a listener completed or dispatched.

**The behaviour change.** Before: a later turn that failed after the commit wrote the last chunk and the client saw a whole response. Now: the connection closes without it, in every turn, as the first turn already did; a chunked response lacks its last chunk, one with `Content-Length` is short. The in-memory engine's events read `head 200 chunked | body 14 | abort` where they read `… | end`. No existing scenario changed: none failed a later turn after the commit.

### Point 9: the scheduler and the clock (`ARCHITECTURE.md` 10.7)

```scala
trait ServletRequest:
  def scheduler: com.anjunar.scalaee.http.spi.Scheduler   // now(): Long; schedule(delayMillis)(task: () => Unit): Cancellable
trait AsyncContext:
  def schedule(delayMillis: Long)(body: => Unit): com.anjunar.scalaee.http.spi.Cancellable
```

`request.scheduler.now()` is the clock (milliseconds since the epoch). `request.scheduler.schedule` runs its task on the engine's timer execution, not as a turn. `request.asyncContext.schedule(ms) { … }` runs the body as a later turn of the request, inside the deployment's set-up actions (CDI's request context bound again), and not at all once the request completed; `cancel()` drops it. On the in-memory engine both follow the manual clock: `server.advance(ms)` in the test kit.

### Point 10: the principal and roles, the client gone (`ARCHITECTURE.md` 10.7, Q-S7)

```scala
package com.anjunar.scalaee.servlet
object UserPrincipal:
  def apply(name: String): UserPrincipal
trait Authentication:
  def principal: UserPrincipal
  def authType: String
  def isUserInRole(role: String): Boolean
object Authentication:
  val Key: com.anjunar.scalaee.http.AttachmentKey[Authentication]
  val BasicAuth, FormAuth, ClientCertAuth, DigestAuth: String
  def apply(name: String, authType: String, roles: Set[String]): Authentication

package com.anjunar.scalaee.servlet.http
trait HttpServletRequest:
  def userPrincipal: Option[UserPrincipal]        // the authentication's principal
  def remoteUser: Option[String]
  def authType: Option[String]
  def isUserInRole(role: String): Boolean         // "**": any authenticated user; "*": false (Spec 13.3)
  def authentication: Option[Authentication]
  def setAuthentication(authentication: Authentication): Unit
  def logout(): Unit

package com.anjunar.scalaee.http
final class ClientAbortException(message: String) extends java.io.IOException(message)
final class HttpServerExchange:
  def isClientGone: Boolean
package com.anjunar.scalaee.http.spi
trait ExchangeConnection:
  def watchClient(gone: () => Unit): Unit = ()
package com.anjunar.scalaee.http.testing
final class InMemoryEngine:
  def disconnect(response: TestResponse): Boolean
package com.anjunar.scalaee.servlet.testkit
final class TestServer:
  def disconnect(response: TestResponse): Boolean
```

Setting the principal: a filter calls `request.setAuthentication(Authentication("alice", "BEARER", Set("admin")))`, or a core handler in front of the deployment (`DeploymentInfo.addInitialHandlerChainWrapper`) calls `exchange.putAttachment(Authentication.Key, …)`. Both land on the exchange, so every wrapper, dispatch and asynchronous turn of the request sees it; `logout()` removes it; `setAuthentication(null)` throws.

The client gone: an `AsyncListener` on the request's `AsyncContext` hears `onError` with a `ClientAbortException` when the client goes away while the request waits between turns, then `onComplete`, then `requestDestroyed`; turns already queued or scheduled do not run. The core marks the exchange `isClientGone`, aborts it and reports nothing. The engines: the JVM's reads ahead on the idle connection of an open exchange whose body was read, on a virtual thread of its own (data, the next request, ends the watch and stays in the input; the end of the stream or an error is the client gone); Node's listens for the response's `close` before its end; the in-memory engine's test calls `disconnect`.

## 2. Verification

All on 2026-12-08, in one sbt session after `sbt --server shutdown`, without `SCALA_EE_UPDATE_GOLDEN`; every check passed:

| Check | Result |
|---|---|
| `forbiddenApiCheck`, `sourceScan` | PASS, 0 violations (core; API, container, test kit, JSON, CDI module) |
| `conformanceCheck` (the core) | 33 scenarios, identical on HotSpot, a native image, Node.js JavaScript and WebAssembly |
| `servletConformanceCheck` | 80 scenarios (76 before, the 4 new `xr-rs1-*`), identical to the golden files on the four hosts; no existing golden file changed |
| `servletCdiConformanceCheck` | 7 scenarios (5 before, `cdi-auto-start` and `cdi-auto-start-off` new), identical on the four hosts |
| `servletWireCheck` | 42 cases (`client-gone` new: `onError ClientAbortException; onComplete` on the JVM's engine, Node.js JavaScript, WebAssembly and WebAssembly with direct style) |
| `wireCheck`, `tlsCheck` | 124 and 15 cases, identical to their golden files |
| `servletCdiCheck`, `servletCdiValidateCheck` | PASS; the broken deployment still fails `cdiValidate` with W101 and W104 |

The new golden files were written by the repository's mechanism (`SCALA_EE_UPDATE_GOLDEN=1` for missing files; the three wire logs were removed and written again, so their diff is the two lines of the new case) and read line by line. No benchmark was run.

## 3. Findings and choices

* **F-XR1-1: the automatic start is on by default**, as Q-S10 recommends; the owner has not decided Q-S10. Every CDI program that builds its server by hand now needs a `ServerStartup.Disabled` producer, or it also starts a server on 0.0.0.0:8080 at `Startup`. This project's CDI conformance program has one. **Scala EE JAX-RS's CDI programs (its `cdi-tests`, `RestCdi`'s documented use) do not yet**: they must add one, or move to a `DeploymentCustomizer`.
* **F-XR1-2: `ServletCdi`'s primary constructor takes the `BeanManager`**, since the start runs inside `initialize`, before an `SeContainer` exists. `new ServletCdi(container)` and `ServletCdi(container)` still compile; the public `val container` is gone. Three lines of this project's CDI conformance program used it and now use `beanManager.createInstance()`; JAX-RS does not use it.
* **F-XR1-3: the off switch is a bean, not a property.** An extension sees no SE initializer properties, and Scala.js has no system properties. `ServerStartup` is a final case class: produce it `@Dependent` or `@Singleton`, not normal-scoped.
* **F-XR1-4: discovery is the whole registry unless `ServerStartup.packages` narrows it**; the validation bootstrap validates the whole registry as before. A program whose registry holds several applications, such as this project's conformance program, narrows it.
* **F-XR1-5: the principal is an `Authentication` on the exchange**, the seam Q-S7 recommends, under another name than its `SecurityContext`: that is Jakarta REST's and Jakarta Security's name for other interfaces, and JAX-RS's adapter would hold two. No `login`, `authenticate`, constraints or `@ServletSecurity`.
* **F-XR1-6: the client-gone sign is `AsyncListener.onError` with a `ClientAbortException`**, as Tomcat gives it; Servlet has no listener of its own for it, and none was added. It reaches a request that is asynchronous and waits between turns; a synchronous request has no listener, and its exchange is still marked and aborted.
* **F-XR1-7: a half-close is the client gone, on both engines.** The JVM's watcher cannot tell the end of the client's side from a closed connection, and Node's `node:http` (`httpAllowHalfOpen` false) closes the response on it. Before, the JVM answered a half-closed client of an exchange left open; now it aborts it, as Node's did. XR-RS1's point 6 asks the opposite of Node.js; it is **left to the owner**, and an option such as `ServerOptions.AllowHalfOpen` for both engines would serve either answer.
* **F-XR1-8: the JVM's watcher costs a virtual thread per exchange left open after its root handler, and up to 100 ms** after such an exchange ends before the connection reads the next request, if none has come; a request that arrives ends the watch at once. An exchange whose body is not read yet is watched once the receiver has read it; one read through the blocking stream is not watched. Nothing was benchmarked (none was to be run).
* **F-XR1-9: new abstract members of `ServletRequest` and `HttpServletRequest`** break a class that implements them directly (one in the conformance program's chapter 9 did); the wrappers delegate. The built-in `HttpServletRequest` bean's client proxy is generated again and needed nothing.
* **F-XR1-10: the image builder's guard is not exercised by a scenario**: the conformance program's native image is built without CDI's build-time bootstrap (ADR-C18 is opt-in), so no `Startup` runs in the builder. The guard reads the property the builder sets.

## 4. What is left open

* XR-RS1 points 1 (a small artifact of values), 4 (`block` that runs the exchange's queue), 5 (`%2F`) and 6 (half-close; F-XR1-7): the owner's.
* Q-S7 and Q-S10 are built as recommended, not decided by the owner.
* In Scala EE JAX-RS (not changed here): its CDI module can add its servlet with a `DeploymentCustomizer` and its programs need the off switch (F-XR1-1); its adapter's own timers can move to `request.scheduler` and `AsyncContext.schedule`, its `SecurityContext` onto `Authentication`, `ConnectionCallback` onto `onError` with `ClientAbortException`, and its stand-in for point 8 (`abort` thrown from `service`) can go.
