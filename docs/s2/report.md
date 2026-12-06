# Scala EE Servlet — Report of S2, the servlet container

| | |
|---|---|
| Date | 2026-12-06 |
| Phase | S2 (`ARCHITECTURE.md` 18.2), started at the owner's word (his "jupp", passed on as "Bitte mit S2 beginnen"); Q-S4 (Servlet 6.1) and Q-S8 (Scala-style accessors) decided before it (his "ja passt beidex", E-S3) |
| Result | **All acceptance criteria met.** The container's conformance program gives the same log on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly: 50 scenarios, 31 of them by chapter 2 to 6, 9, 11 and 12 of Servlet 6.1. One scenario differs between the JVM and Node.js by design (`@Streaming`). Each of the eleven deployment problems has a negative test. B-S2 and B-S4 are measured and their budgets proposed; B-S1's servlet path is met in two runs (0.92 and 0.95 of Undertow's servlet path, p99 better). |
| Code | `servlet-api/` (`scala-ee-servlet-api`, 965 lines), `servlet/` (`scala-ee-servlet`, 1,900 lines, 14 of them per platform), `servlet-tests/` (1,580 lines and 52 golden files), `servlet-bench/` (130); in the core, three public members added (6) |
| Evidence | `docs/s2/evidence/` (conformance, scans, bench runs 1 and 2, the two probes) |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata`; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0; Node.js v26.4.0; Scala EE Reflection 1.0.0 and its sbt plugin from the local Ivy repository; Undertow 2.4.3.Final with `io.undertow.ee:undertow-servlet` 2.0.2.Final for the comparison |
| Commits | `8e6bb6d` (S2), local, after `2e1e3de` (Q-S4 and Q-S8 recorded); the owner's decision on the two budgets in the commit after it. Nothing is pushed |

## 1. What was built

Two cross-built libraries, the same source on the JVM and on Scala.js except for 14 lines.

**`scala-ee-servlet-api`**, the Servlet 6.1 API in Scala types (11). It depends on Scala EE Reflection's annotations and on `scala-ee-http` for the one `Cookie` type.

* `Servlet`, `GenericServlet`, `HttpServlet` (with `doPatch`), `ServletConfig`, `ServletContext`.
* `Filter`, `HttpFilter`, `FilterChain`, `FilterConfig`.
* `ServletRequest`, `HttpServletRequest`, `ServletResponse`, `HttpServletResponse` as traits, and their four wrappers.
* `RequestDispatcher`, `DispatcherType`, `HttpServletMapping`, `ServletConnection`.
* The listeners of chapter 11 and their events, on the API's own marker `EventListener`.
* `ServletContainerInitializer`, the registrations, `ServletException`, `UnavailableException`.
* `LanguageTag` for `Locale`, `UserPrincipal` for `Principal`.
* The annotations `@WebServlet`, `@WebFilter`, `@WebListener`, `@WebInitParam`, `@MultipartConfig`, `@HandlesTypes` and the new `@Streaming`, each marked `@reflect`.
* The types of later phases are declared so that the API does not change shape: `HttpSession` and `Part` (S3), `AsyncContext`, the read and write listeners and the upgrade types (S4). Their methods on the request throw `UnsupportedOperationException` until then.

**`scala-ee-servlet`**, the container on the core (8).

* **Deployment in code** (8.2): `Servlets.deployment` with servlets, filters, URL and servlet-name mappings, listeners, initializers, init parameters, error pages, MIME types, handler-chain wrappers and setup actions, as Undertow's `DeploymentInfo`. Classes are named by Reflection's `ClassDescriptor` or given as instances.
* **Discovery** (8.2): `discover()` and `discover(packages*)` read `@WebServlet`, `@WebFilter`, `@WebListener` and `@HandlesTypes` from Reflection's registry, in the order of the class names.
* **Validation**: `deploy()` collects every problem and throws them together, each with a stable code, W101 to W111 (the table is in `ARCHITECTURE.md` 8.2). `start()` validates again after the initializers and listeners have registered.
* **Lifecycle** (Spec ch. 2): initializers, listeners, `contextInitialized`, filters, then every servlet, those with `loadOnStartup` first; `stop()` and `undeploy()` in reverse. A servlet whose `init` fails is out of service, and the deployment still starts.
* **Mapping** (Spec ch. 12): exact, longest prefix, extension, default, context root; `servletPath`, `pathInfo`, `HttpServletMapping`; the match cached per path in a bounded cache.
* **Filters** (Spec ch. 6): one chain per mapped servlet and dispatcher type, computed at the start; wrappers; `asyncSupported` of the chain.
* **Listeners and the context** (Spec ch. 4, 11): attributes with their listeners, request listeners in order and in reverse, programmatic registration while the context initialises.
* **Request and response** (Spec ch. 3, 5): headers, cookies, languages, parameters from the query, attributes, paths, the body as stream or reader; the response's buffer, commit, `reset`, `resetBuffer`, content type and charset, redirects with Servlet 6.1's status and buffer forms.
* **Dispatch and errors** (Spec ch. 9, 10.9): `forward`, `include`, named dispatchers, wrapped requests; error pages by exception type, by status, and the default page; the plain answer without one.
* **The container as handlers** (8.1): the initial wrappers, the initial handler, the outer wrappers, the request listeners, the inner wrappers, the filter chain, the servlet. A setup action wraps every turn of a request, which is where CDI's request context will hang (S5).
* **The two contracts** (7.3): A, blocking streams, where the exchange can block; B, the body buffered before `service` and writes that do not wait, where it cannot. A servlet may ask for a buffered body on the JVM too. `@Streaming` needs A: on Node.js the deployment is refused with W106.

Shared code takes no lock and has no volatile field: the deployment is built once and published through the handler that `start()` returns; what changes afterwards (attributes, the mapping cache, the count of running requests) is in atomics and concurrent maps, which Scala.js provides too.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| Conformance programs by chapter 2 to 6, 9, 11, 12 | **Met.** 31 scenarios named by chapter (2: five, 3: six, 4: three, 5: five, 6: four, 9: three, 11: two, 12: three), and one each for error pages and for the handler chain. 789 lines on HotSpot and in a native image, 787 on Node.js with either backend; the logs are identical except in the scenario of the next line | `evidence/conformance/` |
| Contracts A (JVM) and B | **Met.** Three scenarios. Contract B and contract A run on every target, on in-memory exchanges that cannot or can block. `contract-a-streaming` has one golden file per platform: on the JVM the body is streamed in three reads, on Node.js the deployment is refused with W106 | `servlet-tests/golden/contract-*.log` |
| Every deployment problem as a negative test | **Met.** W101 to W111, each with the cases that are legal beside it; all problems of one deployment reported together; discovery, the lifecycle and registration by initializers and listeners (14 scenarios) | `servlet-tests/golden/deploy-*.log` |
| B-S2 | **Measured.** 15 to 17 ms from the process's start to the first response in a native image with 50 discovered servlets (7.2). Budget proposed: 50 ms | `evidence/probes/b-s2-start.txt` |
| B-S4 | **Measured, and independent of the deployment's size.** About 2 kB per request beyond the core's (7.3). Budget proposed: 2.5 kB | `evidence/probes/b-s4-allocation.txt` |
| B-S1, the servlet path (15.2 names S2 for it) | **Met.** 0.92 and 0.95 of Undertow's servlet path, p99 626 against 1,734 µs and 651 against 1,916 µs, no errors (7.1) | `evidence/bench/` |

The checks of S1 pass with the container in the build: the core's conformance program, the wire tests (124 cases, 7 expected differences), the source scan, and the class-file scan, which now covers the API (83 class files) and the container (92) as well as the core, with no violation.

## 3. How to reproduce

From PowerShell, in the repository:

```
sbt "servletConformanceCheck; forbiddenApiCheck; sourceScan"
sbt servletBenchCheck
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native image (about half a minute), and `SCALA_EE_UPDATE_GOLDEN=1` writes missing golden files. Run `sbt shutdown` before changing either, because the sbt server keeps its environment. `servletBenchCheck` takes about three minutes; `S1_BENCH_WARMUP` and `S1_BENCH_SECONDS` shorten it.

The probes run from what the conformance check has built:

```
target\s2\conformance\conformance-image.exe start-probe
java "@target\s2\conformance\jvm.args" start-probe
java "@target\s2\conformance\jvm.args" alloc-probe
```

sbt 2 puts jars on the class path, so after a change run `sbt "servletTests/Runtime/fullClasspath"` (or the conformance check) before a probe; `compile` alone leaves the jars as they were.

A scenario whose first line is `[per-platform]` is compared with `<name>.jvm.log`, `<name>.js.log` or `<name>.native-image.log`; every other scenario has one golden file for all targets.

## 4. The platforms compared

| | HotSpot | Native image | Node.js, JavaScript | Node.js, WebAssembly |
|---|---|---|---|---|
| Conformance log | 789 lines | identical to HotSpot's | 787 lines | identical to JavaScript's |
| Contract on the engine | A | A | B | B (A with JSPI arrives in S4) |
| `@Streaming` | Streams | Streams | W106 at `deploy()` | W106 at `deploy()` |
| Metadata files for the image | | None | | |
| The image | | 20.6 MB for the conformance program, built in 21 s | | |

The 49 scenarios that have one golden file are the proof that a servlet sees the same API and the same behaviour on every target. What differs is confined to whether an exchange can block, and the program states it rather than hides it: a servlet that must stream says so with `@Streaming` and fails the deployment where it cannot.

## 5. Defects found and fixed

1. **`java.util.EventListener` does not link on Scala.js.** The API's listener traits extended it, as Jakarta's do. The JVM compiled; the Scala.js linker refused ("Referring to non-existent class"). The API now has its own marker trait `EventListener`.
2. **The response buffer was allocated whole for every request.** The first run of the allocation probe showed about 9,900 bytes per request beyond the core, 8 kB of it the buffer of a 10-byte response. The buffer now starts at 256 bytes and doubles up to the buffer size; the container's cost fell to about 2,000 bytes (7.3).
3. **Closing the writer gave a chunked response**, and on Scala.js an extra empty chunk. A servlet that closes its writer before the commit now gets one response with a `Content-Length`, and `flushBuffer` sends no empty part once the response has started.
4. **`sendRedirect(location, status, clearBuffer = false)` lost what the writer held.** The writer is now drained into the buffer before the response is closed.
5. **The server's error listener was called twice** for a failure after the commit and for an error page that fails itself. `fail` reports by itself, so the container reports only on the path that does not call it.
6. **A servlet whose `init` threw something other than `UnavailableException` answered 503.** It answers 500 now; 404 and 503 are for the permanent and the temporary `UnavailableException`, the answers Spec 2.3.3.2 gives them for `service`.
7. **Two volatile fields** in the container, which the class-file scan would have refused once it covered the container. Both are written before the handler is published and need none.
8. **Found by the review of the JVM's log before the golden files were written:** a message that printed an anonymous class's name, which differs between the JVM and Scala.js (the test uses a named class now); an expectation about an unknown charset that was wrong once the reader had been taken (the check moved before the reader).
9. **The build:** the WebAssembly row did not find the tests' Reflection metadata until the project that links the program enabled Reflection's plugin, since the plugin generates the module list of the linked program.

## 6. Deviations from the architecture, now recorded in draft 0.6

From the specification, each shown by a case of the conformance program (18.3):

* **Every servlet is created and initialised when the deployment starts**, those with `loadOnStartup` first, then the others in declaration order (Spec 2.3.1 allows it). Creating one on its first request would need a lock or a race on the JVM.
* **A failing `init`** answers 404 (permanent), 503 (temporary) or 500 (anything else) for that servlet; the deployment starts.
* **URL patterns are checked more strictly than Spec 12.2** (W103): `*` is legal only in `/…/*` and `*.ext`.
* **`TRACE` answers 405**; the `Allow` header comes from `allowedMethods`, which a servlet overrides, not from reflection over the `doXxx` methods.
* **A filter that two mappings select runs once** in a chain, as in Tomcat.
* **The error dispatch keeps the request's method.** The attributes `exception` and `exception_type` are the root cause and `message` is the thrown exception's, as in Tomcat. Error pages are not chained.
* **A body over the entity limit under contract B** is answered with 413 by the core before any servlet runs, so no error page answers it.
* **The context path without its slash** (`/app`) is redirected with 302 to `/app/`.

From drafts 0.4 and 0.5 of this architecture:

* **Annotations take Jakarta's two forms**, `@WebServlet("/a")` and `@WebServlet(urlPatterns = Array("/a", "/b"))`, not a repeated parameter: a Scala annotation cannot have one before named parameters.
* **An initializer is found by its `@HandlesTypes`**, not as a subtype, because under `reflectionScope := Annotated` only annotated classes are described. One that handles nothing carries an empty `@HandlesTypes()` or is added in code.
* **`locales`**, the specification's name, instead of `acceptLanguages`.
* **The API depends on `scala-ee-http`** for `Cookie` (4.1 listed Reflection's annotations only).
* **The core gained three public members** for the layer above: `Sender.sendAndWait` (a part sent and waited for, where the exchange can block), `HttpServerExchange.fail` (was internal) and `reportError` (5.3).
* **B-S4 is measured in bytes**, not as a number of objects: the JVM counts bytes per thread.

## 7. Benchmarks

One machine, 28 processors, Windows 11, everything on it. The numbers are for comparison between the two servers of one run, not absolute.

### 7.1 B-S1, the servlet path

A servlet that writes 13 bytes of `text/plain`, on the container over the JVM's engine and on Undertow's servlet module; servers in JVMs of their own, 64 kept-alive connections, 8 s warm-up, 12 s measured. The budget is judged on round 1: at least 0.9 of Undertow, p99 no worse.

| Run | Ours, req/s | Undertow, req/s | Ratio | p99, ours / Undertow | Round 2 | Round 3 (4 connections) |
|---|---|---|---|---|---|---|
| 1 | 285,252 | 311,212 | **0.92** | **626 / 1,734 µs** | 282,556 / 304,704 (0.93) | 113,283 / 124,648 (0.91) |
| 2 | 283,161 | 297,278 | **0.95** | **651 / 1,916 µs** | 282,770 / 298,212 (0.95) | 119,377 / 118,856 (1.00) |

No errors in any round. Undertow's median is lower (about 90 µs against 210 µs at 64 connections) and its tail higher; ours is the flatter curve, as in S1. S0's prototype had measured 0.96; the container as built, with the whole of chapters 2 to 6 on the path, keeps 0.92 to 0.95. Set beside S1's run 3 of the cores (294,018 against 406,282 req/s), our container takes about 3 % off its core's throughput and Undertow's servlet module about 23 % off its core's; the runs are separate, so the two percentages are an indication, not a measurement.

### 7.2 B-S2, start to first response

A native image of the tests' program: 50 servlets found by discovery in a package, deployed and started, a server on a free port, and one request over a real socket.

| | Process start to first response | Of that after `main` begins | Discovery | Deploy and start | Server and first response |
|---|---|---|---|---|---|
| Native image, 7 runs | **15 to 17 ms** | 3.5 to 4.0 ms | 1.9 ms | 0.1 ms | 1.5 to 2.0 ms |
| HotSpot, 3 runs | 314 to 334 ms | 191 to 209 ms | 116 to 128 ms | 21 to 24 ms | 54 to 57 ms |
| Node.js (fastopt, in-memory engine), 3 runs | 117 to 121 ms | 31 to 32 ms | 22 to 23 ms | 5 ms | 4 ms |

The native image is the row B-S2 asks for; the others are for orientation. About 11 ms of its 15 pass before `main` begins, which is the operating system and the image's start, not the container. The proposed budget is 50 ms on this machine, three times the measurement, so that it finds a regression and not a slow day. The whole process, exit included, took 19 to 20 ms from the third run on (27 and 53 ms in the first two, before the file was cached).

Two cosmetic points in the probe's output: the native image prints `jvm` as its platform's name, and the decimal separator follows the locale.

### 7.3 B-S4, allocation per request

Bytes allocated by the request's thread, as HotSpot counts them, on the in-memory engine; 200,000 requests of warm-up and 200,000 measured per row. "Core alone" is a handler that answers what the servlet answers.

| | Bytes per request | Beyond the core |
|---|---|---|
| Core alone | 3,448 | |
| 1 servlet | 5,456 | 2,008 |
| 50 servlets | 5,424 | 1,976 |
| 50 servlets, a path not mapped (404) | 5,248 | 1,800 |
| 50 servlets, 3 filters on `/*` | 5,448 | 2,000 |

The budget's direction was "a fixed number, independent of the deployment's size". It is: 50 servlets cost what one costs, and three filters add nothing, because the chains are built when the deployment starts. By the code, not by a profile, the 2 kB are the request and response facades, the writer with its encoder and the buffer's first 256 bytes. Proposed budget: at most 2.5 kB per request beyond the core's. Node.js has no such counter; the row is the JVM's.

## 8. What S2 leaves to S3

* **S3's content:** `HttpSession` and the session listeners over the core's sessions, form parameters, multipart, the encodings of form bodies, the default servlet with resources and welcome files. The API's types for them exist; their methods throw until S3.
* **B-S3's servlet path on Node.js** was not measured in S2: 15.2 names S1 and S3 for it, and S1 left the core at 0.646 on WebAssembly against the floor of 0.65. S3 measures the servlet path on both backends against a bare `node:http` handler; the container's 2 kB per request say that most of the distance is still the core's.
* **Trailers** on the response, which 8.8 lists, wait for S4 with the rest of the asynchronous API.
* **The comparison with Undertow** by the same requests (`spikes/undertow-compare`, 18.3) is S6's; S2 compared by the specification's text and, where it leaves a choice, with Tomcat's and Undertow's behaviour as read in S0's survey.
* **The two budgets are set.** The owner accepted B-S2 at 50 ms and B-S4 at 2.5 kB per request on the day of this report (his "Das passt", E-S3); where this report says "proposed", read "set".
