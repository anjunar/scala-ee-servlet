# Scala EE Servlet — Independent review of the JVM engine's HTTP/1.1 parser

| | |
|---|---|
| Date | 2026-12-08 |
| Scope | The HTTP/1.1 request parser of the JVM engine (`http/src/main/scalajvm/com/anjunar/scalaee/http/internal/jvm/JvmEngine.scala`), `object HeadChecks` (`http/src/main/scala/com/anjunar/scalaee/http/internal/Connectors.scala`) and `RequestTarget` (`http/src/main/scala/com/anjunar/scalaee/http/internal/RequestTarget.scala`), checked against RFC 9112 (and RFC 9110 where 9112 points to it) for request smuggling, message framing and path normalisation. Where a finding only shows in the layer above, that layer was read as well: `HttpServerExchange`, `ExchangeConnection.collect`, `PathResourceManager`, and the container's `DefaultServlet`, `Mapping`, `Dispatch` and `Async`. This is the review by someone other than the author that `ARCHITECTURE.md` 14 asks for, decided by the owner on 2026-12-08 (item 14 of his answers to S7, "alles wie empfohlen") |
| Basis | `master` at 637cd32, clean. The probes ran against scala-ee-http and scala-ee-servlet 1.0.0-SNAPSHOT from the local Ivy repository, whose sources of every file named here are identical to 637cd32 (compared file by file) |
| Method | First the code, read line by line against RFC 9112 sections 2 to 7 and 11, RFC 9110 sections 7.8 and 10.1.1, and Servlet 6.1 section 3.5.2. Then 99 probes over raw sockets, each to check something the reading suggested: a server on the JVM engine with core routes and a servlet deployment, and a client that sends exact bytes and records every response on the connection and whether the server closed it. No fuzzing and no load runs |
| Result | **Three high findings, two medium, five low and one note (section 2).** The head parser itself is strict and holds: all 35 malformed-head and framing probes that target it are refused with the right status, and the connection is closed. The weaknesses are next to it. (1) A body framing error found while a handler or servlet reads the body through the **blocking stream** leaves the connection open, and the bytes after the error are parsed as the next request. Behind a proxy, which is how the engine is meant to run until this review is done, that is request smuggling. (2) The decoded path keeps **empty segments** (`//`), so a filter on `/private/*` and the default servlet's `WEB-INF` check can be bypassed with `//`. (3) On Windows and macOS the **resource manager** serves a file under other spellings of its name (case, 8.3 short names, trailing dot), which the filter mappings do not recognise. The rule of `ARCHITECTURE.md` 14, to run behind a proxy, should stay until at least F-1 to F-4 are fixed |
| Evidence | `docs/parser-review/evidence/`: `probes.log` (the run this report quotes, 99 probes) and `probe/` (the sbt project that produced it) |
| Toolchain | Windows 11; Oracle GraalVM 25.0.4.1 (JDK 25); Scala 3.9.0; sbt 2.1.2; for comparison, `javap` of Undertow 2.4.3.Final's `PathResourceManager` |
| Code | None changed. The findings come with suggested fixes; none is applied, as the relay asked |
| Commits | Local only. Nothing is pushed, tagged or uploaded |

Severity, as used here:

- **High**: an access-control bypass or request smuggling in a deployment the project supports.
- **Medium**: exploitable under extra conditions, or a cheap denial of service.
- **Low**: a deviation from the specifications with limited impact, or one that needs a mistake of the application.
- **Info**: posture, no defect.

## 0. Verdict

The parser that reads the head, `Parser.head`/`Parser.fields` with `HeadChecks`, is as strict as `ARCHITECTURE.md` 14 says. CRLF is strict, and so are header names, values and folding. `Content-Length`/`Transfer-Encoding` conflicts, transfer codings, chunk sizes, `Host` and `Expect` are all checked (section 4). I found no way to make it disagree with a strict front end about where a request ends, **as long as the body is read by the receiver or not at all**.

The engine's claim that "Refused means 400 and the connection closed" does not hold for the body read through the blocking stream (F-1). On the JVM, the blocking stream is what every servlet reading `request.getInputStream()` uses. That is the most important finding, because the documented mitigation (run behind a proxy) is exactly the setting where it becomes smuggling.

Path handling refuses what leaves the root, encoded dot segments, encoded slashes, backslashes and NUL. It departs from Servlet 6.1 3.5.2 in three ways, and two of them are exploitable today:

- It keeps empty segments (F-2).
- It keeps path parameters (F-4).
- It lets encoded control characters and invalid UTF-8 through (F-7).

F-3 is not the parser's, but it is the same class of problem (one resource, two names) and showed up in the same probes.

## 1. Scope and method

Read in full: `JvmEngine.scala` (767 lines), `RequestTarget.scala` (100 lines), `HeadChecks` (`Connectors.scala` 82–134) and the parts of the following that the findings touch:

- `HttpServerExchange.scala`
- `spi/Engine.scala`
- `PathResources.scala`
- `DefaultServlet.scala`
- `Mapping.scala`
- `Dispatch.scala`
- `Async.scala`

Read for comparison:

- The core's `WireServer` and `Fuzz`, to see which read path they exercise.
- `PathText` of Scala EE JAX-RS, which matches on the raw URI (section 6).
- Undertow's `PathResourceManager`, through `javap`.

The probe program (`evidence/probe/src/main/scala/probe/Probe.scala`) starts the engine on `127.0.0.1` with short timeouts, so that the timeout probes finish quickly: body 1 s, head 3 s, idle 5 s, request 10 s. Its routes:

**Core routes** (`/core`)
- `echo/…`: answers without reading the body.
- `blocking-catch`: reads the body through the blocking stream and catches the exception, as an application that handles I/O errors would.
- `blocking-throw`: lets the exception escape, so the core answers.
- `async`: reads the body with the receiver.
- `negative-length`, `interim`, `upgrade`, `mem`: used by F-5, F-6, F-9 and F-10.

**Servlet deployment** (`/app`)
- `/read`: reads `request.getInputStream()`.
- `/paths/*`: prints the servlet path and the path info.
- A filter that answers 403 on `/private/*` and `/protected-files/*`.
- The default servlet over a temporary directory holding `WEB-INF/secret.txt`, `private/secret.txt`, `protected-files/secret.txt` and `public/index.txt`.

The client writes bytes exactly as given (`\r\n` in the log is CR LF on the wire). It reads until 900 ms of silence and reports every response and whether the server closed the connection.

Not reviewed:

- Node's engine. Its parser is llhttp; it shares `HeadChecks` and `RequestTarget`, see section 6.
- TLS, the response path except F-10, sessions, multipart, compression, and `ProxyPeerAddressHandler`.

## 2. Findings

| Id | Severity | Finding | Probes |
|---|---|---|---|
| F-1 | **High** | A framing error in a body read through the blocking stream leaves the connection open; the rest is parsed as the next request | F1-a to F1-h |
| F-2 | **High** | Empty segments stay in the decoded path: `//` bypasses URL-pattern filters and the `WEB-INF` check; `/a//../b` normalises unlike Servlet 6.1 and nginx | F2, F3 |
| F-3 | **High** on Windows and macOS, none on case-sensitive file systems | The resource manager serves a file under another spelling of its name (case, 8.3 name, trailing dot) that filters do not match | F3 |
| F-4 | **Medium** (High with Scala EE JAX-RS behind URL-pattern filters, from code reading) | Path parameters stay in the decoded path; `.`/`..` with parameters and empty segments with parameters are not refused | F2 |
| F-5 | **Medium** | The receiver allocates the declared `Content-Length` before any byte of the body arrives | F6 |
| F-6 | Low | Absolute form: the authority is dropped and `Host` used, against RFC 9112 3.2.2 | F4 |
| F-7 | Low | Encoded control characters and malformed UTF-8 reach the decoded path | F2 |
| F-8 | Low | No bound on the total size of chunk extensions | F8 |
| F-9 | Low | Upgrade is accepted on HTTP/1.0, without the `upgrade` connection option, and on a request with content | F9 |
| F-10 | Low | The response framing trusts the application: `Content-Length: -1`, a final 1xx status | F5 |
| F-11 | Info | No cap on connections, no minimum body rate; the request timeout is not armed while a blocking handler reads | code |

## 3. The findings

### F-1 (High): a body framing error leaves the connection open when the body is read through the blocking stream

**Where.**

- `FixedInput` and `ChunkedInput` (`JvmEngine.scala` 295–350) throw `HttpStatusException` (400), or 408 through `Wire.timed` (356–358), when the body is malformed, cut off or late. They do not mark the connection.
- Only the receiver's `pump` (405–422) sets `keep = false` on an error, and only `pump` sets `bodyRead` (413).
- After the exchange, `serveOne` continues with `c.keep && drain(c)` (674). `drain` (678–692) sees `bodyRead == false` and calls `c.bodyInput()`, which returns **the same** failed stream, and reads on.
- `ChunkedInput.advance` has already consumed the bad line. Its state (`left == 0`, `done == false`) asks for the next size line, so the next line in the input is taken as one. If that line is a last chunk (`0`), `drain` ends normally, the connection is kept, and what follows is read as a new request.
- On the JVM the blocking stream is what a servlet reads: `Dispatch.scala:359` buffers the body only when the exchange cannot block (`getOrElse(!exchange.canBlock)`).
- The 400 that the container itself sends (F1-d) or that the core sends for an escaped exception (F1-c) goes out without `Connection: close`, because `keep` is still true when `writeHead` (432–461) runs.

**Evidence** (`probes.log`, F1):

| Probe | Body sent after the head | Answers | Connection |
|---|---|---|---|
| F1-a, catch | `ZZ\r\n0\r\n\r\nGET /core/smuggled …` | 200 "read failed: malformed chunk size", **200 for `/core/smuggled`** | open |
| F1-b, catch | `0000000000000040\r\n0\r\n\r\nGET /core/smuggled … Content-Length: 7\r\n\r\n\r\n0\r\n\r\n` | 200 read failed, **200 for `/core/smuggled`** | open |
| F1-c, escaped exception | same as F1-b | 400 from the core, **200 for `/core/smuggled`** | open |
| F1-d, servlet `getInputStream()` | same as F1-b | 400 from the container, **200 for `/core/smuggled`** | open |
| F1-e, receiver (control) | same as F1-b | 400 with `Connection: close` | closed |
| F1-f, catch | `1`, 1.3 s pause (body timeout 1 s), then `0\r\n\r\nGET /core/smuggled-after-timeout …` | 200 "read failed: the body did not arrive in time", **200 for the second request** | open |
| F1-g, catch | `3\r\nabcXY\r\n0\r\n\r\nGET …` | 200 "read failed: chunk data not followed by CRLF" | closed |
| F1-h, catch | `3\r\nabcX\r\n0\r\n\r\nGET /core/smuggled …` | 200 read failed, **200 for `/core/smuggled`** | open |

F1-b is the smuggling case:

1. A front end that forwards chunked framing and accepts leading zeros in a chunk size (RFC 9112 7.1 grammar allows any number of HEXDIG) reads `0000000000000040` as 64.
2. Its next 64 bytes are `0\r\n\r\nGET /core/smuggled HTTP/1.1\r\nHost: a\r\nContent-Length: 7\r\n\r\n`.
3. It then sees `\r\n0\r\n\r\n` and the end of one request.
4. The engine refuses the 16-digit size, which it is right to do, but then keeps reading. It takes `0` as the last chunk and serves `GET /core/smuggled` as the next request. Its `Content-Length: 7` swallows the front end's closing `\r\n0\r\n\r\n`.

Behind a proxy that reuses its upstream connections, the response to the smuggled request goes to whichever client is next in line.

F1-g closed only by chance: after `abc`, `advance` reads `X` and fails. The retry in `drain` reads `Y`, which fails again. F1-h has a single stray byte, so the retry finds the CRLF and continues.

F1-f shows the same for a timeout. The part of the line read before the timeout is lost, and the next line is taken as a size.

The core's own tests never reached this path. The wire server and the fuzzer of S6 read every body with `receiveFullBytes` (`http-tests/.../WireServer.scala` 26, 33; `http-tests/src/main/scalajvm/.../Fuzz.scala` 138), which goes through `pump`. That explains S6's "no connection left open".

**Spec.**

- RFC 9112 6.3: where the length of a request's body cannot be determined reliably, the server responds 400 and then closes the connection; a recipient that times out before the body is complete considers the message incomplete and closes the connection. A malformed chunk is the same situation: where the next message starts is no longer known.
- RFC 9112 11.2 calls request smuggling out as the risk of exactly this.
- `ARCHITECTURE.md` 14: "Refused means 400 and the connection closed".

**Fix.** The body stream should fail once and stay failed:

1. In `JvmExchangeConnection.bodyInput`, wrap `FixedInput`/`ChunkedInput` in a stream that catches every throwable of a read. That covers `HttpStatusException`, `EOFException`, `SocketTimeoutException`/408 and `IOException`. The wrapper records the failure, sets `keep = false` and rethrows. Every later read rethrows the recorded failure without touching `conn.input`.
2. `drain` returns false when the body failed.
3. Because `keep` is false before the error response is written, `writeHead` adds `Connection: close` by itself. An application that started its response before reading still gets the connection closed after `finish`.
4. The 413 of `BlockingExchange.inputStream`'s counter is thrown above the engine's stream, between two complete reads. It can stay as it is: the framing is intact, and `drain` reads at most `MaxDrain` more.
5. As defence in depth, set a `broken` flag inside `ChunkedInput` when `bad` is called, so a second `advance` cannot parse on.

Optional: accept leading zeros in a chunk size, so that the size line is not a point of disagreement in the first place. Strip them before the 15-digit check, as RFC 9112 7.1's grammar allows. Once the fix above is in, the stricter behaviour is safe either way: a disagreement then ends in 400 and a closed connection.

**Tests to add.** F1-a to F1-h as wire cases of the core, with a blocking handler that catches and one that does not. The same bytes go to a servlet reading `getInputStream()` in the container's wire check. Expected: one response, connection closed. The fuzzer should read a share of its bodies through the blocking stream.

### F-2 (High): empty segments stay in the decoded path

**Where.**

- `RequestTarget.normalise` (`RequestTarget.scala` 80–100) removes dot segments as RFC 3986 5.2.4 does and keeps empty segments.
- `/admin//../x` becomes `/admin/x`: the `..` removes the empty segment.
- `//x//y//` stays as sent.
- The container then works on that path:
  - `Mapping.urlPatternApplies` (`Mapping.scala` 145–155) and `longestPrefix` (128–140) compare literally.
  - `DefaultServlet.hidden` (`DefaultServlet.scala` 59–61) checks for the prefix `/WEB-INF/`.
  - `PathResourceManager` (`PathResources.scala` 15) drops leading slashes and lets `Path.resolve` collapse the inner ones.

**Evidence** (F2, F3):

| Request | What happened |
|---|---|
| `GET /app//WEB-INF/secret.txt` | **200 "WEB-INF SECRET"** (`/app/WEB-INF/secret.txt` is 404) |
| `GET /app/public/..//WEB-INF/secret.txt` | **200 "WEB-INF SECRET"** |
| `GET /app//private/secret.txt` | **200 "PRIVATE SECRET"**: the filter on `/private/*` did not apply (`/app/private/secret.txt` is 403) |
| `GET /app/paths//x` | path info `//x` |
| `GET /core/echo/admin//../x` | decoded path `/core/echo/admin/x` |

The first three need no proxy: the container alone serves `WEB-INF` and filtered content.

Behind a proxy there is a second effect, from nginx's documented behaviour; this review did not run nginx:

1. nginx matches `location` blocks against a normalised URI, with `merge_slashes on` by default. It sees `/admin//../x` as `/x`.
2. With `proxy_pass` without a URI part, nginx forwards the original `/admin//../x`.
3. The engine serves `/admin/x`.

So a rule on `location /admin` is bypassed. Servlet 6.1 gives the same answer as nginx: step 6 removes empty segments before step 7 removes dot segments, so its own example table has `/foo//../bar` → `/bar`.

**Spec.** Servlet 6.1 3.5.2:

- Step 6 removes empty segments other than the last by default; containers may be configured to keep them.
- Step 10 requires, where empty segments are kept, that a `..` preceded by an empty segment be refused with 400 (example: `/path//../info`).
- The example table has `/foo//bar` → `/foo/bar`.

RFC 9112 itself leaves normalisation to the origin; this is a Servlet rule and a consistency problem.

**Fix.**

1. In `normalise`, refuse a `..` whose preceding segment is empty (400). This is Servlet 6.1's rule for a container that keeps empty segments. It removes the disagreement with nginx and with every other layer whatever order they normalise in.
2. Remove empty segments other than the last from the decoded `path` (step 6, the Servlet default). Keep `rawPath` and `requestURI` as sent. Then `//private/x` is `/private/x` for the mapping and the filters.
   - This changes `requestPath` for such requests, so it is the owner's call.
   - If empty segments are to be kept, item 1 is required and the container must at least match its patterns and `hidden` on a path with empty segments collapsed.
3. Make `DefaultServlet.hidden` segment based: the first non-empty segment equal, ignoring ASCII case, to `WEB-INF` or `META-INF`. Use `Ascii` rather than `String.toUpperCase`. `toUpperCase` uses the default locale, so under a Turkish locale `/web-inf` becomes `/WEB-İNF` and is not hidden (code reading).
4. `PathResourceManager` could refuse a path with an empty inner segment, as a second line.

**Tests to add.** The F2 and F3 rows above, plus Servlet 6.1's example rows for empty segments, in the conformance scenarios of both engines.

### F-3 (High on Windows and macOS): the resource manager serves a file under another spelling of its name

**Where.** `PathResourceManager.getResource` (`PathResources.scala` 13–20) resolves the path under the root. It checks that the normalised path and its real path stay inside the root. It does not check that the name found is the name asked for. On a file system that matches names case-insensitively, or that knows other names for a file, the default servlet then serves a file under a URL that no filter mapping recognises. Servlet mappings are case-sensitive (Servlet 6.1 12.1).

**Evidence** (F3, on NTFS):

| Request | Answer | Control |
|---|---|---|
| `/app/PRIVATE/secret.txt` | **200 "PRIVATE SECRET"** | `/app/private/secret.txt`: 403 |
| `/app/private./secret.txt` (trailing dot) | **200 "PRIVATE SECRET"** | |
| `/app/WEB-INF./secret.txt` | **200 "WEB-INF SECRET"** | `/app/WEB-INF/…`, `/app/web-inf/…`: 404 |
| `/app/PROTEC~1/secret.txt`, `/app/protec~1/secret.txt` (8.3 name of `protected-files`) | **200 "PROTECTED SECRET"** | `/app/protected-files/secret.txt`: 403 |
| `/app/private%20/secret.txt` | 404 (`Path.of` refuses a trailing space) | |
| `/app/private/secret.txt::$DATA` | 403 (the filter matched) | |

The trailing dot and the 8.3 names are Windows only. Case-insensitive matching is also the default of APFS on macOS; I did not run that, it follows from the file system. On Linux with a case-sensitive file system, none of these applies.

**Spec and precedent.** Not an RFC matter. Undertow's `PathResourceManager` has `caseSensitive`, `true` by default (`javap` of the builder: `iconst_1` into `caseSensitive`), and checks `isFileSameCase` before it serves a file.

**Fix.** After the existing checks, require the real name to be the requested name, element by element:

```scala
val realRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS)
val real     = p.toRealPath(LinkOption.NOFOLLOW_LINKS)
if !real.startsWith(realRoot) || realRoot.relativize(real).toString != root.relativize(p).toString then None
```

`toRealPath(NOFOLLOW_LINKS)` returns the names as stored, without following links. I checked this on this machine with a scratch program over the same tree:

| Asked for | `toRealPath(NOFOLLOW_LINKS)` gives |
|---|---|
| `PRIVATE/secret.txt` | `private\secret.txt` |
| `private./secret.txt` | `private\secret.txt` |
| `PROTEC~1/secret.txt` | `protected-files\secret.txt` |
| `private/secret.txt`, `protected-files/secret.txt` | unchanged |

So the comparison refuses exactly the bypasses. Links inside the root are still allowed, and the existing check with links followed still applies. The fix also covers `hidden`'s case on Windows without relying on it.

**Tests to add.** The F3 rows, in the container's tests on Windows (the JVM's CI on Windows, if there is one) and as a unit test with a case-insensitive file system, for example Jimfs configured for Windows.

### F-4 (Medium): path parameters stay in the decoded path

**Where.** `RequestTarget.normalise` compares a segment with `.` and `..` exactly, so `..;` and `.;` are names, and `;` is never removed. Servlet 6.1 3.5.2 step 4 removes path parameters before mapping. Step 10 refuses `.` or `..` with a parameter and an empty segment with parameters.

**Evidence** (F2):

| Request | Decoded path |
|---|---|
| `/core/echo/a/..;/b` | `/core/echo/a/..;/b` |
| `/core/echo/a/.;/b` | `/core/echo/a/.;/b` |
| `/core/echo/a/%2e%2e;/b` | `/core/echo/a/..;/b` (the encoded dots are not caught, because the decoded segment is `..;`) |
| `/core/echo/a;jsessionid=1/b` | `/core/echo/a;jsessionid=1/b` |
| `/core/echo/a/;p/b` | `/core/echo/a/;p/b` |

All five are answered 200.

**Impact.** Inside this container a parameter makes a mapping miss, which fails closed: `/app/paths;x/y` is not `/paths/*`. The danger is a layer that strips parameters after the container has matched its filters. Scala EE JAX-RS is such a layer: `RestServlet.relative` takes the raw `requestURI` below the servlet's prefix, and `PathText.prepare` removes matrix parameters before matching. So the two layers see different paths:

1. With `RestServlet` on `/api/*` and an authorisation filter on `/api/admin/*`, a request for `/api/admin;x/users` is `/api/admin;x/users` to the container. The filter does not apply.
2. To JAX-RS it is `admin/users`, and the admin resource answers.

This is from reading both repositories; the JAX-RS servlet module is not published locally, so it was not probed. It is the classic `;` bypass, and the reason Servlet 6.1 removes parameters before mapping. The same holds for any proxy or framework that strips `;…`. Tomcat's `..;` confusion is the best known form.

**Fix.**

1. Refuse `.` and `..` with parameters, and empty segments with parameters (step 10). Compare the segment up to its first `;` after decoding, so `%2e%2e;` is caught as well.
2. Remove path parameters from the decoded `path` before mapping (step 4). Keep them in `rawPath`/`requestURI`, from which `jsessionid` and JAX-RS's `@MatrixParam` read them. Then filters and JAX-RS agree.

**Tests to add.** The rows above and Servlet 6.1's example rows with `;`. In Scala EE JAX-RS, a wire case with a filter on a sub-path and a matrix parameter in that segment.

### F-5 (Medium): the receiver allocates the declared length before the body arrives

**Where.** `ExchangeConnection.collect` (`spi/Engine.scala` 114–119) does `new Array[Byte](n.toInt)` for a declared `Content-Length` up to `maxEntitySize` (10 MiB by default), before the first byte of the body. `receiveFullBytes` uses it.

**Evidence** (F6): 20 connections, each with a head declaring `Content-Length: 10000000` and no body. Heap used went from 3 MiB to **204 MiB**, and back to 3 MiB once they closed. A few hundred such connections, each a few hundred bytes of head, reach any heap. The memory is held for the body timeout (30 s by default) or longer if the client trickles bytes.

**Fix.** Allocate as data arrives: start at `min(n, 64 KiB)` and grow, at most to `n`. Or collect chunks and copy once at the end, which costs one copy. Guard `n.toInt` for a configured `maxEntitySize` above `Int.MaxValue`, which wraps today.

### F-6 (Low): absolute form, the authority is dropped and `Host` used

**Where.** `RequestTarget.parse` (31–35) keeps only the path and query of an absolute-form target. `HttpServerExchange.hostName` (58) reads `Host`. The authority is not checked at all: the character check of line 40 runs on the path only.

**Evidence** (F4): `GET http://evil.example/core/echo` with `Host: good.example` gives `host=good.example`. The same happens with user info and a port (`http://user:pw@evil.example:8443/…`), with `https://` on a plain listener, and with an empty authority (`http:///core/echo`).

**Spec.** RFC 9112 3.2.2: when the target is in absolute form, the origin server must ignore `Host` and use the target's authority.

**Impact.** Small. A front end that routes by the absolute form's authority and an engine that builds absolute URLs (redirects, `requestURL`) from `Host` disagree about the host.

**Fix.** Either parse the authority (no user info; host and port as for `Host`) and use it as the request's host, or refuse an absolute form whose authority differs from `Host`. Either way, apply the character checks to the authority too.

### F-7 (Low): encoded control characters and malformed UTF-8 reach the decoded path

**Evidence** (F2):

| Encoded | Decoded |
|---|---|
| `%01` | `\x01` |
| `%0D%0A` | CR LF |
| `%7F` | DEL |
| `%E2%82` (truncated), `%C0%AE` (overlong `.`), `%FF` | U+FFFD each, answered 200 |

The overlong form does not become a `.`, which is right.

**Spec.** Servlet 6.1 3.5.2 step 10 refuses control characters, encoded or not, and illegal UTF-8 sequences. The example table has `/foo%7Fbar` → 400.

**Impact.**

- CR LF in a decoded path reaches logs and anything that writes the path into a header (header injection is prevented by `HeaderMap`'s check, `HeaderMap.scala` 8–9).
- Different raw paths collapse to the same decoded path through U+FFFD.

**Fix.** In `RequestTarget.escapes`, refuse bytes below 0x20 and 0x7F (NUL is already refused). Decode with a `CharsetDecoder` set to `REPORT`, and answer 400 on malformed input.

### F-8 (Low): no bound on the total size of chunk extensions

**Where.** `ChunkedInput.advance` bounds each size line by `MaxChunkLine` (4096) and checks extensions for control characters only.

**Evidence** (F8): 2,000 one-byte chunks, each with a 4,000-byte extension: 8,014,005 bytes on the wire for 2,000 bytes of data, accepted ("read 2000 bytes").

**Spec and precedent.** RFC 9112 7.1.1: a server ought to limit the total length of chunk extensions it receives. Go limited the overhead after CVE-2023-39326.

**Impact.** Bandwidth and parsing time out of proportion to the data. Not a framing problem.

**Fix.** Count the bytes of extensions (or of size lines) per body. Refuse with 400 once they exceed a limit, either fixed (for example 64 KiB) or relative to the data read.

### F-9 (Low): upgrade accepted on HTTP/1.0, without the connection option, and on a request with content

**Where.**

- `HttpServerExchange.upgrade` (196) answers 101 whenever it is called.
- The servlet container's `Async.upgradeNow` (87) only checks that an `Upgrade` header exists. If the application set a response `Upgrade`, it is used even if the client did not offer it.
- After the 101, `ConnectionLoop.raw` hands every byte still in the input to the new protocol, including an unread body.

**Evidence** (F9):

- `GET /core/upgrade HTTP/1.0` with `Upgrade: echo` is switched.
- `Upgrade: echo` without `Connection: upgrade` is switched.
- `POST /core/upgrade` with `Content-Length: 5` and body `hello` is switched, and the upgraded protocol receives `hello` as its first data (`echo:hello`).

**Spec.** RFC 9110 7.8:

- A server must ignore `Upgrade` in an HTTP/1.0 request.
- A sender of `Upgrade` must also send the `upgrade` connection option, so that intermediaries do not forward it.
- A server must send 100 Continue before 101 when the request has `Expect: 100-continue`. The engine does not: `bodyInput` is never called on this path. This is from code reading, not probed.

**Impact.** Needs an application that upgrades. Behind a proxy, a 101 for a request the proxy did not treat as an upgrade is the basis of the known "upgrade smuggling" tricks: the proxy may open a tunnel to the backend that its own rules no longer see. Body bytes becoming protocol data is a framing confusion of the same kind.

**Fix.** In the core:

1. Refuse to upgrade (fail the exchange, or answer without switching) an HTTP/1.0 request, or one whose `Connection` lacks `upgrade`.
2. Send 100 Continue first when it was expected.
3. Read the content before switching, or refuse an upgrade on a request with content.
4. In `upgradeNow`, switch only to a protocol the client listed.

### F-10 (Low): the response framing trusts the application

**Evidence** (F5):

- F5-a: an application that sets `Content-Length: -1` gets it written as is (`declaredLength`, `HttpServerExchange.scala` 274, accepts `-1` through `toLongOption`). The body is not bounded, and the next pipelined response appears inside this one's body.
- F5-b: `statusCode = 102` as a final status (`statusCode_=`, 92, accepts 100–999) is written as `HTTP/1.1 102 Unknown`. The next response is then taken as this request's.

**Impact.** Both need a mistake of the application. Behind a proxy that pools connections, either one desynchronises responses.

**Fix.**

- Refuse a response `Content-Length` that is not 1 to 18 digits when the head is committed.
- Limit `statusCode_=` to 200–599, keeping 101 for `upgrade` and any 1xx for an explicit interim-response API.

### F-11 (Info): connection limits and body rate

From code reading:

- `HeadTimeout` is a deadline for the whole head (`input.deadline`, `JvmEngine.scala` 640), which is the right defence against slow heads.
- For the body, `BodyTimeout` bounds each read, not the body. The request timeout is armed only after the root handler returns (`Connectors.serve`, 38–48). So a blocking handler that reads a body arriving one byte every 29 s holds its virtual thread and socket for as long as the client wants.
- There is no cap on the number of connections, so file descriptors are the limit.

Suggestions:

- A deadline or minimum rate for the body, armed like the head's.
- An optional `MaxConnections`.

Both matter less behind a proxy, which usually has its own.

## 4. What holds

Probed (F7-01 to F7-35, F2). Each case was refused with the status shown and the connection closed, or behaved as expected:

| Area | Behaviour |
|---|---|
| Framing headers | 400 for `Content-Length` with `Transfer-Encoding`, `Transfer-Encoding` in HTTP/1.0, `chunked` twice or not last, `chunked;q=1`, `Content-Length: +5`, `5, 5`, two `Content-Length` fields, 19 digits. 501 for `gzip, chunked` |
| Chunked body (read by the receiver) | 400 for bare LF after a size, in an extension or after data; `0x5`; `5 ` with no extension; 16 hex digits |
| Fields | 400 for a space before the colon, a vertical tab before the value, obs-fold, a whitespace line before the first field, bare-LF line ends, NUL in a value |
| Host | 400 for two `Host` fields, none in HTTP/1.1, and `Host: a@b` |
| Request line | 400 for a tab or two spaces as separator and `http/1.1`. 505 for `HTTP/2.0`. 400 for `CONNECT` |
| Expect | 417 for `Expect` other than `100-continue`. With `100-continue`, 100 then 200. A final answer without 100 closes the connection |
| Keep-alive and drain | A valid chunked body with an extension and a trailer, followed by a pipelined request: both answered. An unread `Content-Length` body: drained, then the pipelined request answered |
| Paths | 400 and closed for `/../x`, `/core/../../x`, `%2e%2e`, `.%2e`, `%2F`, `%5C`, `\`, `%00`, `#`, `%zz`, a truncated `%4`. `%252e%252e` is decoded once, to the literal `%2e%2e` |

From code reading:

- Line reading is strict CRLF, with length limits that give 414 and 431.
- Up to four empty lines are allowed before the request line (RFC 9112 2.2).
- The method must be a token.
- Higher minor versions of 1 are treated as 1.1 (RFC 9110 2.5).
- Trailers are read within `MaxTrailerSize` and dropped, not merged into the headers.
- `drain` is bounded by `MaxDrain` and refuses to drain a body whose `100-continue` was not answered.
- Response header values are checked for CR, LF and NUL when set (`HeaderMap`).

## 5. The proxy rule

`ARCHITECTURE.md` 14 says the JVM engine runs behind a proxy that normalises requests until this review is done. That rule should stay for now, for two reasons:

- F-1 is worst behind a proxy, which is precisely the configuration that rule requires. It should be fixed first.
- A proxy does not cure F-2 to F-4 by itself. nginx, for example, normalises for its own `location` matching but forwards the original URI when `proxy_pass` has no URI part.

So the recommended rule, until F-1 to F-4 are fixed and their probes are in the wire corpus:

- Run behind a proxy that does not reuse upstream connections across clients, or that buffers whole request bodies and sends them with `Content-Length`. nginx's default `proxy_request_buffering on` does the latter. Either way, F-1 cannot mix two clients' requests.
- Have the proxy forward a normalised path, or refuse `//`, `;` and non-ASCII escapes in paths.
- Do not serve static files from a case-insensitive file system with access rules on paths.

After the fixes, `ARCHITECTURE.md` 14's statement "Refused means 400 and the connection closed" should name the body as well as the head.

## 6. Notes for the other repositories

- **Scala EE JAX-RS.** `RestServlet.relative` matches on the raw `requestURI` below the servlet's prefix. `PathText.prepare` removes dot segments before matrix parameters, so `..;` survives as a literal `..` segment that a template variable can capture (`{name}` = `..`). With F-4 as it stands, a container filter and the JAX-RS match can see different paths (F-4's example).
  - Two fixes, which do not exclude each other: the container removes parameters (F-4's fix), or JAX-RS derives its matching path from the container's decoded path.
  - In either case, `prepare` should remove matrix parameters before dot segments, or refuse dot segments with parameters.
  - If the container starts removing empty segments (F-2, item 2), JAX-RS should not match `//` differently.
- **Node's engine** (this repository). It shares `HeadChecks` and `RequestTarget`, so F-2, F-4, F-6 and F-7 apply to it as well. F-1 and F-3 concern the JVM's streams and its resource manager and were not checked on Node.

## 7. Evidence and how to repeat it

`docs/parser-review/evidence/probe/` is a standalone sbt project; it is not part of the build:

```powershell
sbt publishAllLocal
```

Run that in the repository first, unless 1.0.0-SNAPSHOT is already in `~/.ivy2/local`. Then, in `docs/parser-review/evidence/probe`:

```powershell
sbt run
```

Or `sbt "run F1"` for the probes whose id starts with F1. Each probe prints:

- the bytes it sent (`>`),
- every response (`<`), with its status line, its framing headers and its body,
- bytes that are not a response,
- whether the server closed the connection.

`probes.log` is the run of 2026-12-08, with sbt's own lines removed. One earlier run with 98 probes (everything but F1-h) gave the same answers. Port numbers, the `Date` header and the heap figures of F6 change from run to run.
