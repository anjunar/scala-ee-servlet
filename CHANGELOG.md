# Changelog

## 2.0.0 (2026-12-28)

- Align the servlet container, HTTP interfaces and CDI integration with Scala EE 2.0.

* New: `ResourceManager.precompressed`, files that a build compressed ahead. `ResourceManager.directory("dist").precompressed`
  sends `main.js.br` (Brotli) or `main.js.gz` for `main.js` to a client that accepts it, through `ResourceHandler` and
  the container's default servlet alike, with an `ETag` for each and `Vary: Accept-Encoding`. No request pays for the
  compression. The plug-in `sbt-scala-ee-dev` writes such files (`sbt client/bundle`).

## 1.1.2 (2026-12-23)

* Fixed on Windows: a large response could stand still, until `WriteTimeout` closed its connection after 30 seconds, when
  another thread read from the same connection meanwhile. That is so for every asynchronous response, for a response that
  begins before the request's body has been read, and for an upgraded connection such as a WebSocket's. Windows does not
  always wake a virtual thread that waits to write while another one waits to read (JDK-8334574), so on Windows the
  threads that read connections are platform threads now. 1.0.0 to 1.1.1 are affected on Windows, not on Linux.

## 1.1.1 (2026-12-23)

* Fixed: with `scala-ee-servlet-cdi`, every request left about 730 bytes behind until the server ended, 700 MiB after a
  million of them: the `RequestContextController` that begins its request context is a dependent instance, which the
  container holds until it is destroyed. 1.0.0 and 1.1.0 are affected.
* Fixed on Node.js 26.9 and later: the part of a response that a handler had sent before it failed in the same turn was
  lost, and the client saw a connection closed without a byte. Node keeps the chunks of a turn in the response since
  then; the engine now hands them to the socket before it closes.

## 1.1.0 (2026-12-13)

* Security (the family's review of 2026-12-12; `docs/ARCHITECTURE.md` 5.4, E-S25). 1.0.0 is affected, and there is no
  1.0.1: update to this release.
  * Fixed on Node.js: a client that sent an upgrade or `CONNECT` request, whatever the answer, and reset the connection
    ended the server's process. Update a server on Node.js that 1.0.0 runs.
  * `ProxyPeerAddressHandler` believes only the fields that the deployment says its proxy writes, the new `ProxyFields`:
    `XForwarded` (`X-Forwarded-For` and `-Proto`, the default), `XForwardedWithHost` or `Forwarded`, and takes the
    others from the request. Before, it read `Forwarded` first, so a client behind a proxy that writes `X-Forwarded-*`
    chose its own address, scheme and host. **Behind a proxy that writes `Forwarded`, or that sends the public name in
    `X-Forwarded-Host`, name the fields now.**
  * The redirects that add a slash to a directory or a context root start with one slash: `GET //evil.example/../docs`
    was answered with `Location: //evil.example/../docs/`, another host.
  * A response header's value with any control character but a tab is refused, as in a request.
  * A resource that is compressed is read in pieces of 64 KiB instead of whole.
  * Fixed: on Node.js, a compressed response sent in several parts was one gzip member per part, of which Chromium reads
    only the first: the page ended early. It is one member now.
  * `Part.write` refuses a relative name that leaves the multipart location.
  * An upgraded connection whose `HttpUpgradeHandler` reads slower than the client sends holds the client back above
    64 KiB, and on Node.js nothing more is read from a client that does not take its answers, above 1 MiB.
    `UpgradedConnection.close` never waits, and the new `writeBlocks` says whether a write does.
* New: `AllowedOrigins` in `scala-ee-http`, whose pages may make a browser send a request the server acts on: the
  request's own origin, those an application names, or any. Scala EE WebSocket checks its handshakes with it.
* A request body limit that a handler in front of a servlet deployment sets on the exchange (`maxEntitySize`) is kept,
  also when it is above the deployment's; before, the deployment cut it back to its own limit (A-S1 of the Anjunar
  stack plan, which raises it for audio and e-book uploads). Without such a handler nothing changes: the smaller of the
  deployment's and the server's limit applies.
* The upgrade seam for a protocol on top, for `scala-ee-websocket` (A-S5 and F-AS10 of the Anjunar stack plan;
  `docs/ARCHITECTURE.md` 10.8). `UpgradedConnection` gains `onData(data, end, error)` with read errors, `write(bytes,
  done, error)` with its completion, `pause` and `resume`, `setIdleTimeout` with the new `UpgradeIdleTimeoutException`,
  and `onShutdown`, all with defaults, so that an engine written against 1.0 still links. `ServerOptions
  .UpgradeIdleTimeout` (0, none, by default). `ProtocolUpgrade.upgrade` and `ProtocolUpgrade.exchange` in
  `servlet.container`: a filter or servlet answers the handshake and takes the core's connection. A `WebConnection`'s
  `ReadListener` hears a failed read in `onError`. The in-memory engine's `keepUpgradedOpen`, `clientSends`,
  `clientEnds` and `clientFails` play the client of an upgraded connection in tests.
* An upgraded connection that this side closes shuts its output after what was written and drops what the client still
  sends for a second before the socket closes. Before, the JVM's engine closed it at once, and a reset could discard
  what the client had not read yet.
* `ServerOptions.WriteTimeout` (30 s by default; 0 sets none, as in 1.0): a write of a response that the client does not
  take for that long fails with the new `WriteTimeoutException`, which the handler hears in the sender's `error`, and
  the connection closes (A-S2 of the Anjunar stack plan). Before, a client that stopped reading held a writing thread on
  the JVM for ever. On the JVM a write goes out in pieces of 64 KiB, each allowed the whole time-out, and the writes of
  an upgraded connection are bounded too; on Node.js a write waiting for `drain` may go that long without progress.
* `HttpServer.Builder.wrapHandler(wrapper)` puts a handler in front of the root handler set so far; of two wrappers the
  later is outermost (A-S2).
* Servlet CDI: `DeploymentCustomizer` and `HttpServerCustomizer` gain `priority` (0 by default); the automatic start
  applies them by priority, smaller first, then by the full name of the bean class, where 1.0 named no order. An
  `HttpServerCustomizer` puts handlers in front of the deployment with `builder.wrapHandler` (A-S2).
* `ServerOptions.WriteTimeout` bounds an upgraded connection on Node.js too, as on the JVM (XR-W2 from Scala EE
  WebSocket): a write goes out in pieces of 64 KiB, and when none has left for the time-out the waiting writes fail with
  `WriteTimeoutException`, the reader hears it in `error` and the socket is destroyed. Before, a client that took
  nothing held such a connection open unless the idle time-out was set.
* `AccessLogHandler` and `AccessLogReceiver` in `http.handlers`: a line per request when its exchange completes, in
  Apache's common or combined format or a pattern of Undertow's short tokens, to a receiver the application gives (A-S3
  of the Anjunar stack plan). `%D` is milliseconds, as Undertow's; `%t` is in UTC; `%u` comes from a function, since
  the core knows no user. `HttpServerExchange.responseBytesSent` counts the bytes of the body handed to the engine,
  after gzip, for `%b`.
* Fixed: on the JVM, `HttpServer.stop()` called from a handler could let the process end at once, without waiting for
  the running exchanges, because its thread inherited the daemon status of the handler's virtual thread. The wire
  case `wire/shutdown-waits-for-a-running-exchange` checks it.
* Fixed: on Node.js, `stop()` could close a connection before the response that had just ended was sent (seen over
  TLS); it now also waits until each response is handed to the system.
* Fixed: on Node.js, an upgrade request over TLS reported `isSecure` false and the scheme `http` (A-S6 of the plan).
* Fixed: a client still sending a request body that the server refused (413) could lose the answer, as "connection
  reset", when it had not read it before the server closed (A-S4 of the plan). Both engines now linger when they
  close: they read and drop what the client still sends until it ends, nothing came for 2 seconds, or 10 passed.
  On Node.js a response whose request body was not read to its end is therefore ended after that body.

## 1.0.0 (2026-12-08)

* `scala-ee-http` (phase S1, `docs/s1/report.md`): `HttpServer` with its builder and `ServerOptions`, `HttpHandler`
  and `HandlerWrapper`, `HttpServerExchange` (status, headers, cookies, attachments, `dispatch`, `execute`, commit
  listeners), `HeaderMap`, `Cookie` and `SameSite`, `Headers`, `Methods`, `StatusCodes`, the request receiver and the
  response sender, `Resource` and `ResourceManager`, the handlers (`PathHandler`, `ResourceHandler`,
  `ResponseCodeHandler`, `RedirectHandler` and others), sessions (`SessionManager`, `SessionConfig`, the in-memory
  manager), and the in-memory engine with `TestRequest` and `TestResponse`. The JVM's engine on the JDK's sockets and
  virtual threads; Node's on `node:http`, linked to JavaScript and to WebAssembly.
* `scala-ee-servlet-api` and `scala-ee-servlet` (phase S2, `docs/s2/report.md`): the Servlet API of Jakarta Servlet 6.1
  in Scala types (an `Option` where the specification returns `null`, properties where it has getters and setters), the
  container with deployment in code (`Servlets`, `DeploymentInfo`, `DeploymentManager`) and by discovery through Scala
  EE Reflection, mapping, filters, listeners, the servlet context, error pages and dispatch; contract A (blocking) where
  the exchange can block and contract B (asynchronous) where it cannot. Deployment problems W101 to W111.
* Phase S3 (`docs/s3/report.md`): `HttpSession` and its listeners over the core's sessions, form parameters,
  multipart with its limits (W112, W113), the writer's encodings, the default servlet and welcome files.
* Phase S4 (`docs/s4/report.md`): `AsyncContext` with timeouts, listeners, dispatches, `start` and `completeWith`; read
  and write listeners; upgrade with a `WebConnection`; direct style on Node.js linked to WebAssembly with JSPI
  (`ServerOptions.DirectStyle`), with the core's `Suspension` SPI for request-bound state. W106 exempts asynchronous
  servlets.
* `scala-ee-servlet-cdi`, `scala-ee-servlet-json` and `scala-ee-servlet-testkit` (phase S5, `docs/s5/report.md`): web
  components created through Scala EE CDI, the request context bound to every turn and the session context to a
  session's requests, the built-in beans `HttpServletRequest`, `HttpSession` and `ServletContext`, deployment problems
  as CDI deployment problems; JSON bodies through `scala-ee-json`; `ServletTestKit` with a manual clock.
* Phase S6 (`docs/s6/report.md`): HTTPS listeners on both engines from one `TlsConfiguration`; `EncodingHandler`
  (gzip), `ProxyPeerAddressHandler`, `GracefulShutdownHandler`; two parser defects that fuzzing found, fixed; the
  differences from Undertow's core in `docs/differences-from-undertow.md`.
* XR-RS1, points 7 to 10 (`docs/xr-rs1/report.md`): the CDI module starts the server at `Startup` from discovery
  (`DeploymentCustomizer`, `HttpServerCustomizer`, `ServerStartup` with its off switch `ServerStartup.Disabled`,
  `RunningServer`) and stops it at `Shutdown`; a failure after the commit ends the response unfinished in every turn;
  `ServletRequest.scheduler` and `AsyncContext.schedule`; the security seam `Authentication` with `userPrincipal`,
  `remoteUser`, `authType`, `isUserInRole` and `logout`; `onError` with a `ClientAbortException` when the client goes
  away, on every engine.
* XR-RS1, points 5 and 6, and phase S7 (`docs/s7/report.md`): `ServerOptions.AllowEncodedSlash`, off by default, lets
  a `%2F` in the path through and keeps it encoded in the decoded path; `ServerOptions.AllowHalfOpen`, off by default,
  answers a client that half-closed after its request on both engines. XR-RS1 point 4, the part of it this repository
  takes: on the JVM, a blocking operation whose completion comes later, from another thread, now waits for it (it
  returned at once before), ends with a `ClientAbortException` if the exchange is ended elsewhere first, and with the
  request timeout's 503 after `ServerOptions.RequestTimeout`. `Headers.AcceptLanguage`. The public API is frozen:
  `apiCheck` runs MiMa and TASTy-MiMa on the six modules (`api-check/exclusions.txt`: the `internal` packages and the engine's seam
  `http.spi` are not API, but for `Scheduler` and `Cancellable`). The guide `docs/guide.md`; the release procedure
  `docs/release.md` with `publishAllLocal`, `publishAllSigned` and `scripts/publish-central.ps1`.
* XR-S1 and XR-S2, answered by Scala EE CDI in its draft 0.40: `scala-ee-servlet-cdi` enters the session of a request with
  `SessionContextController.enter` and leaves it when the request ends, so that invalidating a session waits for its
  asynchronous requests instead of destroying its session-scoped beans under them; a session created inside a request
  is attached to it with `attach`, so that it is active for the rest of that request (a login). First turns and
  suspensions run inside `Contexts.unbound`; `ServletCdi.none` is removed.
* Scala EE Reflection 1.0.1 with the whole family (the owner's decision of 2026-12-08).
* The parser review's findings, fixed (`docs/parser-review/report.md`, `docs/parser-review/fixes.md`; draft 0.15). Behaviour
  that changed:
  * A body whose framing breaks while a handler reads it, through the receiver or the blocking stream, fails every later
    read and closes the connection after one answer (`Connection: close`); nothing after it is read as a request.
  * The decoded path (`requestPath`, `relativePath`, the servlet path, the path info) follows Servlet 6.1 3.5.2: path
    parameters and empty segments other than the last are removed (`/a;x//b` is `/a/b`); `requestURI` keeps them. A dot
    or empty segment with parameters (`/a/..;/b`, `/a/;x/b`), a `..` after an empty segment (`/a//../b`), a control
    character, encoded or not, and malformed UTF-8 are refused with 400.
  * An absolute-form target's authority must equal `Host`; user info in it is refused.
  * `ResourceManager.directory` finds a file only under its name as stored: another case, an 8.3 name or a trailing dot
    on Windows is not found. The default servlet hides `WEB-INF` and `META-INF` by the first segment, ASCII-only.
  * `upgrade` switches only an HTTP/1.1 request that lists the protocol in `Upgrade`, has the `upgrade` connection
    option, no content and no `Expect: 100-continue`; anything else throws `HttpStatusException(400)`. The container
    switches only to a protocol the client listed.
  * `statusCode` accepts 200 to 599; a response `Content-Length` that is not 1 to 18 digits fails the response.
  * The chunk extensions of a body are bounded to 64 KiB on the JVM.
  * The receiver's buffer for a body of declared length grows as the body arrives, from 64 KiB.
  * `ServerOptions.MaxConnections` (default 0, no limit) caps the connections per listener. On the JVM
    `ServerOptions.RequestTimeout` also bounds the reading of the body: a body still arriving after it fails with 408.
  * The JVM's engine is no longer required to run behind a proxy; one is recommended for rate limits.
