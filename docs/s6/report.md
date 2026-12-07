# Scala EE Servlet — Report of S6: TLS, graceful shutdown, compression, the proxy handler, hardening, the comparison with Undertow

| | |
|---|---|
| Date | 2026-12-07 |
| Phase | S6 (`ARCHITECTURE.md` 18.2), started on the coordinator's relay of the owner's "alles außer das orm" ("Weiter mit S6 … ohne dass er jeden Schritt einzeln freigeben muss"); the owner has not confirmed S6 in his own words in this thread |
| Result | **All acceptance criteria met.** TLS on both engines with the same answers on the JVM and on Node.js with both backends; compression, the proxy handler and graceful shutdown built, their scenarios identical on four targets; 20,000 fuzzed requests without a finding after two defects they found were fixed; the comparison with Undertow written, its 42 differing cases of 124 all listed and accepted; B-S1 met (0.74 of Undertow's core, 0.95 of its servlet path, p99 better in both); B-S6 measured, 4 KiB of heap per idle connection after a third fix, against Undertow's 2 KiB. The parser's review by a second person, which 14 asks for before the engine faces the internet without a proxy, is not done |
| Code | New in the core: `TlsConfiguration`, `JvmTls`, `BodyTransform`, `handlers/ServerHandlers.scala` (`EncodingHandler`, `ProxyPeerAddressHandler`, `GracefulShutdownHandler`), the platforms' gzip (`Compressor`). Changed: both engines (TLS listeners; on the JVM two defects of the body readers fixed and idle buffers given up), the exchange (the response transform). New in the tests: three conformance scenarios, the TLS check with its client and key material, the fuzzer, Undertow's wire server, B-S6 |
| Evidence | `docs/s6/evidence/`; the golden files of `http-tests/golden/` and `http-tests/tls/`; `http-tests/undertow/differences.txt` |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25); Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0 with JSPI; Node.js v26.4.0; Undertow 2.4.3.Final |
| Commits | Committed locally on the owner's "ja, lokal committen" (2026-12-07). Nothing is pushed |

## 1. What was built

**TLS on both engines** (5.5, 6.2, 6.3). `HttpServer.builder.addHttpsListener(port, host, tls)` with a platform-neutral `TlsConfiguration.pem(chain, key)`; on the JVM also `JvmTls.configuration(sslContext)`. The JVM's engine listens on an `SSLServerSocket` (PKCS#8 keys of RSA, EC, Ed25519 and Ed448; ALPN `http/1.1`); Node's on `node:https` with the same PEM text. `requestScheme` is `https` and `isSecure` true on such a listener. The material in `http-tests/tls/` is a self-signed test certificate for `localhost`, made for the check and for nothing else.

**Compression** (5.4). `EncodingHandler(next, minimumSize = 256, compressible = textual)` compresses with gzip through the platform's deflater, `java.util.zip` on the JVM and `node:zlib` on Node.js, when the client accepts gzip, the status has a body, no `Content-Encoding` is set, the type is compressible and a declared length is at least the minimum. It adds `Vary: Accept-Encoding` to every compressible response and makes a strong `ETag` weak. It works through a new seam of the exchange, `setResponseTransform(BodyTransform)`: decided at the commit, after the commit listeners; a transformed response is chunked; every part of the body, a `Resource` included, passes through it, under the sender, the blocking streams and the container alike. On Node.js each part is one gzip member (Node has no synchronous deflate stream that flushes), which every gzip reader accepts.

**The proxy handler** (5.4, 14). `ProxyPeerAddressHandler(next, trusted)` reads `Forwarded` (RFC 7239), else `X-Forwarded-For`, `-Proto`, `-Host` and `-Port`, into `sourceAddress`, `requestScheme` and `Host`, only when the connection's peer is trusted (`ProxyPeerAddressHandler.trusting("10.0.0.1", …)`). Of a list the last element counts, the one the trusted proxy appended; `unknown`, obfuscated names, bad ports and schemes other than http and https change nothing.

**Graceful shutdown** (5.4, 5.5). `GracefulShutdownHandler(next)`: after `shutdown()` a new exchange gets 503 with `Connection: close`; `awaitShutdown` is a `Future` that completes when the exchanges running at the shutdown have ended; `start()` opens it again.

**Hardening** (14, R-S1). `fuzzCheck`: 20,000 requests mutated from 14 valid ones (bit flips, inserted and deleted bytes, duplicated ranges, truncation, splices, long runs, repeated headers, tokens such as `Transfer-Encoding: chunked`, bare CR and LF, NUL, huge numbers), each over its own loopback connection to the JVM's engine in the fuzzer's process; half of the clients half-close after the request, so that the engine meets the end of the stream wherever the request stops, the other half wait for the engine to close. Seeded and reproducible; a failing input is written to `target/s6/fuzz/failures/`.

**The comparison with Undertow** (`docs/differences-from-undertow.md`). Part 1 sets the API side by side; part 2 is `undertowCheck`, which sends the wire client's 124 cases to Undertow's core serving the same routes and requires every difference to be listed with its verdict in `http-tests/undertow/differences.txt`.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| TLS on both engines | **Met.** The wire server over TLS on the JVM's engine and on Node's, linked to JavaScript and to WebAssembly, against a JVM client that trusts only the test certificate: 15 cases (handshake TLSv1.3 with ALPN `http/1.1`, keep-alive, uploads, chunked both ways, 200 kB, upgrade, 400, plain HTTP to the TLS port, an untrusting client, gzip over TLS), the same answers on all three | `http-tests/tls/jvm.log`, `node.log`; `evidence/tls-summary.txt` |
| Graceful shutdown, compression, the proxy handler | **Met.** Three conformance scenarios (`encoding-handler`, `proxy-peer-address`, `graceful-shutdown`), identical on HotSpot and on Node.js linked to JavaScript and to WebAssembly; compression decoded on each platform | `http-tests/golden/`; `evidence/conformance-summary.txt` |
| Fuzzing the JVM's parser | **Met.** 20,000 cases: no 500, no status the parser does not give, no connection left open, no exception but the refusals; the engine answers and has closed every connection afterwards. Two defects found on the way and fixed (5) | `evidence/fuzz-summary.txt` |
| The comparison with Undertow; every difference recorded and either accepted or fixed | **Met.** 42 of 124 cases differ, each listed: 41 accepted, 1 a difference of the routes; none needed a fix | `docs/differences-from-undertow.md`; `evidence/undertow-summary.txt` |
| B-S1 | **Met.** The core 0.74 of Undertow's core (300,582 against 403,695 req/s at 64 connections), p99 562 against 944 µs; the servlet path 0.95 of Undertow's servlet module (300,134 against 316,894), p99 588 against 1,767 µs | `evidence/b-s1.md`, `evidence/b-s1-servlet.md` |
| B-S6 | **Measured** (Information): 10,000 idle kept-alive connections cost 4.0 KiB of heap each on the JVM's engine, 2.0 KiB on Undertow's core; 35.4 KiB before S6 gave idle connections' buffers up | `evidence/b-s6.md`, `evidence/b-s6-before.md` |

## 3. How to reproduce

```
sbt "conformanceCheck; wireCheck; tlsCheck; undertowCheck; fuzzCheck; forbiddenApiCheck; sourceScan"
sbt "servletConformanceCheck; servletWireCheck; servletCdiConformanceCheck; servletCdiValidateCheck"
sbt "benchCheck; idleBenchCheck"
```

`SCALA_EE_SKIP_NATIVE_IMAGE=1` leaves out the native images. The benchmarks want a quiet machine. On Windows the fuzzer opens at most 110 connections a second: a closed loopback connection stays in TIME_WAIT for two minutes on either side, and the first runs used up the 16,384 ephemeral ports.

## 4. The benchmarks

All on the one machine of every earlier phase (28 processors, Windows 11), the load generator on it, judged on the first round.

| | Ours | Undertow 2.4.3 | Ratio or verdict |
|---|---|---|---|
| B-S1, the core, 64 connections | 300,582 req/s, p99 562 µs | 403,695 req/s, p99 944 µs | 0.74 (budget 0.70), p99 better |
| B-S1, the servlet path, 64 connections | 300,134 req/s, p99 588 µs | 316,894 req/s, p99 1,767 µs | 0.95 (budget 0.90), p99 better |
| B-S3, the core on Node.js | 0.82 of `node:http` on JavaScript, 0.76 on WebAssembly | | within; a 10 MB body −0.8 ms and 30.4 ms above the bare handler (budgets 15 and 60) |
| B-S6, heap per idle connection, 10,000 connections | 4.0 KiB (35.4 KiB before the fix) | 2.0 KiB | Information |
| B-S6, working set per idle connection | 43.1 KiB (67.2 before) | 2.1 KiB | Information: mostly heap pages touched while the connections opened, which the JVM keeps |

S1 measured 0.72 of the core and S2 0.92 and 0.95 of the servlet path; TLS, the transform and the idle buffers cost nothing measurable. A first run of `benchCheck` the same hour is not counted: Undertow's first round lost 63 of 64 connections to ports still in TIME_WAIT after B-S6 (`evidence/b-s1-disturbed-run.md`); its second round, undisturbed, gave 0.72. B-S6 opens all 10,000 connections and, after five idle seconds, gets an answer again on a thousand of them, the path that takes the buffers back.

## 5. Defects found and fixed

* **A chunked body cut off inside a chunk-size line or its trailer answered 500** (fuzzing): the line reader's `EOFException` reached the receiver's error callback as a failure of the server. It is 400 now, as the rest of the chunked decoder's ends.
* **A body read that timed out answered 500** (fuzzing): `SocketTimeoutException` from the body's `BodyTimeout`. It is 408 now, with the connection closed.
* **An idle kept-alive connection held 32 KiB of buffers** (B-S6): the connection's input and output buffers are given up after a second without a request and allocated again by the next request's first byte. 35.4 KiB of heap per idle connection became 4.0 KiB; under load nothing changes (B-S1).

## 6. Deviations and choices

* **`BodyTransform`** is new public API of the core (5.1 said "handlers that wrap the sender"): wrapping the sender would miss the blocking streams and the container's output, which write past it. Three calls, decided at the commit.
* **Node's gzip is multi-member**: one member per part, because `node:zlib` has no synchronous stream to flush; a reader of RFC 1952 reads all members. On the JVM one member with a sync flush per part.
* **`ProxyPeerAddressHandler` believes the last element**, where Undertow's takes the first: behind a proxy that appends, the first is the client's to write.
* **The engine sends `100 Continue` and refuses what Undertow accepts**, as before; part 2 of the comparison lists each case.
* **The fuzzer runs against the JVM's engine only**, as 18.2 says: Node's parser is llhttp, fuzzed by its own project; the core's head checks after it are shared code that the conformance program covers.

## 7. What S6 did not do

* B-S1 "on two machines" (15.2): there is one machine; the run here is the fourth on it.
* TLS beyond the listener: no client certificates, no SNI with several certificates, no reloading of keys.
* `deflate` and `br` in `EncodingHandler`; compression of requests.
* A native image of the TLS check and of the fuzzer: S0 showed `SSLSocket` in a native image (A-S2); the conformance program with the new scenarios is built there by `conformanceCheck`.

## 8. What S6 leaves

* 1.0 of the core and the container is complete in scope; what is open is the owner's (Q-S5 to Q-S7, Q-S9 to Q-S14), XR-S2 in CDI and RR-S1 in Reflection.
* Of the three conditions 14 sets before the JVM's engine faces the internet without a proxy, the comparison with Undertow and the fuzzing are done; **the review of the parser by someone other than its author is not**, so the documented way stays behind a proxy.
