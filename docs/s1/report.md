# Scala EE Servlet — Report of S1, the HTTP core `scala-ee-http`

| | |
|---|---|
| Date | 2026-12-06 |
| Phase | S1 (`ARCHITECTURE.md` 18.2), started at the owner's word (his "Alles ja so...", passed on as "Bitte mit S1 beginnen") |
| Result | **Four of the five acceptance criteria met; one budget is met on JavaScript but missed on WebAssembly (below).** The conformance program gives the same 578 lines on HotSpot, in a native image, on Node.js linked to JavaScript and linked to WebAssembly. The wire tests and the malformed-request corpus (124 cases) pass on both engines, and the 7 cases where the engines answer differently are recorded with their reasons. One handler of the application runs as a test. On a quiet machine B-S1 is met (0.72 of Undertow's core, p99 609 µs against 909 µs), and so is B-S3 on JavaScript (0.71 of `node:http`). On WebAssembly the core reaches 0.646, just under the floor of 0.65; that floor is the servlet path's budget, applied here to the core. The receiver for large bodies is fixed: a 10 MB body now costs 6 to 14 ms more than a bare `node:http` handler on JavaScript, where S0 measured 126 ms more. The absolute 50 ms of B-S3 cannot be judged on this machine, because the bare handler alone took 15 to 92 ms between runs. 8.3 states the budget as the cost above that handler instead, which the owner decided (Q-S16), and all runs meet it. |
| Code | `http/` (`scala-ee-http`, about 3,600 lines: 2,440 shared, 670 JVM, 460 Node), `http-tests/` (1,290), `http-bench/` (410), the checks in `project/` (690) |
| Evidence | `docs/s1/evidence/` (conformance, wire, scans, bench runs 2 and 3) |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata`; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0; Node.js v26.4.0; Undertow 2.4.3.Final for the comparison |
| Commits | `8dcf9e7` (architecture and S0) and `8b2cf28` (S1 in progress), both local, on the owner's "committe mal alles"; this report, run 3 of the benchmarks and draft 0.5 are not committed yet |

## 1. What was built

`scala-ee-http`, the core of 4.1 and 5, as one cross-built library that depends only on the Scala library:

* **The exchange** (5.1): request and response, attachments, commit and completion listeners, `dispatch`, `execute` and an `executionContext`, `upgrade`, `endExchange`, the blocking streams of 7.2 where the platform can block, and the engine's `scheduler`. The exchange's state is three atomic flags (`started`, `committing`, `complete`) changed by compare-and-set, so a completion on another thread and the handler's return agree on who ends the exchange. There is no lock.
* **Headers, cookies, dates** (5.2): `HeaderMap` (case-insensitive, in order), `Cookie` with `SameSite`, and the core's own IMF-fixdate formatter and parser, because `java.time` would need a further library on Scala.js. The `Date` of a response is formatted once a second.
* **Receiver and sender** (5.3): the whole body read at once, with 413 before more than `MaxEntitySize` is buffered; partial reads; 100 Continue when the body is first asked for; the sender for whole sends, part sends with a callback, and resources (`send(resource, offset, length)`), which hand a file to the platform.
* **Handlers** (5.4): `PathHandler` (exact and prefix), `RoutingHandler` (templates, 405 with `Allow`), `ResponseCodeHandler`, `RedirectHandler`, and `ResourceHandler` with the conditional requests, one range, `If-Range`, 416, directories and welcome files. Resources come from memory, or from a directory through the platform.
* **Sessions** (5.6, Q-S15): the SPI (`SessionManager`, `Session`, `SessionConfig`, `SessionListener`, `SessionIdGenerator`), `InMemorySessionManager` with expiry and a cap, `CookieSessionConfig`, an id generator of 128 bits from the platform's cryptographic generator, and `SessionHandler` with `Sessions.find` and `getOrCreate`.
* **Limits and timeouts** (14): request line, head size, header count, chunk line, trailer size, entity size, idle, head, body and request timeouts, shutdown timeout and drain.
* **Engines** (6):
  * The in-memory engine, with a manual clock, for the conformance program.
  * The JVM's engine (HTTP/1.1 on `ServerSocket` and a virtual thread per connection), ported from S0 onto the seam.
  * Node's engine on `node:http`. The core's `HeadChecks` and `RequestTarget` run on it after Node's parser, so the two engines refuse the same heads wherever Node exposes what the checks look at.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| The core's conformance programs identical on all targets | **Met.** 30 scenarios, 578 lines, identical on HotSpot, in a native image, on Node.js linked to JavaScript and to WebAssembly; no per-platform golden file | `evidence/conformance/` |
| The wire tests on both engines | **Met.** 26 wire cases (keep-alive, HEAD, HTTP/1.0, chunked both ways, a late answer, the request timeout, failures before and after the start, limits, drain, `Expect`, static files with ranges and 304, sessions, 100 Continue, upgrade); identical on both engines | `evidence/wire/` |
| The malformed-request corpus | **Met.** S0's 98 requests (70 malformed, 28 valid or either) against both engines; the JVM's engine as in S0; JVM and Node differ in 7 cases, each listed with its reason in `http-tests/wire/expected-differences.txt` (all of them Node's parser deciding first, see 4) | `evidence/wire/summary.txt` |
| One of the application's handlers ported as a test | **Met.** `SecurityHeadersHandler` and its `ContentSecurityPolicy` from `anjunar-stack`, the policy copied unchanged, the handler changed only where the API differs (the list is in the file's header); scenario `application-security-headers` | `http-tests/.../SecurityHeadersHandler.scala` |
| B-S1 and B-S3 within budget, the receiver profiled for large bodies | **B-S1 met; B-S3 met on JavaScript, 0.646 against 0.65 on WebAssembly; the receiver fixed** (8) | `evidence/bench/` |

The scans of 4.1, 4.2 and 13 pass as well. The forbidden-API scan covers the shared code's class files: atomics, the concurrent map and `java.io` are allowed, and `internal/jvm` and `Platform` are platform code. The source and dependency scan covers threads, locks, `java.net`, `java.nio.file`, `java.time`, regular expressions and `lazy val` (`evidence/scans/`).

## 3. How to reproduce

From PowerShell, in the repository:

```
sbt "conformanceCheck; wireCheck; forbiddenApiCheck; sourceScan"
sbt benchCheck
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native image (about a minute), and `SCALA_EE_UPDATE_GOLDEN=1` writes missing golden files. Run `sbt shutdown` before changing either, because the sbt server keeps its environment. `benchCheck` takes about seven minutes; `S1_BENCH_WARMUP` and `S1_BENCH_SECONDS` shorten it.

## 4. The engines compared

S0 found Node's parser more lenient on ten requests (E-S7). S1 applies the core's checks after it and closes the gaps where the difference was in the engine, not the parser:

* **Node's refusals framed like the JVM's.** A `clientError` handler answers what Node's parser refuses with the JVM's bytes (`Content-Length: 0`, `Connection: close`; 431 for a head too large, 408 for a timeout); Node's default answer has no `Content-Length`.
* **Missing `Host` and unknown expectations go to the core.** `requireHostHeader` is off and a `checkExpectation` listener is added, so the core's `HeadChecks` refuse a missing `Host` and an unknown `Expect`, framed like the JVM's refusals.
* **Inside a head or a body.** A connection that ends inside a head is closed without an answer on both engines; one that ends inside a body is answered 400 on both.
* **CONNECT** (the authority form) is refused with 400 on both.
* **An abort after the start sends what was written, then closes.** Node uses `destroySoon`, the JVM a FIN, so the client sees the same cut response.
* **100 Continue.** The JVM's engine now sends it when the body is first asked for, even if part of the body has arrived. RFC 9110 lets a server omit it then (Undertow does), but Node sends it, and with the same answer on both the connection stays open.
* **Node's own request timeout is off.** The exchange's `RequestTimeout` is the core's timer on both engines; Node's `requestTimeout` would time the receipt of the request and answer 408 itself. It also refused to start with a head timeout longer than the request timeout.

The 7 differences that remain come from llhttp, which decides before the core sees the request and does not expose the raw request line or chunk extensions: a `Content-Length` in the trailer, `chunked,` with an empty list element, ten empty lines before the request line, a 10 kB chunk extension, a 20 kB request line (431 against 414), two spaces in the request line, and `HTTP/1.2` (Node refuses it; RFC 9110 2.5 allows answering it as 1.1). None of them is a valid request refused for a reason of the core's. The wire client ignores `Date`, Node's `Keep-Alive` hint and the `Connection: keep-alive` Node adds, which says what HTTP/1.1 means without it.

## 5. Defects found and fixed

1. **An aborted exchange did not run its completion listeners.** `fail` after the response started closed the connection and marked the exchange complete, but skipped the listeners. The engines' count of running exchanges, a session's count of running requests and the request timer all hang on those listeners. The wire test found it: Node's server waited for an exchange that never ended before closing on shutdown. Now the listeners run however an exchange ends: ended, aborted or upgraded (`ARCHITECTURE.md` 5.1, rule 1).
2. **One timer per request was B-S1's bottleneck.** The request timeout was armed for every exchange, and the JVM's `ScheduledThreadPoolExecutor` kept cancelled tasks until their deadline. At 130,000 requests per second with a 300 s timeout, that is tens of millions of dead entries in one locked queue. Now the timer is armed only for an exchange still open after its root handler returns, with the time that is left, and cancelled timers leave the queue at once. In the first full run, before this fix, the core reached 0.69 with p99 7.7 ms against Undertow's 1 ms. Run 3, after it, is in 8.
3. **Lines that depended on the console.** The conformance program printed `ä` through the JVM's console encoding. Non-ASCII is now printed as `<hex>`, so the golden files do not depend on the encoding.
4. **Small fixes that the review of the JVM's output found before the golden files were written:**
   * a request with two `Host` headers in a scenario;
   * a blocking exchange whose part sends kept it open;
   * a test of lazy expiry that refreshed the session it tested;
   * `Content-Length: 0` on 304 responses (both engines);
   * a test session-id generator that returned one constant id, which the manager now refuses after 100 repeats instead of looping.
5. **`PathResourceManager` moved** into `internal/jvm`, where the forbidden-API scan treats it as platform code.

## 6. Deviations from the architecture, now recorded in draft 0.5

* `SessionManager.create(exchange, config)` and `find(exchange, config)` take the `SessionConfig`, as Undertow's do, rather than `create(exchange)`.
* Expiry is checked exactly when a request names a session, and by a sweep every five seconds on the engine's scheduler, rather than by a timer wheel. A session with requests still running does not expire.
* `SessionDestroyedReason` has a fourth case, `Evicted`, for the cap.
* The exchange exposes `scheduler` and `executionContext`.
* 5.1 described the exchange's state as changed "under one lock"; it is three atomic flags.

## 7. Sessions

The six session scenarios check:

* creation, with the cookie's attributes and with `Secure` taken from the exchange;
* finding by cookie;
* expiry, both lazy and by the sweep;
* that a session with a request still running does not expire;
* the cap, with eviction of the oldest inactive session or 503;
* id change and invalidation with the cookie cleared;
* listeners with their reasons;
* ids of 32 hex digits.

The wire test `wire/session` runs two requests with the cookie against both engines. The manager is shared code, safe across threads with atomics and a concurrent map; Scala.js provides both.

## 8. Benchmarks

B-S1: the JVM's engine against Undertow's core, a 13-byte response, 64 kept-alive connections, measured on the first round, as in S0. B-S3: Node's engine against a bare `node:http` handler. In both, the load comes from a JVM on the same machine.

| Run | Machine | B-S1 throughput | B-S1 p99 (ours / Undertow) | B-S3 JS | B-S3 Wasm | 10 MB read whole: JS / Wasm / bare |
|---|---|---|---|---|---|---|
| 1 (before fix 2) | loaded (Undertow 182k) | 0.69 | 7,665 / 983 µs | 0.65 | 0.58 | 29.1 / 62.5 / 15.2 ms |
| 2 | loaded (Undertow 180k) | 0.75 | 7,084 / 1,783 µs | 0.67 | 0.62 | 30.1 / 67.2 / 24.4 ms |
| 3 | quiet (Undertow 406k, as in S0) | **0.72** | **609 / 909 µs** | **0.71** | **0.646** | 97.7 / 137.3 / 91.6 ms |

Run 1's files were overwritten; its numbers are copied from the run's output. Runs 2 and 3 are in `evidence/bench/`.

### 8.1 B-S1

**Met in the quiet run:** 0.72 of Undertow's core, with a better p99 (609 against 909 µs); S0's prototype reached 0.74. In runs 1 and 2 the machine was loaded: Undertow itself did less than half of S0's rate. There our p99 stayed several milliseconds high, while Undertow's few I/O threads held theirs. A JFR profile under load shows young GC pauses of about 3 ms, no monitor contention, and the hot spots in header handling: `Ascii.lower`, token checks, string hashing. S6 repeats B-S1 on two machines (15.2), and S2 can trim the header path.

### 8.2 B-S3, throughput

The core reaches 0.71 of `node:http` on JavaScript and 0.646 on WebAssembly. The 0.65 of 15.2 is the budget of the servlet path (S2). S0's prototype core did 0.79 and 0.72 on its smaller path. S1's core does more per request: the core's head checks and request-target parsing after Node's parser, the date, and the session-capable handler chain of the wire server.

Two changes went in: the `Date` is cached by second, and a response whose last write completes its declared length is sent with `res.end(chunk)` in one write. A profile on JavaScript shows a third of the time in `writev`, because Node combines the head with a string body but not with a buffer.

**Next step:** S2 must win the gap back on WebAssembly before the servlet path can meet 0.65 there. Where to look: the header map's lower-casing, the checks repeated after Node's parser, and the copy into a Scala array.

### 8.3 B-S3, large bodies (the receiver profiled)

S0 read a 10 MB body in 134 ms on JavaScript, where a bare handler took 8 ms; the cost was the receiver's work per chunk. S1's receiver asks the engine for the whole body (`readFully`). Node's engine keeps the chunks as Node buffers, joins them once with `Buffer.concat` and copies once into a Scala array. Against a bare handler on the same run, that costs:

| Run | JavaScript, above bare | WebAssembly, above bare |
|---|---|---|
| 1 | 14 ms | 47 ms |
| 2 | 6 ms | 43 ms |
| 3 | 6 ms | 46 ms |

WebAssembly pays the copy across the boundary, which S0 measured at about 36 ms for 10 MB.

The budget's absolute "within 50 ms on JavaScript" depends on the loopback and the load generator more than on the receiver. The bare handler alone took 15, 24 and 92 ms in the three runs. **Proposal:** state the budget as the cost above a bare handler on the same run: at most 15 ms on JavaScript and 60 ms on WebAssembly for 10 MB. This changes a budget of 15.2, so it was the owner's call (Q-S16). **He decided it as proposed the same day** (E-S3), and `benchCheck` now judges it so. All three runs are within it.

## 9. What S1 leaves to S2

* **Win back the core's cost on Node.js**, so that the servlet path meets B-S3's 0.65 on WebAssembly (8.2).
* **Repeat B-S1's tail under load on two machines** (S6). Trim the header path if the tail holds there.
* **Cosmetics in the in-memory engine:** its upgrade event prints `head 101 chunked` and the connection as `open`. The upgrade itself is right on both real engines (`wire/upgrade`).
* **Commit the rest:** this report, run 3 of the benchmarks and draft 0.5 are not committed yet (all code fixes are in `8b2cf28`).
