# Scala EE Servlet — Guide

How to serve HTTP with `scala-ee-http` and servlets with `scala-ee-servlet`, on the JVM, in a native image and on
Node.js. The design and its reasons are in `ARCHITECTURE.md`, cited here by section; what differs from Undertow is in
`differences-from-undertow.md`.

## 1. Where code runs

One program runs on four hosts. What a servlet may do with a request body depends on whether the exchange can block
(7.3):

| Host | Engine | A servlet's body by default |
|---|---|---|
| HotSpot, GraalVM native image | the project's own, on the JDK's sockets, one virtual thread per request | read as it arrives (contract A) |
| Node.js, linked to JavaScript | `node:http` | read from memory, buffered before `service` (contract B) |
| Node.js, linked to WebAssembly | `node:http` | contract B; contract A with `ServerOptions.DirectStyle` (JSPI) |

A servlet marked `@Streaming` needs contract A and fails deployment where it cannot have it (W106). An asynchronous
servlet reads with a `ReadListener`, which works under both. `request.isBodyBuffered` says which contract a request has.
The JVM's parser has had an independent review, and its findings are fixed (`docs/parser-review/`). A reverse proxy in
front is recommended on the internet, for what the server does not do: rate limits per client and a minimum body rate
(14).

## 2. The core: server, handlers, exchange

`scala-ee-http` is Undertow's core in Scala types (5). A server has listeners, options and one root handler:

```scala
import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.PathHandler

val root = PathHandler()
  .addExactPath("/health", exchange => exchange.responseSender.send("ok"))
  .addPrefixPath("/app", deploymentHandler)
val server = HttpServer.builder
  .addHttpListener(8080, "127.0.0.1")
  .setOption(ServerOptions.RequestTimeout, 60000)
  .onError((exchange, failure) => log(failure))
  .setHandler(root)
  .build()
server.start()      // Future[Seq[ListenerInfo]]: binding is asynchronous on Node.js
server.stop()       // Future[Unit]
```

The exchange has the request's `requestMethod`, `requestURI`, `requestPath`, `relativePath`, `queryString`,
`requestHeaders` and cookies, and the response's `statusCode`, `responseHeaders`, cookies and `responseSender`.
`requestURI` is the target as sent; `requestPath` and `relativePath` are decoded and normalised as Servlet 6.1 3.5.2
does, without path parameters and empty segments (`/a;x//b` is `/a/b`), and the servlet path and path info follow from
them. A final status is 200 to 599. Headers
are names in any case; `get` returns an `Option`. Cookies are values (`Cookie(name, value).withHttpOnly(true)`):
`setResponseCookie` replaces one. Attachments are typed (`AttachmentKey[T]("name")`, `getAttachment` returns an
`Option`). A body arrives through `requestReceiver` (`receiveFullBytes` as a `Future` or with callbacks), within
`maxEntitySize`, which a handler can set per request: a servlet deployment behind it keeps a limit set so, raised or
lowered, and otherwise applies the smaller of its own and the server's. A handler that has more to do later calls `dispatch(handler)` or queues work with `execute(body)`:
every turn of an exchange runs on the exchange's execution, never two at once (7.5).

The options (`ServerOptions`, 5.5), with their defaults:

| Option | Default | |
|---|---|---|
| `MaxEntitySize` | 10 MiB | a request body beyond it is answered with 413 |
| `MaxRequestLine`, `MaxHeaderSize`, `MaxHeaders`, `MaxChunkLine`, `MaxTrailerSize` | 8 KiB, 16 KiB, 100, 4 KiB, 8 KiB | the parser's limits (14) |
| `IdleTimeout`, `HeadTimeout`, `BodyTimeout`, `RequestTimeout`, `ShutdownTimeout` | 60 s, 20 s, 30 s, 300 s, 30 s | `BodyTimeout` bounds each read of a body; on the JVM `RequestTimeout` bounds the whole body too, so a slow upload of a large file needs a larger one |
| `WriteTimeout` | 30 s | a write of a response the client does not take for this long fails with `WriteTimeoutException` and the connection closes; each 64 KiB of a write may take this long on the JVM, and of an upgraded connection's on both engines (1.1, 5.5) |
| `MaxConnections` | 0, no limit | the connections each listener keeps open; one more is closed at once |
| `MaxDrain` | 64 KiB | how much of an unread body is drained to keep a connection |
| `DirectStyle` | false | blocking style on Node.js linked to WebAssembly (7.1) |
| `AllowEncodedSlash` | false | lets `%2F` in a path through, kept encoded in the decoded path (5.5) |
| `AllowHalfOpen` | false | answers a client that half-closed after its request instead of treating it as gone (5.5) |

The handlers of 5.4: `PathHandler`, `RoutingHandler`, `ResourceHandler` with `ResourceManager.directory(path)`,
`ResponseCodeHandler`, `RedirectHandler`, `SessionHandler`, `EncodingHandler` (gzip), `ProxyPeerAddressHandler`,
`GracefulShutdownHandler` and, since 1.1, `AccessLogHandler`.

### Compression

Two parts, for what a build knows and for what a request makes (both also in a deployment, chapter 3):

```scala
// Files: the compressed form a build left beside each, main.js.br or main.js.gz, for a client that accepts it.
ResourceManager.directory("dist").precompressed

// Answers made on request, pages and JSON: gzip on their way out.
builder.wrapHandler(next => new EncodingHandler(next))
```

`precompressed` (since 1.2) compresses nothing itself: `sbt client/bundle` of
[Scala EE Dev](https://github.com/anjunar/scala-ee-dev), or any tool that writes `.br` and `.gz`, does it once. A
compressed file more than two seconds older than its file is not used, so copy both with their times. Do not call it for
a directory that users write to: whoever stores `report.txt.gz` there decides what is sent for `report.txt`.

The length of a compressed answer can give a secret away that stands in it beside words of the request (the attack
BREACH). Do not wrap `EncodingHandler` around answers that hold both, such as a page with a CSRF token that repeats a
search term.

Behind a proxy, `ProxyPeerAddressHandler` takes the client's address and scheme from what the proxy writes, and only
from a peer you trust by address. Name the fields your proxy sets on every request; it passes every other one on as the
client sent it:

| Your proxy sets | `ProxyFields` |
|---|---|
| `X-Forwarded-For`, `X-Forwarded-Proto` (the usual nginx configuration) | `XForwarded`, the default |
| these and `X-Forwarded-Host` (Apache's `mod_proxy_http`, Caddy, Traefik) | `XForwardedWithHost` |
| `Forwarded` (RFC 7239) | `Forwarded` |

```scala
new ProxyPeerAddressHandler(next, ProxyPeerAddressHandler.trusting("127.0.0.1"), ProxyFields.XForwardedWithHost)
```

`Part.write(name)` writes a relative name below the multipart location and refuses one that leaves it, and it takes an
absolute name as it is: never pass it `submittedFileName`, which the client chose.

HTTPS is a listener: `addHttpsListener(8443, host, TlsConfiguration.pem(chain, key))`, the same certificate on every
host (6.2, 6.3).

An access log (1.1, 5.4) is a handler outermost, writing a line per request when it completes. The receiver is yours,
a logger or the console:

```scala
HttpServer.builder
  .setHandler(deployment)
  .wrapHandler(next => new AccessLogHandler(next, line => logger.info(line)))   // Apache's combined format
```

`AccessLogHandler.Common`, `"common"`, `"combined"` or a pattern of Undertow's short tokens (`%h %u %t "%r" %s %b %D`,
`%{i,Referer}`, `%{o,Content-Type}`, `%{c,theme}`) choose the line; `%D` is milliseconds, as Undertow's, and `%t` is
in UTC. For `%u` give `user`; behind a servlet deployment:
`user = x => x.getAttachment(Authentication.Key).map(_.principal.name)`.

## 3. Servlets

The Servlet API is Jakarta Servlet 6.1 in Scala types (11): an `Option` where the specification returns `null`, a
property where it has a getter and a setter (`response.status = 404`, `request.contentType`), `Seq` for enumerations.
A deployment is built in code, as with Undertow's `Servlets`, or found by discovery:

```scala
import com.anjunar.scalaee.servlet.container.Servlets

val info = Servlets.deployment
  .setContextPath("/app")
  .addServlet(Servlets.servlet("orders", new Orders).addMapping("/orders/*").setAsyncSupported(true))
  .addFilter(Servlets.filter("audit", new Audit))
  .addFilterUrlMapping("audit", "/*")
  .discover("com.example.web")      // @WebServlet, @WebFilter, @WebListener in these packages
val manager = Servlets.newContainer().addDeployment(info)
manager.deploy()                    // DeploymentException with every problem (W101 to W113) at once
val handler = manager.start()       // the deployment as a handler of the core
```

Discovery needs Scala EE Reflection's plug-in on the application, with `reflectionScope := ReflectionScope.Annotated`:
the annotations carry `@reflect`, so the classes that carry them are described, in a native image without metadata as
well (11.2). A servlet registered by instance needs no description.

`addInitialHandlerChainWrapper` puts a handler of the core in front of the deployment, which is where an application
routes between its servlets and its own handlers, as with Undertow. Error pages (`addErrorPage`), welcome files, the
default servlet for static resources (`setResourceManager`, with `precompressed` as in chapter 2), forms and multipart with their limits (`setMaxParameters`,
`setMaxParts`, `@MultipartConfig`) are as in the specification (8.7, 8.8).

## 4. Asynchronous requests

`startAsync` returns an `AsyncContext` with a timeout, listeners, `dispatch`, `complete`, `start(body)`, which runs a
later turn of the request, and `completeWith(future)`, which completes when the future does (10.6). `schedule(delay)`
runs a turn after a delay on the exchange's clock, and `request.scheduler` is that clock (10.7). A client that goes away
while a request waits is an `onError` with a `ClientAbortException`. Read and write listeners work under both contracts
(10.3); upgrade hands over a `WebConnection` (10.5), for an HTTP/1.1 request that asked for the protocol with
`Upgrade` and `Connection: upgrade`, without content (RFC 9110 7.8).

A protocol of its own on top of HTTP/1.1, such as `scala-ee-websocket`, takes the connection itself (1.1, 10.8). A filter
or servlet answers the handshake with what it sees, the headers, the session and the `Authentication`, sets the
response headers of the 101, and calls `ProtocolUpgrade.upgrade(request, protocol)(connection => ...)`. The request
ends as usual; then the listener gets the core's `UpgradedConnection`: `onData` with `end` and `error`, `write` with a
completion, `pause` and `resume`, `setIdleTimeout` (`ServerOptions.UpgradeIdleTimeout` by default, none unless set),
and `onShutdown` for a goodbye when the server stops. On the in-memory engine a test keeps such a connection open
with `keepUpgradedOpen` and plays the client with `clientSends`, `clientEnds` and `clientFails`.

## 5. Sessions and security

`request.getSession(true)` creates a session in the deployment's session manager, the core's in-memory one unless the
deployment sets another; its listeners and timeouts are the specification's (9). The container implements no
authentication: a filter or a handler in front of the deployment sets an `Authentication` (name, type, roles), and
`userPrincipal`, `remoteUser`, `authType` and `isUserInRole` read it; `logout` removes it (11.4).

```scala
final class Bearer extends HttpFilter:
  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    verify(request.getHeader("Authorization")) match
      case Some(user) =>
        request.setAuthentication(Authentication(user.name, "Bearer", user.roles))
        chain.doFilter(request, response)
      case None => response.sendError(401)
```

## 6. CDI

With `scala-ee-servlet-cdi` on an application of Scala EE CDI, the extension discovers the deployment, creates
servlets, filters and listeners as beans, binds the request context to every turn of a request and the session context
to a session's requests, offers `HttpServletRequest`, `HttpSession` and `ServletContext` as beans, and reports a
deployment problem as a CDI deployment problem, so that `cdiValidate` fails on it (12.2). A request holds its session
until it ends, asynchronous requests included: a session invalidated meanwhile loses its session-scoped beans when the
request is over, not under it. A session created inside a request is that request's session at once, so a login can
store the user in a session-scoped bean in the request that creates the session (9.5). At `Startup` it builds and
starts the server on port 8080 unless a `ServerStartup` bean says otherwise; `DeploymentCustomizer` and
`HttpServerCustomizer` beans adjust both, by their `priority`, smaller first (1.1), and `ServerStartup.Disabled` turns
the start off (tests, a server of the application's own). A server customizer puts the application's handlers in
front of the deployment with `builder.wrapHandler`; of two, the one with the larger priority is outermost (1.1).

```scala
@Singleton object Server:
  @Produces def startup: ServerStartup = ServerStartup(port = 9000)
  @Produces def proxy: HttpServerCustomizer = _.setOption(ServerOptions.RequestTimeout, 30000)
  @Produces def guard: HttpServerCustomizer = _.wrapHandler(next => new ApiRequestGuard(next))
```

## 7. JSON

`scala-ee-servlet-json` reads and writes `scala-ee-json` values: `request.json` and `response.writeJson(json)` in a
servlet, `exchange.receiveJson()` and `exchange.sendJson(json)` in a handler, `Problem(status, title, detail)` for RFC
9457 documents, and the filter `JsonProblems`, which answers a body that is no JSON with 400 (12.3).

## 8. Testing

`ServletTestKit.deploy(info)` deploys into the in-memory engine of the core: `send(TestRequest(method, target, headers,
body))` returns a `TestResponse` with `status`, `header(name)` and `text`, with no sockets, the same on every host.
`blocking = true` gives contract A on the JVM. Its clock is manual: `advance(millis)` runs timeouts and scheduled turns;
`disconnect` makes the client go away (6.4).

## 9. Moving from Undertow

S7's pilot moved the application's nine handlers and three MCP servlets (a copy under `pilot/`, its patch
`docs/s7/evidence/pilot.patch`, `docs/s7/report.md`). What changed:

* Imports: `io.undertow.server` and `io.undertow.util` to `com.anjunar.scalaee.http`, `jakarta.servlet` to
  `com.anjunar.scalaee.servlet`.
* Names: getters and setters to properties (`setStatusCode(c)` to `statusCode = c`, `getRequestHeaders` to
  `requestHeaders`), constants in camel case (`StatusCodes.NotFound`, `Headers.ContentType`), `HttpString` to a string.
* `null` to `Option`: `getFirst` and `getHeader` return an `Option`, so `Option(x)` around them goes.
* Undertow's IO threads: there are none. A handler that dispatched off the IO thread before blocking
  (`if exchange.isInIoThread then exchange.dispatch(this)`) needs no dispatch on the JVM; `getIoThread.execute(task)`
  becomes `execute(task)`.
* `dispatch(handler)` is Undertow's `dispatch(HttpHandler)`: when the handler returns, the exchange ends unless the
  handler dispatched again. Undertow's `dispatch(SameThreadExecutor.INSTANCE, runnable)` leaves the exchange open after
  the runnable, for an answer written later; its equivalent dispatches once more inside the handler:

  ```scala
  exchange.dispatch { dispatched =>
    dispatched.dispatch()   // keep the exchange open after this turn, as Undertow's Runnable dispatch does
    start(dispatched)       // the answer comes later, through dispatched.execute(...)
  }
  ```

  Ported literally, as `dispatch(_ => start(exchange))`, the exchange ends empty when the turn returns; the pilot's
  page handler did that until its tests caught it.
* Cookies are values: a commit listener that changed the session cookie in place sets a changed copy.
* `start()` and `stop()` return futures; there are no thread settings (`setIoThreads`, `setWorkerThreads`).
* The receiver takes `receiveFullBytes(bytes => ..., failure => ...)`; the exchange is in scope.
* A servlet registered with Undertow by class and created reflectively is registered by instance, or found by
  discovery.

## 10. Not in 1.0

HTTP/2 (Q-S5), WebSocket (a member of its own on the seam of section 4, `scala-ee-websocket`, Q-S6), declarative
security, `login` and `authenticate` (Q-S7), session replication (N-S7), rate limits and a minimum body rate (a proxy
in front does these, 14).
