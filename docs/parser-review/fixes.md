# Scala EE Servlet — The parser review's findings, fixed

| | |
|---|---|
| Date | 2026-12-08 |
| Responds to | `docs/parser-review/report.md` (`bc1c8b6`), findings F-1 to F-11 |
| Decision | The owner approved every fix as the review recommended (2026-12-08, passed on by the project's coordinator). The proxy rule stays in the documentation until F-1 to F-4 are fixed |
| Architecture | Draft 0.15 (`docs/ARCHITECTURE.md` 5.5 and 14) |
| Evidence | E-S19, `docs/evidence/E-S19-parser-review-fixed.txt` |

## 1. Result

All eleven findings are fixed in the core, the container and Node's engine. Each fix but F-5's, which concerns memory, has a wire case or a conformance case that fails on the code the review saw.

| Finding | Fix | Tests |
|---|---|---|
| F-1 (High) | A failed body read fails the body for good and marks the connection not to be kept | 10 core wire cases, 5 container wire cases, fuzzing of two bodies read through the blocking stream |
| F-2 (High) | Empty segments are removed from the decoded path; a `..` that would remove one is refused; `hidden` works on segments | `request-target` scenario, 3 container wire cases, 2 corpus cases, pilot spec |
| F-3 (High on Windows and macOS) | A file is found only under its name as stored, on both engines | new `directory-resources` scenario (18 cases, 4 targets) |
| F-4 (Medium) | Path parameters are removed from the decoded path; a dot or empty segment with parameters is refused | `request-target` scenario, 2 container wire cases of the default servlet, 12 container wire cases with a filter on a sub-path, 3 corpus cases |
| F-5 (Medium) | The receiver's buffer grows with the body, starting at 64 KiB | No test of its own, since it concerns memory; every check that reads bodies passes |
| F-6 (Low) | An absolute-form target's authority must equal `Host`; user info and bad characters are refused | `request-target` and `exchange-request` scenarios, 1 corpus case |
| F-7 (Low) | Encoded control characters and malformed UTF-8 are refused | `request-target` scenario, 2 corpus cases |
| F-8 (Low) | Chunk extensions are bounded to 64 KiB per body on the JVM | 1 corpus case |
| F-9 (Low) | Upgrade only for HTTP/1.1, with the connection option, without content, without `Expect: 100-continue`, to a listed protocol | `upgrade` and `ch2-upgrade` scenarios, 3 wire cases |
| F-10 (Low) | Final statuses are 200 to 599; a response `Content-Length` must be 1 to 18 digits | `headers-final-after-start` scenario |
| F-11 (Info) | `ServerOptions.MaxConnections`; on the JVM the request timeout bounds the body's reading | 2 wire cases |

## 2. The changes

### F-1: a broken body framing closes the connection

- `JvmEngine.scala`: the body stream of an exchange is now a `GuardedInput` around `FixedInput` or `ChunkedInput`. The first read that throws records the failure, calls `bodyFailed`, and rethrows. `bodyFailed` sets `keep = false` before any answer is written, so the answer carries `Connection: close`. Every later read throws the recorded failure without touching the connection.
- `drain` returns false when the body failed, so nothing after the broken framing is read as a request.
- `ChunkedInput` also marks itself broken when it refuses a line (defence in depth, the review's item 5).
- This covers the receiver and the blocking stream, a handler that catches the failure and one that lets it escape, and a servlet reading `getInputStream()`.
- Leading zeros in a chunk size are still refused. With the fix, a front end that reads them differently gets 400 and a closed connection, not a second request.

### F-2 and F-4: the decoded path follows Servlet 6.1 3.5.2

`RequestTarget.decodePath` now works segment by segment:

1. Path parameters, from the first `;` of a segment as sent, are removed (step 4). A dot segment or an empty segment with parameters is refused (step 10): `/a/..;/b`, `/a/.;/b`, `/a/;p/b`.
2. Each segment is decoded as UTF-8 (F-7, below).
3. Dot segments are removed (step 7). A `..` that would remove an empty segment is refused (step 10): `/a//../b`.
4. Empty segments other than the last are removed (step 6): `//a//b/` is `/a/b/`.

`rawPath` and `requestURI` keep the target as sent, so `jsessionid` and JAX-RS's `@MatrixParam` still read the parameters there. An encoded semicolon (`%3B`) is part of a name, not a parameter: `/admin%3Bx/users` decodes to `/admin;x/users`.

`DefaultServlet.hidden` compares the first non-empty segment with `WEB-INF` and `META-INF`, upper-casing ASCII only. `String.toUpperCase` followed the default locale.

**Behaviour change.** `requestPath`, `relativePath`, the servlet path and the path info no longer contain `;params` or empty segments. The pilot's spec for a target starting with `//` now expects the decoded paths without the empty segment (`/other.example/de`); the application also looks at `requestURI`, so it still answers 404 there.

### F-3: resources by their stored names

- JVM (`PathResources.scala`): after the existing checks, `toRealPath(NOFOLLOW_LINKS)` gives the names as stored. Relative to the root, they must equal the names asked for. A link inside the root stays allowed; the check with links followed still applies. A path with an empty inner segment is not served either.
- Node (`Platform.scala`): `fs.realpathSync.native` gives the stored names, `fs.realpathSync` keeps the names asked for, and both resolve links. They differ exactly when another spelling was asked for.
- On this machine (NTFS) the new scenario serves `/public/a.txt` and refuses `/PUBLIC/a.txt`, `/Public/a.txt`, `/public/A.TXT`, `/public./a.txt`, `/public/a.txt.`, `/public/a.txt `, `/public/a.txt::$DATA`, `/LONGDI~1/x.txt` and `/longdi~1/x.txt`. The four targets (JVM, native image, JS, Wasm) answer alike.

### F-5: the receiver allocates as the body arrives

`ExchangeConnection.collect` starts a declared-length body at 64 KiB, or the declared length if that is smaller. It grows by doubling up to the declared length. A head that declares 10 MiB and sends nothing holds 64 KiB. A configured `maxEntitySize` above what one array holds no longer wraps.

### F-6: the absolute form

An absolute-form target's authority is checked with the characters of `Host`. User info and an empty authority are refused. The authority must equal `Host`, ignoring ASCII case, or the request is refused with 400. RFC 9112 3.2.2 lets the server use the authority; requiring both to agree means no layer behind it can read them differently. Undertow refuses a differing `Host` too.

### F-7: control characters and UTF-8

A segment is decoded with a strict UTF-8 decoder. Malformed or overlong sequences are refused. So are control characters, encoded or not: C0, DEL and C1.

### F-8: chunk extensions

`ChunkedInput` counts the extension bytes of a body. Past 64 KiB it refuses with 400 and closes. Node's parser does not expose extensions, so their sum cannot be counted there; llhttp bounds a single chunk's.

### F-9: upgrade

`HttpServerExchange.upgrade(protocol, …)` switches only an HTTP/1.1 request that meets all of these conditions (RFC 9110 7.8):

- `Upgrade` lists the protocol;
- `Connection` has the `upgrade` option;
- it has no content (a `Content-Length` other than 0, or any `Transfer-Encoding`);
- it does not expect `100-continue`.

Anything else throws `HttpStatusException(400)` and is not switched.

The container's `upgradeNow` switches to the protocol the application named in the response's `Upgrade`, else to the client's first. A protocol the client did not list is refused by the core, and the handler is released.

An upgrade with `Expect: 100-continue` is refused rather than answered with 100 and then 101. Clients that upgrade do not send it, and the refusal is the smaller change.

### F-10: response framing

- `statusCode_=` accepts 200 to 599. 101 comes only from `upgrade`, 100 Continue only from the engine.
- A response `Content-Length` must be 1 to 18 digits. A malformed one fails before the commit begins, so the exchange still answers 500. One that a commit listener sets fails inside the commit, and the connection closes.

### F-11: connections and slow bodies

- `ServerOptions.MaxConnections` (`max-connections`, default 0: no limit) caps the connections each listener keeps open.
  - On the JVM one more connection is closed as soon as it is accepted.
  - On Node it is `server.maxConnections`.
- On the JVM, `ServerOptions.RequestTimeout` now also bounds the reading of the body, from the end of the head, for the receiver and for a blocking handler. A read waits at most until that deadline. A body still arriving after it fails with 408, and the connection closes. `BodyTimeout` still bounds each read.

## 3. Tests and results

Every check of the repository was run on the changed code (E-S19):

| Check | Result |
|---|---|
| `conformanceCheck` | 34 scenarios (one new), identical on JVM, native image, JS and Wasm |
| `servletConformanceCheck` | 81 scenarios, native image included |
| `servletCdiConformanceCheck` | 7 scenarios, native image included |
| `wireCheck` | 149 cases (126 before); JVM and Node differ in 17, all listed |
| `servletWireCheck` | 75 cases (52 before); JVM and Node differ in 14, all listed |
| `undertowCheck` | 63 of 149 cases differ from Undertow, all listed with their verdicts |
| `tlsCheck` | 15 cases, no difference |
| `fuzzCheck` | 20,000 cases mutated from the valid requests, two of which are now read through the blocking stream; no finding, no connection left open |
| `forbiddenApiCheck`, `sourceScan` | PASS |
| `servletCdiCheck`, `servletCdiValidateCheck` | PASS |
| `apiCheck` against the 1.0.0-SNAPSHOT of `a7d354b` | 0 problems |
| `pilotCheck` | 41 specs |

The new wire cases repeat the review's probes:

- F1-a to F1-h, with a handler that catches the failure and one that lets it escape, and a body cut off before its length. On the JVM each gets one answer with `Connection: close`, and the connection closes; the smuggled request is never answered. F1-f, a body that stalls past the request timeout, does the same.
- The same bytes go to a servlet reading `getInputStream()`. A whole body followed by a pipelined request still gets both answered.
- A filter on `/api/admin/*` in front of a servlet on `/api/*`, the review's F-4 example. It answers 403 for `/api/admin/users`, `/api/admin;x/users`, `/api/admin;x=1;y=2/users`, `/api//admin/users`, `/api/admin//users`, `/api/x/../admin/users`, `/api/x;p/../admin/users` and `/api/%61dmin/users`, on the JVM and on Node. `/api/admin/..;/users` is refused with 400. `/api/admin%3Bx/users` and `/api/ADMIN/users` reach the servlet, with the path info `/admin;x/users` and `/ADMIN/users`.
- A second server with `MaxConnections` 1: the second connection is closed unanswered while the first is open, and the first is served again afterwards, on both engines.

Eight of the core's new cases and five of the container's answer differently on the JVM and on Node, each listed with its reason (`http-tests/wire/expected-differences.txt`, `servlet-tests/wire/expected-differences.txt`):

- Six F-1 cases in the core and four in the container follow from the contract of 7.3. Only the JVM's exchange can block, so only there does a handler read a broken body itself and answer. On Node, llhttp refuses the framing with 400 before the receiver sees it. Both engines answer once and close.
- The container's fifth, a whole body and a pipelined request, differs only in Node's `Connection: keep-alive`.
- `chunk-extensions-80k` (F-8): Node cannot count extensions.
- `upgrade-with-content` (F-9): both refuse with 400. The JVM then drains the declared body and keeps the connection; Node closes it.

### 3.1 The review's probes, run again

The review's probe project (`docs/parser-review/evidence/probe`) ran unchanged against the 1.0.0-SNAPSHOT published from `f8a3e7d`. Its log is `docs/parser-review/evidence/probes-after-fixes.log`, next to the review's `probes.log`. Of the 99 probes, these answer differently now:

| Probes | Before the fixes | After |
|---|---|---|
| F1-a, F1-b, F1-c, F1-d, F1-f, F1-h | the read fails, then the smuggled request is answered too; the connection stays open | one answer with `Connection: close`; the connection closes |
| F2: `admin//../x`, `a/..;/b`, `a/.;/b`, `a/%2e%2e;/b`, `a/;p/b`, `%01`, `%0D%0A`, `%7F`, `%E2%82`, `%C0%AE`, `%FF` | 200 | 400, closed |
| F2: `//x//y//`, `a;jsessionid=1/b` | 200, the decoded path as sent | 200, decoded path `/core/echo/x/y/` and `/core/echo/a/b` |
| F3: `//WEB-INF`, `public/..//WEB-INF` | 200 "WEB-INF SECRET" | 404 |
| F3: `//private` | 200 "PRIVATE SECRET" | 403, the filter applies |
| F3: `PRIVATE`, `private.`, `WEB-INF.`, `PROTEC~1`, `protec~1` | 200, the secret | 404 |
| F3: `/app/paths//x`; `/app/x//../paths/y` | path info `//x`; 404 | path info `/x`; 400, closed |
| F4-a to F4-d (the absolute form) | 200, the host from `Host` | 400, closed |
| F9-a; F9-b and F9-c | 101 | 400 and closed; 400, the connection kept (the framing is intact) |
| F5-a, F5-b | `Content-Length: -1` written; `102` written as the final status | 500, and the pipelined request is answered correctly |
| F6 | heap 3 MiB, 204 MiB with the 20 heads, 3 MiB | 3 MiB, 5 MiB, 3 MiB |
| F8 | 200, all 8 MB of extensions read | the server refuses after 64 KiB and closes; the probe, still writing its 8 MB, gets a reset and sees no answer |

F8's missing answer is the client's view of the reset: the engine closes in stages, but stops draining after 256 KiB. The wire case `chunk-extensions-80k` sends 80 KiB and gets the 400. Every other probe answers as before, F7's 35 strict refusals among them.

## 4. What is left

- **Body rate.** There is no minimum rate for a body. On the JVM the request timeout, 300 s by default, now bounds the whole body; a very slow, large upload needs a larger `RequestTimeout`.
- **F-8 on Node.** Node does not expose chunk extensions, so only llhttp's bound on a single chunk applies.
- **Upgrade with `Expect: 100-continue`** is refused, not answered with 100 then 101.
- **A servlet upgrade without the client's `Upgrade` header** stays a 500: it is the application's error, not the client's.
- **Leading zeros in a chunk size** stay refused (the review's optional item); since F-1, a disagreement ends in 400 and a closed connection.

## 5. The proxy rule

The review asked to keep "behind a proxy" until F-1 to F-4 are fixed and their probes are in the wire corpus. Both are now true, so the documentation no longer requires a proxy. It still recommends one on the internet, for rate limits, connection limits and a minimum body rate, which this server does not have (`ARCHITECTURE.md` 14, README, guide, release notes).

## 6. For Scala EE JAX-RS

- The container's decoded path no longer has path parameters or empty segments. A dot or empty segment with parameters (`..;`, `.;`, `/;x`) is refused with 400 before any filter or servlet sees it.
- A filter on a sub-path now applies to every spelling of that sub-path with parameters or empty segments. That is the wire case above.
- If JAX-RS derives its matching path from the container's decoded path (`servletPath` and `pathInfo`), a `;` in it is a literal character that came from `%3B`, not a matrix parameter. Stripping it there would let `/api/admin%3Bx/users` reach the admin resource past the filter. Matrix parameters belong to `requestURI`, segment by segment, before decoding.
- If JAX-RS keeps matching on the raw `requestURI`, it should remove matrix parameters before dot segments and refuse dot segments with parameters, as the review's section 6 says.
