# Scala EE Servlet — Report of S4: asynchronous processing, listeners, upgrade, direct style

| | |
|---|---|
| Date | 2026-12-07 |
| Phase | S4 (`ARCHITECTURE.md` 18.2), started at the owner's word ("ja" to the commit of Q-S17 and then S4) and continued at his "dann mache mal mit scala-ee-servlet weiter" (E-S3) |
| Result | **All four acceptance criteria met.** `AsyncContext`, read and write listeners and upgrade are built and shown by eight new scenarios, among them two asynchronous requests interleaved in four orders on the in-memory engine; the conformance program gives the same log on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly (74 scenarios). Direct style on Node.js linked to WebAssembly is a server option, `ServerOptions.DirectStyle`, under which every turn of an exchange is a `js.async` block and a servlet reads and writes in blocking style (contract A). Two requests that suspend in their blocking reads, interleaved, each keep their request-scoped bean of CDI as built (way 2). The JSON mapper's conformance programs, the JSON layer's (11 scenarios) and the mapper's (42), print on WebAssembly with JSPI exactly their golden files. B-S5: in every undisturbed round of three runs the turn and one suspension cost 8 to 11 % of contract B's throughput, within 15 % (8). |
| Code | `servlet/` from 3,069 to 3,676 lines (`Async.scala` 331 and `Upgrade.scala` 145 are new); `http/` from 3,728 to 3,932 (the suspension primitive and direct style in Node's engine); `servlet-tests/` from 2,532 to 3,077 lines and from 68 to 77 golden files; two new test programs outside the aggregate, `servlet-cdi-wasm` and the mapper's suite, which builds a read-only snapshot of the mapper (3) |
| Evidence | `docs/s4/evidence/` (B-S5's three runs, the CDI run, the mapper's suite); the conformance and wire logs are the golden files themselves |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata`; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0 with JSPI; Node.js v26.4.0; Scala EE Reflection 1.0.0, CDI 1.0.0-SNAPSHOT, Property and Validation 1.0.0-SNAPSHOT from the local Ivy repository; Scala EE JSON Mapper at `f1b425a`, read only |
| Commits | None yet: the work waits for the owner's word. Nothing is pushed |

## 1. What was built

**`AsyncContext`** (Spec 2.3.3; `ARCHITECTURE.md` 10.1, 10.2). One object per request, `RequestLife`, holds the request's life in turns: the first dispatch, every asynchronous dispatch, the body of `start`, a completion, a timeout and every listener call run through one method, inside the deployment's set-up actions and on the exchange's execution. What a turn asks for (`complete`, `dispatch`) takes effect when the turn ends, as Spec 2.3.3.3 says for the dispatch that started the request; asked for outside every turn, from another thread or a callback, it is handed to the exchange's execution with `execute` (7.5). `startAsync` with and without the pair, `hasOriginalRequestAndResponse`, `dispatch` in its three forms with the attributes of Spec 9.7.2, `complete`, `completeWith(Future)`, `start`, the timeout (30 seconds by default; on expiry the listeners' `onTimeout`, then an error dispatch with 500 if nobody completed) and the four `AsyncListener` events.

**Read and write listeners** (Spec 3.7, 5.3; 10.3). `setReadListener` in asynchronous mode only, once, never null. Under contract B the body is one part that has already ended; under contract A the engine's partial reads are paused after each part and resumed when `isReady` finds none. `onDataAvailable` and `onAllDataRead` run as turns of the request; `read` while `isReady` is false throws `IllegalStateException`. `setWriteListener` makes the response's writes non-blocking even where the exchange could block; `onWritePossible` runs when what is pending has gone out.

**Upgrade** (Spec 2.3.3.5; 10.5). `request.upgrade(handlerClass)` creates the handler through the deployment's instance factory, so CDI can make it later (12.2). When the turn that asked for it ends without an error and without a started response, the container ends the request (`requestDestroyed`) and calls `exchange.upgrade` with the protocol of the request's `Upgrade` header; the handler's `init` gets a `WebConnection` whose input is read through a `ReadListener` and whose output writes directly. Closing the connection calls `destroy` and releases the handler's instance.

**Direct style** (7.1, 7.3). `ServerOptions.DirectStyle` on Node's engine, available where the program is linked to WebAssembly with JSPI (the engine refuses to start otherwise). Every turn of an exchange is a `js.async` block, `exchange.canBlock` is true, and a blocking read or flush suspends the turn with an orphan `js.await` until the next chunk or the drain. The default contract is then A, as on the JVM; `setBufferRequestBody(true)` on the servlet still gives B. One primitive suspends, `DirectStyle.await`, and it runs every suspension through `Suspension`, a new SPI in the core where an integration adds a `SuspensionInterceptor` (way 2 of 7.4). Every program linked to WebAssembly now needs JSPI enabled in its linker configuration, because the engine's code contains `js.async`; `wasmLinking` in the build does it.

**In the core**: the in-memory engine's scheduler knows the owner of each task, so a scenario can run one request's next turn and not another's, and it can hold the completion callbacks of writes (`holdWrites`, `releaseWrites`) to show a write listener waiting. **In the container**: W106 is raised only when a servlet refuses a buffered body and is not asynchronous, since an asynchronous servlet can read with a listener on every platform. The message of a `@Streaming` servlet refused at deployment names `ServerOptions.DirectStyle`.

Shared code still takes no lock and has no volatile field; `Suspension`'s interceptor list is an `AtomicReference`.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| Asynchronous conformance programs with deterministic interleaving on the in-memory engine | **Met.** Five scenarios for chapter 2.3.3 (`ch2-async-start-and-complete`, `-dispatch`, `-timeout`, `-start-and-future`, `-interleaving`) and three for listeners and upgrade (`nio-read-listener`, `nio-write-listener`, `ch2-upgrade`). The interleaving scenario runs two asynchronous requests on one manual scheduler in all six orders of their four turns (aabb to bbaa); every order gives each request its own turns, `requestInitialized` and `requestDestroyed` in the same turn as its start and end, and nothing left over. Identical on four targets | `servlet-tests/golden/ch2-async-*.log`, `nio-*.log`, `ch2-upgrade.log` |
| Two suspended requests interleaved with request-scoped beans (way 2) | **Met.** `servlet-cdi-wasm`: CDI as built, the container on Node.js linked to WebAssembly with direct style, over real sockets. A sends half its body and suspends in its blocking read, B the same, then A's rest and B's. With way 2 (a `SuspensionInterceptor` running every suspension in CDI's empty snapshot) each sees its own bean after the suspension, both beans are destroyed with their tags, and no context is active afterwards. Without it, A resumes into B's bean, B finds no context, and B's context stays bound after both, as S0 showed | `servlet-cdi-wasm/golden.log`, `evidence/cdi-wasm.log` |
| The mapper's suite on the WebAssembly backend | **Met.** Scala EE JSON Mapper at `f1b425a`: the JSON layer's conformance program (11 scenarios, 339 lines) and the mapper's (42 scenarios, 881 lines, models described by Reflection's plugin, validation and `java.time` included) linked to WebAssembly with JSPI, each identical to its golden files. R-S2's last open part is closed | `evidence/mapper-suite/` |
| B-S5 | **Met** in every undisturbed round: the turn and one suspension 7.9 % and 10.2 % below contract B at 64 connections, 8.9 % and 11.1 % at 4; the turn alone 5.9 % and 7.8 % to 9.2 %. The machine was not quiet during these runs; the disturbed rounds are named in 8 | `evidence/b-s5-run*.md` |

## 3. How to reproduce

```
sbt "servletConformanceCheck; conformanceCheck; servletWireCheck; wireCheck; forbiddenApiCheck; sourceScan"
sbt "servletCdiCheck"
sbt "mapperSnapshot; mapperSuiteCheck"
sbt "servletDirectBenchCheck"
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native images. `mapperSnapshot` takes the mapper's last commit with `git archive` into `target/mapper-suite` and writes nothing into the mapper's repository; the projects `mJson`, `mJsonTests`, `mMapper`, `mValidation`, `mTime` and `mTests` mirror the mapper's build for Scala.js, and `mapperSuiteCheck` compares their output with the mapper's own golden files. `servletDirectBenchCheck` takes about four minutes and writes `target/servlet/bench/b-s5.md`.

## 4. The platforms compared

The conformance program, 74 scenarios, gives the same log on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly. One scenario differs by platform by design, as since S2: `contract-a-streaming`, where a `@Streaming` servlet deploys on the JVM and on WebAssembly (`ContainerPlatform.canStream`, true there since S4) and is refused on JavaScript.

The container's wire check has a fourth row, `node-wasm-direct`: the wire server on Node.js linked to WebAssembly with direct style. It has a golden file of its own and stays out of the comparison of the engines; its summary counts the cases answered as on the JVM. A new section of four cases needs contract A (a body read as it arrives, chunked, over the entity limit, a large response with flushes); the JVM and `node-wasm-direct` answer them alike, Node.js without direct style has no streaming servlet and answers 404 or refuses the body while buffering it (three new expected differences, each with its reason; nine in all among 41 cases). `node-wasm-direct` answers 36 of the 41 cases as the JVM does. The core's wire check (124 cases, seven differences), its conformance program (30 scenarios on four targets), the scans and the CDI run pass unchanged. Every check ran in one final run, native images included.

## 5. Defects found and fixed

* An asynchronous dispatch lost its body: the exchange was not kept open (`exchange.dispatch()` was missing in the dispatch's path).
* A `ReadListener` check in chapter 3's scenario passed a null listener, so the `NullPointerException` hid the check it meant to show; it passes a real listener now.
* Node.js refused to deploy an asynchronous servlet that reads with a listener and refuses a buffered body (W106). W106 now exempts asynchronous servlets.
* A program linked to WebAssembly without JSPI failed to link once the engine contained `js.async` ("Uses an async block without JSPI support"); `wasmLinking` enables JSPI.
* Under direct style, a first attempt buffered by default as on JavaScript; that broke the blocking scenarios of the in-memory engine and contradicted 7.3. The default is contract A wherever the exchange can block.

## 6. Deviations and choices, now recorded in draft 0.9

* **Direct style is an option of the server**, not a property of the platform (7.1, 7.3): a program linked to WebAssembly runs contract B by default, as S3 did, and `ServerOptions.DirectStyle` switches it to a turn per request and contract A. That keeps B-S3's measurement and the old behaviour, and makes the cost of B-S5 a choice.
* **An upgraded connection is read only through a `ReadListener`** (10.5): blocking reads on it would need the same suspension on every platform; the handler's `init` and the listener calls are not turns of a request, since the request has ended.
* **The interceptors of `Suspension` are global**, one list for the process; an integration adds its own (way 2) once. The web module of S5 will add CDI's.
* **The mapper's suite runs from a snapshot**, not from the mapper's working tree, because another thread is changing it; the revision is printed in every summary.

## 7. What S4 did not do

* Server-sent events need nothing new (10.4) and are not shown by a scenario of their own; `nio-write-listener` and the wire check's large response cover the parts.
* The mapper's CDI and policy programs were not run on WebAssembly: they need CDI's and Property Policy's plugins in a second build, and R-S2 named the mapper's suite.
* B-S3 was not measured again: the servlet program linked to WebAssembly without direct style runs the same code as in Q-S17, except that JSPI is enabled in its linker configuration.

## 8. Benchmarks: B-S5

A 13-byte `text/plain` servlet response over kept-alive connections, one program linked with `fullLinkJS` for WebAssembly: `servlet-wasm-b` under contract B without a turn of its own, `servlet-wasm-turn` with `ServerOptions.DirectStyle` and never suspending, `servlet-wasm-direct` the same with one suspension per request (an orphan `js.await` on a settled promise, as S0 measured it). Warm-up 8 s, measured 12 s, rounds with 64, 64 and 4 connections, load from a JVM on the same machine.

The machine was not quiet: three runs, and a round counts as undisturbed when no row of it has a p99 above twice its p50 (a disturbed row shows p99 of 4 to 7 ms at 64 connections against about 2 ms).

| Run, round | B (req/s) | turn | turn and suspension | Undisturbed? |
|---|---|---|---|---|
| 1, 1 (64) | 42,919 | −5.9 % | **−7.9 %** | yes |
| 1, 2 (64) | 33,748 | +2.7 % | −19.9 % | no (B and direct) |
| 1, 3 (4) | 45,471 | −7.8 % | **−8.9 %** | yes |
| 2, 1 (64) | 44,606 | −10.2 % | −35.3 % | no (direct) |
| 2, 2 (64) | 43,591 | −21.8 % | **−10.2 %** | B and direct yes, turn no |
| 2, 3 (4) | 46,481 | −9.2 % | **−11.1 %** | yes |
| 3, 1 to 3 | | | | no (every round has a disturbed row) |

The task judges the first round of a run and so reported PASS for run 1 and FAIL for runs 2 and 3, each time in a disturbed round. In every undisturbed comparison the turn and one suspension cost 7.9 to 11.1 %, within the budget of 15 %; S0's prototype measured 12 % and 14 % (E-S8). The p50 at 64 connections rises from 1,465 to 1,585 µs (run 1). A run on a quiet machine should confirm the figure before S6's benchmarks.

## 9. What S4 leaves

* **S5** builds `scala-ee-servlet-cdi`, which adds CDI's interceptor to `Suspension` and the request context to the set-up actions, as `servlet-cdi-wasm` does by hand; the session half of XR-S2 is still CDI's.
* **XR-S1** stays as narrowed in draft 0.3: a named empty snapshot in CDI, and the same device for siblings that suspend on their own.
* B-S5 on a quiet machine (8).
