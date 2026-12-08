# Scala EE Servlet

An HTTP core and a servlet container for Scala 3, the successor of Undertow and its servlet module in the Scala EE
family. The same servlets, filters and listeners run on the JVM (the project's own engine on the JDK's sockets and
virtual threads), in a GraalVM native image without metadata, and on Node.js (`node:http`), linked to JavaScript or to
WebAssembly.

```scala
import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

final class Hello extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write(s"Hello from ${request.requestURI}")

val manager = Servlets.newContainer().addDeployment(
  Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello"))
)
manager.deploy()
val server = HttpServer.builder.addHttpListener(8080, "127.0.0.1").setHandler(manager.start()).build()
server.start()   // a Future of the listeners; stop() likewise
```

**Status.** Phases S0 to S7 are done, and 1.0.0 is on Maven Central with the family's joint release
([docs/release.md](docs/release.md)). S1: `scala-ee-http`, the exchange, headers, cookies, receiver and sender,
sessions, handlers and both engines (`docs/s1/report.md`). S2: the Servlet API in Scala types and the container, with
deployment in code and by discovery, filters, listeners, error pages and dispatch (`docs/s2/report.md`). S3: sessions,
forms, multipart and the default servlet (`docs/s3/report.md`). S4: asynchronous processing, read and write listeners,
upgrade, and direct style on Node.js linked to WebAssembly (`docs/s4/report.md`). S5: the CDI integration, the JSON
helpers and the test kit (`docs/s5/report.md`). S6: TLS, compression, the proxy handler, graceful shutdown, fuzzing and
the comparison with Undertow ([docs/differences-from-undertow.md](docs/differences-from-undertow.md),
`docs/s6/report.md`). Scala EE JAX-RS's requests XR-RS1 (`docs/xr-rs1/report.md`). S7: a pilot that moves the
application's handlers and MCP servlets onto this repository (a copy under `pilot/` that Git ignores; its result is
`docs/s7/evidence/pilot.patch`), the API frozen with `apiCheck`, and the guide
([docs/guide.md](docs/guide.md), `docs/s7/report.md`). The design is [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

The JVM's parser has had the independent review that the architecture asks for, and its findings are fixed
([docs/parser-review/fixes.md](docs/parser-review/fixes.md)). A reverse proxy in front is recommended, no longer
required, for rate limits and slow clients (14).

`master` builds 1.1.0-SNAPSHOT: the Anjunar stack plan's items A-S1 to A-S6 (a body limit of a handler in front kept, a
write time-out, `HttpServer.Builder.wrapHandler` and an order for the CDI customizers, an access log, a lingering
close, the upgrade seam for Scala EE WebSocket) and WebSocket's XR-W2 ([CHANGELOG.md](CHANGELOG.md)).

## Modules

| Artifact | Platforms | Depends on |
|---|---|---|
| `scala-ee-http` | JVM, Scala.js | the Scala library only |
| `scala-ee-servlet-api` | JVM, Scala.js | `scala-ee-http`, Scala EE Reflection's API |
| `scala-ee-servlet` | JVM, Scala.js | the API, `scala-ee-http`, Scala EE Reflection |
| `scala-ee-servlet-testkit` | JVM, Scala.js | the container |
| `scala-ee-servlet-json` | JVM, Scala.js | the API, `scala-ee-json` |
| `scala-ee-servlet-cdi` | JVM, Scala.js | the container, Scala EE CDI's API |

Under Scala EE CDI, `scala-ee-servlet-cdi` discovers the servlets, filters and listeners, creates them as beans, binds
the request and session contexts to every turn of a request, and starts the server at `Startup` unless an application
turns it off (`ServerStartup.Disabled`). Tests deploy into the in-memory engine:

```scala
import com.anjunar.scalaee.servlet.testkit.ServletTestKit
import com.anjunar.scalaee.http.testing.TestRequest

val server = ServletTestKit.deploy(Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello")))
assert(server.send(TestRequest("GET", "/hello")).text == "Hello from /hello")
```

## Building

sbt 2.1, Scala 3.9.0, JDK 25 (GraalVM with `native-image` for the native image row), Node.js 26 for Scala.js (JSPI for
direct style on WebAssembly).

```text
sbt conformanceCheck            # the core's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly)
sbt servletConformanceCheck     # the container's, by chapter of Servlet 6.1, likewise
sbt servletCdiConformanceCheck  # the CDI integration's, likewise
sbt wireCheck servletWireCheck  # over sockets against the JVM's and Node's engines
sbt tlsCheck                    # HTTPS on both engines
sbt fuzzCheck                   # 20,000 mutated requests against the JVM's parser
sbt undertowCheck               # the wire cases against Undertow's core; every difference listed
sbt forbiddenApiCheck sourceScan
sbt pilotCheck                  # S7: the application's handlers and MCP servlets with their specs (needs the pilot copy)
sbt apiCheck                    # MiMa and TASTy-MiMa: the published modules against themselves and SCALA_EE_API_BASELINE
sbt publishAllLocal             # the twelve published artifacts into the local Ivy repository (docs/release.md)
sbt benchCheck servletBenchCheck servletNodeBenchCheck servletDirectBenchCheck idleBenchCheck   # the budgets of 15.2
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` skips the native image; `SCALA_EE_UPDATE_GOLDEN=1` writes missing golden files. The sbt
server reads both when it starts.

## Licence

MIT, see [LICENSE](LICENSE).
