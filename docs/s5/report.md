# Scala EE Servlet — Report of S5: the CDI integration, the JSON helpers, the test kit

| | |
|---|---|
| Date | 2026-12-07 |
| Phase | S5 (`ARCHITECTURE.md` 18.2), started on the coordinator's relay of the owner's "alles außer das orm" ("Ja, weiter mit S5 … Fang mit dem Teil an, der XR-S2 nicht braucht"); the owner has not yet confirmed S5 in his own words in this thread |
| Result | **All five acceptance criteria met, with XR-S2's two session gaps documented, not closed.** `scala-ee-servlet-cdi` creates servlets, filters and listeners through CDI, binds the request context to every turn of a request, asynchronous ones included, and the session context to the requests of a session; its extension contributes the built-in beans `HttpServletRequest`, `HttpSession` and `ServletContext` and turns the deployment's problems into CDI deployment problems in `cdiValidate`. Its conformance program (5 scenarios, 99 lines) gives the same log on HotSpot, in a native image built without metadata and on Node.js linked to JavaScript and to WebAssembly. `cdiValidate` of a deliberately broken application fails with W101 (a duplicate mapping) and W104 (a servlet whose dependency no bean satisfies). `scala-ee-servlet-json` and `scala-ee-servlet-testkit` are built and shown by two new scenarios of the container's program (76 scenarios, four targets) |
| Code | New: `servlet-testkit/` 110 lines, `servlet-json/` 104, `servlet-cdi/` 227, `servlet-cdi-tests/` 388 and 5 golden files, `servlet-cdi-broken/` 15. Changed: the container (`HttpServletRequestHandle.ended`), the API (`@Described`, `setCharacterEncoding`, three setters `@unreflected`), the container's program (`Modules.scala`, two golden files) |
| Evidence | `docs/s5/evidence/` (the summaries of both conformance runs, the failing `cdiValidate`); the logs are the golden files themselves (E-S15) |
| Toolchain | Windows 11; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata` and no metadata file; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0 with JSPI; Node.js v26.4.0; Scala EE Reflection 1.0.0, CDI 1.0.0-SNAPSHOT and scala-ee-json 1.0.0-SNAPSHOT from the local Ivy repository |
| Commits | None yet: the work waits for the owner's word. Nothing is pushed |

## 1. What was built

**The test kit** (`scala-ee-servlet-testkit`, 4.1, 6.4). `ServletTestKit.deploy(info)` deploys and starts a deployment on the in-memory engine and returns a `TestServer`: `get`, `post`, `send` and `request` give responses as values, the scheduler is the test's (`advance`, `runAll`, or `autoRun`), and `client()` is a `TestClient` whose cookie jar keeps the session across requests (it reads `Set-Cookie` and drops a cookie whose `Max-Age` is zero or less). No test framework, shared code.

**The JSON helpers** (`scala-ee-servlet-json`, 12.3). `exchange.receiveJson` and `sendJson` on the core; `request.json` and `response.writeJson` on the servlet layer; `Problem` for RFC 9457 documents; the filter `JsonProblems`, which answers a JSON syntax error from the chain with 400 and its problem document.

**The CDI integration** (`scala-ee-servlet-cdi`, 12.2). `new ServletCdi(container).install(info)`:

* the class instance factory: a class that is a bean is created as that bean (an `@ApplicationScoped` servlet works through its client proxy), any other through `Unmanaged`, with constructor injection and the lifecycle callbacks;
* the set-up action: the request context is activated in the request's first turn, inside CDI's empty snapshot, and deactivated at the end of the turn in which the request ends (`HttpServletRequestHandle.ended`, new in the container), after `requestDestroyed`; a request that goes asynchronous keeps `Contexts.snapshot()` in its notes, and every later turn runs inside it;
* the session listener: a session context begins with each HTTP session, is active in the requests that find the session when they start, and is invalidated with it; a changed session id follows;
* `installSuspensions()`, way 2 of 7.4, for direct style on WebAssembly.

**The extension** (`ServletCdiExtension`), found by CDI as every extension:

* the built-in beans as synthetic beans, `HttpServletRequest` and `HttpSession` request-scoped, `ServletContext` application-scoped, behind client proxies generated in this module; a fourth, request-scoped `CurrentRequest`, holds the request the set-up action binds in the first turn;
* in a validation bootstrap, the deployment that discovery finds is validated with the module's instance factory, and each problem becomes a CDI deployment problem.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| The built-in beans | **Met.** `cdi-built-in-beans`: a servlet created at deployment, before any request, gets the three beans injected, and a request-scoped bean gets the request and the session; in every request the injected request is that request; an asynchronous request completed by plain code on another execution inside its snapshot reaches them as well; the session is created by its first use; a second deployment on the same CDI container gets its own `ServletContext`; outside a request the request bean throws `ContextNotActiveException`, with no deployment the context bean `IllegalStateException` | `servlet-cdi-tests/golden/cdi-built-in-beans.log` |
| Contexts over asynchronous requests | **Met.** `cdi-contract-c`: three asynchronous requests of one session, interleaved and completed in three ways (`AsyncContext.start`, plain code with a snapshot, a `Future` on `Contexts.propagating`), each keep their own request bean to the end and add to the same session bean; between the turns no request context is active | `cdi-contract-c.log` |
| The scenarios of E-S9 as conformance programs | **Met.** Experiments 5 and 6 of S0 (`cdi-instances`, `cdi-contract-c`, `cdi-session-ends-during-async`, `cdi-session-created-in-request`) on the module as built, with the same results as S0, including XR-S2's two gaps | `servlet-cdi-tests/golden/` |
| A duplicate mapping failing `cdiValidate` | **Met.** `servletCdiValidateCheck` runs `cdiValidate` of `servlet-cdi-broken` and expects it to fail with W101 (two servlets on `/same`) and W104 (a servlet that needs a `Missing` no bean provides, reported with CDI's C201) | `evidence/cdi-validate-broken.txt` |
| A native image with CDI and no metadata | **Met.** The conformance program built with `--exact-reachability-metadata` and no metadata file (23 s), its log identical to HotSpot's | `evidence/cdi-conformance-summary.txt` |

## 3. How to reproduce

```
sbt "servletConformanceCheck; conformanceCheck; servletWireCheck; wireCheck; forbiddenApiCheck; sourceScan"
sbt "servletCdiConformanceCheck; servletCdiValidateCheck"
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native images. Every check above ran in one final run, native images included, and passed. `forbiddenApiCheck` now scans the three new modules too (0 violations).

## 4. The platforms compared

The CDI program gives the same 99 lines on all four targets, raw output included. The container's program, now 76 scenarios with `kit-requests-as-values` and `json-helpers`, is identical on four targets as before, with its one per-platform scenario (`contract-a-streaming`). The wire checks of the core (124 cases) and of the container (41 cases, `node-wasm-direct` 36 as on the JVM) pass unchanged.

## 5. Defects found and fixed

* `Problem.respond` on a servlet response whose writer had been taken answered 500 (`getOutputStream` after `getWriter`); it resets the response first.
* The `ServletContext` bean kept the first deployment's context: `AtomicReference.compareAndSet` compared a new `Some` by reference. It compares the context itself now.
* `TrieMap` does not link on Scala.js; the session states are a `ConcurrentHashMap`.

## 6. Deviations and choices, now recorded in draft 0.10

* **`CurrentRequest`**, a fourth synthetic bean, carries the request into the request context, because the producer of a synthetic bean sees no request and shared code has no thread-local (12.2). One request-scoped instance per request.
* **`@Described`** (new in `scala-ee-servlet-api`, `@reflect @notInherited`) on `HttpServletRequest`, `HttpSession` and `ServletContext`, so that Reflection describes them and can generate their client proxies, without describing the container's implementations.
* **`setCharacterEncoding`** replaces the request's `characterEncoding_=` (RR-S1, 17.4): Reflection 1.0 cannot describe a property whose setter takes another type than its getter returns, and a trait with such a property cannot be proxied. `ServletResponse`'s `contentType_=` and `contentLength_=` have the same shape; they keep it, with `@unreflected`, because no proxy needs them. Reversible once Reflection meets RR-S1.
* **Validation at build time only in a validation bootstrap**, and of discovery's whole registry (12.2).
* **One running deployment per CDI container** for the `ServletContext` bean; deployments one after another work.

## 7. What S5 did not do

* **XR-S2** is CDI's and still open: a session created inside a request is not active for the rest of it, and invalidating a session under an asynchronous request destroys its beans under that request. Both are documented in `ServletCdi` and shown by the program.
* **The server in the container's lifecycle** (`Startup`, `Shutdown`, the customizers, 12.2) is not built; the acceptance does not name it.
* **The mapper's exceptions as responses** wait for Q-S9; `scala-ee-servlet-json` depends on `scala-ee-json` only.
* `servlet-cdi-wasm`, S4's program for way 2, still wires CDI by hand; it is S4's evidence and stays as it was.
* The decoding copy of `request.json` (XR-S5) was not measured.

## 8. What S5 leaves

* XR-S2 in CDI, then two scenarios of this program change their expected output.
* RR-S1 in Reflection, then `characterEncoding_=` can come back.
* S6 (TLS, graceful shutdown, compression, hardening, the comparison with Undertow), when the owner starts it.
