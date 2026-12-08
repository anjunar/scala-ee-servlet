# Scala EE Servlet — Report of S7: the pilot, XR-RS1's last points, the API freeze, 1.0 prepared

| | |
|---|---|
| Date | 2026-12-08 |
| Phase | S7 (`ARCHITECTURE.md` 18.2) and the points 1, 4, 5 and 6 of Scala EE JAX-RS's request XR-RS1 (17.4), started on the coordinator's relay "Bring scala-ee-servlet lokal auf 1.0"; the open questions put to the owner with recommendations and decided by him on 2026-12-08: "alles wie empfohlen" (section 3) |
| Result | **All acceptance criteria met; 1.0 is prepared locally and not published.** Points 5 and 6 of XR-RS1 are two server options, off by default; point 4 is fixed where it belongs to this repository (`block` on the JVM waits for a later completion, bounded by the request timeout); point 1 needs nothing here. The pilot moved the application's handlers and its three MCP servlets onto this repository: 41 specs green, the application's own 31 of them ported (one left out, not HTTP); A-S8 holds with eight kinds of change beyond imports, names and null checks, one of them a trap that the specs caught. A-S9 is verified by Scala EE JAX-RS, which runs on the container. The API is frozen: `apiCheck` (MiMa and TASTy-MiMa) finds no problem in the six published modules against themselves and against the last local build. README, guide, changelog and the release procedure are written. The parser's review by someone other than its author (14) is still to come; until then the JVM's engine runs behind a proxy |
| Code | New options `ServerOptions.AllowEncodedSlash` and `AllowHalfOpen`; `RequestTarget` (an encoded slash kept encoded), both engines and the in-memory one (the options); the JVM's `block`; `Headers.AcceptLanguage`. New in the build: `apiCheck` (`project/ApiCheck.scala`, `api-check/`), `version.sbt`, the POM settings, `publishAllLocal`, `publishAllSigned`, `pilotCheck`, `scripts/publish-central.ps1`. New in the tests: the conformance scenario `xr-rs1-encoded-slash`, two wire cases of the core (`block-waits-for-a-later-completion`, `block-without-completion`) and ten of the container (half-close, encoded slash). The fuzzer waits for a free ephemeral port instead of counting a full port pool as a finding |
| Evidence | `docs/s7/evidence/`: `pilot.patch` and `pilot-check.log`, `api-check-against-b70196c.txt`, `checks-native-image.log` (the three conformance programs on four targets and the fuzzing), `fuzz-summary.txt`, `wire-summary.txt`, `undertow-summary.txt`, `servlet-wire-summary.txt` and `servlet-wire-first-run.txt` (F-S7-8); the golden files of `http-tests/` and `servlet-tests/` |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25); Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0 with JSPI; Node.js v26.4.0; Undertow 2.4.3.Final; MiMa 1.2.1 (mima-core), TASTy-MiMa 1.4.1 with tasty-query 1.10.0 |
| Commits | Local only, as the coordinator's relay and the owner's standing rule allow. Nothing is pushed, tagged or uploaded |

## 1. What was built

### XR-RS1 point 5: an encoded slash (`ServerOptions.AllowEncodedSlash`)

Off by default: a `%2F` (either case) in the path is refused with 400 before any handler sees it, as Servlet 6.1 3.5.2 (step 10) asks by default and as the engines did before. On: the request passes, and the decoded path (`requestPath`, `relativePath`, the servlet path, the path info, the mapping's match value) keeps the slash as `%2F` and writes every other `%` as `%25` (step 8), so that it never separates segments and the decoded path stays unambiguous; `requestURI` has the target as sent. Dot segments are removed before decoding, so `..%2F..%2Fsecret` is one segment named `..%2F..%2Fsecret`, not a way out of the root. An encoded backslash is refused either way. The option is read by all three engines through `RequestTarget.parse`.

The conformance scenario `xr-rs1-encoded-slash` sends eleven targets to one deployment with the option off and on, identical on four targets; the container's wire check sends four of them to both engines over sockets.

Compared with Undertow: Undertow keeps `%2F` encoded by default and decodes it into a separator when its own `ALLOW_ENCODED_SLASH` is true. This option's "on" is therefore Undertow's default; this project never decodes an encoded slash into a separator (`docs/differences-from-undertow.md` 1.2).

### XR-RS1 point 6: a half-close (`ServerOptions.AllowHalfOpen`)

Off by default: a client that ends its side of the connection after its request counts as gone, as with `node:http`'s default, and since draft 0.12 on the JVM as well: an exchange still open is aborted and a waiting request hears `onError` with a `ClientAbortException`. On: both engines answer it, as Undertow does, and close after the response; Node's engine sets `httpAllowHalfOpen`, the JVM's watcher marks the connection to close instead of reporting the client gone. With the option on, a client that went away entirely is noticed only when a write fails. Two wire cases of the container (`half-close-by-default`, `half-close-allowed`) show both answers, the same on the JVM, on Node.js linked to JavaScript and on Node.js linked to WebAssembly with direct style.

### XR-RS1 point 4: `block` on the JVM

As decided (section 3, point 2), the exchange's queue is not run inside a blocking wait: a turn of the container inside a waiting turn would break the rule of 7.5, and Scala EE JAX-RS has its own queue for the work it needs to do meanwhile. What was wrong here is fixed: the seam's default `block` returned as soon as `start` returned, which is right for the JVM engine's own writes (they complete inside `start`) and wrong for an operation of a layer above that completes later, from another thread. The JVM's connection now waits for the completion or the failure. While it waits nothing else of the exchange runs, neither the request timeout (a turn of its own) nor the client watcher, so the wait bounds itself: it ends with a `ClientAbortException` when the exchange is ended or aborted elsewhere, and with the request timeout's `RequestTimeoutException` after `ServerOptions.RequestTimeout`, which answers 503 unless the response started. Two wire cases show it: `block-waits-for-a-later-completion` (the completion comes 30 ms later from the engine's timer; the answer says that the wait lasted) and `block-without-completion` (none comes; 503 after the wire server's request timeout of 1.5 s). Node.js without direct style cannot block and says so; both are listed as expected differences of the contract, not of the parser.

### XR-RS1 point 1

Nothing in this repository, as decided: each API keeps its own value types (Scala EE JAX-RS's `LanguageTag` carries a quality and `*`, so it is another type), and JAX-RS's adapter passes a principal through unchanged when it implements both traits, which is one line in that repository.

### The pilot (A-S8)

A copy of the application's HTTP edge at `anjunar-stack` 52314401, under `pilot/program/`, which Git ignores (section 3, point 15): the handlers and helpers of `backend/http` (`AcmeChallengeHandler`, `ApiRequestGuard`, `ApplicationHandler`, `ApplicationRoute`, `ClientAssetHandler`, `ContentSecurityPolicy`, `Handlers`, `PublicOrigin`, `SecurityHeadersHandler`, `SsrPageHandler`, `TenantHandler`), `TenantRegistry` and `SsrClientAssets`, the three MCP servlets (`McpGateway`, `McpEndpoint`, `McpBridgeEndpoint`) with what they use of the servlet API (`ClientAddress`, `McpBrowserHandoff`, the limiters, `McpAuthorization`, `McpRequestBudget`), and the application's own specs of them. What they use of the rest of the application (configuration, the SSR runtime, analytics, CDI lookups, the MCP domain, Jackson and the token libraries) is a stand-in under `pilot/program/src/main/scala/stubs/`, under the application's names, so that the ported files keep their imports. `McpEndpoint`'s JSON-RPC body (the tool catalogue, the dispatch, the schema validation, the tool metrics: about 450 lines on Jackson, json-mapper 1.2 and Jakarta Validation, none of them about HTTP) is replaced by one answer per call; everything it does at the edge is ported. `anjunar-stack` itself was only read.

`pilotCheck` runs 41 specs, all green (`evidence/pilot-check.log`): 31 of the application's 32 specs of these files, ported the same way (the one left out tests the CSP report process, a business process of the application), and `McpServletsPilotSpec`, ten new specs that deploy the three servlets into the test kit as the application's `ApplicationMain` deploys them and check what they answer at the edge: metadata, the bearer challenge, an authorised call, method, type, accept and size checks, duplicate version headers, foreign hosts and forged routing headers, a site's own address, the bridge's form, the fall-through to the application's handlers, and the connector's absence without configuration.

The result is `evidence/pilot.patch`: 17 files differ from the application's, 275 lines added and 779 removed, about 490 of the removals the stub of `McpEndpoint`'s body and 13 the spec left out. Section 2 classifies the rest.

### The API freeze (`apiCheck`)

Scala EE JSON Mapper's check, ported: MiMa and TASTy-MiMa, run by a small program in its own JVM (`api-check/tool`), because TASTy-MiMa has no sbt 2 plug-in. Three steps: a self-test on two fixture versions whose differences break both binary and TASTy compatibility (each tool must find at least one problem; each finds three); the six published modules against themselves (no problem); and the six against the release named by `SCALA_EE_API_BASELINE`, resolved by MiMa's plug-in (no problem allowed). What is not API is in `api-check/exclusions.txt`: the `internal` packages and the engine's seam `http.spi`, except `Scheduler` and `Cancellable`, which `ServletRequest.scheduler` and `AsyncContext.schedule` return; and members that are package-private in Scala and public in the class files.

Run against the local build of the last commit (`b70196c`, published locally as 1.0.0-SNAPSHOT) with `SCALA_EE_API_BASELINE=1.0.0-SNAPSHOT`: 0 problems from either tool in every module (`evidence/api-check-against-b70196c.txt`). The changes of S7 are additions (two options, one header constant) and the parser's `RequestTarget`, which is internal.

### 1.0 prepared

`version.sbt` (1.0.0-SNAPSHOT), the POM (licence MIT, developer, SCM, homepage), `publishTo` for Central's snapshots and a local staging directory, early-semver; `publishAllLocal` and `publishAllSigned` for the twelve artifacts (six modules, each for the JVM and Scala.js); `scripts/publish-central.ps1`, the mapper's, renamed. `README.md` with an example, the modules, the test kit and the checks; `CHANGELOG.md` by phase; `docs/guide.md`, ten sections from the server to moving from Undertow; `docs/release.md`, what has to happen before the release (Reflection, CDI and the JSON mapper at 1.0.0 on Central, `jsonV` and `cdiV` set to them) and the release itself, which the owner does. The examples of the README and the guide were compiled against the modules once, from a temporary file that was deleted.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| A pilot: the application's three MCP servlets and its handlers | **Met** as decided: a copy under `pilot/`, a patch as the result, the application untouched. 41 specs green | `evidence/pilot.patch`, `evidence/pilot-check.log` |
| A-S8: the servlets and handlers move with changes of imports, null checks and names only | **Verified, with additions.** Most changed lines are of the three kinds: `io.undertow.*` and `jakarta.servlet.*` to `com.anjunar.scalaee.*`; getters and setters to properties, constants in camel case, `HttpString` to `String`, `getReason` to `reason`; `Option(x.getFirst(h))` to `x.get(h)`, `!= null` to `isDefined`, `getRequestContentLength > 0` to `requestContentLength.exists(_ > 0)`. Eight more kinds, each mechanical once known: (1) no IO threads: `onWorkerThread` becomes the identity, `getIoThread.execute` `execute`; (2) Undertow's dispatch of a `Runnable` needs a second `dispatch()` (F-S7-1); (3) a `ResponseCommitListener` is a function; (4) cookies are values: the session cookie is replaced by a changed copy instead of changed in place; (5) the receiver's callbacks take the bytes or the failure, not the exchange; (6) `start()` and `stop()` return futures, the port comes from `listeners.head.address.port`, `setIoThreads` and `setWorkerThreads` go; (7) `PathResourceManager(dir, n)` is `ResourceManager.directory(dir)`, `ResponseCodeHandler.HANDLE_200` `ResponseCodeHandler(StatusCodes.Ok)`; (8) `getHostPort` is `destinationAddress.port`, equivalent here because the application uses it only without a `Host` header. `ByteBuffer.wrap` goes, the sender takes bytes. Servlets are registered by instance | `evidence/pilot.patch`; `docs/guide.md` 9 |
| A-S9: a REST layer needs nothing from the container beyond 12.7 | **Verified, with additions.** The spike is Scala EE JAX-RS (its RS4 and RS5), whose server is a servlet on this container on four hosts. It needed ten things it asked for as XR-RS1; points 7 to 10 were built in draft 0.12, 5 and 6 now, 4 in the part that belongs here; 2 and 3 were closed on its side and 1 stays there by decision. 12.7 lists them | `docs/xr-rs1/report.md`; this report, 1 |
| The API freeze | **Met.** `apiCheck` passes: the self-test finds problems with both tools, the six modules against themselves and against the last local build have none. R-S8 is met: the freeze follows the REST layer's spike | `evidence/api-check-against-b70196c.txt` |
| `apiCheck`, the guide | **Met** | `project/ApiCheck.scala`, `api-check/`; `docs/guide.md` |
| Every **[E]** decided | **Met.** The seam `http.spi` stays internal in 1.0, not API (`apiCheck`'s exclusions), but for `Scheduler` and `Cancellable`, which are API since draft 0.12; HTTP/2 on Node.js as **[E]** is not in 1.0 (Q-S5); a `servletValidate` for builds without CDI stays a candidate for later (18.2) and is not part of 1.0; the direct-style row was lifted in draft 0.3 | `ARCHITECTURE.md` 6.1, 17.3.4, 18.2 |

The other checks, run again with S7's changes: the three conformance programs identical on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly (the core's 33 scenarios, the container's 81, the CDI integration's 7); the core's wire check, 126 cases, the 9 differences between the engines all expected; the container's wire check, 52 cases on four rows, the 9 differences expected (it failed once on Node.js, F-S7-8, and passed when run again); `tlsCheck`, 15 cases on three targets; `undertowCheck`, 43 of 126 cases differ, all listed (the two new ones: one alike, one a difference of the routes); `fuzzCheck`, 20,000 requests, no finding.

## 3. The owner's decisions of 2026-12-08

Put to him in one list with a recommendation for each (2026-12-08, 05:03 UTC); his answer at 05:45 UTC, relayed by the coordinator as applying to the whole list: "alles wie empfohlen". Recorded in `docs/evidence/E-S3-owner-decisions.md`.

1. XR-RS1 point 1: no shared artifact; JAX-RS's adapter passes a principal through when it implements both traits.
2. XR-RS1 point 4: the queue is not run inside `block`; `block` on the JVM waits for a later completion.
3. XR-RS1 point 5: `ServerOptions.AllowEncodedSlash`, off by default.
4. XR-RS1 point 6: `ServerOptions.AllowHalfOpen`, off by default.
5. Q-S5: no HTTP/2 in 1.0; the proxy in front speaks it.
6. Q-S6: WebSocket after 1.0, as a module `scala-ee-websocket` of this repository. The application has two endpoints, so it can leave Undertow completely only then.
7. Q-S7: the seam `Authentication` only, as built; no `login`, `authenticate` or constraints.
8. Q-S9: the glue between the mapper and HTTP stays in the JAX-RS module (its Q-RS3); here the JSON helpers only.
9. Q-S10: the CDI module starts the server at `Startup` by default, off with `ServerStartup.Disabled`, as built.
10. Q-S11: UTF-8 by default; the old default through `DeploymentInfo.setDefaultEncoding`.
11. Q-S12: this project is part of the family's joint 1.0.
12. Q-S13: the names as they are.
13. Q-S14: the buffered contract is an option per servlet on the JVM, not the default.
14. The parser's review: an independent Claude session without the author's context reviews the parser, the head checks and the path handling against RFC 9112; until it or someone else has, "behind a proxy only" stays in the documentation.
15. The pilot: a copy under `pilot/` that Git ignores; the result is a patch; `anjunar-stack` stays untouched.
16. Servlet 6.2: read; a maintenance release at M1 without removals; nothing changes for the freeze; read again when 6.2 is final.

## 3a. Findings and choices

* **F-S7-1: Undertow's dispatch of a `Runnable` is not `dispatch(handler)`.** Undertow's `dispatch(SameThreadExecutor.INSTANCE, runnable)` leaves the exchange open after the runnable, for an answer written later; `dispatch(handler)` here is Undertow's dispatch of an `HttpHandler`, after which the exchange ends unless the handler dispatched again. Ported literally, the page handler answered every page empty; its five specs failed until it dispatched again inside the handler (`dispatch { e => e.dispatch(); start(e) }`). The guide (9) and the scaladoc of `dispatch(handler)` say so. A `dispatch(task: Runnable)` that leaves the exchange open, as Undertow's does, could be added later without breaking anything; it was not added to an API that the pilot has just run with.
* **F-S7-2: MiMa stops on JARs built with Scala EE Reflection's plug-in.** Reflection's Q-18 leaves the generated `$$Reflection` TASTy files out of the JAR and keeps their class files; MiMa 1.2.1 reads the TASTy of each class it finds and stops with a `NoSuchFileException`. `apiCheck` unpacks a released JAR without what the plug-in generates (`ApiCheck.withoutGenerated`), which is not API and which the compiled classes it is compared with do not hold either. JSON Mapper's `apiCheck`, from which this one was ported, compares with a release only once one exists, and will meet the same; so will every member that uses the plug-in (passed on to the coordinator).
* **F-S7-3: `AllowEncodedSlash` on is Undertow's default, not Undertow's option.** See 1. A servlet that decodes its path info again must not use the result as a file path: `..%2F..%2Fsecret` decodes to `../../secret`. That is why the option is off.
* **F-S7-4: `block` bounds its own wait.** See 1. Without the bound, a completion that never came held the request's virtual thread and its connection for as long as the client stayed, since neither the request timeout nor the client watcher runs during a turn.
* **F-S7-5: one header constant was missing.** The application reads `Accept-Language` in two handlers; `Headers` had no constant for it, and the pilot wrote the name. `Headers.AcceptLanguage` is added; the pilot uses it.
* **F-S7-6: the fuzzer counted the machine's port pool as a finding.** Windows has 16,384 ephemeral ports, shared with every program, each closed loopback connection two minutes in TIME_WAIT. One run with other sessions' tests on the machine failed to connect. A `BindException` from the client's own socket now waits a second and connects again, up to a minute, and is counted on a line of its own (one wait in the run of `evidence/fuzz-summary.txt`); it never reaches the server and is no finding.
* **F-S7-7: the pilot's stand-ins are not the application.** The specs show what the edge answers, not that the application's JSON-RPC, tools and token verification work on the container; those are covered by the application's own `McpEndpointSpec` once it moves, which is the application's step.
* **F-S7-8: one case of the container's wire check failed once on Node.js.** `stream-over-the-entity-limit` (a 600 kB body to a servlet behind the entity limit) got no answer instead of 413 on both Node.js rows without direct style, in one of two runs after the last change to the JVM's engine; the JVM and the direct-style row answered as always, and the second run matched every golden file. S7 changed nothing on Node's path. The likely cause, not verified: Node refuses the body while it buffers it and closes, and the client, still sending, sees the connection reset before it reads the 413. It is left for the parser's review, which looks at how both engines refuse a body.

## 4. How to reproduce

```
sbt "conformanceCheck; servletConformanceCheck; servletCdiConformanceCheck"
sbt "wireCheck; servletWireCheck; tlsCheck; undertowCheck; fuzzCheck"
sbt pilotCheck          # needs the copy under pilot/, which Git does not keep
sbt apiCheck            # with SCALA_EE_API_BASELINE=1.0.0-SNAPSHOT after publishAllLocal of the commit to compare with
sbt publishAllLocal
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native images. `SCALA_EE_API_BASELINE` is read when sbt starts: `sbt shutdown` before changing it.

## 5. What S7 leaves

* **The parser's review** (14, decision 14): an independent session reviews the parser, the head checks and the path handling against RFC 9112. Until then the JVM's engine runs behind a proxy, and the README, the guide and the release notes say so.
* **The release** (`docs/release.md`): when the family publishes, with Reflection, CDI and the JSON mapper at 1.0.0 first. `jsonV` and `cdiV` still name the snapshots.
* **WebSocket** (Q-S6) after 1.0; until then the application keeps Undertow for its two endpoints.
* In Scala EE JAX-RS (not changed here): the principal's pass-through (point 1); the two options are there to use (points 5 and 6); its own queue stays its own (point 4).
* XR-S2's two session gaps, from S5, stay open in CDI. (Closed after S7: CDI met XR-S2 in its draft 0.40, and the module uses it in draft 0.14, E-S18.)
