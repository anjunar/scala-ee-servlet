# Scala EE Servlet — Material (S0, step 1: the survey)

Written on 2026-12-06 for step 1 of S0 (`ARCHITECTURE.md` 18.1). It turns every statement of the architecture document
marked (k) into a reading or a correction (A-S10), records what the application's handlers and servlets need when read
in full, and lists the specification's requirements as kept, changed or dropped.

Nothing outside this folder was changed. Line numbers are those of the files named in section 1.

## 1. What was read

| Source | Version | Where it came from | How |
|---|---|---|---|
| Undertow core | `io.undertow:undertow-core:2.4.3.Final`, sources jar (666 Java files) | The local Coursier cache, `repo1.maven.org/maven2/io/undertow/undertow-core/2.4.3.Final/` | Read where the document makes a claim; grep over the rest |
| Undertow servlet | `io.undertow.ee:undertow-servlet:2.0.2.Final`, sources jar (168 Java files) | The same cache | The same |
| Servlet API | `jakarta.servlet:jakarta.servlet-api:6.1.0`, sources jar (76 Java files) | The same cache | The declarations, `@since` tags and Javadoc where cited |
| Servlet specification | Jakarta Servlet 6.1, `spec/src/main/asciidoc/servlet-spec-body.adoc` at the tag `6.1.0-RELEASE` of `github.com/jakartaee/servlet` (8955 lines) | Downloaded with `curl` on 2026-12-06 | The chapters on mapping, sessions, request encoding, non-blocking I/O, convenience methods, and the change logs since 5.0 and 6.0, verbatim. Chapters 2 (life cycle, asynchronous processing) and 3 (non-blocking input) through a reader that quoted the published HTML page; the cited sentences were checked against the AsciiDoc |
| The application | `anjunar/anjunar-stack` at `38b80ce8` | The owner's working directory | All seven handler classes of `application/backend/…/http` and the three servlets of `features/mcp/rest` (1979 lines with `ApplicationMain.scala`) |

The extracted sources live in the session's scratch directory, outside the project, and are not kept. The
specification's section numbers below are those of the published edition; the AsciiDoc has none, so the line of the
AsciiDoc source is given beside the heading.

## 2. The (k) statements

One row per statement. *Confirmed* means the reading says what the document says; *corrected* means the document is
wrong or incomplete in a detail, and section 5 lists the change for draft 0.3.

### 2.1 Undertow

| # | Document | Statement | Verdict | Evidence |
|---|---|---|---|---|
| K1 | 1 (table), 2.1 | Undertow stands on XNIO: channels, conduits, pooled buffers, I/O threads, a worker pool | Confirmed | 200 of the core's 666 source files import `org.xnio`; `HttpServerExchange` imports `XnioIoThread` (line 57) |
| K2 | 1 (table) | Deployments are found in archives, described by `web.xml` and annotations read by reflection, loaded by class loaders | **Corrected.** That is WildFly's undertow subsystem, not Undertow. Standalone Undertow deploys programmatically only: no file of `undertow-servlet` mentions `web.xml`, and no class scans for annotations. A `ServletContainerInitializerInfo` carries the classes its `@HandlesTypes` names, collected by the integrator | grep over 168 files; `api/ServletContainerInitializerInfo.java:32` |
| K3 | 2.1 | A listener creates an `HttpServerExchange` and hands it to the root `HttpHandler`; handlers compose by wrapping; state travels as attachments; bodies through channels, `Receiver`/`Sender`, or streams after `startBlocking()` | Confirmed | `HttpServerExchange`, `io/Receiver.java`, `io/Sender.java` |
| K4 | 2.1 | Handlers run on I/O threads; `dispatch` moves to the worker pool or keeps the exchange open; an exchange not dispatched ends when the handler returns | Confirmed, with two additions: a handler that *resumed* reads or writes also keeps its exchange open, and a rejected dispatch is answered with 503 | `Connectors.java:370-395` |
| K5 | 5.1 | `dispatch()` without arguments keeps the exchange open | Confirmed, but Undertow **deprecates** it: "hard to use safely", use `dispatch(SameThreadExecutor.INSTANCE, task)` instead. The race it means is a completion on another thread before the handler's stack has returned | `HttpServerExchange.java:862-873` |
| K6 | 2.1 | The servlet layer is a separate module; `DeploymentInfo` describes a web application, a `DeploymentManager` deploys it and returns an `HttpHandler` | Confirmed | `api/DeploymentManager.java:39-50` (`deploy()`, `HttpHandler start()`, `stop()`, `undeploy()`) |
| K7 | 2.1, 8.1 | The initial handler matches the path, dispatches to a worker, sets up the thread, runs the filter chain and the servlet | Confirmed | `handlers/ServletInitialHandler.java:174-176` dispatches when on an I/O thread |
| K8 | 2.1, 8.1 | Handler-chain wrappers at three places: initial, outer, inner | Confirmed, names exact | `api/DeploymentInfo.java:795` (`addOuterHandlerChainWrapper`), `:810` (inner), `:819` (initial) |
| K9 | 8.1 | Thread set-up actions wrap the rest of the request | Confirmed: `ThreadSetupHandler.create(Action)` wraps an `Action.call(exchange, context)` | `api/ThreadSetupHandler.java:26-31`; `DeploymentInfo.java:510-515` |
| K10 | 8.3 | Instances come from an `InstanceFactory` | Confirmed: `InstanceHandle<T> createInstance()`; the handle releases | `api/InstanceFactory.java:26-33` |
| K11 | 3.3, 7.4 | Request-bound state: `ServletRequestContext.current()` reads a thread-local | Confirmed | `handlers/ServletRequestContext.java:59` (`ThreadLocal`), `:100` |
| K12 | 2.1, 9.3 | Sessions are a `SessionManager`, in memory by default, with a `SessionConfig` for the cookie | Confirmed, and **all of it is in the core**, not the servlet layer: `io.undertow.server.session` holds `SessionManager`, `InMemorySessionManager`, `SessionConfig`, `SessionCookieConfig`, `SslSessionConfig`, `PathParameterSessionConfig`, `SecureRandomSessionIdGenerator` | `undertow-core/io/undertow/server/session/` |
| K13 | 5.1 rule 1 | An exchange ends when its handler returns, unless dispatched | Confirmed (K4) |  |
| K14 | 5.1 rule 2 | A dispatched exchange is ended by its owner | Confirmed |  |
| K15 | 5.1 rule 3 | Headers are final once the response has started; a change throws; commit listeners run just before, in reverse order of registration | **Corrected in part.** `setStatusCode` throws after the start, but `HeaderMap` has no such check: a header set after the start is silently lost. Throwing is this design's own rule, a deliberate difference. Commit listeners are response wrappers and run in reverse order of registration: confirmed | `HttpServerExchange.java:1561-1566`; `util/HeaderMap.java` (no check); `HttpServerExchange.java:2020-2032`, `WrapperConduitFactory` `:2617-2630` (`position = count - 1`, decreasing) |
| K16 | 5.1 rule 4 | An exchange belongs to one execution at a time; not thread-safe | Undertow's practice through `dispatch`; its Javadoc does not say it | `HttpServerExchange.java` (no statement) |
| K17 | 5.1 rule 5 | An exception out of a handler gives 500 if the response has not started | Confirmed, with an addition: `RequestTooBigException` gives 413. The exception is logged and the exchange ended | `Connectors.java:397-412` |
| K18 | 5.3 | `Receiver` and `Sender` take callbacks | Confirmed. **Corrected in detail:** the sender works on `ByteBuffer` and `String`, not byte arrays; `send(String)` and `send(ByteBuffer)` end the exchange when done, the forms with an `IoCallback` do not | `io/Sender.java:45-104`; `io/Receiver.java:54-222` (full and partial, bytes and strings, `pause`, `resume`) |
| K19 | 5.5 | The builder follows `Undertow.builder()` | Confirmed: `addHttpListener(port, host)`, `addHttpsListener(port, host, SSLContext)`, `setHandler`, `setServerOption`, `setIoThreads`, `setWorkerThreads`. Undertow's `start()` returns nothing and binds synchronously; this design's returns a `Future` | `Undertow.java:115-560` |
| K20 | 8.2 | Programmatic deployment as `DeploymentInfo` | Confirmed (K2) |  |
| K21 | 8.4 | Two servlets on one pattern fail the deployment | Confirmed in Undertow (`UT010007`, `IllegalArgumentException`) and in the specification (K31). Undertow treats the empty pattern as the exact path `/` | `handlers/ServletPathMatches.java:276-306`; `UndertowServletMessages.java:68` |
| K22 | 8.8, 18.3 | The request's character encoding falls back to a deployment default | Confirmed: Undertow asks the header, then `defaultRequestEncoding`, then `defaultEncoding` of the deployment, and returns `null` when none is set; its reader then reads ISO-8859-1 | `spec/HttpServletRequestImpl.java:638-656`, `:957` |
| K23 | 10.1 | Asynchronous timeout 30 seconds by default | Confirmed: `defaultAsyncContextTimeout = 30000` | `api/DeploymentInfo.java:89`; `spec/AsyncContextImpl.java:117-120` |

### 2.2 The Servlet API and the specification

| # | Document | Statement | Verdict | Evidence |
|---|---|---|---|---|
| K24 | 5.2 | Servlet 6.0 added a map for cookie attributes not yet known | Confirmed: `Cookie.setAttribute`, `getAttribute`, `getAttributes`, `@since Servlet 6.0`; the change log names `SameSite`. `jakarta.servlet.http.Cookie` itself stays a mutable bean; the immutable value is this design's | `http/Cookie.java:476-533`; spec, "Changes Since Jakarta Servlet 5.0", Issue 175 (adoc 8710) |
| K25 | 8.7 | `sendRedirect` has a wider form in 6.1 | Confirmed: `sendRedirect(location, sc)`, `(location, clearBuffer)`, `(location, sc, clearBuffer)`, `@since Servlet 6.1`; Issue 74 | API sources; spec change log since 6.0 |
| K26 | 11.3 | `doPatch` is in 6.1 | Confirmed for the API: `HttpServlet.doPatch` is `@since Servlet 6.1` (`HttpServlet.java:277-279`). The specification's change log lists "support for the HTTP `PATCH` method" already among the changes of 6.0 (Issue 133, adoc 8707) | as cited |
| K27 | 11.4 | `PushBuilder` is deprecated in 6.1 | Confirmed: `@Deprecated`, "In favor of 103 early hints", on `PushBuilder` and `newPushBuilder`; Issue 538 made push optional | `http/PushBuilder.java:87-89`, `http/HttpServletRequest.java:297-299` |
| K28 | 11.4 | `SingleThreadModel`, `HttpUtils`, `HttpSessionContext` were removed in 6.0 | Confirmed: change log since 5.0, Issue 418 (adoc 8745-8748); none is in the 6.1 sources |  |
| K29 | 7.5 | One servlet instance per declaration serves concurrent requests | Confirmed: "Number of Instances" (2.2, adoc 366) and multithreading (2.3.3.1) |  |
| K30 | 8.4 | Mapping order: exact, longest path prefix, extension, default; the empty pattern is the context root | Confirmed, verbatim: "Use of URL Paths" (12.1, adoc 6077-6103) and "Specification of Mappings" (12.2, adoc 6105-6129). Matching is case-sensitive. The request URL is decoded as UTF-8 (adoc 6066) | `http/MappingMatch.java` (`CONTEXT_ROOT`, `DEFAULT`, `EXACT`, `EXTENSION`, `PATH`) |
| K31 | 8.2 | A url-pattern mapped to several servlets must fail the deployment | Confirmed: 12.2, adoc 6131-6133 |  |
| K32 | 8.5, 11.6 | Every filter and the servlet must declare `asyncSupported` for `startAsync` | Confirmed (2.3.3.3): `asyncSupported` defaults to false (adoc 557); `isAsyncSupported()` turns false once the request has passed a filter or servlet without it (adoc 668-671); `startAsync` then MUST throw `IllegalStateException`, the check deferred to that call (adoc 581-584, 948-952). The default timeout is 30000 ms (adoc 722) |  |
| K33 | 10.3 | Read and write listeners only in asynchronous mode or upgrade; `read` when not ready throws | Confirmed: "Non-Blocking IO" of the request (3.8) and of the response (5.4, adoc 2465-2473) both require `IllegalStateException` otherwise |  |
| K34 | 8.8 | The specification's default request encoding is ISO-8859-1 | **Corrected in detail:** ISO-8859-1 for every content type but `application/x-www-form-urlencoded`, whose default is US-ASCII with `%nn` decoded as ISO-8859-1; `getCharacterEncoding()` returns `null` when the client sent no charset; a deployment may set a default (`setRequestCharacterEncoding`, `<request-character-encoding>`) | "Request Data Encoding" (3.12, adoc 1794-1821) |
| K35 | 9.2 | Session tracking by cookie only, no URL rewriting | **A departure from a MUST, now stated as such.** Cookies are required of every container (7.1.1, adoc 3147-3149) and so is support for sessions with clients that refuse cookies (7.1.4 "Session Integrity", adoc 3199-3202), commonly by URL rewriting. The standard cookie name is `JSESSIONID`; the container MUST let `HttpOnly` be configured | adoc 3140-3203 |

All 35 readings agree with the design's direction. Six correct a detail (K2, K15, K18, K34, and the additions of K4 and K17), one
records a departure from the specification that the document must state plainly (K35), and one turns a remark into a
design question (K12).

## 3. The application, read in full

E-S1 counted calls; reading the ten classes adds what the counts could not show. F1 to F7 are E-S1's.

| # | Where | What it does | What the design needs |
|---|---|---|---|
| F8 | `TenantHandler` | Removes a request header (the internal token) and puts resolved tenant headers into the *request*, so that JAX-RS downstream trusts them | Request headers are mutable. 5.2 says the map is mutable and belongs to the exchange: confirmed as a requirement, to be kept |
| F9 | `SecurityHeadersHandler` | In a commit listener, reads `getResponseCookies`, finds `JSESSIONID` and sets `HttpOnly`, `SameSite=Lax` and `Secure` on it; sets security headers that depend on the content type the servlet chose | Commit listeners must see and replace response cookies. With an immutable `Cookie` (5.2) the core needs `responseCookies` as a replaceable collection. For the session cookie itself, 9.2's `SessionConfig` defaults (`HttpOnly`, `SameSite=Lax`, `Secure` when secure) make this code unnecessary |
| F10 | `SsrPageHandler` | Calls `dispatch(SameThreadExecutor.INSTANCE, task)`, renders on a Node.js thread inside the JVM (Javet), and completes with `exchange.getIoThread.execute(respond)` from a `CompletableFuture` callback | The design drops `dispatch(executor, …)` and `getIoThread` (5.1). It needs a public way to run code on the exchange's execution: proposed `exchange.execute(body)`, which the engine seam already has internally ("Schedules", 6.1). Without it, rule 4 makes the callback's use of the exchange a hand-over the application cannot express |
| F11 | `Handlers.onWorkerThread`, `AcmeChallengeHandler` | Dispatches to the worker pool before reading a file with `Files.readAllBytes` | On the JVM engine every handler may block (7.1), so the wrapper becomes the identity. On Node.js the same handler must use `Sender.send(resource)` (6.5) |
| F12 | `ClientAssetHandler` | Sets `relativePath` and calls the resource handler | `relativePath` settable (5.1): confirmed |
| F13 | `ApplicationHandler` | Sets `maxEntitySize` per route before the JAX-RS handler; adds a commit listener that sets `X-Robots-Tag` unless the content type is an image; answers redirects and problems; rejects targets starting with `//` | All in 5.1 and 5.4 |
| F14 | `McpEndpoint`, `McpBridgeEndpoint` | Check `getContentLengthLong`, then read the body with `getInputStream.readNBytes(limit + 1)`; write through `getWriter` or `getOutputStream`; use `isCommitted`, `getHeaders(name)` to find duplicate `Host` headers, `setStatus`, `setHeader`, `setContentType`, `setCharacterEncoding`. No session, no async, no dispatcher | Contract B fits all three servlets, as 7.3 says: now read, not inferred (**src**) |
| F15 | `McpGateway` | Creates its endpoint lazily under `synchronized`, through `CDI.current().select(…)`, and destroys it in `destroy` | `synchronized` is a no-op on Scala.js, which is right there. The static `CDI.current()` is Weld's; CDI's equivalent is a question for the pilot (S7), not for the container |

## 4. The specification's requirements: kept, changed, dropped

By chapter of Jakarta Servlet 6.1. *Kept* means as the specification says; *changed* means kept in purpose with a
different form, and the difference goes to `docs/differences-from-undertow.md` in S6; *dropped* means not offered.

| Ch. | Requirement | Verdict | Where in the design |
|---|---|---|---|
| 2 | `service` dispatches by method to `doGet` … `doPatch`, `doHead` from `doGet`, `doOptions` with `Allow` | Kept | 11.3 |
| 2 | `doTrace` echoes the request, without sensitive headers since 6.1 (Issue 469) | Changed: answers 405 unless overridden; echoing requests is an old cross-site tracing hazard, and refusing is simpler than filtering | 11.3 |
| 2 | One instance per declaration; concurrent requests through it | Kept | 7.5 |
| 2 | `init` once before the first request, `destroy` once after the last; `UnavailableException` | Kept | 8.2 |
| 2 | Asynchronous processing: `startAsync`, `complete`, `dispatch`, timeout 30 s, listeners, `asyncSupported` through the whole chain | Kept; `completeWith(Future)` added | 10.1 |
| 2 | `AsyncContext.start(Runnable)` runs on a container thread | Changed: a virtual thread on the JVM, a later turn on Node.js | 10.2 |
| 3 | Parameters from the query and from a form body; `getParameter` before or after reading the stream as the specification orders | Kept | 8.8 |
| 3 | `multipart/form-data` through `@MultipartConfig` and `getParts` | Kept | 8.8 |
| 3 | Attributes, headers (case-insensitive names), path elements (`contextPath + servletPath + pathInfo`), URI decoding and normalisation (3.5) | Kept | 8.8 |
| 3 | Non-blocking input (`ReadListener`) only in async or upgrade | Kept | 10.3 |
| 3 | HTTP/2 server push | Dropped (optional since 6.1) | 11.4 |
| 3 | Cookies, SSL attributes (`jakarta.servlet.request.X509Certificate`, cipher suite, key size, `secure_protocol` of 6.1) | Kept | 8.8 |
| 3 | Locale from `Accept-Language` | Changed: `LanguageTag` for `Locale` | 11.1 |
| 3 | Default request encoding ISO-8859-1 (US-ASCII for forms), `getCharacterEncoding()` `null` without a charset | Changed: the deployment default is UTF-8; `getCharacterEncoding()` returns `None` when neither the client nor the deployment set one, so the signal of the specification survives | 8.8, K34 |
| 4 | `ServletContext`: init parameters, attributes, programmatic registration during initialisation, dispatchers, MIME types, session configuration | Kept | 8.6 |
| 4 | `getRealPath`, class-loader resources, `getContext(path)`, `log`, reloading | Dropped | 8.6 |
| 5 | Buffering, `flushBuffer`, `reset`, `resetBuffer`, commit on overflow | Kept | 8.8 |
| 5 | Headers; `sendRedirect` (with 6.1's forms, relative locations allowed), `sendError`; trailers | Kept | 8.7, 8.8 |
| 5 | Non-blocking output (`WriteListener`) only in async or upgrade | Kept | 10.3 |
| 5 | Response encoding from `setCharacterEncoding`, `setContentType`, `setLocale`; default ISO-8859-1 | Changed: UTF-8 default, as for the request | 8.8 |
| 6 | Filters per URL pattern and servlet name, per dispatcher type, in declaration order; wrappers | Kept | 8.5 |
| 7 | Cookie tracking with the standard name `JSESSIONID`, configurable `HttpOnly` | Kept; the name is configurable as the specification permits | 9.2 |
| 7 | Sessions for clients without cookies (7.1.4), usually URL rewriting; SSL sessions | **Dropped**, a departure from a MUST (K35): URL rewriting leaks ids into logs and referrers, which the specification itself warns of (adoc 3192-3195) | 9.2 |
| 7 | Session timeouts, last access, invalidation, `changeSessionId`, attributes, listeners | Kept | 9 |
| 7 | Distributable sessions, passivation, activation | Dropped | 9.4 |
| 8 | `@WebServlet`, `@WebFilter`, `@WebListener`, `@WebInitParam`, `@MultipartConfig`, `@HandlesTypes`, `ServletContainerInitializer` | Changed: found in Reflection's registry, not by scanning archives | 8.2, 11.2 |
| 8 | `web-fragment.xml`, ordering, `metadata-complete`, JSP pluggability | Dropped | 8.2 |
| 9 | `RequestDispatcher.forward` and `include` with their attributes; error dispatch (6.1: by `GET`, with `jakarta.servlet.error.method` and `.query_string`) | Kept | 8.7 |
| 9 | `AsyncContext.dispatch` | Kept | 10.1 |
| 10 | WAR layout, `WEB-INF`, class loading | Dropped | 8.2 |
| 10 | Error pages by status and exception; welcome files | Kept | 8.6, 8.7 |
| 11 | Context, request and session listeners and their attribute listeners, `HttpSessionIdListener`, order of notification | Kept | 8.6 |
| 11 | `HttpSessionBindingListener`, `HttpSessionActivationListener` | Dropped | 11.4 |
| 12 | Mapping rules, duplicate patterns fail, `HttpServletMapping` | Kept | 8.4 |
| 13 | Declarative and programmatic security, authentication mechanisms, constraints | Dropped in 1.0 (Q-S7) | 11.4 |
| 14 | `web.xml` | Dropped | 8.2 |
| 15 | Jakarta EE integration (resource injection, JNDI) | Dropped; CDI through `scala-ee-servlet-cdi` | 12.2 |
| 6.1 | HTTPS must be supported (Issue 95) | Kept: both engines have TLS | 6.2, 6.3 |
| 6.1 | Sessions usable outside request processing (Issue 546) | Kept: the session store is not tied to a request | 9.3 |
| 6.1 | Parameter methods may throw on parse errors (Issue 431) | Kept: a malformed form body throws, never yields partial parameters | 8.8 |

## 5. Corrections for draft 0.3

1. 1 (the comparison table): standalone Undertow deploys programmatically; `web.xml`, archives and class loaders are
   WildFly's (K2).
2. 5.1 rule 1: add that resumed reads or writes keep the exchange open too, and that a rejected hand-over is
   answered with 503 (K4).
3. 5.1 rule 3: say that Undertow throws for the status and silently drops late headers, and that throwing for
   headers is this design's deliberate difference (K15).
4. 5.1 rule 5: add 413 for an entity beyond the limit (K17).
5. 5.1: Undertow deprecates `dispatch()` without arguments; keep `dispatch()` and `dispatch(handler)` with the race
   handled by the engine (S0's JVM prototype shows how), and add `exchange.execute(body)` for completion from
   another execution (K5, F10).
6. 5.2: the response's cookies are a replaceable collection reachable from commit listeners (F9).
7. 5.3: Undertow's sender takes `ByteBuffer` and `String`; this design's takes `Array[Byte]` on purpose (K18).
8. 8.8 and 18.3: the specification's defaults are ISO-8859-1 and, for forms, US-ASCII; `getCharacterEncoding()`
   returns `None` without a charset (K34).
9. 9.2 and 11.4: dropping URL rewriting departs from 7.1.4; say so (K35).
10. 9.3: Undertow keeps sessions in its core. A question for the owner (new Q-S15): should the session SPI and the
    in-memory manager move to `scala-ee-http`, so that handlers without servlets have sessions? Recommended: yes.
11. 11.3: `ServletConnection` (6.0, `getServletConnection()`) is missing from the table; keep it, with the connection
    id, protocol and secure flag.
12. Every (k) above becomes **(src)** or **(spec)**, with this file as the evidence (E-S4).

## 6. Not read

* Undertow's HTTP/1.1 parser (`HttpRequestParser`) in depth: S0's experiment 2 compares behaviour on the wire
  instead of reading it.
* Chapter 13 (security) and the deployment descriptor's schema: dropped in 1.0.
* The specification's chapters 2 and 3 were read through a reader of the HTML page for the life cycle and asynchronous
  processing; the cited sentences (one instance, the 30 s timeout, async support through the chain,
  `IllegalStateException` for `startAsync` and for listeners) were checked in the AsciiDoc (adoc 376, 557-584, 668-671,
  722, 948-952, 1600-1648); the rest of those chapters was not read line by line.
