# Scala EE Servlet — Report of S0, the survey and proof of concept

| | |
|---|---|
| Date | 2026-12-06 |
| Phase | S0 (`ARCHITECTURE.md` 18.1), started at the owner's word ("Wir können mit dem scala-ee-servlet anfangen") |
| Result | **Exit criteria met; no kill criterion reached.** Every assumption that names S0 (A-S1 to A-S7, A-S10) is verified, two with conditions. XR-S1 is narrowed to a small request, the request half of XR-S2 is withdrawn and its session half is written with reproductions. The JSPI row of section 13 can leave **[E]** for contract A, with the conditions of section 5 |
| Code | `s0/`, throwaway, never published: about 5,000 non-empty lines in 30 Scala files, plus the build and its conformance check. Nothing in this repository is committed (the owner commits) |
| Evidence | `docs/s0/evidence/exp1` to `exp5-6`; the survey is `docs/MATERIAL.md` |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata` and no metadata file; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0; Node.js v26.4.0; Scala EE Reflection 1.0.0 and Scala EE CDI 1.0.0-SNAPSHOT from the local Ivy repository; Undertow 2.4.3.Final with `undertow-servlet` 2.0.2.Final for the comparison |

## 1. Summary

S0 built a small prototype of the design and ran six experiments on it. The prototype has the HTTP core (exchange,
handlers, receiver and sender, commit listeners, dispatch), an in-memory engine, the JVM's engine on sockets and
virtual threads with TLS, Node's engine on `node:http`, and a servlet container reduced to what the experiments use:
deployment and discovery through Reflection, mapping, filters, sessions, forms and multipart, the three contracts of
7.3, asynchronous processing, and a CDI integration written against CDI as built.

What it shows, in short:

1. **One program, four targets, one log.** The container's conformance program prints the same 179 lines on HotSpot,
   in a native image, on Node.js linked to JavaScript and linked to WebAssembly; the only scenario that differs is
   the one that prints the contract chosen per platform, by design (E-S5).
2. **The JVM's engine is as strict as Undertow or stricter on every one of 98 requests** of a malformed-request
   corpus, with no valid request refused (E-S6). It serves a 13-byte response at 0.74 of Undertow's core throughput
   with a better p99, and its servlet path at 0.96 of `undertow-servlet`'s; the kill criterion is a factor of three.
   Virtual threads, plain sockets and TLS work in the native image.
3. **`node:http` gives the seam what it needs**: backpressure in both directions, `100-continue`, upgrade with the raw
   socket, timeouts. It is more lenient than the JVM's engine on ten malformed requests, so the core must repeat a
   few head checks on Node (E-S7).
4. **Direct style on Node.js works.** A servlet reads and flushes in blocking style on the WebAssembly backend with
   JSPI, while other requests are served; 50 requests suspended at once each read their own body. CDI's full test
   program (270 lines) and Reflection's link check (249 lines) give the same output on WebAssembly as on JavaScript
   (E-S8).
5. **Request-bound state can follow a suspension.** Without help two interleaved requests see each other's
   request-scoped bean, as R-S3 feared, and the beans leak. With the container's suspension primitive wrapped in an
   empty snapshot of CDI's (way 2 of 7.4) each request keeps its own bean, with CDI's API as it is. Node's
   `AsyncLocalStorage` also keeps its store across JSPI suspensions (way 1) when it is entered with `run` (E-S9).
6. **CDI as built carries everything the container needs but two things about sessions**: an asynchronous request
   between its turns does not count as a running request of its session, so invalidating the session destroys its
   beans under it; and a session created inside a request cannot become active for the rest of that request, where
   Weld creates the session on first use. Servlets created through `Unmanaged`, request-scoped beans over
   asynchronous requests completed on other threads, and session beans across requests all work, on all four
   targets (E-S9).

## 2. Step 1, the survey

`docs/MATERIAL.md` (E-S4) read Undertow 2.4.3 core and `undertow-servlet` 2.0.2 in source, the Servlet 6.1
specification by chapter, and the application's seven handlers and three servlets in full. All 35 statements the
document marked (k) agree with its direction; six are corrected in a detail, one records a departure from a MUST
(no URL rewriting), and one turns into a question (sessions in the core, proposed Q-S15). Its section 5 lists twelve
corrections; draft 0.3 makes them. A-S10 is verified.

## 3. Step 2, the experiments

Each experiment is a program whose log is compared, scenario by scenario, with golden files reviewed by hand
(`s0/exp*/golden`), on the targets it runs on. A scenario whose first line is `[per-platform]` has a golden file per
target. The checks are sbt tasks of `s0/build.sbt` (section 8).

### 3.1 Experiment 1: one program, four targets (A-S2, A-S6)

The program runs a handler and a servlet with a filter, a session and a multipart upload on the in-memory engine,
in 16 scenarios: the core's basics, commit listeners, errors and dispatch; the container's responses, mapping,
filters, forms and encodings, sessions, multipart, asynchronous processing with and without `asyncSupported`,
deployment problems, discovery through Reflection's registry; the Java library types of 11.1; and the contract
chosen per platform.

| Target | Lines | Against the golden files |
|---|---|---|
| HotSpot | 179 | identical |
| Native image | 179 | identical, and byte for byte the same output as HotSpot's |
| Node.js, JavaScript | 179 | identical |
| Node.js, WebAssembly | 179 | identical |

The one per-platform scenario (`contracts`) differs as designed: `buffered=false` on the JVM and `buffered=true` on
Node.js (contract B), and `System.lineSeparator` is CRLF on Windows' JVM and LF on Node. The second is a reason for
the rule of 13 that the core writes `\r\n` itself.

`library-types` shows `Charset` (UTF-8, ISO-8859-1, US-ASCII, UTF-16), `PrintWriter` over `OutputStreamWriter`,
`BufferedReader.readLine`, `InputStream.readNBytes`, `readAllBytes`, `transferTo` and `ByteBuffer` behaving the same
on all four. The Scala.js 1.23 library (`scalajs-javalib-1.23.0.jar`, 1222 entries) has no `java.security.Principal`
and no `java.util.Locale`: its `java.security` holds only `AccessControlException`, `Guard` and `Permission`. 11.1's
choice of the API's own types for both is confirmed.

### 3.2 Experiment 2: the JVM's engine (A-S1, A-S2, B-S1)

The engine reads and writes HTTP/1.1 itself: one virtual thread per connection, keep-alive and pipelining, chunked
bodies with extensions and trailers, `100-continue`, limits (request line, header section, header count, entity),
timeouts (head, idle), upgrade, TLS through `SSLServerSocket` with ALPN `http/1.1`. Its conformance program
(8 scenarios, 55 lines) is identical on HotSpot and in the native image; it includes 200 kept-alive connections of 25
requests each (5,000 answers, each on a virtual thread) and 20 concurrent TLS connections (TLSv1.3).

**The corpus** (`evidence/exp2/corpus-run1.md`, rerun in `exp3/corpus-with-node.md`): 98 requests, each on a new
connection, sent to the engine, to Undertow's core and to the JDK's `jdk.httpserver`. 20 are valid, 70 malformed, 8
are either. The engine accepts every valid request and refuses every malformed one; Undertow accepts 17 of the
malformed ones, among them `Transfer-Encoding: gzip, chunked`, `xchunked`, a `Transfer-Encoding` in HTTP/1.0, obsolete
line folding, bare LF in chunk lines, paths that leave the root, `%2F` and `%00` in paths, a 20 kB request line, a
70 kB header value and an unknown expectation. Where Undertow says nothing and closes (bad chunk sizes) the engine
answers 400. Undertow refuses one valid request, a request line preceded by one empty line, which RFC 9112 2.2 says a
server SHOULD ignore. "As strictly as Undertow or more so" holds for all 98.

**B-S1** (`evidence/exp2/bench-run1.md`): a 13-byte `text/plain` response over kept-alive connections, server and
load generator in separate JVMs on the same machine, 8 s warm-up, 12 s measured.

| 64 connections, round 1 | req/s | p50 | p99 | p99.9 |
|---|---|---|---|---|
| S0 core | 301,644 | 201 µs | 603 µs | 954 µs |
| Undertow core | 409,197 | 75 µs | 1,160 µs | 2,755 µs |
| S0 servlet | 294,839 | 204 µs | 640 µs | 1,134 µs |
| Undertow servlet | 307,404 | 90 µs | 1,780 µs | 3,779 µs |
| S0 servlet on `jdk.httpserver` | 148,527 | 335 µs | 1,963 µs | 3,250 µs |
| `jdk.httpserver` alone | 97,417 | 569 µs | 2,197 µs | 3,798 µs |

At 4 connections the ratios are the same (S0 core 52,949 against 68,624; S0 servlet 51,159 against 53,597). Round 2
was disturbed by other load on the machine and is in the evidence file as it was. The engine is at 0.74 of
Undertow's core and 0.96 of its servlet path, with a lower tail at 64 connections; Undertow's lower median comes from
its I/O threads answering without a hand-over. A factor of three is far away. A-S1 is verified.

### 3.3 Experiment 3: Node's engine (A-S7, B-S3)

Node's engine adapts `node:http`: requests and responses as exchanges, the receiver on `data` and `end` with
`pause` and `resume`, the sender on `write` and `drain`, `100-continue` through `checkContinue`, upgrade through the
server's `upgrade` event with the raw socket, limits and timeouts through `maxHeaderSize`, `headersTimeout`,
`requestTimeout` and `keepAliveTimeout`, and the entity limit counted by the receiver. Its conformance program
(7 scenarios, 48 lines) is identical linked to JavaScript and to WebAssembly:

| A-S7 asks for | Shown by |
|---|---|
| Backpressure on the request | An 8 MB upload to a handler that reads slowly: the client's writes are held back (`write` returns false) |
| Backpressure on the response | 32 MB to a client that reads only after 300 ms: the handler waits for `drain` |
| `100-continue` | `100 Continue` and then the response; with the body never read, no `100` |
| Upgrade with the raw socket | `101 Switching Protocols`, then bytes in both directions on the socket |
| Per-request timeouts | No blank line within 500 ms gives 408 and a close; an idle kept-alive connection is closed after 500 ms |

A-S7 is verified. **The corpus against Node** (`evidence/exp3/corpus-with-node.md`): S0's Node engine answers as a
bare `node:http` handler does, except where the core itself checks the target (paths leaving the root, `%2F`, `%00`,
bad escapes, a backslash, a fragment, `*` with `GET`: 400 where `node:http` passes them through). Node accepts ten
malformed requests the JVM's engine refuses: `request-line-two-spaces`, `version-2.0`, `version-0.9`, `host-twice`,
`host-with-space`, `host-with-userinfo`, `headers-300`, `te-gzip-then-chunked`, `te-in-http-1.0`,
`chunk-extension-10k`; of the debatable ones it also accepts ten empty lines before the request line, and it refuses
the valid `HTTP/1.2` request line. Seven of the ten can be checked from what `IncomingMessage` exposes
(`httpVersion`, `rawHeaders`, `headers['transfer-encoding']`): the core should apply the same head checks after
either engine's parser, so that the engines differ only where Node's parser decides before the core sees the request
(two spaces, empty lines, a long chunk extension). R-S4 stands, smaller.

**B-S3** (`evidence/exp3/bench-node-run2.md`, `copy-bench.md`), the same 13-byte response. Run 2's first round, on a
quiet machine; its later rounds and run 1 were disturbed by other load and are kept in the evidence as they were:

| 64 connections | req/s | of `node:http` | p50 | p99 |
|---|---|---|---|---|
| bare `node:http` | 63,691 | 1 | 982 µs | 1,282 µs |
| S0 core, JavaScript | 50,163 | 0.79 | 1,248 µs | 1,577 µs |
| S0 servlet, JavaScript | 44,052 | 0.69 | 1,420 µs | 1,813 µs |
| S0 core, WebAssembly | 45,933 | 0.72 | 1,363 µs | 1,710 µs |
| S0 servlet, WebAssembly | 41,847 | 0.66 | 1,491 µs | 1,877 µs |

The core costs a fifth of `node:http`'s throughput, the container another tenth; WebAssembly costs a few percent more
than JavaScript. Body copies between JavaScript buffers and Scala arrays cost 0.4 µs per kB on JavaScript (2.6 to
7.5 GB/s) and about 3.7 µs per kB on WebAssembly (about 270 MB/s), so a 10 MB body takes 1.4 ms each way on
JavaScript and 36 ms on WebAssembly. **Uploads read whole are S1's first optimisation**: a 10 MB body takes 134 ms on
JavaScript and 156 to 241 ms on WebAssembly across the runs (B-S5's run measured the same server), where a bare
handler that only counts the bytes takes 8 ms. The copy from
JavaScript explains about 2 and 40 ms of it; the rest is the receiver's path per chunk, which S1 profiles. At 100 kB the gap is 392 µs against
533 µs (JavaScript) and 766 µs (WebAssembly). None of these numbers is a kill criterion; they become budgets in S1.

### 3.4 Experiment 4: direct style on Node.js (A-S3, B-S5)

Contract A on the WebAssembly backend with JSPI: Node's engine runs each request's turn inside a `js.async` block
(the seam `DirectStyle`: `turn`, `await`), and a servlet's blocking read is an orphan `js.await` on the next chunk,
with no JavaScript frame in between. The blocking input keeps a queue of chunks and pauses the request above 256 kB,
resumes below 64 kB; a blocking `flush` waits for `drain`. Six scenarios, compared with golden files:

| Scenario | What it shows |
|---|---|
| `direct-blocking-read` | A suspends in its read with half its body; `GET /fast` is served from start to end; A resumes and reads the rest. Events in order: `upload A read 'hello', fast served, upload A read 'world'` |
| `direct-interleaved` | 50 requests, all suspended inside their bodies at the same time, each reads its own bytes |
| `direct-expect-continue` | `100 Continue` goes out when the servlet first reads, not before; none when it never reads |
| `direct-request-backpressure` | 8 MB read in blocking style with sleeps: the client's writes are held back |
| `direct-response-backpressure` | 32 MB written with flushes to a client that reads after 300 ms: the flushes suspend until `drain` |
| `direct-failures` | A servlet that throws after a suspension gives 500; a client that goes away in the middle of a blocking read is reported, and no turn is left suspended |

**The siblings on WebAssembly** (`exp4Siblings`): CDI's test program (its conformance, negative and test-kit suites,
`scala-ee-cdi-tests`) and Reflection's link check of its phase 3 (registry, dispatchers, proxies, the whole registry
dump) were compiled here from their sources, against their published artifacts, and linked to JavaScript and to
WebAssembly with JSPI:

| Program | JavaScript | WebAssembly |
|---|---|---|
| CDI's test program | 270 lines, identical to CDI's `expected-js.txt` | 270 lines, identical to `expected-js.txt` |
| Reflection's link check | 249 lines | 249 lines, identical to JavaScript's |

The stack links and runs on WebAssembly with JSPI; experiment 5 adds the container with CDI on top (3.5). A-S3 is
verified. Two findings came out of it:

* Scala.js 1.23's compiler crashes (`MatchError: Ident(body)`) when `js.async` is given a by-name parameter directly;
  a block that calls a closure works. The primitive is written that way; worth a report to Scala.js.
* After `response.end()` Node emits no `drain` for writes that were waiting, and `close` follows: a waiting flush must
  listen to `drain`, `finish` and `close` once per response and release every waiter, or the same failure is
  reported twice and a suspended turn is never resumed. Node's engine does so now.

**B-S5**: see section 6.

### 3.5 Experiments 5 and 6: request-bound state and CDI (A-S4, A-S5)

The program (`s0/exp5-6`) deploys servlets through the web module's CDI integration of 12.2, written in S0 against
CDI 1.0.0-SNAPSHOT's API with nothing added (`CdiIntegration.scala`, 75 lines):

* Servlets are created through `Unmanaged`: constructor injection, `@PostConstruct`, `@PreDestroy`, disposal.
* A request's first turn activates a request context through a `RequestContextController` and, when the request has
  a live session, runs inside `SessionContextController.run(state)`. When the request goes asynchronous, the turn
  ends inside `Contexts.snapshot()`, and every later turn of the request (`AsyncContext.start`, a completion, a
  `Future`'s callback) runs inside that snapshot; the turn in which the request ends deactivates the controller.
* An HTTP session's state is begun with `begin(id)` when the session is created and invalidated with it.
* The first turn runs inside an *empty snapshot*, one taken where no context is active: its `run` unbinds whatever is
  bound and restores it afterwards, so that a context activated in the turn does not stay bound when the request
  continues asynchronously.

`cdiValidate` passes for the deployment (4 beans, 0 problems). The log is identical on HotSpot, in the native image
and on Node.js linked to JavaScript; WebAssembly adds the three direct-style scenarios.

| Scenario | Targets | Result |
|---|---|---|
| `exp6-servlets` | all four | A servlet created through `Unmanaged` on its first request, with an application-, a request- and a session-scoped bean injected; a new request bean per request, destroyed at its end; the session's cart across two requests; `@PreDestroy` of the servlet, the cart and the session context at undeploy. A session created in the request itself: the cart is `ContextNotActiveException` (XR-S2, below) |
| `exp5-contract-c` | all four | Three asynchronous requests of one session, interleaved: A completed by `AsyncContext.start`, B by plain code on another execution inside a snapshot, C by a `Future` on `Contexts.propagating`. Each sees its own request bean and tag; between the turns no request context is active; each bean is destroyed once, when its request ends; the session's cart has all six entries |
| `exp5-jvm-threads` | HotSpot, native image | 30 asynchronous requests on the JVM's engine at once, completed on a pool of four platform threads by all three ways: each saw its own bean, none leaked onto a pool thread outside its snapshot, each bean destroyed exactly once, every request ended on its connection's virtual thread |
| `exp5-session-ends-during-async` | all four | XR-S2: R1 goes asynchronous in a session; R2 invalidates the session; the cart is destroyed while R1 is still open, and R1's later `cart.add` gives `ContextNotActiveException` |
| `exp5-session-created-in-request` | all four | XR-S2: a request that creates the session cannot use a session-scoped bean in the rest of that request; the next request can |
| `exp5-jspi-unprotected` | WebAssembly | R-S3 reproduced: A sets its bean's tag and suspends in its read; B does the same; A resumes and reads tag `B` from B's bean; B resumes with no request context at all; neither bean is ever destroyed; B's deactivation fails; afterwards A's dead context is left bound outside any request |
| `exp5-jspi-way2` | WebAssembly | The same requests with the suspension primitive wrapped in the empty snapshot: each sees its own bean and tag after its suspension, each bean is destroyed when its request ends, nothing is bound afterwards |
| `exp5-jspi-way1-als` | WebAssembly | Node's `AsyncLocalStorage` around two JSPI turns that resume in the other order: each turn sees its own store after its suspension; the caller sees none. Entered with `enterWith` inside the turn instead, the store leaks to the caller until the caller's turn ends |

**A finding about the end of a request.** `AsyncContext.complete()` called outside the request's own execution
(a pool thread, plain code) does not end the request there: the container hands the end to the exchange's execution
as a turn of the request, where the request's contexts are bound and its controller deactivates. On the JVM's engine
every later turn of an exchange, `AsyncContext.start`'s body included, runs on the connection's virtual thread, which
is idle while the request is asynchronous. So a request context is activated and destroyed on the same thread, as
CDI's controller documents ("meant for use on one thread"), and the question XR-S2 asked about the request context
does not arise. This replaces "a new virtual thread" for `AsyncContext.start` in 7.5 and 10.2.

## 4. The assumptions

| Id | Assumption | Verdict | Evidence |
|---|---|---|---|
| A-S1 | A blocking engine on virtual threads is within B-S1 against Undertow | **Verified.** 0.74 of Undertow's core, 0.96 of its servlet path, better p99 | E-S6 |
| A-S2 | Virtual threads, `ServerSocket` and `SSLSocket` work in a native image with `--exact-reachability-metadata` and no metadata file | **Verified.** Experiments 1, 2 and 5 run in native images: 5,000 requests on virtual threads, TLSv1.3 with ALPN, CDI over 30 concurrent virtual-thread clients | E-S5, E-S6, E-S9 |
| A-S3 | The WebAssembly backend with JSPI runs the container, Reflection's registry and CDI on Node.js 26, with `js.await` below a servlet's blocking read | **Verified**, with the two findings of 3.4 | E-S8, E-S9 |
| A-S4 | Request-bound state can follow a JSPI suspension, by one of the ways of 7.4 | **Verified** for way 2 with CDI as built, and for the platform's half of way 1; way 3 is not needed | E-S9 |
| A-S5 | `Contexts.snapshot` and the controllers as built carry an asynchronous request that ends on another execution | **Verified** for the request context, given the rule of 3.5 that a request ends in a turn of its own execution. **Refuted** for the session context: XR-S2 is a precondition there | E-S9 |
| A-S6 | The Java library types of 11.1 link on Scala.js; `java.security.Principal` does not exist there | **Verified**, and `java.util.Locale` does not exist there either | E-S5 |
| A-S7 | `node:http` exposes backpressure both ways, `100-continue`, upgrade with the raw socket, per-request timeouts | **Verified** | E-S7, E-S8 |
| A-S10 | Every (k) holds against Undertow's sources and the specification | **Verified**, six details corrected | E-S4 |

## 5. Requirements on CDI

### XR-S1: request-bound state across a suspension (narrowed)

**Reproduction.** `exp5-jspi-unprotected`: two requests whose turns suspend and resume out of order on the
WebAssembly backend. The first reads the second's request bean; the second finds no context; no bean is destroyed;
a dead context stays bound.

**What S0 found.** CDI's API as built is enough for the container's own suspensions. Way 2 of 7.4 needs no change in
CDI: the container's one suspension primitive runs every `js.await` inside an empty snapshot (`exp5-jspi-way2`):

```scala
final class SavingDirectStyle(underlying: DirectStyle, none: Contexts.Snapshot) extends DirectStyle:
  def await[T](promise: js.Promise[T]): T = none.run(underlying.await(promise))   // none: taken where nothing is active
```

What remains is small and additive:

1. **A name for the empty snapshot.** That an empty snapshot unbinds and restores follows from `Snapshot.run`'s
   contract ("restores the thread's previous context state"), but nothing documents it as the way to suspend. Proposed:
   `Contexts.unbound[T](body: => T): T`, "runs `body` with no context active on the calling thread and restores the
   previous state", with a test in CDI's suite. Until it exists, the web module takes the empty snapshot at start-up.
2. **Suspensions outside the container's primitive.** Way 2 protects only the awaits that go through the shared
   primitive. A sibling that calls `js.await` itself (the ORM's direct style, ORM 10.1) would leak again. Either the
   family shares one primitive (this project's `DirectStyle` seam, in `scala-ee-http`), or CDI's Scala.js seam can be
   backed by `AsyncLocalStorage` (way 1), which covers every suspension as long as each turn is entered with `run`
   (`exp5-jspi-way1-als`); `enterWith` must not be used. Recommended: the shared primitive for 1.0; way 1 if a
   sibling needs to suspend on its own.

### XR-S2: the session context over an asynchronous request (rewritten)

The request half is **withdrawn**: the request context needs no SPI of its own, given that the container ends every
request in a turn of its own execution (3.5, `exp5-contract-c`, `exp5-jvm-threads`). The session half is written as
two requests with reproductions:

1. **A running request of a session is the request, not one `run` block of it.** `SessionContextController.invalidate`
   waits for the requests of the session that are inside `run`. An asynchronous request between its turns is not, so
   the session's beans are destroyed while the request is still open, and its later turn fails
   (`exp5-session-ends-during-async`). Proposed: a handle for a request of a session, for example
   `enter(state): SessionRequest` and `SessionRequest.leave()`, with `run` binding it per turn; destruction waits for
   the last handle to leave. Weld defers the destruction of an invalidated session's context to the end of the
   request that invalidated it (k: Weld's sources were not re-read for this report); for other requests of the
   session the proposal is stricter than Weld.
2. **A session begun inside a request becomes active for the rest of that request.** Today the web module can only
   run a whole turn inside `run(state)`; a session created by `request.getSession()` in the middle of `service` has no
   active context until the next request (`exp6-servlets`, `exp5-session-created-in-request`). Weld Servlet binds a
   lazy session bean store to the request, which creates the HTTP session on first use of a session-scoped bean (k).
   Proposed: `SessionContextController.attach(state)`, binding a just-begun session to the active request context for
   the rest of the request, or a lazily created session as Weld's.

Both are additive and needed by S5 only (`scala-ee-servlet-cdi`). A login that stores the user in a session-scoped
bean, in the request that creates the session, needs the second.

## 6. B-S5: direct style on WebAssembly

The same 13-byte response on the WebAssembly backend, three ways (`evidence/exp4/bench-direct-run2.md`, a quiet
machine; run 1 was taken while the machine was busy and is kept as it was, not used):

| | 64 connections, req/s | p50 | p99 | 4 connections, req/s | p50 |
|---|---|---|---|---|---|
| Contract B, no turn of its own (experiment 3's servlet) | 41,338 | 1,511 µs | 1,958 µs | 42,510 | 89 µs |
| Contract A, a `js.async` turn per request, never suspending | 36,259 | 1,713 µs | 2,552 µs | 37,689 | 101 µs |
| Contract A, one suspension per request | 35,583 | 1,747 µs | 2,586 µs | 36,722 | 104 µs |

A second round at 64 connections gave the same within 2 %. The turn costs 12 % of throughput and 12 µs at the median;
a suspension adds 2 % and 3 µs. Uploads on one kept-alive connection, read whole by the receiver (contract B) or in
blocking style (contract A, one suspension per chunk not yet arrived):

| Body | Receiver | Blocking reads |
|---|---|---|
| 1 kB × 4000 | 62 µs | 110 µs |
| 100 kB × 1000 | 551 µs | 533 µs |
| 10 MB × 30 | 156 ms | 174 ms |

Direct style costs little beyond the turn, and nothing measurable for large bodies; for small ones the price is one
suspension for a body that arrives after the head. B-S5 recommends direct style where a servlet needs it on the
WebAssembly backend (streaming, a blocking client of the ORM), and keeps contract B as the default for synchronous
servlets on Node.js, as decided with Q-S1.

## 7. Kill criteria

| Kill criterion | Reached? |
|---|---|
| Virtual threads or TLS sockets do not work in the native image | No (A-S2) |
| The JVM prototype is more than three times slower than Undertow, unexplained | No: 0.74 and 0.96 (B-S1) |
| `node:http` cannot give the seam backpressure or upgrade | No (A-S7) |
| The family's stack does not link on the WebAssembly backend | No: CDI's and Reflection's programs and the container with CDI run there (A-S3) |

## 8. Evidence

| Id | What | Where |
|---|---|---|
| E-S4 | The survey: Undertow's sources, the specification, the application's handlers and servlets | `docs/MATERIAL.md` |
| E-S5 | Experiment 1: the four logs, the summary, the native image's build log | `docs/s0/evidence/exp1/` |
| E-S6 | Experiment 2: the logs on HotSpot and in the native image, the corpus, B-S1 | `docs/s0/evidence/exp2/` |
| E-S7 | Experiment 3: the logs on JavaScript and WebAssembly, the corpus with Node, B-S3 (two runs), the copies | `docs/s0/evidence/exp3/` |
| E-S8 | Experiment 4: the log on WebAssembly, the siblings' programs (summary and the compared lines), B-S5 (two runs) | `docs/s0/evidence/exp4/` |
| E-S9 | Experiments 5 and 6: the four logs, the summary, `cdiReport` of the deployment | `docs/s0/evidence/exp5-6/` |
| E-S10 | This report | `docs/s0/report.md` |

The golden files the logs are compared with are in `s0/exp*/golden`, reviewed by hand when written.

## 9. How to reproduce

From `s0/`, in PowerShell (sbt's thin client needs it). `SCALA_EE_UPDATE_GOLDEN=1` writes missing golden files;
`SCALA_EE_SKIP_NATIVE_IMAGE=1` skips the native images; run `sbt shutdown` after changing either.

| Command | What it runs | Time |
|---|---|---|
| `sbt exp1Check` | Experiment 1 on four targets | about 1 min with the native image |
| `sbt exp2Check` | Experiment 2 on HotSpot and in a native image | about 1 min |
| `sbt "exp2Bench/runMain com.anjunar.scalaee.servlet.s0.bench.BenchMain corpus <out.md>"`, `bench <out.md>` | The corpus and B-S1 | 3 min for B-S1 |
| `sbt exp3Check` | Experiment 3 on Node.js, JavaScript and WebAssembly | about 1 min (its timeouts wait) |
| `sbt exp4Check`, `sbt exp4Siblings` | Experiment 4 and the siblings' programs on WebAssembly | about 1 min |
| `sbt exp56Check` | Experiments 5 and 6 on four targets | about 1 min with the native image |

The benchmarks need the programs linked with `fullLinkJS` (`exp3/fullLinkJS`, `exp3Wasm/fullLinkJS`,
`exp4/fullLinkJS`) and take the paths of their `main.js` or `main.mjs` as arguments (`BenchMain` prints its usage).

## 10. Not done, and what S1 inherits

* Reading a large body whole on Node.js: the receiver's path per chunk, not the copy, costs most of the 134 ms for
  10 MB (3.3). S1 profiles it and sets B-S3's budget.
* The core's head checks after Node's parser (3.3), so that the engines differ only where `node:http` decides first.
* Scala.js 1.23's crash on `js.async` with a by-name parameter (3.4) is worth a report upstream; S0 works around it.
* The JVM's engine closes the connection after a request with `Expect: 100-continue` whose body arrived with the
  head (no `100` was sent, which RFC 9110 permits); it could keep it open once the body has been read whole. S1.
* The corpus is a corpus, not a fuzzer; fuzzing stays in S6.
* B-S1 was measured with server and load generator on one machine; S6 repeats it on two.
* Property's rule for suspensions (XR-S3) was not exercised: S0 did not use Property.
* HTTP/2, WebSocket, sessions in the core (Q-S15) and the REST spike were out of S0's scope.
