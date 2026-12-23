# Scala EE Servlet

An HTTP server and a servlet container for Scala 3: an HTTP core with handlers in the manner of Undertow's
(`scala-ee-http`), and a container with the Jakarta Servlet 6.1 API in Scala types (`scala-ee-servlet`). The same
servlets, filters and listeners run on the JVM (the project's own engine on the JDK's sockets, a virtual thread per
request, on Windows a platform thread), in a GraalVM native image without metadata, and on Node.js (`node:http`), linked to JavaScript or to
WebAssembly.

Servlet is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3, where it stands in for Undertow and its servlet container: JAX-RS runs on it as a servlet, and WebSocket
connections are upgraded from it.

**Documentation: [docs.anjunar.com/en/guides/servlet](https://docs.anjunar.com/en/guides/servlet)**

The family's entry on GitHub, with a link to every library: [anjunar/scala-ee](https://github.com/anjunar/scala-ee)

## Adding it to a build

```scala
// build.sbt
libraryDependencies += "com.anjunar" %% "scala-ee-servlet" % "1.1.1"
```

`scala-ee-servlet` brings `scala-ee-http` and the API. A servlet registered as an instance needs nothing else.
Discovery of `@WebServlet`, `@WebFilter` and `@WebListener` reads Scala EE Reflection's descriptions, so a module that
uses it enables Reflection's plug-in:

```scala
// project/plugins.sbt
addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.1.0")

// build.sbt
enablePlugins(ScalaEeReflectionPlugin)
reflectionScope := ReflectionScope.Annotated
```

It needs Scala 3.9.0 or later, and sbt 2.1 for the plug-in; the family is built and checked on JDK 25.

1.1.1 is the current release, on Maven Central under `com.anjunar`. The branch `master` builds the next version's
snapshot, which is not published: `sbt publishAllLocal` puts it into the local Ivy repository.

## A first example

```scala
import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

final class Hello extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write(s"Hello, ${request.getParameter("name").getOrElse("world")}!") // an Option, not null

val manager = Servlets.newContainer().addDeployment(
  Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello"))
)
manager.deploy()
val server = HttpServer.builder.addHttpListener(8080, "127.0.0.1").setHandler(manager.start()).build()
server.start()   // a Future of the listeners; stop() likewise
```

`http://127.0.0.1:8080/hello?name=Ada` answers `Hello, Ada!`.

From 1.2 on, which is not released yet, `ResourceManager.directory("dist").precompressed` sends the files that a build
compressed ahead, `main.js.br` or `main.js.gz` for `main.js`, to a client that accepts them.

## Modules

| Artifact | Contents |
|---|---|
| `scala-ee-http` | the HTTP server, its handlers and engines, TLS, sessions, the in-memory engine for tests; the Scala library only |
| `scala-ee-servlet-api` | the Servlet API: `HttpServlet`, `HttpFilter`, requests, responses, sessions, `AsyncContext` |
| `scala-ee-servlet` | the container: deployments in code and by discovery, mapping, filters, listeners, error pages, multipart |
| `scala-ee-servlet-json` | `request.json`, `response.writeJson`, problem documents (RFC 9457) |
| `scala-ee-servlet-cdi` | servlets, filters and listeners as CDI beans, request and session contexts, the server started at `Startup` |
| `scala-ee-servlet-testkit` | a deployment on the in-memory engine: requests and responses as values |

All are published for the JVM and Scala.js.

## Documentation

The family's documentation is one site, [docs.anjunar.com](https://docs.anjunar.com/en). It describes the 1.1 line and
[marks what comes with 1.2](https://github.com/anjunar/scala-ee-docs/blob/master/content/en/start/next.md).

* [Servlet guide](https://docs.anjunar.com/en/guides/servlet): a servlet, the server, asynchronous requests, sessions,
  JSON, testing, the container under CDI, recipes.
* [Quickstart](https://docs.anjunar.com/en/start/quickstart) and [tutorial](https://docs.anjunar.com/en/tutorial): the
  members at work together, from an empty directory to a complete application.
* Reference: [annotations](https://docs.anjunar.com/en/reference/annotations),
  [diagnostic codes](https://docs.anjunar.com/en/reference/diagnostics),
  [modules](https://docs.anjunar.com/en/reference/modules).

In this repository:

| Document | For |
|---|---|
| [Guide](docs/guide.md) | how to use the HTTP core and the container |
| [Differences from Undertow](docs/differences-from-undertow.md) | an Undertow user: what stays the same and every difference |
| [Architecture](docs/ARCHITECTURE.md) | the design, its decisions and budgets |
| [The parser's review](docs/parser-review/fixes.md) | the independent review of the JVM's HTTP parser and what was fixed |
| [Changelog](CHANGELOG.md), [release](docs/release.md) | what each release changed; the owner's steps to publish |

## Building from source

sbt 2.1, Scala 3.9.0, JDK 25 (GraalVM with `native-image` for the native image row), Node.js 26 for Scala.js. The
siblings come from Maven Central.

```text
sbt conformanceCheck            # the core's conformance program on HotSpot, a native image and Node.js (JavaScript, WebAssembly)
sbt servletConformanceCheck     # the container's, by chapter of Servlet 6.1, likewise
sbt servletCdiConformanceCheck  # the CDI integration's, likewise
sbt wireCheck servletWireCheck  # over sockets against the JVM's and Node's engines
sbt tlsCheck                    # HTTPS on both engines
sbt fuzzCheck                   # 20,000 mutated requests against the JVM's parser
sbt undertowCheck               # the wire cases against Undertow's core; every difference listed
sbt forbiddenApiCheck sourceScan
sbt apiCheck                    # MiMa and TASTy-MiMa; SCALA_EE_API_BASELINE names the release to compare with
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` skips the native image; the sbt server reads it when it starts.

## Licence

MIT ([LICENSE](LICENSE)).
