# Scala EE Servlet — Report of S3: sessions, forms, multipart, the default servlet

| | |
|---|---|
| Date | 2026-12-07 |
| Phase | S3 (`ARCHITECTURE.md` 18.2), started at the owner's word (his "okay" to "Soll scala-ee-servlet mit S3 weitermachen?"), interrupted once by the usage limit and continued at his "dann mal weiter, das kontingent ist wieder da" (E-S3) |
| Addendum | **B-S3 met after Q-S17** (2026-12-07, section 10): the owner chose to work on the core's Node engine first; with it the servlet path is at 0.745 and 0.744 of `node:http` on JavaScript and 0.711 and 0.714 on WebAssembly in two runs, the core alone at 0.82 to 0.84 and 0.75 to 0.76. Every check passes unchanged. What follows in sections 1 to 9 is the state before it. |
| Result | **Both acceptance criteria met.** Chapter 7 of Servlet 6.1 is shown by eight scenarios, forms and multipart by three under both contracts, the default servlet by three; the conformance program gives the same log on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly (66 scenarios). Uploads within and beyond every limit are sent over sockets to the JVM's engine and to Node's (37 cases, six differences, each explained by the contract). B-S3's servlet path on Node.js is measured and **missed**: 0.63 of a bare `node:http` handler on JavaScript and 0.58 on WebAssembly against the floor of 0.65, with the core alone at 0.70 and 0.65 in the same runs (8.1; Q-S17 is new for it). B-S4 after S3: 1,120 bytes per request beyond the core's, within 2.5 kB and lower than S2's 2,008. |
| Code | `servlet/` grew from 2,270 to 3,070 lines as `wc -l` counts them at `ceb93bd` and now (S2's report gave 1,900 by another count), 108 of the new ones per platform (multipart's temporary files and `Part.write`); `servlet-tests/` from 1,670 to 2,530 lines and from 52 to 68 golden files, with a wire check of its own (`servlet-tests/wire/`); in the core, one method made public and one order changed (6) |
| Evidence | `docs/s3/evidence/` (conformance, wire, scans, bench, the allocation probe) |
| Toolchain | Windows 11, 28 processors; Oracle GraalVM 25.0.4.1 (JDK 25), `native-image` with `--exact-reachability-metadata`; Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0; Node.js v26.4.0; Scala EE Reflection 1.0.0 and its sbt plugin from the local Ivy repository |
| Commits | Local, after `ceb93bd`. Nothing is pushed |

## 1. What was built

**Sessions** (Spec ch. 7; `ARCHITECTURE.md` 9.6). `HttpSession` is a view of the core's `Session`.

* The deployment has a store of its own, an `InMemorySessionManager` with the deployment's timeout and an optional cap, or the application's (`setSessionManager`). The initial handler puts the store and the cookie configuration on the exchange, so a core handler in front of the servlets and a servlet see one session.
* `getSession`, `getSession(create)`, `changeSessionId`, `requestedSessionId`, `isRequestedSessionIdValid`, `isRequestedSessionIdFromCookie` on the request; id, times, the interval, attributes, `invalidate`, `isNew` on the session, with the `IllegalStateException`s of Spec 7.6 on an invalid one.
* `HttpSessionListener`, `HttpSessionAttributeListener` and `HttpSessionIdListener`, fed from the core's session events, so they hear of a timeout, an eviction, the undeploy and of what a core handler does.
* A listener that throws does so through the call that caused it; where there is no call, the server's error listener or `DeploymentManager.sessionReport` gets it.

**Form parameters** (Spec 3.1; 8.8). A `POST` body of type `application/x-www-form-urlencoded` is read as parameters on the first call of the parameter methods, after the query's values, in the charset of the request or the deployment's default (UTF-8). A body that is no form is an `IllegalStateException` on every call and a 400 if nothing catches it. `maxParameters` (1,000) bounds query and body together.

**Multipart** (Spec 3.2; 8.8). One streaming parser. Under contract B the parts are slices of the buffered body; under contract A the body is read as it arrives, and a file part beyond `fileSizeThreshold` goes to a temporary file, which is deleted when the exchange completes. Limits on the request, on each part, on the number of parts and on a part's head answer 413; a malformed body answers 400. `Part.write` works on both platforms. Fields are parameters too.

**The default servlet** (Spec 10.5, 10.10, 12.2; 8.4). Named `default`. It hands a file to the core's `ResourceHandler`, so the servlet path has the core's validators, conditional requests and ranges; redirects a directory to its slash; tries the welcome pages as resources and then as servlets; hides `/WEB-INF` and `/META-INF`; serves an error page with the error's status; and copies a file into an include or through a wrapped response.

**New on `DeploymentInfo`:** `setSessionManager`, `setSessionConfig`, `setMaxSessions`, `setMaxParameters`, `setMaxParts`, `setMaxPartHeaderSize`, `setDefaultMultipartConfig`, `setWelcomePages`, `addWelcomePage`. **New on `DeploymentManager`:** `sessionManager`, `sessionReport`. **Two new deployment problems:** W112 (a welcome page that is no name) and W113 (a negative limit), each with a negative test.

Shared code still takes no lock and has no volatile field. The one piece of platform code in the container is `MultipartPlatform` (66 lines on the JVM over `java.nio.file`, 42 on Node.js over `node:fs`), which the class-file scan skips by name.

## 2. Acceptance (18.2)

| Criterion | Result | Evidence |
|---|---|---|
| Chapter 7 | **Met.** Eight scenarios: creating and joining, attributes and `invalidate`, the listeners' order and `changeSessionId`, the timeout (by the sweep and exactly), the commit and requests without a session, listeners that throw, the application's store and the undeploy, the cap. Identical on four targets | `servlet-tests/golden/ch7-*.log`, `evidence/conformance/` |
| Uploads within and beyond the limits on both engines | **Met.** The wire check sends 17 uploads over sockets to the JVM's engine and to Node's, linked to JavaScript and to WebAssembly: eight within the limits (a file of exactly `maxFileSize`, a request just inside `maxRequestSize`, chunked, every byte value, `Part.write` of a part from a temporary file and from memory, fifty parts) and nine beyond them or malformed (one byte over, the request over its limit with a length and chunked, over the entity limit, 51 parts, a part's head over its limit, a body cut off, no boundary line, a servlet without a configuration). Every part comes back with its size and a hash of its bytes; afterwards no temporary file is left. Six cases differ between the engines, each by the contract (4) | `servlet-tests/wire/`, `evidence/wire/` |
| Forms, encodings, the default servlet, welcome files (S3's content) | Three scenarios for forms and multipart under contracts A and B, three for the default servlet; five form cases, six session cases and eight static cases in the wire check | `servlet-tests/golden/ch3-*.log`, `ch10-*.log` |
| B-S3, the servlet path on Node.js (15.2 names S3 for it) | **Met after Q-S17** (section 10): 0.745 and 0.711. Before it **missed**: Two runs after the container's changes: the servlet path 0.636 and 0.632 of `node:http` on JavaScript, 0.587 and 0.580 on WebAssembly, against 0.65; the core alone 0.70 and 0.71, and 0.66 and 0.64. Before the changes 0.578 on JavaScript. No errors. The container is at about a tenth of its core, so the miss is mostly the core's (8.1, Q-S17) | `evidence/bench/` |

The other checks pass with S3 in the build: the core's conformance program (30 scenarios, four targets), the core's wire check (124 cases, 7 expected differences), the source scan, and the class-file scan of the core, the API and the container with no violation.

## 3. How to reproduce

From PowerShell, in the repository:

```
sbt "conformanceCheck; wireCheck; servletConformanceCheck; servletWireCheck; forbiddenApiCheck; sourceScan"
sbt servletNodeBenchCheck
java "@target\servlet\conformance\jvm.args" alloc-probe
```

`servletWireCheck` is new: the wire server of `servlet-tests` on each engine, the same JVM client against each, one line per case, compared with `servlet-tests/wire/jvm.log` and `node.log`; a case where the engines differ must be listed with its reason in `expected-differences.txt`, and a listed case that no longer differs fails too. `servletNodeBenchCheck` is new as well and takes about six minutes. The container's conformance check now writes to `target/servlet/conformance`. `SCALA_EE_SKIP_NATIVE_IMAGE=1` and `SCALA_EE_UPDATE_GOLDEN=1` work as before; run `sbt shutdown` before changing either.

## 4. The platforms compared

| | HotSpot | Native image | Node.js, JavaScript | Node.js, WebAssembly |
|---|---|---|---|---|
| Conformance log | 1,398 lines | identical to HotSpot's | 1,396 lines | identical to JavaScript's |
| Sessions, forms, the default servlet | The same log | The same | The same | The same |
| Multipart on the in-memory engine | Contracts A and B, the same log | The same | The same | The same |
| Multipart on the engine | Contract A: read as it arrives, file parts beyond the threshold in temporary files | (as HotSpot) | Contract B: buffered, parts in memory | Contract B |
| A body over the entity limit | The servlet's read fails, the error page answers 413 | (as HotSpot) | 413 from the core before the servlet, no error page | The same |

The six expected differences of the wire check are these two rows: five uploads where the JVM reports one or two temporary files while the request runs and Node.js none, and the upload over the entity limit, where the JVM's answer has the error page's body and Node's has none (S2 recorded that difference for contract B). What the application reads of the parts, sizes and bytes, is the same in all 17 cases.

## 5. Defects found and fixed

1. **A forward to a servlet that calls `sendError` answered an empty 404** (a defect of S2). The forward closed the response's output, which finished the response before the error page ran; the page then failed with "the status cannot change after the response started". The output is now only closed when no error is pending. Found by the default servlet's welcome-file forward.
2. **The core ended a session before it told the listeners**, so `sessionDestroyed` could not read the attributes (Spec 11.3.4), and two ends of one session could both report. `InMemorySessionManager` now claims the end with an atomic flag, tells the listeners while the session is valid, and marks it invalid after them. The core's own conformance program and wire check pass unchanged.
3. **The class-file scan found a lazy value** in the container: an `object` inside the class that bridges the session events compiles to one, with a volatile field and `VarHandle`s. It is a class and a value now. The scan had not been run between writing the code and the end of the phase; it did what it is for.
4. **Parameters were empty after `parts`**, and `getParameter` did not rethrow after the parts had failed: the form's "body not yet read" condition was applied to multipart too.
5. **The multipart location was not created.** `Part.write` and the first temporary file failed for a relative location that did not exist yet; both platforms create it now. Found by the wire check.
6. **In the tests:** a content line that begins with the whole boundary is a delimiter by the grammar, so the test's "not a boundary" line was one (it begins with a prefix of the boundary now); two sessions destroyed at an undeploy have no order to rely on (the scenario uses one); the "exact" expiry was in fact the sweep's (the interval is now out of step with the sweep).

## 6. Deviations and choices, now recorded in draft 0.7

From the specification, each shown by a case (18.3):

* **A body that is no form** throws from the parameter methods and answers 400 (Servlet 6.1 asks for the exception; the status is ours, as Tomcat's). **Too many parameters** answer 400, **too many parts** 413.
* **The query is decoded leniently and the form body strictly.** The core decodes the query for every handler and keeps a broken escape as it is; the container refuses a broken escape in a body.
* **`maxFileSize` bounds every part**, fields included, where the specification speaks of files: a field of unbounded size in memory is the same risk.
* **`Part.write` moves a temporary file**; a second `write` or a later `inputStream` of that part throws an `IOException`. The specification allows the move and asks an application not to rely on reading afterwards.
* **No `SessionCookieConfig`.** The cookie is described once, by the core's `CookieSessionConfig` on the deployment.
* **`sessionCreated` that throws** fails the request, but the session exists and its cookie is set: the core creates the session before it tells the listeners.
* **The attributes of an ending session are removed one by one** after `sessionDestroyed`, each an `attributeRemoved`, when attribute listeners exist, as Undertow does; without such listeners nothing is removed.
* **The application's own store keeps its sessions at an undeploy** and its own timeout; the specification knows only the container's store.
* **The default servlet's copy** (into an include, through a wrapped response) sets the validators but answers no conditional request and no range.
* **A directory on Node.js cannot be included** or written through a wrapped response, because `node:fs` reads asynchronously and an include must write before it returns; it fails with an `IllegalStateException` that says so. In-memory resources work on every platform. S4's asynchronous dispatch lifts it.
* **No directory listing:** a directory without a welcome page answers 403.

In the core:

* `ResourceHandler.serve(exchange, resource)` is public, for the default servlet.
* The order in `InMemorySessionManager.destroy` (5, 2).

## 7. What a client sees of a refused upload

An upload beyond a limit is answered with 413 as soon as the limit is passed, and the connection is closed. The JVM's engine reads and drops up to 64 kB of what is still unread, then shuts its output and reads up to 256 kB more for a fifth of a second before it closes (S1). A client that has more than that still to send gets a reset once the server closes. A client that reads while it writes, as browsers and `curl` do, has the 413 by then; one that reads only after it has sent everything may see the reset instead. The wire client reads in a second thread for that reason, after its first version reported "connection closed" for the 570 kB upload over the entity limit on both engines. Undertow closes in the same way; S6's comparison will show it side by side.

## 8. Benchmarks

One machine, 28 processors, Windows 11, everything on it. The numbers compare the servers of one run.

### 8.1 B-S3, the servlet path on Node.js

`servletNodeBenchCheck`: a servlet that answers 13 bytes of `text/plain` over kept-alive connections, on Node's engine linked with `fullLinkJS` to JavaScript and to WebAssembly, against a bare `node:http` handler that answers the same, and the core's handler alone for the container's share. Load from a JVM on the same machine; 8 s warm-up, 12 s measured; rounds with 64, 64 and 4 connections, judged on the first round as in S1. Requests per second:

| Round 1, 64 connections | Before the changes | Run 1 | Run 2 |
|---|---|---|---|
| `node:http` | 60,286 | 60,241 | 62,892 |
| Core alone, JavaScript | 42,566 (0.706) | 41,989 (0.697) | 44,862 (0.713) |
| **Servlet, JavaScript** | 34,858 (**0.578**) | 38,342 (**0.636**) | 39,732 (**0.632**) |
| Core alone, WebAssembly | 39,418 (0.654) | 39,627 (0.658) | 40,482 (0.644) |
| **Servlet, WebAssembly** | disturbed (see below) | 35,332 (**0.587**) | 36,461 (**0.580**) |
| Servlet against its core, JavaScript | 0.82 | 0.91 | 0.89 |
| Servlet against its core, WebAssembly | about 0.82 | 0.89 | 0.90 |

No errors in any run. The ratios to `node:http` are in brackets.

**The machine was disturbed in places.** Single rounds drop to 9,000 to 26,000 requests per second for any server, the bare `node:http` handler included (round 1 of the servlet on WebAssembly before the changes, rounds 2 and 3 of both later runs); those rounds are in the files and are not judged. In the undisturbed rounds before the changes the servlet on WebAssembly was at 0.52 to 0.54.

**What the profile showed.** A CPU profile of the servlet program on JavaScript under load (`node --cpu-prof`, `evidence/bench/profile-before.txt`) put 19 % of the time in the socket's `writev` and 57 % idle; of the container's own share, the largest two were `String.split` in `contentType = …`, which on Scala.js compiles a regular expression on every call (1.6 % inclusive, with `Pattern` among the hottest functions by self time), and the response's writer, an `OutputStreamWriter` with its `CharsetEncoder` and buffer created for every response (2.3 %). A bare `node:http` handler answers as fast with a string, a buffer or a Latin-1 string to `end`, so the way the core hands the body to Node is not the cost.

**What changed** (8.8 of the architecture). The content type and its charset are split by hand; the writer encodes UTF-8, ISO-8859-1 and US-ASCII straight into the response's buffer and keeps the platform's writer for every other charset. A new scenario, `ch5-writer-encodings`, shows the bytes for four charsets, with a pair of surrogates split over two writes, surrogates alone and a text longer than the buffer; its log is identical on all four targets. The container's share fell from 18 % of its core's throughput to 9 to 11 %.

**Why the floor is still missed.** The servlet path cannot be faster than its core, and the core alone is at 0.70 on JavaScript and 0.64 to 0.66 on WebAssembly in these runs. With the container at a tenth, 0.65 needs a core at about 0.72 on either backend; on WebAssembly the core alone is at the floor already. S0's prototype had a core at 0.79 and 0.72 and a servlet path at 0.69 and 0.66; S1 recorded that the core as built is slower. The profile names three places in the core's Node engine: `writeHead` groups the headers in a `LinkedHashMap` and sets them one by one with `setHeader`, the head checks (about 2 %), and the copy of the header list (`HeaderMap.toSeq`). S3 did not touch them: the core is S1's, its wire check guards it, and whether to work on it or to state the floor per layer is the owner's question Q-S17.

### 8.2 B-S4, allocation per request, after S3

The probe of S2, run twice after S3 (`evidence/probes/b-s4-allocation.txt`); the two runs agree to 2 bytes. Bytes per request beyond the core's 3,448:

| | S2 | S3 |
|---|---|---|
| 1 servlet | 2,008 | 1,120 |
| 50 servlets | 1,976 | 1,120 |
| 50 servlets, 3 filters on `/*` | 2,000 | 1,112 |
| 50 servlets, a path not mapped | 1,800 | 2,056 |

**Met**, under 2.5 kB in every row and independent of the deployment's size. The rows with a servlet fell by about 900 bytes: the probe's servlet writes through the writer, which no longer creates an encoder and its buffer. The unmapped path rose by 256 bytes: since S3 it goes to the default servlet, which asks the resources before it answers 404, where S2's default servlet answered 404 at once.

## 9. What S3 leaves

* **S4:** asynchronous processing, the read and write listeners, upgrade, direct style with JSPI; with it the include of a Node.js directory resource and trailers.
* **S5:** CDI's session scope over these sessions (9.5, XR-S2).
* **S6:** the comparison with Undertow by the same requests, where the choices of section 6 are set beside Undertow's.
* **B-S3's servlet path** (Q-S17): done after this report, section 10.
* **The machine's disturbances** make single rounds of the Node benchmark useless; S6's benchmarks should run more rounds and judge the median.

## 10. After the report: Q-S17 and the core's Node engine

The owner decided Q-S17 as recommended (2026-12-07, 01:01 UTC, "alles okay =)", E-S3): work on the core's Node engine first, and state the floor per layer only if 0.65 is still out of reach. A first profile of the core alone (`node --cpu-prof`, fastopt, the S1 bench server under a Node load of 64 connections) gave about 20 µs of busy time per request against 11.7 µs for a bare `node:http` handler: about 11 µs in the socket's `writev` against 8 µs, and 9 µs of the core's own code against 3.5. Four changes, all in `scala-ee-http`, none in its API:

* **`HeaderMap` searches linearly** in an array of entries, without case, instead of a `LinkedHashMap` keyed by a lowered copy of each name: Scala.js does not cache a string's hash, so every lookup lowered and hashed the name. It counts its values, and has `foreach` and an internal `valuesOf` that copy nothing. Node's engine refuses more fields than `MaxHeaders` before it builds the map (Node passes up to 2,000), as the JVM's parser does while it reads, so the linear search stays bounded.
* **`HeadChecks.check`** reads the five headers it looks at without copying them and no longer copies the whole map to count it; `Ascii.list` splits by hand (`split(',')` compiles a regular expression on Scala.js); `Ascii.isToken` uses a table.
* **Node's engine writes the head with one call**, `writeHead(status, reason, flatArray)`, instead of grouping the headers in a map and calling `setHeader` per name; Node validates names and values there as it does in `setHeader`. `HTTP/1.1` is taken as it is, without building and parsing the version string.
* **The exchange's commit** builds the head once in a list, without the two copies it made; `Sender.send(text)` copies ASCII text in an ASCII-compatible charset by hand instead of encoding it through a `CharsetEncoder`.

The profile then gave 51,800 requests per second for the fastopt core where it had 43,900. Measured by `servletNodeBenchCheck`, two runs, round 1 of 64 connections (`evidence/bench/b-s3-servlet-core-run1.md`, `-run2.md`):

| | Run 1 | Run 2 |
|---|---|---|
| `node:http` | 63,475 | 62,866 |
| Core alone, JavaScript | 52,117 (0.821) | 52,852 (0.841) |
| **Servlet, JavaScript** | 47,258 (**0.745**) | 46,749 (**0.744**) |
| Core alone, WebAssembly | 47,884 (0.754) | 47,913 (0.762) |
| **Servlet, WebAssembly** | 45,150 (**0.711**) | 44,894 (**0.714**) |

**B-S3's floor of 0.65 is met** on both backends with room, by both runs, without errors; S0's prototype had 0.69 and 0.66. Round 2 of run 1 agrees (0.739, 0.699); round 2 of run 2 was disturbed on WebAssembly.

Checked again with the changes: all checks with the native image (the core's conformance program and wire check, the container's conformance program and wire check, the class-file and source scans), unchanged golden files. S1's own benchmark (`benchCheck`, `evidence/bench/b-s1-core-after.md`, `b-s3-core-after.md`): B-S1 on the JVM 0.73 of Undertow's core with a better p99 (631 against 1,183 µs), as in S1; a 10 MB body 3.0 ms above a bare handler on JavaScript and 32.1 ms on WebAssembly, within 15 and 60. A first run of it was disturbed (Undertow and this core at half their usual throughput, `node:http` at 17,554) and is not used. B-S4 (`evidence/probes/b-s4-allocation-after-core.txt`): the core alone allocates 1,944 bytes per request where it allocated 3,448, and the container 840 beyond it with one servlet or 50, 864 with three filters, 1,784 to 1,848 for an unmapped path.
