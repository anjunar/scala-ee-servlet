# Scala EE HTTP and Undertow: the differences

| | |
|---|---|
| Date | 2026-12-07 |
| Phase | S6 (`ARCHITECTURE.md` 18.2): "the comparison with Undertow and `docs/differences-from-undertow.md`" |
| Compared | `scala-ee-http` as built through S6, its JVM engine and its Node.js engine, against Undertow 2.4.3.Final's core (`undertow-core`) |
| How | Part 1 by reading: the API as built against Undertow's (`ARCHITECTURE.md` 5, 6, 14). Part 2 by measurement: the wire client of `http-tests` (26 wire tests and the 98 requests of the malformed-request corpus) sent to Undertow's core serving the same routes (`http-bench/…/UndertowWireServer.scala`), every answer compared with the JVM engine's golden line (`undertowCheck`, `http-tests/undertow/differences.txt`) |
| Rule | Every difference is recorded and either accepted, with its reason, or fixed (18.2, S6's acceptance). Nothing below is open |

This document is for someone who knows Undertow and moves a program to `scala-ee-http`, and for whoever judges whether the engine may face the internet without a proxy in front (14). Undertow's names are given as Undertow writes them.

## 1. The API

### 1.1 What is the same

The shape is Undertow's on purpose (K19, 5): an `HttpHandler` with `handleRequest(exchange)`, an `HttpServerExchange` with the request's parts, a `HeaderMap`, a `Receiver` and a `Sender`, `dispatch`, `endExchange`, commit and completion listeners, attachments, `PathHandler`, `RoutingHandler`, `ResourceHandler`, `RedirectHandler`, `ResponseCodeHandler`, sessions in the core with a `SessionManager`, an `InMemorySessionManager` and a session handler, and a server built with `HttpServer.builder` with listeners, a root handler and options. The rule that an exchange ends when its handler returns unless it was dispatched is Undertow's (5.1, rule 1).

### 1.2 What differs, by design

| Undertow | Scala EE HTTP | Why |
|---|---|---|
| XNIO underneath: I/O threads, a worker pool, channels, conduits, pooled buffers | An engine per platform: a virtual thread per connection on the JVM, `node:http` on Node.js, an in-memory engine for tests (6) | Virtual threads make a blocking engine as fast within the budgets (B-S1); Node.js brings its own loop. Nothing of XNIO is exposed |
| `getIoThread`, `isInIoThread`, `dispatch(executor, runnable)` | `execute(body)` and `executionContext`: the way back onto the exchange's execution (5.1, 7.5). `dispatch(handler)` is Undertow's dispatch of an `HttpHandler`: the exchange ends when the handler returns unless it dispatched again; Undertow's dispatch of a `Runnable`, which leaves the exchange open, is `dispatch { e => e.dispatch(); task }` (S7's pilot, the guide 9) | One rule on every platform: an exchange belongs to one execution at a time |
| `dispatch()` without arguments deprecated | Kept | The core owns the race between a completion elsewhere and the handler's return (5.1) |
| `getRequestChannel`, `getResponseChannel`, `addRequestWrapper`, `addResponseWrapper` | None. A response body transformation is a `BodyTransform` set with `setResponseTransform` (S6), which `EncodingHandler` uses | Conduits expose XNIO. The transform is three calls (`begin`, `part`, `end`) and works on every engine |
| Bodies as `ByteBuffer` and `String` | `Array[Byte]` and `String`, and `Resource` for files | One body type on every platform (5.3) |
| `HttpString` header names | Plain `String`s, compared without case | Decoding bytes is the engine's business (5.2) |
| A header set after the response started is dropped silently | `IllegalStateException` | A lost header is a bug that should be seen (5.1, rule 3; K15) |
| `start()` binds and returns nothing; `stop()` returns nothing | `start(): Future[Seq[ListenerInfo]]`, `stop(): Future[Unit]` | Binding is asynchronous on Node.js (5.5) |
| `UndertowOptions` with many keys | `ServerOptions`: entity size, line and header limits, chunk and trailer limits, idle, head, body, request and shutdown timeouts, drain, direct style, an encoded slash, a half-close | Only what the engines implement; every option has a default (14) |
| No request timeout in the core (an exchange nobody ends stays open until the connection's timeouts) | `ServerOptions.RequestTimeout`: an exchange nobody ends is answered 503 after it (5.1, rule 2) | A forgotten exchange must not hold a connection for ever |
| `SessionConfig` by cookie, path parameter or TLS session; `rewriteUrl` | The cookie only; `HttpOnly` and `SameSite=Lax` by default | Path parameters leak ids; TLS sessions are gone with TLS 1.3 (5.6, 9.2) |
| Sessions expire by a timer per session | Checked when a request names a session, and by a sweep every few seconds; a cap on their number | No timer per session; the cap bounds memory (9.3) |
| Predicates and their text language, exchange attributes, access logs with a format language, the reverse proxy, rate limiting, the many handlers of `io.undertow.server.handlers` | Not built | Each is a handler a program writes in a few lines (5.4, N-S6) |
| HTTP/2, AJP, `mod_cluster` | Not built | HTTP/1.1 and TLS on both engines (Q-S5, N-S6) |
| `GracefulShutdownHandler`: `shutdown()`, `start()`, `awaitShutdown()` and `awaitShutdown(millis)` blocking, `addShutdownListener` | `shutdown()`, `start()`, `awaitShutdown: Future[Unit]`, `activeExchanges`; the refusal is 503 with `Connection: close` | No blocking on Node.js; a `Future` serves as the listener |
| `ProxyPeerAddressHandler` believes `X-Forwarded-*` from every peer and takes the **first** element of `X-Forwarded-For` (read in its class file); `ForwardedHandler` separately for RFC 7239 | One `ProxyPeerAddressHandler` for `Forwarded` and `X-Forwarded-*`, believing only the peers its predicate names; of a list the **last** element counts, the one the trusted proxy appended | The first element is whatever the client wrote; behind a proxy that appends, Undertow's handler lets a client choose its own address (14) |
| `EncodingHandler` with content-encoding providers and predicates; `gzip` and `deflate` | `EncodingHandler(next, minimumSize, compressible)`: gzip only, by content type and declared size; `Vary: Accept-Encoding` on every compressible response; a strong `ETag` of a compressed response made weak | Gzip is what every client accepts; the rest is what a correct cache needs |
| TLS through `SSLContext` (and OpenSSL with wildfly-openssl) | `TlsConfiguration.pem(chain, key)` on both engines, or the JVM's `SSLContext` through `JvmTls.configuration` (S6) | One platform-neutral form; PEM is what Node.js takes |
| `UndertowOptions.ALLOW_ENCODED_SLASH`: `%2F` kept encoded in the path by default, decoded into a separator when true | `ServerOptions.AllowEncodedSlash` (S7, XR-RS1 point 5): refused with 400 by default; when true let through and kept encoded, `%` written `%25` | Servlet 6.1 3.5.2 refuses it by default; an encoded slash never becomes a separator, so a path cannot hide a segment. "On" is Undertow's default |
| A client that half-closes after its request is answered | `ServerOptions.AllowHalfOpen` (S7, XR-RS1 point 6): by default such a client counts as gone, an open exchange is aborted and a waiting request hears `onError`; when true it is answered, as by Undertow | Node's `node:http` does the same by default, and it is how the JVM's engine sees early that a client left (draft 0.12) |

### 1.3 What differs on the wire, by design

These are rules of `ARCHITECTURE.md` 14 that Undertow does not have; part 2 shows each of them in a case.

* The JVM's engine is **stricter** than Undertow's parser: it refuses what RFC 9112 forbids or lets a recipient refuse, where Undertow accepts and normalises (S0 measured 17 such requests, E-S6).
* An exchange nobody ends is answered **503** after the request timeout; Undertow leaves it open.
* Every refusal **closes** the connection (`Connection: close`), so that nothing a client sent after a request the server did not understand is read as a request.

## 2. On the wire

`sbt undertowCheck` starts Undertow 2.4.3's core with the wire server's routes written in Undertow's API (`UndertowWireServer`: Undertow's defaults, with the entity limit, the idle timeout and the parse timeout set as the wire server sets them), sends it the wire client's 126 cases and compares each answer with the JVM engine's golden line (`http-tests/wire/jvm.log`). The order of header fields is not compared. Every case that differs must be listed in `http-tests/undertow/differences.txt` with its verdict; a listed case that no longer differs fails the check as well.

**Result (2026-12-07; again on 2026-12-08 with S7's two cases of `block`): 43 of 126 cases differ, all 43 listed; 41 accepted, 2 differences of the routes; none fixed, because none showed the engine wrong.** 83 cases are answered alike, the valid requests and the wire tests among them, and S7's `block-waits-for-a-later-completion`.

| Group | Cases | What the engine does | What Undertow does |
|---|---|---|---|
| Transfer codings | 6: `te-unknown`, `te-xchunked`, `te-identity`, `te-chunked-then-gzip`, `te-gzip-then-chunked`, `te-in-http-1.0` | Refuses with 400 or 501 and closes (RFC 9112 6.1, 6.3) | Serves five with an empty body, waits on one. A body read as empty that a proxy read as chunked is the shape of request smuggling |
| Chunked framing | 9: `chunk-size-negative`, `-not-hex`, `-overflow`, `-trailing-space`, `chunk-data-without-crlf`, `chunk-lines-with-bare-lf`, `chunk-extension-10k`, `chunk-extension-control`, `end-inside-a-chunk` | 400 and close | Accepts four; closes without an answer on four; waits on one |
| Paths | 5: `path-leaves-root`, `-encoded`, `path-encoded-nul`, `path-encoded-slash`, `dot-segment-inside-root` | Refuses a path that leaves the root, an encoded NUL or slash (the slash by default: `AllowEncodedSlash` lets it through kept encoded, as Undertow keeps it); removes dot segments before routing | Passes `/../etc/passwd` and `/a/../b` to the handler as the path |
| Limits | 4: `request-line-20k`, `header-value-70k`, `headers-300`, `chunk-extension-10k` (above) | 414 and 431 at the limits of 14 | Accepts larger heads; 400 for many headers |
| Versions and forms | 5: `version-0.9`, `version-2.0`, `target-authority-form`, `absolute-form`, `absolute-form-other-host` | 505 for versions it does not speak; refuses the authority form; gives the path of an absolute-form target | Answers HTTP/0.9; 400 for 2.0; serves `CONNECT a:443`; gives the absolute target as the URI and refuses a differing `Host` |
| Head syntax | 3: `header-obs-fold`, `expect-unknown`, `one-empty-line-first` | Refuses folding and unknown expectations; ignores an empty line first (RFC 9112 2.2) | Joins folded lines; ignores an unknown expectation; refuses the empty line |
| Bodies and limits | 3: `body-shorter-than-content-length`, `body-limit-declared`, `body-limit-chunked` | 400 for a short body; 413 beyond the entity limit, keeping the connection after draining | 500 for both of the first two; resets the connection on the third |
| `Expect: 100-continue` | 2: `expect-continue`, `expect-100-body-sent-at-once` | Sends 100 when the handler starts reading, also when the body is there already | Sends no 100 in either |
| Policies of 5 and 9 | 5: `request-timeout`, `session`, `static-file`, `static-not-modified`, `static-range` | 503 after the request timeout; `HttpOnly` and `SameSite=Lax` on the session cookie; an `ETag` on files | Leaves the exchange open; a bare cookie; no `ETag`, hence 200 where the engine answers 304 |
| Routes | 2: `handler-fails-after-start`, `block-without-completion` | The part sent, then the failure aborts the response; a blocking wait with no completion ends with the request timeout's 503 (S7) | Undertow's sender had already ended the exchange with the whole body; Undertow has no request timeout, and its route leaves the exchange open rather than hold a worker for ever |

In short: where they differ, the engine refuses what Undertow accepts and normalises, it answers 4xx where Undertow answers 500 or nothing, and it adds the policies the architecture chose. S0 measured the same on the corpus alone (17 malformed requests Undertow accepts, E-S6); the corpus is unchanged, and the count of accepted malformed requests is the same with Undertow's routes in place of S0's single handler.

## 3. Beyond the wire tests

* **Hardening.** Undertow is fifteen years on the internet; the engine is new. S6 sent it 20,000 requests mutated from a corpus of valid ones (`fuzzCheck`, `target/s6/fuzz/summary.txt`): no 500, no status outside the parser's, no connection left open, no exception but the refusals, and the engine answered and had closed every connection afterwards. The first runs found two defects, both fixed: a chunked body cut off inside its last chunk's line or trailer answered 500 instead of 400, and a body read that timed out answered 500 instead of 408.
* **Throughput, latency and memory** against Undertow are B-S1 and B-S6 (15.2, `docs/s6/report.md`).
* **TLS.** Both use the JDK's `SSLEngine`/`SSLSocket` on the JVM; the engine offers `http/1.1` by ALPN. `tlsCheck` shows the same 15 answers over TLS on the JVM and on Node.js.
