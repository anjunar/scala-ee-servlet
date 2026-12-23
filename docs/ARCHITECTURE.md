# Scala EE Servlet — Architecture Document

| | |
|---|---|
| Status | Draft 0.24 (2026-12-23): on Windows the engine reads connections on platform threads, since a virtual thread that writes to a socket another one reads from is not always woken there (6.2; E-S27). Draft 0.23 (2026-12-22): on `master` for 1.2, files compressed ahead: a file is answered with the Brotli or gzip form a build left beside it, for a deployment that asks for it (5.4; E-S26). Draft 0.22: **The family's security review** (2026-12-12, `IdeaProjects/SCALA-EE-SECURITY-REVIEW.md`, E-S25): its SV-1 to SV-6, Node's part of its WS-3, and SV-7, found while fixing them, are fixed. On Node.js the socket of an upgrade or CONNECT request had no listener for errors, so one client that reset such a connection ended the server's process, in 1.0.0 too (6.3). A proxy's fields are believed by the family the deployment names (5.4); a redirect that adds a slash names no other host (5.4, 8.4); response headers take no control character (5.2); a compressed resource is read in pieces, and on Node.js a gzip body is one member, since Chromium reads no second one (5.4); an upgraded connection holds back a client that sends more than is read or sends and does not read (10.5, 10.8); `Part.write` stays below the multipart location (8.8). New: `AllowedOrigins` (5.4), for Scala EE WebSocket's handshakes and Scala EE Security. Draft 0.21: **The documents follow the code again** (2026-12-08, A-S6 of the Anjunar stack plan and its audit's F-AS11). 6.5 describes how a file is sent as built, in pieces of 64 KiB on the JVM, where drafts since 0.1 named `FileChannel.transferTo`; 5.4 no longer promises a resource manager over the class path, which was never built; `docs/release.md` gives Q-S12 as decided and the README 1.0.0 as published; the header's "Builds on" and "Not in scope" rows say what they stood on and what is a member of its own now. Node's upgraded exchange over TLS, which the audit found calling itself insecure, was fixed in draft 0.16 and in 1.0.1. Draft 0.20: **The write time-out on Node's upgraded connections** (2026-12-08, XR-W2 from Scala EE WebSocket, E-S24). `ServerOptions.WriteTimeout` now bounds an upgraded connection on Node.js as the JVM's engine bounds it: a write goes out in pieces of 64 KiB, and when none has left for the time-out the waiting writes fail with `WriteTimeoutException`, the reader hears it and the socket is destroyed. Before, a client that took nothing held such a connection open, and its writer waiting, for ever, unless the idle time-out, which also ends a connection that is only quiet, was set (6.3, 17.4). Draft 0.19: **An access log** (2026-12-08, A-S3 of the Anjunar stack plan, E-S23). `AccessLogHandler` writes a line per request when its exchange completes, in Apache's common or combined format or a pattern of Undertow's tokens, to an `AccessLogReceiver` the application gives; the exchange counts the bytes of its body for it, `responseBytesSent` (5.1, 5.4). Its conformance scenario is identical on four targets. Draft 0.18: **A write time-out, handlers in front of the deployment, and an order for the customizers** (2026-12-08, A-S2 of the Anjunar stack plan, E-S22). `ServerOptions.WriteTimeout`, 30 s by default, ends a response the client takes nothing of: the write fails with `WriteTimeoutException` and the connection closes, on both engines and over TLS; until 1.1 a client that stopped reading held a writing thread on the JVM for ever (5.5, 6.2, 6.3). `HttpServer.Builder.wrapHandler` puts a handler in front of the root handler built so far, so that Servlet CDI's `HttpServerCustomizer` can put the application's handlers in front of the deployment, and both kinds of customizer run by a `priority`, then by class name (12.2). Draft 0.17: **The flaky refusal of a large body is explained and fixed** (2026-12-08, A-S4 of the Anjunar stack plan, E-S21). A client still sending a body the server refused with 413 could lose the answer: the engines closed while more of the body arrived, the close reset the connection, and the client's system dropped the answer it had not read yet. Both engines now linger when they close, until the client ends or a few seconds pass (6.2, 6.3); a client that reads only after it sent everything gets its 413 on every run. Draft 0.16: **The upgrade seam for a protocol on top is built, for 1.1** (2026-12-08, A-S5 of the Anjunar stack plan and its finding F-AS10, E-S20). `scala-ee-websocket`, a member of its own since the owner's decision of 2026-12-08 (Q-S6), needs more of an upgraded connection than 1.0 gave: writes that report their completion and failure, reading that pauses and reports a failed read, an idle time-out, a hook at shutdown. `UpgradedConnection` has them now, additively, on the JVM's engine, Node's and the in-memory engine; `ProtocolUpgrade` lets a filter or servlet answer the handshake with the request's headers and session and then take the core's connection; a failed read reaches a `WebConnection`'s `ReadListener` (10.8). On the way two defects of 1.0's `stop` were found and fixed: on the JVM a `stop` called from a handler could let the process end at once, and on Node.js it could close a connection before the response just ended had left. Node's upgraded exchange over TLS also called itself insecure. Eight wire cases, a TLS case and two scenarios show it; every check passes, and `apiCheck` finds the change additive against 1.0.0. Draft 0.15: **The parser review is done and its findings are fixed** (2026-12-08, `docs/parser-review/report.md` and `docs/parser-review/fixes.md`, E-S19). An independent Claude session without the author's context reviewed the JVM engine's parser, the head checks and the path handling against RFC 9112, RFC 9110 and Servlet 6.1 (`bc1c8b6`). It found three high findings, a broken body framing that left the connection open (F-1), empty segments in the decoded path (F-2) and resources found under another spelling of their name on Windows and macOS (F-3), and eight lower ones. The owner approved every fix as recommended (2026-12-08). All eleven are fixed: a failed body read closes the connection; the decoded path follows Servlet 6.1 3.5.2, without path parameters and empty segments, refusing control characters and malformed UTF-8; a resource is found only under its stored name; the receiver allocates as the body arrives; upgrade follows RFC 9110 7.8; the response's status and length are checked; `ServerOptions.MaxConnections` is new, and on the JVM the request timeout bounds the body (5.5, 14). The review's probes are wire cases now (149 in the core, 75 in the container); every check passes, and `apiCheck` finds no incompatibility. The proxy is no longer required, only recommended for what the server does not do (14). Draft 0.14: **CDI's answers to XR-S1 and XR-S2 are used** (2026-12-08, E-S18; CDI draft 0.40, `ff713f4`). `scala-ee-servlet-cdi` enters the session of a request with `SessionContextController.enter` and leaves it in the turn in which the request ends, so an invalidation waits for an asynchronous request of the session; it attaches a session created inside a request with `attach`, so a login's session-scoped beans are there for the rest of the request; it runs first turns and suspensions inside `Contexts.unbound`, and `ServletCdi.none` is gone. The integration's conformance program shows both gaps of S5 closed, identical on four targets (9.5, 12.2, 17.4). The joint release moves to Reflection 1.0.1 with the family (`docs/release.md`). Draft 0.13: **S7 is done and 1.0 is prepared locally** (2026-12-08, `docs/s7/report.md`, E-S17), not published. The owner decided every open question as recommended (2026-12-08, E-S3): Q-S5, Q-S6, Q-S7, Q-S9 to Q-S14, XR-RS1's points 1, 4, 5 and 6, the parser's review by an independent session, the pilot as a copy, Servlet 6.2. Built: `ServerOptions.AllowEncodedSlash` and `ServerOptions.AllowHalfOpen`, both off by default (XR-RS1 points 5 and 6, 5.5); `block` on the JVM waits for a later completion, bounded by the request timeout (point 4, 10.7). The pilot moved the application's handlers and three MCP servlets onto this repository in a copy that Git ignores (41 specs green, the result `docs/s7/evidence/pilot.patch`); A-S8 and A-S9 are verified with additions (17.2). The API is frozen: `apiCheck` runs MiMa and TASTy-MiMa on the six published modules, without a problem against themselves or the last local build. README, guide, changelog and release procedure are written. Still to come: the review of the JVM's parser (14), and the family's joint release. Draft 0.12: **Points 7 to 10 of XR-RS1, Scala EE JAX-RS's request, are built** (2026-12-08, `docs/xr-rs1/report.md`): the CDI module starts the server at `Startup` from discovery, with `DeploymentCustomizer` and `HttpServerCustomizer` beans and the off switch `ServerStartup.Disabled`, and stops it at `Shutdown`, never in a validation bootstrap or the image builder (12.2, Q-S10 as recommended); a failure after the commit ends the response unfinished in every turn (10.7); a servlet reaches the exchange's scheduler and clock (`request.scheduler`, `AsyncContext.schedule`), which the test kit's manual clock drives; an `Authentication` that the application's filter or handler sets gives `userPrincipal` and `isUserInRole` (Q-S7 as recommended); and a request that waits hears `onError` with a `ClientAbortException` when its client goes away, on the JVM's engine, Node's and the in-memory one (10.7). Four conformance scenarios of the container, two of the CDI integration and one wire case are new, identical on every host. XR-RS1's points 1, 4, 5 and 6 stay open (17.4); a half-close now counts as the client gone on both engines. Draft 0.11: **S6, TLS, graceful shutdown, compression, the proxy handler, hardening and the comparison with Undertow, is done** (2026-12-07, `docs/s6/report.md`, E-S16): HTTPS listeners on both engines from one `TlsConfiguration`, with the same 15 answers on the JVM and on Node.js linked to JavaScript and to WebAssembly; `EncodingHandler` (gzip through the platform's deflater, on a new response transform of the exchange), `ProxyPeerAddressHandler` and `GracefulShutdownHandler`, their conformance scenarios identical on four targets; 20,000 fuzzed requests against the JVM's parser without a finding after two defects it found were fixed; `docs/differences-from-undertow.md`, with 42 of 124 wire cases that Undertow's core answers differently, every one listed and accepted. B-S1 holds (0.74 of Undertow's core, 0.95 of its servlet path, p99 better); B-S6 measured, 4 KiB of heap per idle connection after a fix, against Undertow's 2 KiB. The review of the parser that 14 asks for before the engine faces the internet without a proxy is not done. The scope of 1.0 without the owner's open questions is built; the next step is the owner's. Draft 0.10: **S5, the CDI integration, the JSON helpers and the test kit, is done** (2026-12-07, `docs/s5/report.md`, E-S15): `scala-ee-servlet-cdi` creates web components through CDI, binds the request context to every turn of a request, asynchronous ones included, and the session context to a session's requests; its extension contributes the built-in beans `HttpServletRequest`, `HttpSession` and `ServletContext` and turns the deployment's problems into CDI deployment problems, so a duplicate mapping fails `cdiValidate` (W101, and W104 for an unsatisfied dependency). Its conformance program (5 scenarios) is identical on HotSpot, in a native image without metadata and on Node.js linked to JavaScript and to WebAssembly. `scala-ee-servlet-json` and the test kit are built (6.4, 12.3); the container's program has 76 scenarios. XR-S2 is still open in CDI and both session gaps are documented; the server in the container's lifecycle is not built; RR-S1 to Reflection is new and changed the request's encoding setter to `setCharacterEncoding` (17.4). The next step is S6, when the owner starts it. Draft 0.9: **S4, asynchronous processing, listeners, upgrade and direct style, is done** (2026-12-07, `docs/s4/report.md`, E-S14): `AsyncContext` with its timeout, listeners, dispatches, `start` and `completeWith`, every call of the request a turn on its execution (10.6); read and write listeners under both contracts; upgrade with a `WebConnection`; direct style on Node.js linked to WebAssembly as the server option `ServerOptions.DirectStyle`, under which a servlet reads and writes in blocking style (contract A) and every suspension passes the core's `Suspension` SPI (7.1, 7.3, 7.4). The conformance program (74 scenarios, among them two asynchronous requests interleaved in all six orders) is identical on four targets; two requests suspended in their blocking reads keep their request-scoped beans of CDI as built (way 2); the JSON mapper's conformance programs print their golden files on WebAssembly with JSPI, which closes R-S2; B-S5 is met in every undisturbed round (8 to 11 % against 15 %, 15.2). W106 exempts asynchronous servlets. The next step is S5, when the owner starts it. Draft 0.8: **Q-S17 decided and B-S3 met** (2026-12-07, E-S3, `docs/s3/report.md` 10): the owner chose to work on the core's Node engine first; with the header map searched linearly, the head checks without copies and the head written to Node in one call, the servlet path on Node.js is at 0.745 of a bare `node:http` handler on JavaScript and 0.711 on WebAssembly (two runs), the core alone at 0.82 and 0.75; B-S1 and B-S4 hold (15.2). The next step is S4. Draft 0.7: **S3, sessions, forms, multipart and the default servlet, is done** (2026-12-07, `docs/s3/report.md`, E-S13): `HttpSession` and its three listeners over the core's sessions, form parameters, multipart under both contracts with its limits, the writer's encodings, the default servlet and welcome files; the conformance program (66 scenarios, eight for chapter 7) identical on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly; a wire check of the container that sends uploads within and beyond every limit over sockets to both engines (37 cases, six differences that follow from the contract); W112 and W113 each shown by a negative test; B-S4 after S3 about 1.1 kB per request beyond the core's, within its 2.5 kB. B-S3's servlet path on Node.js is measured and **missed**: 0.63 of a bare `node:http` handler on JavaScript and 0.58 on WebAssembly against 0.65, with the core alone at 0.70 and 0.65 and the container at about a tenth of its core after S3 rebuilt the two places its profile named (15.2); what to do about it is Q-S17, new. The text follows what was built (5.4, 8.2, 8.4, 8.6, 8.8, 9.6, 14); the differences S3 added are in 18.3. The next step is S4, when the owner starts it. Draft 0.6: **S2, the servlet container, is done** (2026-12-06, `docs/s2/report.md`, E-S12): the API `scala-ee-servlet-api` in Scala types and the container `scala-ee-servlet` on the core, with deployment in code and by discovery, mapping, filters, listeners, the servlet context, request and response, error pages and dispatch, under contract A where the exchange can block and contract B where it cannot; the conformance program by chapter of the specification (50 scenarios) identical on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly, with one scenario that differs by platform by design (`@Streaming`); every deployment problem (W101 to W111) shown by a negative test; B-S1's servlet path met (0.92 and 0.95 of Undertow's servlet path in two runs, p99 better), B-S2 measured (15 ms from process start to the first response in a native image with 50 discovered servlets) and B-S4 measured (about 2 kB per request beyond the core's, independent of the deployment's size); the owner set their budgets the same day, 50 ms and 2.5 kB per request (15.2, E-S3). The text follows what was built (4.1, 4.2, 8.2 to 8.8, 11.1 to 11.3); the differences from the specification that S2 added are in 18.3. Q-S4 and Q-S8 were decided before S2 (E-S3). Open questions are Q-S5 to Q-S7 and Q-S9 to Q-S14; the next step is S3, when the owner starts it. Draft 0.5: **S1 is done except one budget on WebAssembly** (2026-12-06, `docs/s1/report.md`, E-S11): `scala-ee-http` with both engines and sessions; the conformance program identical on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly (30 scenarios); the wire tests and the corpus pass on both engines with 7 recorded parser differences; B-S1 met (0.72 of Undertow's core, better p99) and B-S3 met on JavaScript (0.71), 0.646 on WebAssembly against the floor of 0.65; the receiver for large bodies fixed. The text follows what was built (5.1, 5.6, 9). New: Q-S16 (how to state the large-body budget of B-S3), decided by the owner the same day as recommended, so B-S3 is missed only by the core on WebAssembly (0.646 against 0.65). Draft 0.4: **the owner approved S0's two open points** (2026-12-06, E-S3): sessions belong to the core, `scala-ee-http`, as in Undertow (Q-S15, 5.6, ADR-S08 accepted), and direct style on Node.js linked to WebAssembly with JSPI leaves **[E]** and is a supported addition to the baseline (13, 17.3.1). Open questions are Q-S4 to Q-S14; the next step is S1, when the owner starts it. Draft 0.3: **S0, the survey and proof of concept, is done** (2026-12-06, `docs/s0/report.md`, E-S4 to E-S10). Its exit criteria are met and no kill criterion was reached: one conformance program gives the same log on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly; the JVM's prototype engine is as strict as Undertow or stricter on a corpus of 98 requests and reaches 0.74 of Undertow's core throughput and 0.96 of its servlet path; `node:http` gives the seam what it needs; direct style with JSPI works, with CDI's and Reflection's own programs identical on WebAssembly; request-scoped beans follow a suspension through the container's suspension primitive with CDI's API as built. Every assumption that named S0 is verified (17.2), the (k) statements are readings now (E-S4), XR-S1 is narrowed and XR-S2 rewritten for the session context (17.4). New: Q-S15 (sessions in the core), the rule that every turn of an exchange runs on the exchange's execution (7.5), budgets B-S1, B-S3, B-S5 (15.2). The open questions Q-S4 to Q-S15 are the owner's; the next step is S1. Draft 0.2: **Q-S1, Q-S2 and Q-S3 decided by the owner** (2026-12-06, as recommended, E-S3): on Node.js a synchronous servlet runs with its request body buffered, beside the Servlet API's asynchronous processing, and direct style on the WebAssembly backend with JSPI is added as an experimental row (7.3, ADR-S05); the JVM's engine is the project's own, on the JDK's sockets and virtual threads, run behind a proxy until it is hardened (6.2, 14, ADR-S04); the HTTP core is the public artifact `scala-ee-http` in this repository (4.1, ADR-S01). The sections that depended on them are revised (Appendix C). The ORM's Q-O5 and the mapper's R-J13, with which Q-S1 was to be weighed, stay open in their documents; the decision holds under either answer (17.3.1). The other eleven questions (Q-S4 to Q-S14) are open, and the body proceeds on their recommendations as working assumptions. Nothing is built yet; the next step is S0 (18.1). Draft 0.1: the first architecture, written on 2026-12-06 at the owner's request. Nothing is built and nothing in this document is decided by the owner beyond his request (marked **[R]**) and what the sibling documents have already fixed (marked **[D]** with the citation). Everything this document adds is a proposal **[P]** until the owner accepts it. Three decisions shape the design and are the owner's: how blocking servlet code runs on Node.js (Q-S1), what the JVM's HTTP engine stands on (Q-S2), and whether the HTTP core below the servlets is a product of its own (Q-S3). The document does not settle them: each is written as a question with its options, a recommendation and what depends on it (17.3), and the sections that depend on one say so. This draft ran no experiment. It rests on a survey of the application's use of Undertow and the Servlet API (E-S1), on readings of the siblings' documents and sources, on public documentation read on the day (E-S2), and on the author's knowledge of Undertow and of the Jakarta Servlet specification, which was **not** re-read for this draft and is marked **(k)** wherever a statement depends on it. The first step of the roadmap replaces every (k) by a reading (18.1). |
| Project | Scala EE Servlet, a member of the Scala EE family; directory and build name `scala-ee-servlet`, organisation `com.anjunar`; root packages `com.anjunar.scalaee.http` (the HTTP core) and `com.anjunar.scalaee.servlet` (the servlet container), artifacts `scala-ee-http` and `scala-ee-servlet-*` (the public core decided with Q-S3, the names with Q-S13) |
| Date | 2026-12-06 |
| Responds to | The owner's request of 2026-12-06, passed on by the project's coordinator and given here in substance, not in his words (cited as "request"): an architecture document for a new `scala-ee-servlet`, a new implementation modelled on Undertow in the way Scala EE CDI is modelled on Weld; the servlet container must also run on Node.js through Scala.js; it integrates with the existing members of the family: Reflection, CDI, Property, Validation and the JSON mapper |
| Builds on | As first written (2026-12-06), and cited by section as the documents then stood: Scala EE CDI, draft 0.37 ("CDI", cited by section; above all 7.2 to 7.6, 12 and 13) and the sources of its API; Scala EE Reflection 1.0 ("Refl.") and its guide for framework authors; Scala EE JSON Mapper, draft 0.5 ("JM"; 4, 15, 16.5, 17); Scala EE Property, draft 0.19 ("Prop.") and its core's propagation context; Scala EE Validation, draft 0.15 ("Val."); the ORM draft 0.2 ("ORM"; 10.1 and Q-O5). The system it replaces, read on 2026-12-06: Undertow 2.4.3.Final with `io.undertow.ee:undertow-servlet` 2.0.2.Final as `anjunar-stack` (`38b80ce8`, "the application") uses them. What the built project depends on now is in `build.sbt` and `docs/release.md` 3: the family's joint 1.0 on Reflection 1.0.1, CDI 1.0.0 and the JSON mapper 1.0.0 (F-AS11 of the Anjunar stack audit) |
| Scope | The HTTP core (exchange, handlers, listeners, the engines of the JVM and of Node.js), the servlet container on it (deployment, mapping, filters, listeners, sessions, dispatch, asynchronous processing, non-blocking I/O, multipart), the public API in Scala types, the execution model on every platform, the integration with Reflection, CDI, the JSON layer and mapper, Validation, Property and the ORM, the modules, the decisions, risks and questions, the proof of concept and the roadmap |
| Not in scope | A REST layer (the successor of JAX-RS and RESTEasy: Scala EE JAX-RS, its own project above this one, 2.4); WebSocket beyond the upgrade seam it needs (Scala EE WebSocket, a member of its own since Q-S6); security beyond a seam (Scala EE Security, Q-S7); server-side rendering; the migration of the application. Draft 0.1 also left out the implementation, which S1 to S7 built |

## How to read this document

Every non-trivial statement carries one of these markers, as in the sibling documents. Section 17 collects the risks, assumptions and questions.

| Marker | Meaning |
|---|---|
| **[R]** | Requirement: the owner's request, or a rule of the family. |
| **[D]** | Decided: the owner's decision, recorded in E-S3 and cited by its question (Q-S*n*), or a decision recorded in a sibling document, cited. This document decides nothing itself. |
| **[P]** | Proposal of this document. It becomes a decision when the owner accepts it; the larger ones have a decision record (ADR-S*nn*, section 16), all in the state *Proposed*. Later sections build on proposals as working assumptions. |
| **[V]** | Verified: this project's evidence (Appendix A) or a sibling's, cited by its id (`E-C…` CDI, `E-J…` JSON mapper, `E-P…` Property, `E-V…` Validation, `E-O…` ORM). |
| **(src)** | Read in source code on 2026-12-06; **(doc)** read in a sibling document or in public documentation (E-S2). A reading is not an experiment. |
| **(spec)** | Read in the text of the Jakarta Servlet 6.1 specification or the sources of its API (E-S4). |
| **(k)** | The author's knowledge, not re-read. Drafts 0.1 and 0.2 used it for Undertow's sources and the specification; since draft 0.3 every such statement is a reading, **(src)** or **(spec)**, or corrected, with E-S4 (`docs/MATERIAL.md`) as the evidence and its number (K1 to K35) where it helps. |
| **[A]** | Assumption: designed for, not yet verified. Each names the phase that verifies it (17.2). |
| **[Q-Sn]** | Question for the owner, with options and a recommendation (17.3). |
| **[E]** | Experimental: may ship behind an explicit opt-in, may be removed. |
| **[U]** | Explicitly unsupported in 1.0. |

Identifiers carry the letter S for this project: ADR-S*nn*, Q-S*n*, A-S*n*, R-S*n* (risks), E-S*n* (evidence), B-S*n* (budgets), XR-S*n* (requirements on the sibling projects), RR-S*n* (requirements on Reflection). The phases are S0 to S7. "Spec" is the Jakarta Servlet specification 6.1, cited by chapter.

**Names used throughout.** The *core* is the HTTP server without servlets: listeners, the exchange and handlers. An *exchange* is one request with its response. A *handler* is code that processes an exchange. An *engine* is the platform's part of the core that accepts connections, reads requests and writes responses. The *container* is the servlet container: it is a set of handlers on the core. A *deployment* is one web application: its servlets, filters, listeners and their configuration under one context path. A *request execution* is whatever a platform runs one request on: a virtual thread on the JVM, one or several turns of the event loop on Node.js. *Direct style* is code that blocks where it waits, as opposed to code that returns a `Future` or registers a callback.

## Contents

1. [Executive summary](#1-executive-summary)
2. [Starting point](#2-starting-point)
3. [Goals, non-goals, and the assumptions of Undertow and of servlets challenged](#3-goals-non-goals-and-the-assumptions-of-undertow-and-of-servlets-challenged)
4. [Module architecture](#4-module-architecture)
5. [The HTTP core](#5-the-http-core)
6. [The engines](#6-the-engines)
7. [The execution model](#7-the-execution-model)
8. [The servlet container](#8-the-servlet-container)
9. [Sessions](#9-sessions)
10. [Asynchronous processing and non-blocking I/O](#10-asynchronous-processing-and-non-blocking-io)
11. [Public API: the Servlet API in Scala types](#11-public-api-the-servlet-api-in-scala-types)
12. [Integration](#12-integration)
13. [Platforms](#13-platforms)
14. [Security of the server itself](#14-security-of-the-server-itself)
15. [Performance and budgets](#15-performance-and-budgets)
16. [Decision records](#16-decision-records)
17. [Risks, assumptions and open questions](#17-risks-assumptions-and-open-questions)
18. [Roadmap and acceptance criteria](#18-roadmap-and-acceptance-criteria)

Appendices: [A — Evidence](#appendix-a--evidence), [B — Sources](#appendix-b--sources), [C — Change log](#appendix-c--change-log)

---

## 1. Executive summary

Scala EE Servlet is a servlet container for Scala 3 with the concepts, names and semantics of Jakarta Servlet 6.1, the Servlet of Jakarta EE 11, built the way Undertow is built **[R]**: a small non-blocking HTTP core of listeners, exchanges and handlers, and the servlet container as handlers on that core. It differs from Undertow in what the family's rules and the second platform require:

| Undertow | Scala EE Servlet |
|---|---|
| Stands on XNIO: channels, conduits, pooled byte buffers, I/O threads and a worker pool **(src)** (200 of its core's 666 source files import `org.xnio`, E-S4 K1) | No I/O framework. On the JVM an engine of its own on the JDK's sockets, one virtual thread per connection; on Node.js the platform's `node:http` **[D]** (6, Q-S2) |
| I/O threads must not block; blocking work is dispatched to the worker pool (doc, E-S2) | One request, one execution: a virtual thread on the JVM, the event loop on Node.js. The split into I/O threads and workers disappears from the API **[P]** (7) |
| The Servlet API is Java: `null`, `Enumeration`, `Locale`, `Principal`, blocking streams | The Servlet API in Scala types, same names in the same roles, as CDI did with its API **[R]** (11) |
| Servlets block; that is what the worker pool is for | On the JVM they block a virtual thread. On Node.js nothing can block: the container buffers the request body before it calls a synchronous servlet, and offers the Servlet API's own asynchronous processing; with the WebAssembly backend and JSPI the same servlet blocks in direct style **[D]** (7.3, Q-S1) |
| Deploys programmatically, through `DeploymentInfo`; archives, `web.xml`, annotation scanning and class loaders are what WildFly's subsystem adds around it **(src)** (E-S4 K2) | A closed world: programmatic deployment as with Undertow's `DeploymentInfo`, and `@WebServlet`, `@WebFilter`, `@WebListener` found in Reflection's registry. No `web.xml`, no WAR, no class loader **[P]** (8.2) |
| Instances are created by reflection or by an `InstanceFactory`; Weld Servlet hooks in through listeners | Instances come from Reflection's dispatchers, or from Scala EE CDI through the same kind of factory; CDI's request and session contexts are driven through the web SPI CDI already has **[D]** (CDI 7.6) **[P]** (12.2) |
| JSP, declarative security, session replication, AJP | None of them (3.3) |

**What the foundations already fix.** The request names the model, and the siblings fix the rest: no run-time reflection, no bytecode generation, only Scala annotations, the JVM, a native image without metadata files and Scala.js from one source, the smallest coherent foundation, MIT. CDI has built its side of this project in advance: the session scope "through a web SPI that the web module of Scala EE calls" (`SessionContextController`, CDI 7.6) **[D]** **[V]** (E-C35), the request context's controller, and the explicit propagation of contexts across executions (`Contexts.snapshot`, CDI 7.5).

**What this document proposes [P].**

1. **Two layers, two artifacts** (4, 5, 8): `scala-ee-http`, the core, depends on the Scala library only and is usable alone; the application writes nine handlers against Undertow's core today **[V]** (E-S1, F2). `scala-ee-servlet` is the container on it.
2. **Undertow's exchange and handler model, kept** (5): `HttpServerExchange`, `HttpHandler`, handler wrappers, attachments, commit and completion listeners, the sender and the receiver, the rule that an exchange ends when its handler returns without having dispatched it. An Undertow user finds his way.
3. **An engine per platform behind one seam** (6): the JVM's engine reads and writes HTTP/1.1 itself, over plain and TLS sockets, on virtual threads; Node's engine adapts `node:http` and `node:https`, which bring the parser, keep-alive and chunking. A third engine in memory runs exchanges without a socket, the same on every platform: it carries the conformance suite and the test kit.
4. **One request, one execution** (7): no I/O threads, no worker pool, no `isInIoThread`. What remains of `dispatch` is its other meaning: the exchange stays open after the handler returns.
5. **The Servlet API in Scala types** (11): `Servlet`, `HttpServlet`, `Filter`, `HttpServletRequest`, `HttpSession`, `AsyncContext`, `@WebServlet` and the rest by their names; `Option` for `null`, Scala collections, `Future` for completion, no `java.util.Locale` and no `java.security.Principal` in signatures.
6. **Three ways to write a servlet, one contract** (7.3, 10): blocking, on every platform, with the body buffered where the platform cannot block; asynchronous with `startAsync` and the read and write listeners, on every platform; and blocking with streaming on Node.js where the program is linked for WebAssembly with JSPI.
7. **Deployment in a closed world** (8.2): Undertow's programmatic deployment, plus discovery through Reflection's registry. The deployment is validated when it is deployed; with CDI the same checks become deployment problems and so fail the application's build through `cdiValidate` (12.2).
8. **Sessions in memory behind an SPI, in the core** (5.6, 9): as in Undertow, so that handlers have them without servlets (Q-S15, decided); cookie tracking only, no passivation, no replication; a `SessionManager` SPI for stores of the application's.
9. **CDI integration as a module** (12.2): servlets, filters and listeners are created through CDI; the request context is active for the whole request, the session context for the requests of a session; request, session and servlet context are injectable; the server starts on CDI's `Startup` event.
10. **Conformance by logs, comparison with Undertow** (18.3): programs whose output is compared on HotSpot, in a native image and on Node.js, and the same requests sent to Undertow, with every difference recorded.

**What is missing in the family** (12, 17.4). Request-bound state is the weak point on Node.js. CDI's Scala.js platform has one active request context at a time **[D]** (CDI 13.3), and Property's propagation context is one per thread, which on Scala.js is one for the program **(src)**. Both are sound as long as a request runs in one synchronous turn. They are not once a request can suspend in the middle of a servlet, which is exactly what direct style on Node.js does. That is a requirement on CDI (XR-S1) and a rule or a guard in Property (XR-S3), and it concerns the ORM's plan for Node.js in the same way (ORM 10.1). S0 showed the failure and the cure **[V]** (E-S9): wrapped in an empty snapshot of CDI's, the container's one suspension primitive keeps every request's beans its own, with CDI's API as built, so XR-S1 shrinks to naming that device and to suspensions outside the container. S0 also showed that the request context needs no SPI of its own, because the container ends every request on the request's own execution, while the session context does need two additions (XR-S2). And the application's web layer is JAX-RS: 524 resource paths against three servlets **[V]** (E-S1, F1). This project is the floor under a REST layer, not its replacement.

**The three decisions that shaped the design**, taken by the owner on 2026-12-06 as recommended **[D]** (17.3, E-S3):

| | Question | Decision | Mainly affects |
|---|---|---|---|
| Q-S1 | How does blocking servlet code run on Node.js, where nothing can block? | The buffered synchronous servlet and the asynchronous API work on every backend and are the baseline; direct style with streaming is added on the WebAssembly backend with JSPI, experimental until S0 has verified it. The ORM's Q-O5 and the mapper's R-J13 stay open in their documents; this decision holds under either answer | 7, 10, 13; CDI and Property on Scala.js (XR-S1, XR-S3); the ORM |
| Q-S2 | What does the JVM's engine stand on? | An engine of its own on the JDK's sockets and virtual threads, HTTP/1.1 and TLS, behind a proxy until it is hardened; the JDK's `jdk.httpserver` only as a throwaway second engine in S0, for comparison | 6, 14, 15; the size of S1; R-S1 |
| Q-S3 | Is the HTTP core a product of its own, `scala-ee-http`, as `scala-ee-json` is beside the mapper? | Yes, public, in this repository: the application uses Undertow's core directly, and a REST layer and a WebSocket module stand on the core, not on servlets | 4, 5; names; what is published |

**The largest risks** (17.1): an HTTP/1.1 parser of our own faces the internet (R-S1); direct style on Node.js rests on a backend none of the family's suites has run on (R-S2); request-bound state in the siblings assumes that a request does not suspend (R-S3); and the API could be frozen before its main consumer, the REST layer, exists (R-S8).

**S0 is done** (18.1, `docs/s0/report.md`): the survey turned every (k) into a reading (E-S4), and six experiments verified A-S1 to A-S7 (17.2) without reaching a kill criterion. **S1 is done** (`docs/s1/report.md`): the core with both engines and its sessions. **S2 is done** (`docs/s2/report.md`): the API and the container for synchronous servlets, the same on four targets. **S3 is done** (`docs/s3/report.md`): `HttpSession` over the core's sessions, forms, multipart, the default servlet and welcome files, with uploads checked over sockets on both engines. Its one open budget, the servlet path on Node.js at 0.63 and 0.58 against 0.65, was met after the owner's decision on Q-S17 by work on the core's Node engine: 0.745 on JavaScript and 0.711 on WebAssembly (15.2). **S4 is done** (`docs/s4/report.md`): asynchronous processing, the read and write listeners and upgrade, the same on four targets, and direct style on Node.js linked to WebAssembly as a server option, with request-scoped beans kept across suspensions and the JSON mapper's suite passing there (7.1, 10.6). **S5 is done** (`docs/s5/report.md`): the CDI integration with its built-in beans and build-time validation, the JSON helpers and the test kit, the CDI program identical on four targets (12.2, 12.3). **S6 is done** (`docs/s6/report.md`): TLS on both engines, compression, the proxy handler and graceful shutdown, 20,000 fuzzed requests without a finding after two fixes, the comparison with Undertow in `docs/differences-from-undertow.md`, B-S1 repeated and B-S6 measured (15.2). **S7 is done** (`docs/s7/report.md`): the owner's open questions decided as recommended, Scala EE JAX-RS's requests answered, the application's handlers and MCP servlets moved in a pilot, the API frozen with `apiCheck`, and 1.0 prepared. **The parser review is done** (`docs/parser-review/report.md`) and its eleven findings are fixed (`docs/parser-review/fixes.md`, draft 0.15); the proxy in front of the JVM's engine is recommended, no longer required (14). **Next step:** the family's joint release (`docs/release.md`).

---

## 2. Starting point

### 2.1 Undertow

Undertow is the web server of WildFly. Its documentation describes a server as "three things": XNIO workers, listeners and a handler chain (doc, E-S2). What matters for this design, read in Undertow 2.4.3's sources unless marked **(src)** (E-S4, K1 to K23):

* **The core.** A listener (HTTP/1.1, HTTPS, HTTP/2, AJP) reads a request on an I/O thread and, once it is parsed, creates an `HttpServerExchange` and hands it to the root `HttpHandler` (doc). A handler is one method, `handleRequest(exchange)`. Handlers are composed by wrapping: a handler holds the next one. Per-request state travels on the exchange as typed attachments. The request body and the response body are read and written through channels, or through the simpler `Receiver` and `Sender`, or, after `startBlocking()`, through streams.
* **Threads.** Handlers run on I/O threads and must not block there; `exchange.dispatch()` moves the exchange to the worker pool, or keeps it open for a later completion (doc). When a handler returns and the exchange was neither dispatched nor had its reads or writes resumed, the exchange is ended; a dispatch the worker pool rejects is answered with 503 (`Connectors.java`, K4). `dispatch()` without arguments is deprecated as "hard to use safely" in favour of `dispatch(SameThreadExecutor.INSTANCE, task)` (K5).
* **The servlet layer** is a separate module, since Undertow 2.4 even a separate project, `undertow-ee` (doc, E-S2). A `DeploymentInfo` describes one web application programmatically; a `DeploymentManager` deploys it and returns an `HttpHandler`. Inside, an initial handler matches the path to a servlet and its filters, dispatches to a worker, sets up the thread, and runs the filter chain and the servlet. Instances come from an `InstanceFactory`. Extensions (`ServletExtension`) and handler-chain wrappers at three places (initial, outer, inner) let an integrator add handlers around the servlet chain.
* **Sessions** are a `SessionManager` (in memory by default) with a `SessionConfig` that reads and writes the cookie, and all of it lives in Undertow's **core**, `io.undertow.server.session`, not in the servlet layer (K12). This project does the same (Q-S15, decided; 5.6).

The parallel with Weld holds: as Weld is a container one can read and follow, Undertow is a server whose layering is the design. The request is to keep that design and replace what the family's rules forbid.

### 2.2 How the application uses it

Counted and read in `anjunar-stack` **[V]** (E-S1):

| Layer | Use |
|---|---|
| Undertow's core | Nine handler classes on `HttpHandler` and `HttpServerExchange`, wrapped around the servlet chain: tenant routing by host, security headers, sitemap, feed, robots, health, the ACME challenge, server-rendered pages, static assets. From the exchange: headers, status, method, path, query, the sender, attachments, commit listeners, the entity size limit, `dispatch` |
| Servers | `addHttpsListener`, the option `MAX_ENTITY_SIZE`, a `ResourceHandler` over a directory. No XNIO type anywhere |
| Servlets | Three, written by hand, all for MCP: they read the body with `getInputStream.readNBytes(limit + 1)` and write with the writer or the output stream. `HttpServletRequest` is imported in 37 files, mostly for the session, headers and the remote address |
| Sessions | 29 `getSession`, attributes, `changeSessionId` after login, `invalidate`, a maximum inactive interval |
| Deployment | `DeploymentInfo` with `addServlet`, mappings, `addInitialHandlerChainWrapper`, an `ImmediateInstanceFactory` |
| JAX-RS on RESTEasy | 524 `@Path`, 12 request filters, 31 `@Context`; this is the web layer |
| WebSocket | Two annotated endpoints, dispatched to worker threads |
| Not used | JSP, `web.xml`, declarative security, `RequestDispatcher`, asynchronous servlets in main sources, CDI's session scope |

Two findings shape the scope. The core is used directly, so it has to be a public layer and not an internal one (Q-S3). And what the application needs from the Servlet API is a small part of the specification; the rest is in scope because a REST layer and other consumers will need it, not because the application does.

### 2.3 What the sibling projects fix

| Sibling | What it fixes for this project |
|---|---|
| Reflection 1.0 | Discovery (`annotatedWith`, `subtypesOf`), annotations as typed instances, constructors and members through generated dispatchers, on every platform **[D]** (Refl. guide 2, 3). No generator extension point (Refl. Q-6) |
| CDI | `RequestContextController`; `SessionContextController` with `begin`, `run(state)(body)`, `invalidate`, written for "the web module of Scala EE" **[D]** **[V]** (CDI 7.6, E-C35); `Contexts.snapshot` and `Contexts.propagating` (CDI 7.5); `Unmanaged[T]` for objects the container injects but does not own (CDI 11.5, E-C45); portable extensions; `cdiValidate`. On Scala.js the per-thread seam is a single variable (CDI 7.5, 13.3) |
| JSON mapper | `scala-ee-json` reads and writes text and has no dependency (JM 4.1). The mapper "takes and gives trees"; a glue converts bytes at its edge (JM 15.1). Its glue for JAX-RS stays in the application (JM 16.5). Request-bound beans are reached through client proxies and need an active request context (JM 16.3, A-J9) |
| Property | A propagation context per thread, "empty between operations" (Prop. ADR-P09); a model belongs to one thread (Prop. 16) |
| ORM draft 0.2 | "A virtual thread per request" on the JVM; direct style on Node.js through WebAssembly and JSPI, with a `Future` facade as the fallback (ORM 10.1, Q-O5, undecided) |

### 2.4 The request, challenged

The request says "servlet", modelled on Undertow, running on Node.js. Three observations before the design:

1. **Servlets are a blocking API, and Node.js cannot block.** This is the one point where the two halves of the request pull against each other. The Servlet API itself has had the answer since 3.0 and 3.1: asynchronous processing and non-blocking I/O. Undertow's core is non-blocking throughout. So the design is possible without leaving the model; what is open is how much comfort the blocking form keeps on Node.js (Q-S1).
2. **A servlet container is not the application's web layer.** The application has three servlets and 524 resource paths (2.2). This project replaces Undertow and its servlet module. RESTEasy, the JAX-RS glue of the mapper and Weld Servlet's role are replaced by, respectively, a REST project that does not exist yet, glue in that project, and the CDI module of this one. The document designs the container so that a REST layer can stand on it (12.7) and does not design that layer.
3. **Half of Undertow's code serves what the family's rules remove or the platforms provide.** XNIO, conduits and buffer pools exist because Undertow predates virtual threads; AJP, the proxy and JSP support serve application servers. What is left after that is small enough to build, which is the point of 3.3.

---

## 3. Goals, non-goals, and the assumptions of Undertow and of servlets challenged

### 3.1 Goals

| Id | Goal |
|---|---|
| G-S1 | **Servlet 6.1 concepts and names**, so that an experienced Java EE developer finds his way **[R]**; Undertow's names in the core, so that an Undertow user does |
| G-S2 | **One source for the JVM, a native image and Node.js**: the core but its engine, and the whole container, are shared code **[R]** |
| G-S3 | **A Scala-first API**: Scala types only, no `null`, no JVM-only type in a signature (11.1) |
| G-S4 | **Native image first**: no class-path scanning, no reflective instantiation, no metadata file |
| G-S5 | **A closed world**: every servlet, filter and listener class was described by Reflection at build time |
| G-S6 | **The same observable behaviour on every platform**, shown by one conformance suite; where a platform cannot behave the same (blocking on Node.js), the difference is a documented mode, never an accident |
| G-S7 | **Use the platform, build only what is missing** (family rule): the JDK's sockets, TLS and virtual threads; Node's HTTP parser, TLS and streams |
| G-S8 | **Safe facing the network**: strict parsing, limits on everything a client controls, timeouts, with defaults that need no tuning (14) |
| G-S9 | **Small.** No dependency in the core beyond the Scala library; no feature an SPI or a handler can carry |

### 3.2 Non-goals

| Id | Non-goal |
|---|---|
| N-S1 | Jakarta API compatibility: `jakarta.servlet.*` is neither implemented nor recognised (family rule). A Java servlet does not run here |
| N-S2 | Passing the Servlet TCK, which is Java code against `jakarta.*`; conformance is shown by a suite organised by chapter of the specification (18.3) |
| N-S3 | A REST layer, JAX-RS annotations, content negotiation, entity providers (2.4) |
| N-S4 | An application server: WARs, EARs, class loaders per deployment, hot redeployment, cross-context dispatch |
| N-S5 | JSP, Expression Language, tag libraries, server-side templating |
| N-S6 | A reverse proxy, a load balancer, AJP, `mod_cluster` |
| N-S7 | Session replication and passivation (9.4) |
| N-S8 | A client. An HTTP client is a different product |
| N-S9 | The browser. Scala.js here means Node.js; nothing of the server links for a browser, and nothing needs to **[U]** |

### 3.3 The assumptions, challenged

What Undertow and the Servlet specification take for granted, measured against Scala 3, a closed world, virtual threads and a second platform.

| Assumption | Assessment | Consequence |
|---|---|---|
| A fast server needs an I/O framework: selectors, I/O threads, a worker pool, pooled buffers (Undertow on XNIO, src) | True before virtual threads. JDK 25 schedules a blocked virtual thread off its carrier, and since JDK 24 also inside `synchronized`; a connection can simply own a thread. Node.js has the event loop built in | No XNIO, no selector code, no buffer pool. An engine per platform (6); its cost measured in S0: 0.74 of Undertow's core, 0.96 of its servlet path **[V]** (A-S1, E-S6) |
| Handlers must know which kind of thread they are on (`isInIoThread`, `dispatch(this)`) | An artefact of the two pools | Removed from the API. A handler is told whether it may block (`canBlock`), which is always true on the JVM (7.2) |
| Servlets block, one thread per request (Spec ch. 2) | Sound on the JVM, with virtual threads cheap. Impossible on Node.js without a suspension mechanism | The buffered mode and the asynchronous API everywhere; direct style where the backend can suspend (7.3, Q-S1) |
| A web application is an archive with a descriptor, scanned and loaded by its own class loader (Spec ch. 8, 10, 14) | An application-server mechanism. Reflection's registry already knows every described class and its annotations | Programmatic deployment plus discovery by registry query (8.2). No `web.xml`, no fragments, no ordering of fragments |
| Components are instantiated by reflection through a no-argument constructor | Forbidden by the family's rules | Reflection's constructor dispatcher, or an `InstanceFactory` (8.3) |
| Annotations are Java annotations found by scanning | Scala annotations, `@reflect`, found in the index (Refl. guide 2) | 11.2 |
| Request-bound state lives in thread-locals (`ServletRequestContext.current()` in Undertow, **(src)** K11; Weld's contexts) | Sound where a request has a thread. On Node.js requests interleave on one thread | The exchange is passed explicitly inside the container; what siblings bind per thread needs care on Node.js (7.4, XR-S1, XR-S3) |
| The API returns `null`, `Enumeration`, `Locale`, `Principal`, takes `Runnable` | Java types, some missing on Scala.js: neither `java.util.Locale` nor `java.security.Principal` is in Scala.js 1.23's library **[V]** (E-V12, E-S5) | The type mapping of 11.1 |
| Sessions are serialisable and may be passivated or replicated (Spec ch. 7) | Java serialisation is forbidden in framework code (Refl. ADR-007); CDI dropped passivation for the same reason (CDI 7.6) | In memory, behind an SPI; replication is infrastructure (9.4) |
| Session tracking by cookie, URL rewriting or TLS session (Spec ch. 7) | URL rewriting leaks session ids into logs and referrers, as the specification itself warns; nobody should start with it | Cookies only (9.2). A departure from a MUST: the specification requires sessions for clients that refuse cookies (7.1.4) **(spec)** (K35) |
| Security is declared in the descriptor or by `@ServletSecurity` and enforced by the container (Spec ch. 13) | The application uses none of it (E-S1, F4); the family has no security module yet | A seam, not a feature (Q-S7) |
| The container validates a deployment when it starts | Late for a closed world | With CDI, at build time through `cdiValidate` (12.2); without, at deployment |
| HTTP/2, and soon HTTP/3, belong in the server | They belong where TLS ends. The application sits behind an edge and speaks HTTP/1.1 to it **(src)** | HTTP/1.1 in 1.0; HTTP/2 is a question (Q-S5) |

---

## 4. Module architecture

### 4.1 Modules

| Module | Platforms | Depends on | Content |
|---|---|---|---|
| `scala-ee-http` | JVM, Scala.js (Node.js) | the Scala library | The core (5): `HttpServerExchange`, `HttpHandler`, headers, cookies, sessions (5.6, Q-S15), the server builder, the built-in handlers, the engine SPI, the in-memory engine. In its platform sources: the JVM's engine and Node's engine (6) |
| `scala-ee-servlet-api` | JVM, Scala.js | `scala-ee-http`, `scala-ee-reflection-api` | The Servlet API in Scala types (11): traits, `HttpServlet`, the annotations with `@reflect`, the exceptions. No implementation. It depends on the core for the one cookie type of both layers (11.1), as built in S2 |
| `scala-ee-servlet` | JVM, Scala.js | `scala-ee-servlet-api`, `scala-ee-http`, `scala-ee-reflection-api` | The container (8 to 10): deployment, discovery, mapping, filter chains, listeners, dispatch, `HttpSession` over the core's sessions, asynchronous processing, multipart, error pages |
| `scala-ee-servlet-cdi` | JVM, Scala.js | `scala-ee-servlet`, `scala-ee-cdi-api` | Instances through CDI, the request and session contexts, the built-in beans, deployment checks as CDI problems (12.2); the server as part of the container's lifecycle is not built (S5) |
| `scala-ee-servlet-json` | JVM, Scala.js | `scala-ee-http`, `scala-ee-servlet-api`, `scala-ee-json` | Reading a body as a `Json` and writing one, problem documents (RFC 9457), a filter for JSON syntax errors; the mapper's exceptions wait for Q-S9 (12.3) |
| `scala-ee-servlet-testkit` | JVM, Scala.js | `scala-ee-servlet` | A deployment run on the in-memory engine: requests as values, responses as values, no socket, no test framework |
| `…-tests`, `…-cdi-tests`, `…-bench`, `spikes/undertow-compare` | | | Conformance programs, suites, benchmarks, the comparison with Undertow; not published |

**[P]** Notes:

* **Two products in one repository**, as `scala-ee-json` and the mapper (JM 4.1). The core is useful without servlets: to the application's handlers, to a REST layer that may prefer the exchange to the servlet request, to a WebSocket module. It is public **[D]** (Q-S3).
* **The engines live in the core's platform sources**, not in modules of their own. A module per engine would make sense once there are two engines for one platform; the in-memory engine is shared code and needs no platform at all.
* **No sbt plugin in 1.0.** Reflection's plugin describes the classes; with CDI its plugin validates (12.2). A `servletValidate` for builds without CDI is a candidate for later **[E]**.
* **No Jakarta artifact, no Undertow, no XNIO, no Netty** in any published module. `spikes/undertow-compare` depends on Undertow and is never published.
* **Node's engine is facades over `node:` modules** and uses no npm package (G-S9). It does not enable Reflection's plugin: the generator stopped on a facade call in the mapper's proof of concept (JM RR-J3), and nothing in an engine needs a descriptor.
* **Scala Native** has no rows in 1.0 **[U]**; shared code uses nothing that would prevent them, and its engine would be the JVM's design on Scala Native's sockets and threads.

### 4.2 Dependency directions

```text
                          scala-library
                                ▲
              scala-ee-http ────┘            scala-ee-reflection-api
               ▲    ▲    ▲                        ▲          ▲
               │    │    │                        │          │
               │    │    └──── scala-ee-servlet ──┴──▶ scala-ee-servlet-api ──▶ scala-ee-http
               │    │             ▲        ▲
               │    │             │        │
               │  scala-ee-servlet-json    scala-ee-servlet-cdi ──▶ scala-ee-cdi-api
               │    └──▶ scala-ee-json     scala-ee-servlet-testkit
               │
     the application's handlers, a REST layer, a WebSocket module
```

**[P]** Rules, in the family's manner:

* The core knows nothing of servlets, Reflection, CDI or JSON. The container knows nothing of CDI, JSON, the mapper, Validation, Property or the ORM. Each meets the container through an SPI the container defines, in a module that depends on both sides.
* Application code compiles against `scala-ee-servlet-api` and, where it writes handlers, `scala-ee-http`. The API depends on the core for one type, `Cookie` (11.1); the arrow from the API to the core is S2's **[V]**.
* Shared code uses no `java.lang.reflect`, no `java.io.File`, no `java.nio.channels`, no thread and no `synchronized` or `@volatile` that an engine does not hide; a scan of the class files checks it, as in the siblings: the core's since S1, the API's and the container's since S2.
* No `lazy val` in library code (CDI 13.1).

### 4.3 Packages

| Package | Content |
|---|---|
| `com.anjunar.scalaee.http` | `HttpServer`, `HttpServerExchange`, `HttpHandler`, `HandlerWrapper`, `HeaderMap`, `Headers`, `Methods`, `StatusCodes`, `Cookie`, `AttachmentKey`, `Sender`, `Receiver`, `ServerOptions` |
| `com.anjunar.scalaee.http.handlers` | `PathHandler`, `RoutingHandler`, `ResourceHandler` and `ResourceManager`, `RedirectHandler`, `ResponseCodeHandler`, `EncodingHandler`, `ProxyPeerAddressHandler`, `GracefulShutdownHandler` |
| `com.anjunar.scalaee.http.session` | `Session`, `SessionManager`, `InMemorySessionManager`, `SessionConfig`, `SessionIdGenerator`, `SessionListener`, `SessionHandler`, `Sessions` (5.6) |
| `com.anjunar.scalaee.http.spi` | `Engine`, `Connection`, `Scheduler`: what a platform implements |
| `com.anjunar.scalaee.http.testing` | The in-memory engine |
| `com.anjunar.scalaee.servlet`, `.servlet.http`, `.servlet.annotation` | The API, mirroring Jakarta's packages as CDI's mirror its (CDI 11.2) |
| `com.anjunar.scalaee.servlet.container` | `Servlets`, `DeploymentInfo`, `DeploymentManager`, `ServletInfo`, `FilterInfo`, `ListenerInfo`, `InstanceFactory`, `ServletExtension` |
| `…internal` in each | Not API |

### 4.4 Build

As the siblings **[R]**: sbt 2.1, Scala 3.9.0 LTS with 3.10.1 as Next, JDK 25, Scala.js 1.23, Node.js 26, a `projectMatrix` with rows for the JVM and Scala.js; the siblings' artifacts are consumed as published, from the local Ivy repository until the family is on Maven Central. The Scala.js rows are linked twice where direct style is tested: for JavaScript and for WebAssembly with JSPI (13). Conformance programs are `main` programs whose logs are compared with golden files on HotSpot, in a native image built with `--exact-reachability-metadata` and no metadata file, and on Node.js.

---

## 5. The HTTP core

All of this section is **[P]**. Signatures show the shape; details are settled in the phase that builds them.

### 5.1 The exchange

```scala
package com.anjunar.scalaee.http

trait HttpHandler:
  def handleRequest(exchange: HttpServerExchange): Unit

trait HttpServerExchange:
  // the request
  def requestMethod: String                      // Methods.Get, …
  def requestScheme: String
  def requestURI: String                         // as sent
  def requestPath: String                        // decoded, normalised
  def relativePath: String                       // what is left for the next handler; settable
  def queryString: String
  def queryParameters: Map[String, Seq[String]]
  def requestHeaders: HeaderMap
  def protocol: String                           // "HTTP/1.1"
  def sourceAddress: SocketAddress               // the peer, or what a trusted proxy reported
  def destinationAddress: SocketAddress
  def requestContentLength: Option[Long]

  // the response
  def statusCode: Int
  def statusCode_=(code: Int): Unit
  def responseHeaders: HeaderMap
  def isResponseStarted: Boolean                 // the head is on the wire: status and headers are final
  def responseBytesSent: Long                    // the body's bytes handed to the engine, after gzip (1.1)

  // bodies, without blocking (5.3)
  def requestReceiver: Receiver
  def responseSender: Sender

  // bodies, blocking (7.2)
  def canBlock: Boolean
  def startBlocking(): BlockingExchange          // inputStream, outputStream; throws where canBlock is false

  // control
  def dispatch(): Unit                           // the exchange stays open when the handler returns
  def dispatch(handler: HttpHandler): Unit       // run this handler after the current one has returned
  def execute(body: => Unit): Unit               // run body later on the exchange's execution (K5, F10; 7.5)
  def executionContext: ExecutionContext        // the same, for a Future's callbacks (7.5)
  def scheduler: Scheduler                       // the engine's clock and timers (6.1)
  def endExchange(): Unit
  def isComplete: Boolean
  def upgrade(protocol: String)(listener: Connection => Unit): Unit

  // listeners and state
  def addResponseCommitListener(listener: HttpServerExchange => Unit): Unit
  def addExchangeCompleteListener(listener: HttpServerExchange => Unit): Unit
  def getAttachment[T](key: AttachmentKey[T]): Option[T]
  def putAttachment[T](key: AttachmentKey[T], value: T): Option[T]
  def removeAttachment[T](key: AttachmentKey[T]): Option[T]
  def maxEntitySize: Long
  def maxEntitySize_=(bytes: Long): Unit
```

Rules, Undertow's where not said otherwise **(src)** (E-S4, K13 to K17):

1. **An exchange ends when its handler returns**, unless the handler dispatched it, or resumed reads or writes on it, as in Undertow. Ending means: the rest of the request body is drained or the connection is closed, a response without a body is sent if none was started, and the completion listeners run. The completion listeners run however the exchange ends: ended, aborted after the response started, or upgraded (S1 found an abort that skipped them, `docs/s1/report.md`). A handler never has to remember to close. A hand-over that cannot be accepted is answered with 503, as Undertow answers a rejected dispatch.
2. **A dispatched exchange is ended by its owner**: by `endExchange()`, or by a sender that finishes (5.3). An exchange nobody ends is ended by the request timeout (14).
3. **Headers are final once the response has started.** A change after that throws `IllegalStateException`. Undertow throws for the status code but silently drops a header set after the start; throwing for headers too is this design's deliberate difference (K15). Commit listeners run just before, in reverse order of registration, and may still change headers.
4. **An exchange belongs to one execution at a time.** It is not thread-safe; passing it on is a hand-over, as `dispatch` is. Code that holds the exchange on another execution (a callback of a `Future`, another thread) continues on the exchange's own through `execute(body)` (7.5). Undertow's practice, not stated in its Javadoc (K16).
5. **An exception out of a handler** is answered with 500 if the response has not started, 413 if it is the entity limit's (`RequestTooBigException`), and closes the connection otherwise. It is reported to the server's error listener, never swallowed.

Undertow deprecates `dispatch()` without arguments, because a completion on another thread can race the handler's return (K5). Here `dispatch()` and `dispatch(handler)` stay: the core owns the race, as S1's does with three atomic flags (started, committing, complete) changed by compare-and-set, so that a completion on another thread and the handler's return agree on who ends it (E-S5, E-S6), and `execute` is the way back onto the exchange's execution that the application's `SsrPageHandler` needs today (`getIoThread.execute`, E-S4 F10).

What is not taken over: `getIoThread` (replaced by `execute`), `isInIoThread`, `dispatch(executor, …)`, `getRequestChannel` and `getResponseChannel`, conduits and `addRequestWrapper` / `addResponseWrapper`. They expose XNIO. Body transformations (compression) are handlers that wrap the sender (5.4). **As built in S6 [V]** (E-S16): wrapping the sender would miss the blocking streams and the container's output, which write past it, so the exchange has `setResponseTransform(t: BodyTransform)`, three calls: `begin(exchange, declaredLength)` at the commit, after the commit listeners, while headers can change, says whether it applies; then every part of the body, a `Resource` included, passes `part`, and `end` gives the last bytes. A transformed response is chunked. Setting one after the start throws.

**The client gone** **[V]** (draft 0.12, XR-RS1). An exchange still open when its root handler returns is watched by its engine (`ExchangeConnection.watchClient`, 6.1). When its client goes away, the exchange ends as aborted with `isClientGone` set and its completion listeners run; nothing is reported to the error listener, and the cause is a `ClientAbortException` (a `java.io.IOException`, Tomcat's name). The container turns it into `AsyncListener.onError` (10.7).

### 5.2 Headers, methods, status, cookies

* `HeaderMap` maps header names to one or more values, compares names without case, keeps insertion order, and writes names as they were first given. It is mutable and belongs to its exchange. Names are plain strings: Undertow's `HttpString` exists to avoid decoding bytes, which is the engine's business here. `Headers`, `Methods` and `StatusCodes` hold the constants under Undertow's names (`Headers.ContentType`, in the family's capitalisation of constants).
* A value is checked when it is set: a carriage return, a line feed or a NUL in a header name or value throws. Response splitting is refused at this one place (14).
* `Cookie` is an immutable value with the attributes of RFC 6265 and its successors, `SameSite` and `Partitioned` among them, and a map for attributes yet unknown, as Servlet 6.0 added **(spec)** (K24). Parsing and rendering are shared code.
* The response's cookies are a collection that commit listeners can read and replace: the application sets `HttpOnly`, `SameSite` and `Secure` on the session cookie in a commit listener today (E-S4 F9). With the defaults of `SessionConfig` (9.2) it no longer needs to.
* Dates in headers (`Date`, `Expires`, `Last-Modified`) are written and read by a formatter of the core's own for the one fixed format of RFC 9110. `java.time` is not used: it needs a further library on Scala.js (JM 17).

### 5.3 The receiver and the sender

The exchange's two body interfaces never block, so they work on every platform, and they are the only ones a handler needs:

```scala
trait Receiver:
  def receiveFullBytes(callback: Array[Byte] => Unit, error: Throwable => Unit): Unit
  def receiveFullString(callback: String => Unit, error: Throwable => Unit, charset: Charset = UTF_8): Unit
  def receivePartialBytes(callback: (Array[Byte], Boolean) => Unit, error: Throwable => Unit): Unit
  def pause(): Unit                              // backpressure for partial reads
  def resume(): Unit

trait Sender:
  def send(text: String, charset: Charset = UTF_8): Unit           // sends and ends the exchange
  def send(bytes: Array[Byte]): Unit
  def send(bytes: Array[Byte], whenWritten: () => Unit, error: Throwable => Unit): Unit    // a part; the caller ends
  def send(resource: Resource): Unit             // a file: the platform's fastest path (6.4)
  def close(): Unit
```

* `receiveFull…` fails with status 413 when the body exceeds `maxEntitySize`, before it buffers more than the limit.
* **Added in S2 [V]**, for the layer above: `Sender.sendAndWait(bytes)` sends a part and waits until it has left, where the exchange can block (7.2), and throws `IllegalStateException` where it cannot; contract A writes through it (7.3). On the exchange, `fail(t)` is public (the container fails an exchange whose response broke after its start), and `reportError(t)` tells the server's error listener of a failure that a layer above answers itself, as the container's error pages do (8.7).
* The core has these as callbacks, as Undertow has **(src)** (K18), and adds `Future`-returning forms beside them (`receiveFullBytes(): Future[Array[Byte]]`). A callback runs on the exchange's execution.
* A body is an `Array[Byte]` in the API, where Undertow's sender takes `ByteBuffer` and `String` (K18): one body type on every platform, deliberately. On Node.js that costs one copy between a JavaScript buffer and a Scala array per chunk, measured in S0 **[V]** (B-S3, E-S7): 0.4 µs per kB linked to JavaScript, about 3.7 µs per kB linked to WebAssembly. Reading a 10 MB body whole cost 134 ms on JavaScript in S0, where a bare handler that counts the bytes takes 8 ms; the copy is not the cause, the receiver's path per chunk is, and S1 profiles it. Static files do not pay it: `send(resource)` hands the file to the platform.

### 5.4 Built-in handlers

Only what the application uses today or the container needs itself:

| Handler | Does |
|---|---|
| `PathHandler` | Longest prefix or exact path to a handler; sets `relativePath`. Mounts deployments under their context paths |
| `RoutingHandler` | Method and path template to a handler, with path parameters as an attachment. For small services without servlets |
| `ResourceHandler`, `ResourceManager` | Static files with `ETag`, `Last-Modified`, conditional requests, ranges, content types, no directory listing by default. The manager is an SPI: a directory on the JVM (`java.nio.file`) and on Node.js (`node:fs`), and one in memory (`ResourceManager.inMemory`). One over resources of the class path on the JVM, which drafts before 0.21 named, is not built: a program reads its resources into the one in memory or writes a manager of its own. Since S3 `ResourceHandler.serve(exchange, resource)` is public: the container's default servlet has chosen the resource itself and gives it to the handler to answer (8.4). `ResourceManager.precompressed` finds the compressed forms of a file beside it (1.2) |
| `RedirectHandler`, `ResponseCodeHandler` | As their names say |
| `EncodingHandler` | Response compression (gzip) by content type and size, through the platform's deflater: `java.util.zip` or `node:zlib` |
| `ProxyPeerAddressHandler` | What a trusted proxy says of a request's origin into `sourceAddress`, `requestScheme` and `Host`, from the fields the deployment says that proxy writes (`ProxyFields`); trusting is explicit and by address |
| `GracefulShutdownHandler` | Refuses new exchanges with 503 while the server stops, and completes a `Future` when the running ones have ended |
| `AccessLogHandler` | A line per request when its exchange completes, in Apache's common or combined format or a pattern of Undertow's tokens, to an `AccessLogReceiver` (1.1) |

**As built in S6** **[V]** (E-S16; `docs/differences-from-undertow.md` 1.2 compares them with Undertow's). `EncodingHandler(next, minimumSize = 256, compressible = EncodingHandler.textual)`: gzip when `Accept-Encoding` admits it (`gzip` or `*` with a weight above zero), the status has a body (not 1xx, 204, 206, 304), there is no `Content-Encoding`, the type is compressible (text, JSON, JavaScript, XML, SVG) and a declared length is at least the minimum; `HEAD` is never compressed. Every compressible response gets `Vary: Accept-Encoding`; a strong `ETag` of a compressed one becomes weak. One gzip member on both platforms, with a sync flush per part; on Node.js, whose `node:zlib` has no synchronous stream, each part is deflated on its own and the blocks follow each other (1.0 wrote a member per part, of which Chromium 156 reads only the first, E-S25). A resource is read in pieces of 64 KiB, each once the one before has left. `ProxyPeerAddressHandler(next, trusted, fields = ProxyFields.XForwarded)`, only from a peer `trusted` accepts (`ProxyPeerAddressHandler.trusting(addresses*)`): `XForwarded` reads `X-Forwarded-For` and `-Proto`, which the usual nginx configuration sets, `XForwardedWithHost` also `-Host` and `-Port`, `Forwarded` RFC 7239's field. A proxy passes on what it does not write, so the other fields of both families are the client's and are taken from the request (1.0 read `Forwarded` first, so that a client behind a proxy that writes `X-Forwarded-*` chose its own address, scheme and host; the review's SV-1); of a list the last element counts, the one the trusted proxy appended, where Undertow's handler takes the first; `unknown`, obfuscated names, bad ports and other schemes change nothing. `GracefulShutdownHandler(next)`: `shutdown()`, then 503 with `Connection: close` for new exchanges; `awaitShutdown: Future[Unit]` completes when the running ones have ended; `start()` opens it again; `activeExchanges`. The three conformance scenarios are identical on four targets.

**Files compressed ahead** **[V]** (1.2, E-S26). A browser's program has megabytes; compressing it for each request took 148 ms of the server's processor on the JVM and 238 ms of the event loop on Node.js, sending what was compressed ahead 8 and 7 ms. A build can do it once, and better, since Brotli's highest level takes seconds. `ResourceManager.precompressed` gives the same resources, each file with the compressed ones that lie beside it, `main.js.br` and `main.js.gz`, as `Resource.encodings`; `ResourceHandler.serve`, and with it the container's default servlet, answers with the one the client's `Accept-Encoding` gives the highest weight, Brotli before gzip where the weights are equal, and with the file itself where it accepts neither or prefers `identity`. The answer has the type of the file, `Content-Encoding`, and the length, `ETag` and `Last-Modified` of what is sent: each coding is a representation of its own (RFC 9110 8.8.3.3), a range counts its bytes. Every answer for a file that has compressed forms says `Vary: Accept-Encoding`, also the file itself. `EncodingHandler` around it leaves such an answer alone and compresses the rest.

* **By request of the deployment, not by default.** The two suffixes get a meaning: in a directory that others write to, whoever stores `report.txt.gz` decides what a browser gets for `report.txt`. A method of the manager, and not an option of the handler, reaches both callers of `serve`.
* **Not older than the file.** A development build that writes `main.js` again leaves the compressed forms of the release before. One that is more than two seconds older than its file is left alone, and an empty one too. Two seconds, because a ZIP archive stores times in steps of two, and a copy without the times writes the files one after another.
* **Looked up per request**, two more calls of `getResource` for a file, none for a directory or a 404. No cache: the engine's way to send a file (6.5) costs more than the lookup, and a new release in the directory is served at once.

**Origins** **[V]** (1.1, E-S25). `AllowedOrigins.own`, `own.and(origins*)` and `AllowedOrigins.any` say whose pages may make a browser send a request the server acts on: `allows(origin, host)` for a WebSocket handshake, `allowsRequest(method, header)` for a request whose method changes something, by `Sec-Fetch-Site` and else by `Origin`, as Go's `CrossOriginProtection` does it. The own origin has the host and port of `Host`; the scheme is not compared, since behind a proxy that ends TLS the server does not know it. A request without these fields comes from no browser and is allowed. The core calls it nowhere: Scala EE WebSocket and Scala EE Security do.

**The access log** **[V]** (1.1, the Anjunar stack audit's A-S3, E-S23). `AccessLogHandler(next, receiver, pattern = AccessLogHandler.Combined, user = _ => None)` adds a completion listener to every exchange it sees and hands one line to `receiver.logMessage` when the exchange completes: ended, aborted or upgraded, so a handler that throws is logged with its 500. It belongs outermost, `builder.wrapHandler(next => new AccessLogHandler(next, receiver))` (5.5). A request the engine refuses before any handler, a malformed head with its 400, is not logged, as with Undertow. The pattern is `common`, `combined` or a pattern of Undertow's short tokens: `%h` and `%a` (`sourceAddress`, no name lookup), `%A`, `%p`, `%v`, `%m`, `%U`, `%q`, `%H`, `%r`, `%s`, `%b` and `%B` (`responseBytesSent`), `%D` (milliseconds, as Undertow's; Apache's are microseconds), `%T`, `%t` (the request's start, in UTC, since the core has no time zones), `%u` (from `user`: the core knows no user, the servlet container's is the attachment `Authentication.Key`), `%l`, `%{i,Name}`, `%{o,Name}`, `%{c,Name}` and `%%`; an unknown token fails when the handler is made. Values from the request are written with `"` and `\` escaped and everything outside printable ASCII as `\xNN`, so that a request cannot forge a line. The receiver runs on the exchange's execution, and the core brings none: console output is the application's (4.2). Not taken from Undertow: the long forms (`%{REQUEST_LINE}`), `%I`, `%S`, the rotating file receiver and the default receiver's queue. `responseBytesSent` counts the bytes of the body as they are handed to the engine, after a transformation: not the head, not the chunked framing, 0 for a response with no body on the wire (to `HEAD`, 1xx, 204, 304).

Not built: the predicate language and its text syntax, the reverse proxy, rate limiting, the many handlers of `io.undertow.server.handlers`. Each is a handler an application can write in a few lines against 5.1; none belongs to "the smallest coherent foundation".

### 5.5 The server

```scala
val server = HttpServer.builder
  .addHttpListener(8080, "0.0.0.0")
  .addHttpsListener(8443, "0.0.0.0", tls)          // TlsConfiguration: platform-neutral, PEM files or the JVM's SSLContext
  .setHandler(root)
  .setOption(ServerOptions.MaxEntitySize, 10L * 1024 * 1024)
  .onError((exchange, error) => log.error("request failed", error))
  .build()

val bound: Future[Seq[ListenerInfo]] = server.start()    // completes when every listener accepts
val stopped: Future[Unit]            = server.stop()     // graceful: within ServerOptions.ShutdownTimeout
```

* The builder follows Undertow's `Undertow.builder()` **(src)** (K19). Undertow's `start()` binds synchronously and returns nothing; here `start` and `stop` return futures, because binding is asynchronous on Node.js; on the JVM `start` returns a completed one.
* Port 0 binds a free port; `ListenerInfo` tells which, for tests.
* **As built in S7** **[V]** (E-S17; XR-RS1 points 5 and 6, decided by the owner on 2026-12-08, E-S3). Two options, off by default and read by every engine. `ServerOptions.AllowEncodedSlash`: off, a `%2F` in the path is refused with 400 (Servlet 6.1 3.5.2, step 10); on, it is let through and stays `%2F` in the decoded path (`requestPath`, the servlet path, the path info), with every other `%` written `%25` (step 8), so that it never separates segments; `requestURI` keeps the target as sent, and an encoded backslash is refused either way. `ServerOptions.AllowHalfOpen`: off, a client that ends its side after its request counts as gone (10.7), as with `node:http`'s default; on, both engines answer it, as Undertow does, and close after the response.
* **After the parser review** **[V]** (draft 0.15, E-S19, `docs/parser-review/fixes.md`). `ServerOptions.MaxConnections` (`max-connections`, default 0, no limit) caps the connections each listener keeps open: on the JVM one more is closed as soon as it is accepted, on Node.js it is `server.maxConnections` (F-11). On the JVM `ServerOptions.RequestTimeout` also bounds the reading of the body, from the end of the head, for the receiver and for a blocking handler: a body still arriving after it fails with 408 and its connection closes; `BodyTimeout` still bounds each read. The decoded path (`requestPath`, `relativePath`, the servlet path, the path info) follows Servlet 6.1 3.5.2: path parameters and empty segments other than the last are removed, and `requestURI` keeps them (F-2, F-4). `upgrade` switches only an HTTP/1.1 request that listed the protocol in `Upgrade`, has the `upgrade` connection option, no content and no `Expect: 100-continue` (RFC 9110 7.8, F-9). A final status is 200 to 599, and a response `Content-Length` is 1 to 18 digits (F-10).
* **A write time-out, and wrapping the root** **[V]** (1.1, the Anjunar stack audit's A-S2, E-S22). `ServerOptions.WriteTimeout` (`write-timeout-millis`, 30,000): a write of a response that the client does not take for this long fails with `WriteTimeoutException`, which the handler hears in the sender's `error`, and the connection closes. On the JVM a write goes out in pieces of 64 KiB and each piece may wait the whole time-out, so that a client that reads slowly but keeps reading is not cut off; on Node.js a write waiting for `drain` may go that long without progress. It bounds the writes of an upgraded connection too, on the JVM since A-S2 and on Node.js since XR-W2 (E-S24), in pieces of 64 KiB on both. 0 sets none, as in 1.0, where a client that stopped reading held the writing thread for ever: the audit found it for the TLS listener the application serves without a proxy. `Builder.wrapHandler(wrapper)` puts a handler in front of the root handler set so far, and of two wrappers the later is outermost; it is how code that adjusts a builder it did not fill, Servlet CDI's `HttpServerCustomizer` above all (12.2), puts handlers in front of the deployment.
* The engine is chosen by the platform; `HttpServer.builder.engine(Engine.inMemory)` chooses another (6.3).
* On the JVM the listener's accepting thread is a platform thread, so that a program whose `main` returns keeps running while the server does; on Node.js the listening socket keeps the process alive. The same `main` works on both.

### 5.6 Sessions

Sessions are part of the core, as in Undertow, where `io.undertow.server.session` is in `undertow-core` **(src)** (K12). Decided by the owner with Q-S15 **[D]** (E-S3), so that a handler without servlets has sessions and the container's sessions are a view of the core's.

| Undertow **(src)** (`undertow-core` 2.4.3, `io.undertow.server.session`) | Scala EE (`com.anjunar.scalaee.http.session`) **[P]** |
|---|---|
| `SessionManager`: `createSession(exchange, config)`, `getSession(exchange, config)`, `getSession(id)`, listeners, `setDefaultSessionTimeout`, `start`, `stop`, statistics | `SessionManager`, the SPI: `create(exchange, config)`, `find(exchange, config): Option[Session]`, `find(id)`, `changeId` (through the session), the ids and the count of sessions, listeners, the default timeout, `start` and `stop` returning futures (5.5). Statistics later |
| `InMemorySessionManager` | `InMemorySessionManager`: expiry checked exactly when a request names a session, and by a sweep every few seconds on the engine's scheduler for sessions nobody asks for (Undertow's own approach is a timer per session); a cap on the number of sessions, beyond which the oldest inactive session is evicted or creation fails with 503, by configuration (9.3) |
| `Session`: id, creation and last-access time, maximum inactive interval, attributes, `invalidate(exchange)`, `changeSessionId(exchange, config)`, `requestDone(exchange)` | `Session`: the same members in Scala types (`Option` for an absent attribute); `requestDone` is how the manager counts the requests of a session that are still running, which XR-S2's first point needs (9.5) |
| `SessionConfig` with `SessionCookieConfig`, `PathParameterSessionConfig`, `SslSessionConfig`; `rewriteUrl` | `SessionConfig`: where the id is found and written. One implementation, the cookie (9.2); no path parameter, no TLS session, no `rewriteUrl` (K35, 18.3) |
| `SessionIdGenerator`, `SecureRandomSessionIdGenerator` | `SessionIdGenerator`: 128 bits from the platform's cryptographic generator behind the engine's seam (9.2) |
| `SessionListener`: created, destroyed with a reason, attribute added, updated, removed, id changed | `SessionListener`, the same events, with the reason as a Scala enum (timeout, invalidated, undeployed, and evicted for the cap) |
| `SessionAttachmentHandler` puts the manager and the config on the exchange as attachments | `SessionHandler`, the same role; `Sessions.find(exchange)` and `Sessions.getOrCreate(exchange)` read them |

The container (9) uses the core's manager for its deployment: `HttpSession` is a view of a core `Session` that adds the servlet context, `isNew` and the servlet listeners, which are fed from `SessionListener`. CDI's `SessionState` is kept with the core session (9.5). A program that deploys servlets and also has handlers in front of them sees one session in both, through one manager.

---

## 6. The engines

### 6.1 The seam

**[P]** An engine turns the platform's connections into exchanges and back. The shared core holds everything that can be shared: the exchange's state machine, the header map, the rules of 5.1, limits, the sender and the receiver's buffering. What an engine implements is narrow:

| The engine | Does |
|---|---|
| Listens | binds addresses, accepts connections, plain or TLS |
| Reads | gives the core a request head (method, target, version, headers) and then the body in chunks, on demand |
| Writes | takes a response head and body chunks; reports when a write has left; knows how to send a file |
| Schedules | timers for timeouts; "run this later on this exchange's execution" |
| Upgrades | hands the raw connection over after a 101 |
| Ends | closes or reuses the connection as the core decides |
| Watches | tells the core when the client of an exchange left open after its root handler goes away (`watchClient`, draft 0.12, XR-RS1): the JVM's engine reads ahead on the idle connection, Node's listens for the response's `close`, the in-memory engine's test calls `disconnect` |

The seam is internal in 1.0 (`http.spi` is public for the family's own modules, not a compatibility promise) **[E]**. It becomes API when a second engine for one platform exists.

**At the freeze of S7** **[V]** (E-S17): decided so. `apiCheck` does not count `http.spi` as API, with two exceptions that are: `Scheduler` and `Cancellable`, which `ServletRequest.scheduler` and `AsyncContext.schedule` return since draft 0.12 (10.7), and which therefore carry the compatibility promise (`api-check/exclusions.txt`). The seam's `block` changed in S7 on the JVM (10.7).

### 6.2 The JVM's engine

**[D]** (Q-S2, E-S3) An engine of the project's own, on `java.net.ServerSocket` and `Socket`, with a virtual thread per connection (on Windows a platform thread, below). Until the hardening of S6 and a review it was documented to run behind a proxy that normalises requests (14). Both are done, and the review's findings are fixed (draft 0.15), so a proxy is now recommended rather than required. The design of its parts below is **[P]**:

* **Reading and writing block.** The connection's virtual thread reads the request head, runs the handler chain, writes the response and loops for the next request of a kept-alive connection. There is no selector, no state machine spread over callbacks and no buffer pool: the stack is the state.
* **HTTP/1.1 as RFC 9112 defines it**, strictly (14): request line, headers, `Content-Length` and chunked bodies, `Expect: 100-continue`, keep-alive, `Connection: close`, `HEAD`, upgrade. Pipelined requests are answered in order, one after the other. HTTP/1.0 requests are answered and the connection closed.
* **TLS** through `SSLSocket` from an `SSLContext`, with ALPN offering `http/1.1`. The JDK does the protocol.
* **A dispatched exchange** leaves its connection's thread parked until the exchange ends; whoever completes the exchange (another virtual thread, an executor) wakes it. An asynchronous servlet therefore costs a parked virtual thread, not a pool thread.
* **In a native image** virtual threads and `SSLSocket` work with GraalVM 25, `--exact-reachability-metadata` and no metadata file **[V]** (A-S2, E-S6: 5,000 requests on 200 kept-alive connections, each on a virtual thread; TLSv1.3 with ALPN); nothing in the engine uses reflection or resources.
* **Measured in S0** **[V]** (E-S6): as strict as Undertow or stricter on all 98 requests of the malformed-request corpus, refusing 17 that Undertow accepts; 0.74 of Undertow's core throughput and 0.96 of its servlet path for a small response at 64 kept-alive connections, with a lower p99 (B-S1).
* **As built in S6** **[V]** (E-S16). TLS listeners: `addHttpsListener(port, host, tls)` with a `TlsConfiguration` from PEM text (a PKCS#8 key of RSA, EC, Ed25519 or Ed448 and its chain, put in a PKCS#12 store in memory) or from an `SSLContext` (`JvmTls.configuration`); an `SSLServerSocket` offering `http/1.1` by ALPN; on a TLS connection the graceful close skips the half-close, which `SSLSocket` does not support. An idle kept-alive connection gives up its input and output buffers (16 KiB each) after a second and gets them back with the next request's first byte: 4 KiB of heap per idle connection instead of 35 (B-S6). The body readers answer a body cut off inside a chunk line or trailer with 400 and a body read that times out with 408; both were 500 before the fuzzing found them (14).

* **Closing lingers** **[V]** (1.1, the Anjunar stack audit's A-S4, E-S21). A connection that closes shuts its output after the last response and keeps reading and dropping what the client still sends: until the client ends, nothing came for two seconds, or ten passed, as nginx's lingering close does. A close with unread input resets the connection, and a client still sending a body the server refused (413) then lost the answer it had not read yet; on Windows that showed as the flaky "no answer" of `stream-over-the-entity-limit`. Until 1.1 the engine stopped after 256 KiB or 200 ms. Node's engine does the same in its own way (6.3); TLS has no half close and closes as before.
* **The write time-out** **[V]** (1.1, A-S2, E-S22). The socket's output stream notes when a write began, and a write longer than 64 KiB goes out in pieces, each noted on its own. One watchdog on the engine's timer looks at every connection each quarter of the time-out, at most every second, and closes a connection whose write has waited longer: with `SO_LINGER` 0, so that the close resets, since nothing more can reach a client that takes nothing, and an `SSLSocket` closed so does not wait for the write lock its stuck write holds; on a virtual thread of its own, so that the watchdog never waits. The stuck write then fails, and it and every later write of the connection throw `WriteTimeoutException`. There is no timer per write.
* **On Windows the threads that read are platform threads** **[V]** (1.1.2, E-S27). While one virtual thread waits to read from a socket, Windows does not always tell the JDK that the socket can be written again, and another virtual thread that waits to write never goes on (JDK-8334574, open; the JDK asks Windows through one completion port for reads and another one for writes). A write waits only when the client takes a response slower than it comes, so it showed with large ones: with a slow client, one in eight asynchronous responses of 2 MB stood still, one in three while the request's body was still read, and one in two on an upgraded connection. One of the two on a platform thread is enough, measured in every combination, and only the engine's own threads are in its hands: a handler writes on any thread. So the connection's thread and the client watcher are platform threads there, daemons as virtual ones are. A new connection costs 0.2 to 0.4 ms more and an open one about 0.1 MB, a request on a kept-alive one takes a third less time. A platform thread waits differently there: closing the socket wakes it, shutting its input or output on another thread does not. So an upgraded connection without an idle time-out looks once a second whether it has one meanwhile, and the write time-out takes the read time-out away before it closes a TLS socket, which would wait that long for a last byte. When Windows has no thread left, a new connection is closed at once, as one more than `MaxConnections` is, and accepting goes on. What is left to a handler: on Windows it must not read the body on a virtual thread of its own while another virtual thread writes the response.
Why not what exists (the alternatives of Q-S2, weighed in 17.3.2): the JDK's `jdk.httpserver` reads HTTP/1.1 and would save the parser, but it has no upgrade, so no WebSocket, and leaves limits, timeouts and `100-continue` to its own judgement; Undertow's core or Netty as the engine would be a wrapper, not the new implementation the request asks for, and would bring XNIO or Netty's own threading into a native image. The proof of concept builds a `jdk.httpserver` engine in a hundred lines anyway, to have a baseline to measure against (18.1).

### 6.3 Node's engine

**[P]** Facades over `node:http` and `node:https`:

* `http.createServer` gives a request and a response object per exchange. Node has parsed the head with its own parser, and handles keep-alive, chunked encoding, `100-continue` and pipelining. The engine maps them to the seam: the request's `data` and `end` events feed the receiver, with `pause()` and `resume()` as backpressure; writes go to the response, with `drain` as "the write has left".
* TLS is `https.createServer` with PEM material. Upgrade is the server's `upgrade` event, which hands over the socket. **As built in S6 [V]** (E-S16): the same `TlsConfiguration`'s PEM text as `cert` and `key`, `ALPNProtocols: ["http/1.1"]`; a configuration made from a JVM `SSLContext` is refused with `IllegalArgumentException`. The TLS check gives the same 15 answers as on the JVM, linked to JavaScript and to WebAssembly.
* Timeouts use Node's own (`headersTimeout`, `requestTimeout`, `keepAliveTimeout`), set from the same `ServerOptions`.
* A handler runs inside the event's callback. What it may do there is the subject of section 7.
* **A body nobody read to its end** **[V]** (1.1, A-S4, E-S21): the response is sent at once and ended only once the client has sent the rest, which is dropped, or after the same two and ten seconds as on the JVM. Node closes a connection right after the end of a response that closes it, which reset a client still sending a refused body. A response with chunks therefore ends late when its request's body was not read.
* **The write time-out** **[V]** (1.1, A-S2, E-S22): while a write waits for `drain`, the response's socket has `WriteTimeout` as its time-out (`response.setTimeout`). Node counts a write that makes progress as activity, so only a client that takes nothing for that long is cut off. Its `timeout` event destroys the response, and the waiting writes fail with `WriteTimeoutException`. `drain` clears the time-out; after `finish` Node's keep-alive time-out takes the socket's time-out over. **For an upgraded connection** **[V]** (1.1, XR-W2 from Scala EE WebSocket, E-S24) the socket's time-out is the idle time-out, so the write time-out has a timer of its own: a write goes to the socket in pieces of 64 KiB, as on the JVM; while pieces are out, one timer on the engine's scheduler looks when the last of them left, and when none has left for `WriteTimeout` every waiting write fails with `WriteTimeoutException`, the reader hears it in `error`, and the socket is destroyed. Reads do not count here, unlike Node's own time-out: a client that sends but takes nothing is cut off.

* **No event ends the process** **[V]** (1.0.1 and 1.1, E-S25). Node gives the socket of an `upgrade` or `connect` event away without a listener for its errors, and an `error` event that nobody hears ends the process: one client that sent such a request, refused or not, and reset the connection ended the server (the security review's SV-7). The engine listens before it does anything else with the socket, and answers 500 for what escapes a handler's turn instead of throwing it out of Node's event. Sockets of refused upgrades are no longer kept for `stop`.

The engine trusts Node's parser for what only the parser sees, and checks the rest itself. S0 measured the difference **[V]** (E-S7): `node:http` accepts ten malformed requests of the corpus that the JVM's engine refuses (two spaces in the request line, versions 2.0 and 0.9, a second `Host`, a `Host` with a space or user information, 300 headers, `Transfer-Encoding: gzip, chunked`, `Transfer-Encoding` in HTTP/1.0, a 10 kB chunk extension) and refuses the valid `HTTP/1.2`. Seven of the ten are visible in what `IncomingMessage` exposes (`httpVersion`, `rawHeaders`), so the core applies the JVM engine's head checks after Node's parser too **[P]**; what remains differs only where Node's parser decides first, and is recorded by the wire tests, not hidden (G-S6, R-S4, 18.3).

Two details S0 found on the way: after `response.end()` Node emits no `drain` for writes that were waiting, and `close` follows; the engine therefore listens to `drain`, `finish` and `close` once per response and releases every waiting write. And A-S7 holds **[V]** (E-S7, E-S8): backpressure in both directions through `pause`, `resume`, `write`'s result and `drain`; `100-continue` through `checkContinue`; upgrade with the raw socket; timeouts through `headersTimeout`, `requestTimeout` and `keepAliveTimeout`.

### 6.4 The in-memory engine

**[P]** `Engine.inMemory` accepts requests as values and gives responses as values, without a socket, on the caller's execution or on a scheduler it is given. It is shared code. It serves three purposes: the conformance programs of the core and of the container run on it and so are byte-identical on every platform by construction; the test kit is built on it (4.1); and a REST layer's tests need no port. It is also where the container's own code is exercised on Node.js with deterministic interleaving: the scheduler of a test decides in which order two requests' continuations run.

The test kit, as built in S5 **[V]** (E-S15): `ServletTestKit.deploy(info)` deploys and starts a `DeploymentInfo` on the in-memory engine and returns a `TestServer` with `get`, `post`, `send` and `request` (responses as values), the engine's scheduler (`advance`, `runAll`, or `autoRun` for a deployment whose asynchronous turns should simply run), the errors the engine saw, and `client()`, a `TestClient` with a cookie jar that keeps the session across requests. It depends on no test framework.

**[V]** Draft 0.12: `InMemoryEngine.disconnect(response)` (and the test kit's `TestServer.disconnect`) lets a test's client go away from an open exchange (10.7).

### 6.5 Files

`Sender.send(resource)` of a file is the engine's, and the file is never read whole into memory. On the JVM a
`FileChannel` reads the range into one buffer of 64 KiB, piece by piece, each written framed under the connection's
write lock; not `FileChannel.transferTo`, as drafts before 0.21 said: the engine writes through the socket's stream,
which TLS, the chunked framing and the write time-out wrap, and `transferTo` reaches none of them. On Node.js a read
stream of the range, paused while a piece waits for `drain`. A resource that is not a file, and any resource while a
body transformation applies (gzip, 5.4), is read through `Resource.read` and written as bytes.

---

## 7. The execution model

### 7.1 One request, one execution

**[P]** (ADR-S03) Undertow's two kinds of thread are replaced by one notion: a request has an execution, and the platform says what that is.

| Platform | A request runs on | May a handler block? | What a suspended request costs |
|---|---|---|---|
| JVM, native image | The connection's virtual thread (on Windows a platform thread, 6.2) | Yes, always | A parked thread |
| Node.js, JavaScript backend | The event loop, in one or more turns | No | A closure |
| Node.js, WebAssembly backend with JSPI | The event loop; each request inside its own `js.async` block | Yes, where it waits on a promise: it suspends, and the event loop goes on | A suspended WebAssembly stack |

The third row is what makes direct style on Node.js possible. Scala.js's WebAssembly backend is stable since 1.22; with JSPI, `js.await` may suspend anywhere below a `js.async` block, as long as no JavaScript frame lies between the two; it needs an ES module, a single module, no `@JSExport`, and Node.js 25 or later (doc, E-S2; ORM E-O9). The container calls each handler chain from inside a `js.async` block, so a servlet's blocking read is a `js.await` on the next chunk. S0 verified it with the family's stack **[V]** (A-S3, E-S8, E-S9): blocking reads and flushes with backpressure, 50 requests suspended at once, `100-continue` on the first read, failures after a suspension; CDI's test program and Reflection's link check print on WebAssembly exactly what they print on JavaScript; the container with CDI runs there. A turn per request costs 12 % of throughput on a small response, a suspension 2 % more (B-S5). One pitfall: Scala.js 1.23's compiler crashes when `js.async` is given a by-name parameter directly; the primitive passes a block that calls a closure.

**As built in S4** **[V]** (E-S14). The third row is a choice of the server, not of the platform: `ServerOptions.DirectStyle` (default false) on Node's engine. Without it a program linked to WebAssembly behaves as one linked to JavaScript, every turn synchronous and contract B the default. With it, every turn of an exchange (the handler chain and everything queued with `execute`) is a `js.async` block, `exchange.canBlock` is true, a blocking read takes one chunk at a time and pauses the request until it is read, and a flush waits for the drain. The engine refuses to start with the option where the program is linked to JavaScript. Because the engine's code contains `js.async`, every program linked to WebAssembly needs JSPI enabled in its linker configuration (`withWasmFeatures(_.withUseJSPI(true))`), whether or not it turns direct style on. The container's own `Suspension` primitive is in the core (7.4); B-S5 as built is 8 to 11 % for the turn and one suspension (15.2).

**Every turn of an exchange runs on the exchange's execution** **[P]** (S0, E-S9). A later turn of a request, whatever starts it (`AsyncContext.start`, a completion from a pool thread, a `Future`'s callback through `completeWith`, a listener), is queued with `execute` (5.1) and runs where the exchange runs: on the JVM on the connection's virtual thread, which is idle while the request is asynchronous; on Node.js in a later turn of the event loop, inside its own `js.async` block under JSPI. So a request begins and ends on the same execution, and an integration's per-request state (CDI's request context) is activated and destroyed in the same place.

### 7.2 What a handler may assume

* `exchange.canBlock` says whether blocking calls are possible: `true` on the JVM and under JSPI, `false` on the JavaScript backend.
* `startBlocking()` gives streams. Where `canBlock` is false it throws `IllegalStateException` with a message that names the two ways out (the receiver, or the buffered mode of 7.3). It never deadlocks and never busy-waits.
* A handler that only uses the receiver and the sender is correct on every platform. The built-in handlers are written that way.
* `dispatch()` has one meaning left: the exchange outlives the handler's return. On the JVM the engine parks; on Node.js nothing needs to happen at all.

### 7.3 Servlets on a platform that cannot block

The Servlet API's `service(request, response)` is synchronous: when it returns, the response is complete unless the servlet started asynchronous processing (Spec ch. 2). The container offers a servlet three contracts and chooses by platform and by what the servlet does **[D]** (ADR-S05, Q-S1, E-S3):

| | Contract | JVM | Node.js, JavaScript | Node.js, WebAssembly with JSPI |
|---|---|---|---|---|
| A | **Blocking, streaming.** `getInputStream.read` waits for the client; `flush` waits for the socket | Yes | No | Yes |
| B | **Blocking, buffered.** The container has read the whole request body, up to the limit, before it calls `service`; the streams and `getParameter`, `getParts` read from memory. Output is written through without waiting for the socket; Node buffers what the client has not taken | Not needed; available per servlet as an option | Yes: the default for every synchronous servlet | Available |
| C | **Asynchronous.** `startAsync`, `ReadListener`, `WriteListener`, completion by `complete()` or a `Future` (10) | Yes | Yes | Yes |

What follows from contract B:

* **A synchronous servlet written for the JVM runs on Node.js unchanged** as long as its request fits the entity limit and it does not rely on talking to the client while it reads, which a request-response servlet does not. All three of the application's servlets read their body as a whole with a limit **(src)** (2.2).
* **Uploads larger than memory allows need contract A or C.** The limit is `maxEntitySize`, per server, per deployment, per path (a handler in front sets it on the exchange) or per servlet (`@MultipartConfig` carries one already).
* **A long response is not held back**: output goes to the socket as it is written. What is lost is backpressure: a servlet that writes faster than the client reads fills Node's buffer instead of waiting. The container counts what is pending and fails the request beyond a limit, rather than letting the process grow (14).
* **Anything else that would block is not solved by B.** A servlet that calls a database through an API that returns a `Future` on Node.js cannot wait for it in `service`; it uses contract C, or the program is linked for WebAssembly, where the ORM's direct style and contract A are the same mechanism (ORM 10.1). This is why Q-S1 was weighed with the ORM's Q-O5, which stays open in the ORM's document: the three contracts hold under either answer.

The mode is visible: `request.isBodyBuffered`, and the deployment report lists the contract each servlet runs under on the platform it was built for. It is never chosen silently against a declaration: a servlet marked `@Streaming` (11.2) fails deployment on a platform that cannot give it contract A.

**As built in S4** **[V]** (E-S14): the default is contract A wherever the exchange can block, which on Node.js linked to WebAssembly means under `ServerOptions.DirectStyle` (7.1), and B elsewhere; `setBufferRequestBody(true)` on a servlet gives B everywhere. The message of a refused `@Streaming` servlet names the option. W106, a servlet that refuses a buffered body where the exchange cannot block, is raised only for a servlet that is not asynchronous: an asynchronous servlet reads with a `ReadListener`, which works under either contract (10.3).

### 7.4 Request-bound state

Inside the core and the container the exchange is passed as an argument. Nothing in them reads "the current request" from a thread-local **[P]**. `ServletRequestContext.current()`, Undertow's way **(src)** (K11), is not offered.

The siblings do bind state to the thread, for good reasons, and on Scala.js "the thread" is the whole program:

| Sibling | State | On the JVM | On Node.js, one synchronous turn per request | On Node.js, a request that suspends |
|---|---|---|---|---|
| CDI | The active request and session context, behind an internal seam: a `ThreadLocal` on the JVM, a single variable on Scala.js **[D]** (CDI 7.5) | Per virtual thread: correct | Correct: bound when the turn starts, unbound when it ends | Wrong without help, reproduced **[V]** (E-S9): a second request binds its context while the first is suspended; the first resumes into the second's bean, the second finds no context, no bean is destroyed, and the last context stays bound after both |
| Property | The propagation context, one per thread, "empty between operations" **[D]** (Prop. ADR-P09) **(src)** | Correct | Correct | Correct only if no suspension happens inside a batch or a delivery |
| The mapper | A call, a prepared change and a tracked model belong to one thread (JM 17) | Correct | Correct | As Property |

So contract B and the callbacks of contract C are safe with the siblings as they are: the container binds CDI's contexts around every turn it starts, through `Contexts.Snapshot.run`, which exists for exactly this (CDI 7.5). S0 verified this for contract B and C on all four targets **[V]** (A-S5, E-S9): three asynchronous requests of one session, interleaved and completed three ways (`AsyncContext.start`, plain code inside a snapshot, a `Future` on `Contexts.propagating`), each saw its own request bean, each bean was destroyed once, and code outside every turn found no context. Contract A on Node.js is not safe without help: a suspension happens inside the servlet, where the container has no turn to wrap. S0 tried the three ways **[V]** (A-S4, E-S9):

1. CDI's seam on Scala.js reads from Node's `AsyncLocalStorage`, entered by the container per request. The platform half works: a store entered with `run` survives a JSPI suspension, each turn sees its own, and the caller sees none afterwards. `enterWith` leaks the store to the caller. CDI's seam would have to change, and every suspension in the process would pay for Node's async hooks.
2. The family's one suspension primitive saves the bound contexts before and restores them after. With CDI as built this needs no change in CDI: the primitive takes an empty snapshot where nothing is active (`Contexts.snapshot()` between turns) and runs every `js.await` inside it, so a suspended turn unbinds its contexts and gets them back when it resumes, because `Snapshot.run` restores what was bound before. Both interleaved requests saw their own bean, both beans were destroyed, nothing stayed bound, and no suspension was left pending.
3. Direct style on Node.js without request-scoped beans. Not needed.

**Way 2 is chosen** **[P]**. It is this project's to build in its engine and container (5.1, 7.1); what is left for CDI is narrower than draft 0.2 said (XR-S1): a named empty snapshot instead of one taken by convention, and the same rule for siblings that suspend on their own (the ORM). For Property the rule "no suspension inside a batch" may simply be stated, or guarded by an assertion (XR-S3); S0 did not exercise it.

**Way 2 as built in S4** **[V]** (E-S14). The primitive is `com.anjunar.scalaee.http.spi.Suspension`, shared code in the core: `addInterceptor` and `removeInterceptor` keep one list of `SuspensionInterceptor`s for the process (an atomic reference, no lock), and `run` passes a suspension through all of them. Node's engine suspends only there. An integration adds its interceptor once; for CDI it is `around(suspend) = none.run(suspend())` with `none` the snapshot taken outside every turn. `servlet-cdi-wasm` shows it with CDI as built over real sockets: two requests suspended in their blocking reads, interleaved, each find their own request-scoped bean afterwards, both beans are destroyed and no context is active afterwards; without the interceptor the run shows S0's failure. S5's web module adds the interceptor (12.2).

### 7.5 Concurrency inside the container

* On the JVM, requests run in parallel. The container's shared structures (the deployment's tables after start, the session store) are immutable or concurrent; an exchange, a request and a response belong to one execution at a time (5.1, rule 4).
* A servlet instance serves all its requests, concurrently on the JVM, as the specification says (Spec ch. 2). Its fields are shared state on the JVM and effectively so on Node.js once a request can suspend.
* Requests of one session run concurrently and share the session (9.3).
* The container starts no thread of its own on the JVM beyond what the engine does, and uses no executor. `AsyncContext.start` runs its body as a turn on the exchange's execution: on the JVM the connection's virtual thread, which is idle while the request is asynchronous; on Node.js a later turn (7.1, 10.2). S0 verified the effect on HotSpot and in a native image **[V]** (E-S9): 30 asynchronous requests completed from pool threads all ended on their connection's virtual thread, never on a pool thread.
* `AsyncContext.complete()` or `dispatch` from outside a turn of the request hands the rest to the exchange's execution with `execute` (5.1, rule 4) **[P]**. A servlet may therefore complete from any thread, as the specification allows, and the request still ends where it began.

---

## 8. The servlet container

All of this section is **[P]**. Where it says "as the specification", the chapter is named and the wording was read **(spec)** (E-S4).

### 8.1 The container as handlers

As in Undertow **(src)** (K6, K7), a deployed web application is an `HttpHandler`. S0's prototype of this section passed the same checks on HotSpot, in a native image and on Node.js with both backends (E-S6 to E-S9). What it is made of:

```text
engine ─▶ the application's handlers ─▶ PathHandler (context paths)
                                              │
        ┌─────────────────────────────────────┘
        ▼
  initial wrappers                       addInitialHandlerChainWrapper
        ▼
  ServletInitialHandler                  match the path (8.4); build the request and response;
        │                                bind the request for integrations (thread set-up actions)
        ▼
  outer wrappers                         addOuterHandlerChainWrapper
        ▼
  request listeners, session touch       ServletRequestListener.requestInitialized
        ▼
  inner wrappers                         addInnerHandlerChainWrapper
        ▼
  filter chain ─▶ servlet                for this dispatcher type (8.5)
        ▼
  completion                             error pages (8.7); flush; requestDestroyed; unless asynchronous (10)
```

The three wrapper points and their names are Undertow's **(src)** (K8). The application uses the first one today to put its own handlers in front of the servlets (E-S1); with the core public, it can equally compose them outside with a `PathHandler`.

*Thread set-up actions* keep their role under a neutral name, `RequestSetupAction`: an integration wraps "the rest of the request" to bind and unbind what it needs. The CDI module is one (12.2). An action is told whether the request ends inside its wrap or continues asynchronously, and is called again around every later turn of an asynchronous request (10.3).

### 8.2 Deployment

Two sources describe a deployment, and they combine:

**Programmatic**, as Undertow's `DeploymentInfo` **(src)** (K20):

```scala
import com.anjunar.scalaee.servlet.container.*

val info = Servlets.deployment
  .setDeploymentName("stack")
  .setContextPath("/")
  .addServlet(Servlets.servlet("mcp", Reflection.of[McpGateway]).addMapping("/mcp").addMapping("/.well-known/oauth-protected-resource"))
  .addFilter(Servlets.filter("tenant", Reflection.of[TenantFilter]))
  .addFilterUrlMapping("tenant", "/*", DispatcherType.Request)
  .addListener(Servlets.listener(Reflection.of[Startup]))
  .addInitialHandlerChainWrapper(next => new SecurityHeadersHandler(next))
  .setSessionConfig(SessionConfig.cookie.withName("SID").withSameSite(SameSite.Lax).withSecure(true))
  .setDefaultSessionTimeout(30.minutes)
  .setResourceManager(ResourceManager.directory(staticPath))

val manager = Servlets.defaultContainer.addDeployment(info)
manager.deploy()
val handler: HttpHandler = manager.start()
```

Classes are named by Reflection's `ClassDescriptor`, where Undertow takes a `Class` (CDI 11.1 has the same mapping).

**Discovered.** `info.discover()` adds every class of Reflection's registry that carries `@WebServlet`, `@WebFilter` or `@WebListener` (`registry.annotatedWith`, Refl. guide 3), and runs every `ServletContainerInitializer` that carries `@HandlesTypes`, giving each the described classes that extend a type it names or carry an annotation it names. `discover(packages*)` limits it. Discovery is a call, not a default: a program that deploys two applications decides which classes belong to which. **As built in S2 [V]:** an initializer is found by its `@HandlesTypes`, not as a subtype, because under `reflectionScope := Annotated` only annotated classes are described; one that handles nothing carries an empty `@HandlesTypes()`, or is added with `Servlets.initializer`. The classes are added in the order of their names. A class that carries an annotation of its kind wrongly is problem W109 (W111 for `@HandlesTypes`).

What is gone and why: `web.xml`, `web-fragment.xml`, fragment ordering and `metadata-complete` (there is one closed world and one place that describes it); `ServletContext.addServlet(String className)` by class name (no class is loaded by name; the forms that take a descriptor or an instance remain); JSP configuration.

**Lifecycle.** `deploy()` builds and validates: every mapping is legal and unique (two servlets on one pattern fail, as Spec ch. 12 requires), every filter mapping names a servlet that exists, every class has a described public constructor or an instance factory, every `@Streaming` servlet can stream on this platform. Problems are collected and thrown together, each with a stable code (`W101` …), as CDI's are. `start()` runs the initializers, creates the listeners, fires `contextInitialized`, creates filters and the servlets with `loadOnStartup`, and returns the handler. `stop()` and `undeploy()` reverse it: `destroy` on servlets and filters, `contextDestroyed`, sessions invalidated.

**As built in S2 [V].** The codes, each shown by a negative test of the conformance program (`deploy-W101-…` to `deploy-W110-…`, `deploy-W109-W111-discovery`):

| Code | Problem |
|---|---|
| W101 | One URL pattern mapped to two servlets (Spec 12.2) |
| W102 | A filter mapping that names an unknown filter, or a filter mapped to an unknown servlet name (`*` is every servlet) |
| W103 | An illegal URL pattern. Stricter than Spec 12.2, which takes any other string as an exact pattern: a `*` is legal only in `/…/*` and `*.ext`, so `/a*` and `/a/*.do` are refused, as Tomcat refuses the latter |
| W104 | A described class with no public no-argument constructor, and no instance factory (8.3) |
| W105 | Two servlets, or two filters, of one name |
| W106 | A `@Streaming` servlet, or one that refuses a buffered body, where the platform cannot give contract A (7.3) |
| W107 | Error pages: a location without `/`, a status and an exception type on one page, two pages for one status or one type, a status that is no error, two default pages |
| W108 | A listener of none of the types of 8.6 |
| W109 | A discovered annotation on a class of the wrong kind, `@WebServlet` with both `value` and `urlPatterns` or with neither |
| W110 | An illegal context path: `""` for the root, else `/name` without a trailing slash |
| W111 | `@HandlesTypes` on a class that is no `ServletContainerInitializer` |
| W112 | A welcome page that is empty or begins or ends with a slash (S3, 8.4) |
| W113 | A negative `maxParameters`, `maxParts` or `maxPartHeaderSize` (S3, 8.8) |

`start()` validates again after the initializers and the listeners have registered, and fires `contextDestroyed` before it throws. Every servlet is created and initialised when the deployment starts: those with a `loadOnStartup` first, in its order, then the others in declaration order (Spec 2.3.1 allows it). Creating them on the first request would need a lock or a race on the JVM; creating them at the start needs neither. A servlet whose `init` throws is out of service, not the deployment: a permanent `UnavailableException` answers 404, a temporary one 503, anything else 500, and `startReport` lists them.

### 8.3 Instances

`InstanceFactory[T]` creates and releases one servlet, filter or listener, as in Undertow **(src)** (K10: a factory returns a handle, and the handle releases):

| Factory | When |
|---|---|
| Reflection's constructor dispatcher on the public no-argument constructor | The default without CDI |
| `InstanceFactory.immediate(instance)` | The application built the object itself, as it does today with `ImmediateInstanceFactory` (E-S1) |
| CDI's | Set for the whole deployment by `scala-ee-servlet-cdi` (12.2) |

A class without a described constructor is a deployment problem, with Reflection's reason.

### 8.4 Mapping requests to servlets

The rules of Spec ch. 12, unchanged: exact match, then the longest path prefix (`/a/*`), then the extension (`*.x`), then the default servlet (`/`); the empty pattern is the context root. The request gets `servletPath`, `pathInfo` and an `HttpServletMapping` that says which rule matched. The match is computed once per path and cached, bounded in size (a cache keyed by what a client sends must not grow without limit).

The default servlet serves the deployment's `ResourceManager` through the core's `ResourceHandler` (5.4) and answers 404 without one. Welcome files are a list of names tried on a directory path. **As built in S2 [V]:** the cache is a concurrent map that is cleared when it reaches `mappingCacheSize` (1,024 paths by default). A request for the context path without its slash (`/app`) is redirected with 302 to `/app/`, as Tomcat does.

**As built in S3 [V]** (`ch10-…` of the conformance program, the wire check's `static-…` cases). The built-in default servlet is named `default`, so a filter can be mapped to it by name and `getNamedDispatcher("default")` finds it; a servlet the application maps to `/` takes its place.

* **A file** is handed to the core's `ResourceHandler` (5.4), which answers it with its validators, conditional requests, one range and the engine's way to send a file. The servlet response steps aside for that: nothing it buffered is sent, and the exchange is the core's from there. A request is answered for `GET` and `HEAD` only, 405 with `Allow: GET, HEAD` otherwise; a forward serves a file for any method.
* **A directory** without its slash is redirected with 302 to the path with it. With it, the welcome pages are tried in their order (`setWelcomePages`, `index.html` by default; W112 refuses an empty name or one with a slash at either end): first as a resource of the directory, then as a path a servlet is mapped to, which is reached by a forward (Spec 10.10). Without either the answer is 403: there is no directory listing.
* **`/WEB-INF` and `/META-INF`** are answered with 404 to a request, in any case of letters (Spec 10.5); a forward or an include may name them.
* **As an error page** a file is sent with the error's status and without asking the client's validators.
* **Into an include, or through a response a filter wrapped**, the file is written through the response, with `Content-Type`, `Content-Length`, `Last-Modified` and `ETag` and without conditional handling. That needs a resource that reads at once. The in-memory resources do on every platform and a directory on the JVM does; a directory on Node.js reads asynchronously, so there such an include fails with an `IllegalStateException` that names the reason. The limit goes with S4's asynchronous dispatch. An include of a path that is no resource fails with an `IOException`, since an include cannot answer with a status (Spec 9.3).

### 8.5 Filters

`Filter.doFilter(request, response, chain)` as the specification (Spec ch. 6): a chain is built per servlet and dispatcher type (`Request`, `Forward`, `Include`, `Error`, `Async`) from the URL mappings and the servlet-name mappings, in declaration order, once, and reused. A filter may wrap the request and the response (`HttpServletRequestWrapper`, `HttpServletResponseWrapper`), end the chain, or act after it. A filter that takes part in an asynchronous request must declare `asyncSupported`, as must the servlet. **As built in S2 [V]:** the chains are computed per mapped servlet and dispatcher type when the deployment starts; a filter that two mappings select runs once in a chain, as in Tomcat.

### 8.6 Listeners and the servlet context

`ServletContextListener`, `ServletContextAttributeListener`, `ServletRequestListener`, `ServletRequestAttributeListener`, `HttpSessionListener`, `HttpSessionAttributeListener`, `HttpSessionIdListener` (Spec ch. 11). Listeners are called in declaration order on the way in and in reverse on the way out. **As built in S3 [V]:** the three session listeners are fed from the core's session events (9.6).

`ServletContext` carries the context path, init parameters, attributes, the programmatic registration of servlets, filters and listeners while the context initialises, `getRequestDispatcher`, `getNamedDispatcher`, the session configuration and the MIME types. Removed: `getRealPath`, `getResource` and `getResourceAsStream` in their class-loader meaning (`resourceManager` takes their place), `getContext(path)` for other applications, `log`, the JSP methods, `getClassLoader`.

### 8.7 Dispatching and errors

* `RequestDispatcher.forward` and `include` (Spec ch. 9), with the path attributes they set, and the filter chain of their dispatcher type.
* Error pages: a status or an exception type maps to a location; `sendError` and an uncaught exception dispatch there with the `Error` type and the request attributes of the specification. Without a matching page the container writes a short plain answer, never a stack trace.
* `sendRedirect`, with Servlet 6.1's wider forms: a status and whether to clear the buffer **(spec)** (K25).
* **As built in S2 [V]:** an exception is matched by its class and its superclasses, then by the root cause of a `ServletException`, then the status; a page with neither a status nor a type is the default page (Spec 10.9.2). The attributes are Tomcat's choice where the specification leaves one: `exception` and `exception_type` are the root cause, `message` is the thrown exception's. The error dispatch keeps the request's method. A page that fails, or calls `sendError` itself, gets the plain answer (`<code> <reason>[: message]`, `text/plain`); error pages are not chained. A body over the entity limit under contract B is refused with 413 by the core before any servlet runs, so no error page answers it. `sendError` commits the response at once; the page is dispatched when the servlet returns.

### 8.8 Request and response

The request reads from the exchange and adds what the specification defines: parameters from the query and from a form body (`application/x-www-form-urlencoded`), decoded once, on first use; parts from `multipart/form-data` for servlets with a multipart configuration, parsed by a shared parser into memory up to a threshold and into temporary files beyond it (on Node.js the buffered contract keeps them in memory, within the entity limit); attributes; the character encoding with the deployment's default (UTF-8, where the specification's default is ISO-8859-1, and US-ASCII with `%nn` read as ISO-8859-1 for a form body **(spec)** (K34): a deliberate difference, recorded in 18.3; `characterEncoding` is `None` when the client sent no charset, as the specification's `null`, and the default applies only to decoding); cookies; the session (9); `getReader` and `getInputStream`, of which a request gives one.

The response buffers up to its buffer size, commits when the buffer overflows, on `flushBuffer` or at the end; `getWriter` and `getOutputStream`, of which a response gives one; `reset` and `resetBuffer` before the commit; a `Content-Length` when the whole body fits the buffer, chunked encoding otherwise; trailers.

**As built in S2 [V].** Asynchronous processing and upgrade arrive with S4 (their methods throw `UnsupportedOperationException` until then). Trailers are not there yet. The buffer grows from 256 bytes to the buffer size (8 KB by default), so a small response does not allocate the whole of it (B-S4); a body exactly the buffer's size keeps its `Content-Length`. Closing the writer or the stream before the commit sends one response with a `Content-Length`. The `Content-Type` header is written at the commit, with the charset when it was set or the writer was taken. Headers set after the commit are ignored, as the specification says; the core below throws (5.1). `HttpServlet` answers `TRACE` with 405 (Jakarta's `doTrace` echoes the request), and its `Allow` header comes from `allowedMethods`, which a servlet overrides, because finding the overridden `doXxx` would need Java reflection.

**As built in S3 [V]** (`ch3-form-parameters`, `ch3-multipart`, `ch3-multipart-limits-and-malformed-bodies`, each under both contracts; the wire check's uploads on both engines).

*Form parameters* (Spec 3.1). The body is read as parameters when the method is `POST`, the type is `application/x-www-form-urlencoded` and neither the stream nor the reader was taken; the query's values come before the body's. The charset is the one the client named, else the one the servlet set before the first read, else the deployment's default. The query is decoded as the core decodes it, leniently: a broken escape stays as it is. The body is decoded strictly: a broken escape, bytes that are not of the charset, or a value without a name make the body no form. A body that cannot be read as parameters throws an `IllegalStateException` from the parameter methods, on the first call and on every later one, as Servlet 6.1 says; uncaught, it is answered with 400, with 413 beyond the entity limit, and with 400 beyond `maxParameters` (1,000 by default, query and body counted together). After the parameters the stream is empty, and `characterEncoding_=` has no effect any more.

*Multipart* (Spec 3.2). One streaming parser for both contracts: it searches the delimiter with a failure function and copies the bytes between two delimiters in bulk. Under contract B the parts are slices of the body the engine buffered, without a copy. Under contract A the body is read as it arrives; a part stays in memory up to `fileSizeThreshold`, and a file part (one with a `filename`) beyond it goes to a temporary file in the multipart location, which is created when it is first needed (a relative location is under the platform's temporary directory). On Node.js every part stays in memory, within the entity limit. The storage of the parts ends with the request: the temporary files are deleted when the exchange completes, however it ends.

| Limit | From | Beyond it |
|---|---|---|
| The request | `maxRequestSize` of the multipart configuration | 413 |
| A part, file or field | `maxFileSize` | 413 |
| The number of parts | `DeploymentInfo.maxParts`, 50 | 413 |
| A part's head | `DeploymentInfo.maxPartHeaderSize`, 1,024 bytes | 413 |
| The body | `maxEntitySize`: the one a handler in front of the deployment set for the request, raised or lowered; else the smaller of the deployment's and the server's (5.3; A-S1, the Anjunar stack's media uploads) | 413; under contract B before the servlet runs (8.7) |

A body that is not well-formed multipart is an `IOException` and answers 400: no boundary, no first delimiter, a body that ends inside a part, a head without `Content-Disposition: form-data` or without a name, bare line feeds, a folded header line. A request that is not `multipart/form-data` is a `ServletException`, as the specification says (500 uncaught); a servlet without a multipart configuration gets an `IllegalStateException` from `parts` and no parameters from the body. The configuration is that of the servlet the request is dispatched to at the time, so a forward to a servlet with `@MultipartConfig` can read the parts; `DeploymentInfo.defaultMultipartConfig` gives every servlet one. A part without a `filename` is a parameter too, decoded in its own charset if it names one. `Part.write` resolves the name against the location; a part in a temporary file is moved, so it is written once and read before. `submittedFileName` is the name as sent, with only `\"` and `\\` unescaped, and `Some("")` for a file field that was left empty.

*The writer* (`ch5-writer-encodings`). For UTF-8, ISO-8859-1 and US-ASCII the response's writer encodes straight into the response's buffer; every other charset goes through the platform's `OutputStreamWriter`. S3's profile of the servlet path on Node.js (B-S3, 15.2) showed the platform's encoder and its buffer, created for every response, and a regular expression compiled for every `contentType = …` (Scala.js compiles one in `String.split`) as the container's two largest costs. With the writer as it is and the content type split without a regular expression, the container's share of the servlet path fell from 18 % of its core's throughput to about a tenth, and B-S4 from about 2 kB to 1.1 kB (15.2). A surrogate without its partner and a character the charset lacks are written as `?`, as the JDK's encoder does; what the writer takes counts against the buffer size at once, not when an encoder is flushed.

---

## 9. Sessions

All of this section is **[P]**, on the core's sessions (5.6), which the owner decided with Q-S15 **[D]**.

### 9.1 The model

`HttpSession` is a view of the core's `Session` (5.6), as the specification describes it (Spec ch. 7): an id, attributes, a creation time, a last-access time, a maximum inactive interval, `invalidate`, `isNew`. `request.getSession(create)` returns an `Option` in its non-creating form (11.1). `changeSessionId()` gives a new id to the same session, for use after a login (the application does, E-S1).

### 9.2 Tracking

By cookie only. The core's `SessionConfig` (5.6) names the cookie and its attributes; the deployment configures it; the defaults are `HttpOnly`, `SameSite=Lax`, `Secure` when the request was secure, the path of the deployment, and the name `JSESSIONID` the specification standardises. URL rewriting is not implemented; `encodeURL` and `encodeRedirectURL` do not exist (3.3). That is **a departure from a MUST** **(spec)** (K35): the specification requires a container to keep sessions for clients that refuse cookies, which in practice means URL rewriting. It is recorded in 18.3; an id in the URL leaks into logs, referrers and bookmarks, and the application does not want it. Session ids are 128 bits from the platform's cryptographic generator: `SecureRandom` on the JVM, `crypto.randomBytes` on Node.js, behind the engine's seam.

### 9.3 The store

The store is the core's `SessionManager` SPI (5.6), in Undertow's role and place **(src)** (K12): create, find, change the id, remove, and report expiry. A deployment has one manager, the in-memory one by default, or the application's. The built-in manager keeps sessions in memory, expires them by a periodic sweep on the engine's scheduler and exactly when a request names one, and may cap their number (a server that creates a session for every anonymous request must not be an easy way to exhaust memory; beyond the cap, the oldest inactive session is evicted, or creation fails, by configuration).

Requests of one session run concurrently and see the same attributes. The built-in session's attribute map is concurrent on the JVM; what is stored in it is the application's to keep safe, as always. A Scala EE Property model stored in a session belongs to one thread (Prop. 16): two concurrent requests of one session must not both write it, which the guide says and nothing enforces.

### 9.4 What is not there

No passivation, no activation listeners, no `distributable`, no replication: session attributes need not be serialisable (CDI 7.6 took the same decision for session-scoped beans, for the same reason). An application that needs sessions to survive a restart or to be shared between nodes implements `SessionManager` over its store and decides its own encoding, for which `scala-ee-json` and the mapper are at hand. A sticky edge, or stateless tokens, is the more common answer.

### 9.5 CDI's session scope

The core session keeps CDI's `SessionState` beside its attributes when the CDI module is present, and drives `SessionContextController` (12.2). The servlet session's timeout and invalidation are the only source of the scope's end.

S0 found two gaps with CDI as built **[V]** (E-S9), both written as XR-S2: an asynchronous request of a session, between its turns, does not hold the session open, so invalidating the session destroys its beans while the request is still running; and a session created in the middle of a request cannot become active for the rest of that request, so a login that stores the user in a session-scoped bean in the request that creates the session fails. CDI closed both in its draft 0.40 (`SessionContextController.enter` with `SessionRequest`, and `attach`), and the module uses them since draft 0.14 (12.2, E-S18).

### 9.6 As built in S3

**[V]** by the eight `ch7-…` scenarios of the conformance program on four targets and the `session-…` cases of the wire check on both engines (`docs/s3/report.md`). 9.1 to 9.4 stand as written; what the building added or settled:

* **The store.** A deployment has the application's `SessionManager` (`setSessionManager`) or one of its own, an `InMemorySessionManager` with the deployment's timeout and `maxSessions` (no cap by default). Its own store is stopped with the deployment, and every session ends with the reason `Undeployed`, so the listeners hear of each. The application's store keeps its sessions over an undeploy and keeps its own timeout: the deployment only listens to it. `ServletContext.sessionTimeout`, set while the context initialises, applies to the deployment's own store.
* **One session for handlers and servlets.** The initial handler puts the store and the configuration on the exchange (`Sessions.ManagerKey`, `Sessions.ConfigKey`), so a handler the deployment wraps reads the session the servlets see (`Sessions.find`). A request that names a session touches it when it reaches the deployment (Spec 7.6); a request without a `Cookie` header is not looked at further.
* **Tracking.** The cookie is `JSESSIONID=<id>; Path=<context path, or />; HttpOnly; SameSite=Lax`, with `Secure` on a secure request (`setSessionConfig` changes it). An id the store does not know is never taken over: the client gets a new session with a new id. `invalidate` clears the cookie. `SessionCookieConfig` of the specification is not there; the core's `CookieSessionConfig` is the one place that describes the cookie.
* **The view.** `request.getSession` returns one view per request while the session lives; after `invalidate` the same request may create a new session. `getSession(true)` after the commit throws `IllegalStateException` when it would have to create one (Spec 7.1). On an invalid session `creationTime`, `lastAccessedTime`, `isNew`, `invalidate` and the attribute methods throw, as Spec 7.6 says; `id` and `maxInactiveInterval` do not. `lastAccessedTime` is the start of the current request. `isNew` is true until a request joins the session with the id the client sent. `isRequestedSessionIdValid` asks the store for a live session of that id, so it is false after `changeSessionId` in the same request.
* **Listeners** (Spec 11.3) are fed from the core's `SessionListener`, so they hear of what a core handler does to a session too. `sessionCreated` runs in declaration order, `sessionDestroyed` in reverse and while the session is still valid, so that it reads the attributes; then, where attribute listeners exist, the attributes are removed one by one and each removal is an `attributeRemoved`, as Undertow's bridge does. `HttpSessionIdListener` hears `changeSessionId` with the old id. `HttpSessionBindingListener` and `HttpSessionActivationListener` do not exist (11.4).
* **A listener that throws** (Spec 11.6). Under a call of the servlet API (`setAttribute`, `invalidate`, `changeSessionId`, `getSession`) the call throws the listener's exception after the change is made: the attribute is set, the session is ended. `sessionCreated` that throws fails `getSession`, and so the request with 500 if nothing catches it; the session exists and its cookie is set. With nobody to throw to, at a timeout, an eviction or the undeploy, the exception goes to the server's error listener when a request is at hand and to `DeploymentManager.sessionReport` otherwise (at most 100 entries).
* **The core changed in one place for this.** `InMemorySessionManager` ended a session before it told the listeners; it now claims the end first (so that two ends of one session do not both report), tells the listeners while the session is valid, and marks it invalid after them.
* **Expiry and the cap** are the core's (9.3), shown through the servlet API: a session that timed out is gone exactly when a request names it and by the sweep otherwise; beyond `maxSessions` the oldest inactive session is evicted with the reason `Evicted`.

Not built, by this section's design: URL rewriting (9.2), passivation and replication (9.4). CDI's session scope (9.5) is S5's.

---

## 10. Asynchronous processing and non-blocking I/O

All of this section is **[P]**. It is the specification's own model (Spec ch. 2 and 3, since Servlet 3.0 and 3.1) and the part that makes the container whole on Node.js, so it is a first-class citizen here and not an afterthought.

### 10.1 `AsyncContext`

`request.startAsync()` puts the request into asynchronous mode: `service` may return and the response stays open until `complete()` or a `dispatch`. The container:

* calls `exchange.dispatch()`, so that the exchange stays open after the handler returns (7.2);
* leaves `requestDestroyed`, the request context's end and the exchange's end for the completion, which runs as a turn on the exchange's execution wherever `complete()` was called (7.5);
* arms the timeout (`setTimeout`, default 30 seconds as the specification; on expiry the listeners' `onTimeout`, then an error dispatch with 500 if none completed it);
* notifies `AsyncListener`s of `onComplete`, `onTimeout`, `onError`, `onStartAsync`.

`dispatch()` and `dispatch(path)` send the request through the container again with the `Async` dispatcher type.

Two additions in Scala types, both small:

```scala
trait AsyncContext:
  …
  def complete(): Unit
  def completeWith(result: Future[Unit]): Unit      // complete() on success; onError and an error dispatch on failure
  def start(body: => Unit): Unit                    // the specification's start(Runnable)
```

`completeWith` is how a servlet whose work is a `Future` ends its request on every platform:

```scala
override def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
  val async = request.startAsync()
  async.completeWith:
    orders.find(id).map: order =>
      response.contentType = "application/json"
      response.writer.write(render(order))
```

### 10.2 `start`

`AsyncContext.start(body)` runs `body` as a turn on the exchange's execution, with the request's set-up actions around it (8.1): on the JVM on the connection's virtual thread, idle while the request is asynchronous; on Node.js in a later turn of the event loop. Draft 0.2 said "a new virtual thread"; S0 showed why not **[V]** (E-S9): CDI's request context is meant for one thread, and a body on its own thread would activate and destroy it elsewhere. It is not a way to get parallelism on either platform, and the documentation says so; work that needs a thread of its own runs on the application's `ExecutionContext` and comes back with `completeWith`.

### 10.3 Read and write listeners

`ServletInputStream.setReadListener` and `ServletOutputStream.setWriteListener`, in asynchronous mode only: `onDataAvailable` when `isReady` turned true after having been false, `onAllDataRead`, `onWritePossible`, `onError`. `read` after `isReady` returned true does not block, on any platform; `read` when `isReady` is false throws `IllegalStateException`, as the specification requires. On the engines this is the receiver's partial read with `pause` and `resume`, and the sender's part-wise `send` (5.3).

Every listener call is one turn of the request: the container runs the set-up actions around it, so that an integration's state (CDI's contexts) is bound inside the callback and unbound after it.

### 10.4 Server-sent events and long responses

A response that stays open and is written to over time is an asynchronous request that writes and flushes when it has something. Nothing more is built for it in 1.0; an event-stream helper is a few lines above `AsyncContext` and belongs to the REST layer or the application.

### 10.5 Upgrade

`request.upgrade(handler)` with an `HttpUpgradeHandler`, as the specification: after the 101 the handler owns the connection through a `WebConnection` with its two streams. It is the hook a WebSocket module stands on (Q-S6). On the core it is `exchange.upgrade` (5.1), available without servlets. 1.1 adds what a protocol on top needs, and a way to it from a servlet request (10.8).


### 10.6 As built in S4

**[V]** (E-S14; `docs/s4/report.md` 1).

* **One object per request** holds its life in turns and is its `AsyncContext`. The first dispatch, every asynchronous dispatch, the body of `start`, a completion, a timeout and every listener call of 10.3 run through one method, inside the deployment's set-up actions, on the exchange's execution (7.1). `complete` and `dispatch` asked for inside a turn take effect when it ends (Spec 2.3.3.3); asked for outside every turn, they are handed over with `execute` (7.5). The timeout is 30 seconds by default and may be set only while the dispatch that started the request is running.
* **Read listeners**: allowed once, in asynchronous mode, never null. Under contract B the body is one part that has already ended; under contract A the engine's partial reads are paused after each part and resumed when `isReady` finds none. **Write listeners** make the response's writes non-blocking even where the exchange could block; `onWritePossible` runs as a turn when nothing is pending.
* **Upgrade**: `upgrade(handlerClass)` creates the handler through the deployment's instance factory and refuses a second call, a committed response and asynchronous mode. When the turn that asked for it ends without an error or a started response, the request ends (`requestDestroyed`) and the core switches protocols with the request's `Upgrade` header; without one the request fails. The `WebConnection`'s input is read only through a `ReadListener`, its output writes directly and calls `onWritePossible` at once; the handler's `init` and the listener calls are not turns of a request, since the request has ended. Closing the connection calls `destroy` and releases the handler's instance.
* **Scenarios**: five for chapter 2.3.3 and three for listeners and upgrade; the interleaving scenario runs two asynchronous requests on the in-memory engine's manual scheduler, which knows each task's owner, in all six orders of their four turns.

### 10.7 As built for XR-RS1

**[V]** (draft 0.12, `docs/xr-rs1/report.md`), three requests of Scala EE JAX-RS (17.4).

* **A failure after the commit ends the response unfinished, in every turn.** Until draft 0.11 a later turn that failed after the response had started reported the failure and ended the response normally (a chunked body with its last chunk), while the first turn closed the connection. Now every turn does what the first does: the listeners hear `onError`, the exchange fails (reported to the error listener, the connection closed, so the client sees a cut response), and the request completes (`onComplete`, `requestDestroyed`) whatever a listener asked for. Before the commit nothing changed: `onError`, then an error page unless a listener completed or dispatched.
* **The scheduler and the clock.** `ServletRequest.scheduler` is the exchange's `http.spi.Scheduler` (`now()`, `schedule(delay)(task)`, the engine's timers, not a turn); `AsyncContext.schedule(delayMillis)(body): Cancellable` runs `body` as a later turn of the request, as `start` does, and not at all once the request completed. On the in-memory engine both follow its manual clock, so the test kit drives them with `advance`.
* **The client gone.** When an exchange left open after its first turn loses its client, the core ends it as aborted with `isClientGone` set, reports nothing, and runs its completion listeners. The container tells an asynchronous request that waits between turns as Tomcat does: `onError` with a `ClientAbortException` (a new `java.io.IOException` of the core), then `onComplete` and `requestDestroyed`; turns already queued do not run. The engines: the JVM's reads ahead on the idle connection on a virtual thread of its own once the body was read (the next request ends the watch and stays in the input; the end of the stream or an error is the client gone; a poll of 100 ms bounds what the connection waits after the exchange ends); Node's listens for the response's `close` before its end; the in-memory engine's `disconnect(response)`, also `TestServer.disconnect`. A half-close counts as gone on both engines, unless `ServerOptions.AllowHalfOpen` (S7, 5.5).
* **Blocking with a later completion** (S7, XR-RS1 point 4, decided by the owner on 2026-12-08, E-S3). The seam's `block` starts an operation and waits for its completion where the exchange can block. Its default returned as soon as the start did, which is right for the JVM engine's own writes, which complete inside the start, and wrong for an operation of a layer above that completes later from another thread. The JVM's connection now waits for the completion or the failure. It does not run the exchange's queue while it waits (7.5): a turn inside a waiting turn would break the rule, and the layer above keeps its own queue for what it must do meanwhile (Scala EE JAX-RS has one). Since neither the request timeout nor the client watcher runs during a turn, the wait bounds itself: a `ClientAbortException` when the exchange was ended or aborted elsewhere, the request timeout's `RequestTimeoutException` (503 unless the response started) after `ServerOptions.RequestTimeout`. The wire cases `block-waits-for-a-later-completion` and `block-without-completion` show both; Node.js without direct style cannot block and says so.

### 10.8 As built for the Anjunar stack audit (1.1)

**[V]** (draft 0.16, E-S20; A-S5 and F-AS10 of `ANJUNAR-STACK-PLAN.md`, for `scala-ee-websocket`).

* **The connection after a 101** (`UpgradedConnection`, 5.1) gains, with defaults so that an engine written against 1.0 still links:
  * `onData(data, end, error)`: a failed read (a reset, a TLS failure, the idle time-out) goes to `error`; exactly one of `end` and `error` is called, once; a callback that throws ends the reading with `error`.
  * `write(bytes, done, error)`: blocking on the JVM, with the callback before it returns; on Node.js the callback runs once the bytes are handed to the system.
  * `pause` and `resume`: the transport's flow control holds the client back meanwhile.
  * `setIdleTimeout(millis)`: after it `error` hears an `UpgradeIdleTimeoutException`, a new `IOException` of the core, and the connection closes when `error` returns, so that a protocol can say goodbye. `ServerOptions.UpgradeIdleTimeout` is the time-out a connection starts with: 0, none, by default, as in 1.0.
  * `onShutdown(hook)`: runs once when the server stops while the connection is open; `stop` then waits up to `ShutdownTimeout` for the connection to close.
  * `writeBlocks`: whether a write waits for the client on the calling thread, true for the JVM's engine (draft 0.22).

  `close` shuts the output after what was written and drops what the client still sends for a second before the socket closes, since a reset would discard what the client has not read yet. It never waits (draft 0.22): shutting the output waits for a write under way, so it runs on a thread of its own, and a write that the client does not take fails when that second is over. Until then one client of Scala EE WebSocket that did not read kept the engine's only timer thread waiting, and with it every time-out of the server.
* **The engines.** The JVM's reads on the connection's virtual thread, as before; the idle time-out is the socket's read time-out counted from the last byte read or written, and a timer wakes a read that waits without one when a time-out is set later. Node's maps the socket's events (`data`, `end`, `error`, `timeout`, `close`), `pause`, `resume` and the write callback. The in-memory engine delivers the request's body as before. With `keepUpgradedOpen`, a test sends more (`clientSends`), ends (`clientEnds`) or fails the read (`clientFails`); the idle time-out follows the manual clock. On Node.js, whose socket takes every write and returns, nothing more is read from a client above 1 MiB that it has not taken, until half of it is gone (draft 0.22); on the JVM a write on the reading thread waits by itself.
* **From a servlet request.** `ProtocolUpgrade.upgrade(request, protocol)(listener)`, in `servlet.container`, switches the request as `HttpServletRequest.upgrade` does: after its turn and its `requestDestroyed`, with the same refusals. It hands the listener the core's connection instead of a `WebConnection`. A filter or servlet answers the handshake first, with the headers, the session and the `Authentication` it sees. `ProtocolUpgrade.exchange(request)` gives the core's exchange through the request's wrappers. A `WebConnection`'s `ReadListener` now hears a failed read in `onError`, the idle time-out among them, and the connection closes after it.
* **Two defects of 1.0's `stop`, fixed.**
  * On the JVM, `stop` called from a handler started its thread from a virtual thread, so that thread was a daemon, and it closed the listening sockets first. Once their accepting threads ended, the process could end without waiting for the running exchanges. The thread is now explicitly not a daemon, and it closes the sockets itself.
  * On Node.js an exchange ends when `res.end` is called, while Node sends the response a tick later (TLS may hold it longer). `stop` closed the connections as soon as no exchange ran, and the TLS check lost the shutdown route's answer once a new case ran before it. `stop` now also waits until each response is handed to the system (`finish`) or closed.

  Node's upgraded exchange also took `secure` as false over TLS (A-S6 of the plan); it reads the socket now.
* **Evidence.**
  * The core's scenario `upgrade-seam` on four targets.
  * Eight wire cases on both engines: `seam-write-done`, `-pause`, `-echo-then-end`, `-idle-timeout`, `-callback-throws`, `-close-while-the-client-sends`, `-reset-by-the-client` and `-shutdown-hook`. Against Undertow they are listed as differences of the routes, since its core has no such route.
  * The TLS case `upgrade-scheme`.
  * The container's scenario `protocol-upgrade`: the handshake, the refusals, a read error and the idle time-out.

---

## 11. Public API: the Servlet API in Scala types

All of this section is **[P]**. The rule is CDI's (CDI 11): same names in the same roles, Scala types, legacy removed.

### 11.1 Type mapping

| Jakarta Servlet (Java) | Scala EE Servlet | Reason |
|---|---|---|
| `null` for "absent" (`getHeader`, `getParameter`, `getAttribute`, `getSession(false)`, `getPathInfo`) | `Option` | No nulls in the API |
| `Enumeration<String>`, `Collection<String>`, `Map<String, String[]>` | `Seq[String]`, `Map[String, Seq[String]]` | Scala collections |
| Getters without parameters: `getMethod()`, `getRequestURI()`, `getId()` | Members: `method`, `requestURI`, `id` | As CDI's API did (`Bean.scope`, `Bean.beanClass`) **(src)**; Q-S8 |
| Getters with parameters: `getHeader(name)`, `getParameter(name)`, `getAttribute(name)`, `getSession(create)` | Kept by name | They are operations, and the names are what a servlet developer types |
| Setters: `setStatus(int)`, `setContentType(String)` | Assignable members: `status = 404`, `contentType = "…"`; `setHeader(name, value)` and `setAttribute(name, value)` kept | Q-S8 |
| `java.util.Locale` (`getLocale`, `setLocale`) | `LanguageTag`, a small value of the API's own for BCP 47 tags; the request has `locale` and `locales: Seq[LanguageTag]` in the order of preference, under the specification's names (as built in S2; draft 0.5 called the second `acceptLanguages`) | `Locale` does not link on Scala.js without a further library **[V]** (E-V12) |
| `java.util.EventListener` as the listeners' marker | `EventListener`, a marker trait of the API | Not in Scala.js's library **[V]** (S2: the link failed on it, `docs/s2/report.md` 5) |
| `java.security.Principal` (`getUserPrincipal`) | `UserPrincipal`, a trait of the API with `name`; the principal of an `Authentication` (principal, type, roles) that the application's mechanism sets (draft 0.12) | Not in Scala.js's library **[V]** (A-S6, E-S5); see Q-S7 |
| `Runnable`, `Executor` | by-name bodies, `ExecutionContext` | Scala's types |
| Completion by callback only | Callback forms kept; `Future` forms added (`completeWith`) | 10.1 |
| `java.io.InputStream`, `OutputStream`, `BufferedReader`, `PrintWriter` | Kept: `ServletInputStream`, `ServletOutputStream` extend them; `reader`, `writer` | They exist on Scala.js, with the methods the API needs **[V]** (A-S6, E-S5) |
| `java.nio.charset.Charset` | Kept; UTF-8, ISO-8859-1, US-ASCII and UTF-16 are the guaranteed set on every platform | What Scala.js provides **[V]** (A-S6, E-S5) |
| `Class<? extends Servlet>` | `ClassDescriptor[? <: Servlet]` | As CDI 11.1 |
| Java annotations with arrays (`urlPatterns = {"/a", "/b"}`) | Scala annotations with Jakarta's two forms: `@WebServlet("/a")` for one pattern, `@WebServlet(urlPatterns = Array("/a", "/b"))` for several | Reflection's annotation model (Refl. guide 2). Draft 0.5 proposed a repeated parameter, `@WebServlet("/a", "/b")`; a Scala annotation cannot take one before named parameters, so S2 built Jakarta's forms **[V]** |
| `ServletException`, `IOException` as checked exceptions | `ServletException` kept as an unchecked class; I/O failures are `java.io.IOException` | Scala has no checked exceptions |
| `jakarta.servlet.http.Cookie` (mutable bean) | The core's immutable `Cookie` (5.2) | One cookie type in both layers; it is why the API depends on `scala-ee-http` (4.1) |

### 11.2 Annotations

`@WebServlet` with `value` (one pattern, written first: `@WebServlet("/hello")`), `urlPatterns` (an array, for several), `name`, `loadOnStartup`, `asyncSupported`, `initParams`; `@WebFilter` with `value`, `urlPatterns`, `servletNames`, `filterName`, `dispatcherTypes`, `asyncSupported`, `initParams`; `@WebListener`; `@WebInitParam`; `@MultipartConfig`; `@HandlesTypes(classes*)`. All are Scala annotation classes with `@reflect`, so that their carriers are roots under `reflectionScope := Annotated` (Refl. guide 2). `value` and `urlPatterns` together, or neither on a servlet, are deployment problem W109 (8.2), as the specification asks **[V]** (S2).

One annotation is new: `@Streaming` on a servlet declares that it needs contract A of 7.3, so that a platform that cannot give it refuses the deployment instead of buffering silently.

S5 added a second, for integrations: `@Described`, `@reflect` and `@notInherited`, on `HttpServletRequest`, `HttpSession` and `ServletContext`, so that Reflection describes these three traits under `reflectionScope := Annotated` and their client proxies can be generated (12.2), without describing their implementations. Since S5 the request's encoding is set with `setCharacterEncoding`, not `characterEncoding_=` (RR-S1, 17.4).

Not taken over: `@ServletSecurity`, `@HttpConstraint`, `@HttpMethodConstraint` (Q-S7).

### 11.3 Traits and classes

| Name | Role | Notes |
|---|---|---|
| `Servlet`, `GenericServlet`, `HttpServlet` | As the specification. `HttpServlet` dispatches to `doGet`, `doPost`, `doPut`, `doDelete`, `doPatch`, `doHead`, `doOptions` | `doPatch` is `@since` 6.1 in the API; the specification's change log lists PATCH among 6.0's changes **(spec)** (K26). `init` and `destroy` as there |
| `ServletConfig`, `ServletContext` | 8.6 | |
| `ServletRequest`, `HttpServletRequest`, the wrappers | 8.8 | Traits, so that CDI can put the request behind a client proxy (12.2) |
| `ServletResponse`, `HttpServletResponse`, the wrappers | 8.8 | |
| `Filter`, `HttpFilter`, `FilterChain`, `FilterConfig` | 8.5 | |
| `HttpSession` and the listeners | 9, 8.6 | |
| `RequestDispatcher`, `DispatcherType` (a Scala enum) | 8.7 | |
| `AsyncContext`, `AsyncListener`, `AsyncEvent`, `ReadListener`, `WriteListener` | 10 | |
| `Part`, `HttpServletMapping`, `HttpUpgradeHandler`, `WebConnection` | 8.8, 8.4, 10.5 | |
| `ServletConnection` | The connection a request came on: id, protocol, whether it is secure (Servlet 6.0) | From the exchange's connection (5.1) |
| `ServletContainerInitializer` | 8.2 | Found by its `@HandlesTypes` in Reflection's registry, not through `META-INF/services` (as built in S2; draft 0.5 said "as Reflection's subtypes", which the scope `Annotated` does not describe) |
| `EventListener` | The marker every listener trait extends | 11.1 |

### 11.4 Legacy removed

| Not in Scala EE Servlet | Why |
|---|---|
| `web.xml`, fragments, `metadata-complete`, registration by class name | A closed world described in code (8.2) |
| JSP, `jsp-config`, `JspPropertyGroupDescriptor`, tag libraries | N-S5 |
| URL rewriting, `encodeURL`, `SessionTrackingMode.URL` and `.SSL` | 9.2; a departure from a MUST **(spec)** (K35), recorded in 18.3 |
| Declarative security, `login`, `authenticate`, `@ServletSecurity` | Q-S7 |
| `PushBuilder` | HTTP/2 server push; browsers removed it, and 6.1 deprecates it "in favor of 103 early hints" **(spec)** (K27) |
| `HttpSessionActivationListener`, `distributable` | 9.4 |
| `HttpSessionBindingListener` | A listener interface on the stored value; `HttpSessionAttributeListener` covers it |
| `getRealPath`, class-loader resources, `getContext(path)`, `ServletContext.log` | 8.6 |
| `SingleThreadModel`, `HttpUtils`, `HttpSessionContext` | Already removed in Servlet 6.0 **(spec)** (K28) |
| `getLocalName`, `getRemoteHost` by reverse DNS | A blocking lookup on a request path; the addresses are there |

### 11.5 An example from end to end

```scala
import com.anjunar.scalaee.servlet.*, http.*, annotation.*

@WebServlet("/hello")
final class Hello extends HttpServlet:
  override def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    val name = request.getParameter("name").getOrElse("world")
    response.contentType = "text/plain; charset=UTF-8"
    response.writer.write(s"Hello, $name")

object Main:
  def main(args: Array[String]): Unit =
    val manager = Servlets.defaultContainer.addDeployment(Servlets.deployment.setContextPath("/").discover())
    manager.deploy()
    HttpServer.builder.addHttpListener(8080, "0.0.0.0").setHandler(manager.start()).build().start()
```

This program is the same source on the JVM, in a native image and on Node.js. On the JVM `doGet` runs on a virtual thread; on Node.js in the turn in which the request arrived.

### 11.6 Exceptions

`ServletException`; `UnavailableException`; `IllegalStateException` for the specification's state errors (a second `getWriter` after `getOutputStream`, a header after the commit, `startAsync` without `asyncSupported`); `DeploymentException` with the collected problems of 8.2.

---

## 12. Integration

What this project does in this section is **[P]**; what the siblings fix is cited.

### 12.1 Reflection

| The container | Uses |
|---|---|
| Finds components | `registry.annotatedWith[WebServlet]`, `[WebFilter]`, `[WebListener]`; `registry.annotatedWith[HandlesTypes]` for the initializers and the queries for the types they name (Refl. guide 3; as built in S2, 8.2) |
| Reads their configuration | The annotations as typed instances |
| Creates them | The constructor dispatcher of the class descriptor (8.3) |
| Makes its API usable under `Annotated` | `@reflect` on its annotation classes, in `scala-ee-servlet-api`, which describes those and nothing else, as `scala-ee-cdi-api` does (CDI 12.3) |
| Never | `java.lang.reflect`, class loading by name, `ServiceLoader` |

The container needs no proxy. The CDI module needs proxy shapes for three API traits (12.2). **RR-S1**: none known. One limit is inherited: Reflection's generator stopped on a source that calls a JavaScript facade (JM RR-J3); Node's engine is all facades and is therefore kept out of described modules (4.1).

### 12.2 CDI

`scala-ee-servlet-cdi` has the role of Weld Servlet. CDI has prepared it: "a web SPI that the web module of Scala EE calls" **[D]** (CDI 7.6).

**Instances.** The module sets the deployment's `InstanceFactory`:

| A servlet, filter or listener class | Is created |
|---|---|
| is a bean (it has a scope, typically `@ApplicationScoped` or `@Singleton`) | As that bean, through `Instance`. A normal-scoped one is reached through its client proxy; the container holds the reference |
| is not a bean | Through `Unmanaged[T]` (CDI 11.5): constructor and member injection and the lifecycle callbacks, one instance per registration, released on `destroy` |

So `@Inject` works in every web component, as Jakarta requires of a servlet container, and the primary constructor is the injection point (CDI 6).

**Contexts.** A `RequestSetupAction` (8.1):

| Moment | The module |
|---|---|
| A request enters the deployment | activates the request context (`RequestContextController.activate`), and, if the request has a session, runs the rest inside `SessionContextController.run(state)` |
| A session is created | `SessionContextController.begin(id)`; the state is kept with the session (9.5) |
| A session ends | `SessionContextController.invalidate(state)` |
| A request becomes asynchronous | takes `Contexts.snapshot()` and runs every later turn of the request (a listener call, `AsyncContext.start`, a dispatch, the completion) inside `snapshot.run` |
| A request ends | destroys the request context, in a turn on the request's own execution (7.5), where it was activated |
| A turn suspends (direct style on WebAssembly) | the engine's suspension primitive runs the `js.await` inside an empty snapshot, so the turn's contexts are unbound while it waits and bound again when it resumes (7.4, way 2) |

S0 built this with CDI as it is and checked it on all four targets **[V]** (E-S9). What it found, and what is asked of CDI:

* **The request context needs nothing new.** `RequestContextController` is "meant for use on one thread" **(src)**; the container ends every request in a turn of its own execution, so activation and destruction happen in the same place (on the JVM the connection's virtual thread). Draft 0.2's request SPI (the first half of XR-S2) is withdrawn.
* **XR-S2, the session context**, two additive requests with reproductions (17.4): an asynchronous request between its turns does not count as a running request of its session, so `invalidate` destroys the session's beans under it; and a session created in the middle of a request cannot become active for the rest of that request. Needed by S5 only; until then the module documents both (9.5). Met by CDI draft 0.40 and used since draft 0.14 (below).
* **XR-S1, narrowed.** On Scala.js one request context is active at a time (CDI 13.3), which is right for a turn and wrong across a suspension (7.4). Way 2 needs no change in CDI. Asked: a documented name for the empty snapshot (`Contexts.unbound(body)`), and, if a sibling such as the ORM suspends outside the shared primitive, the choice between sharing the primitive and backing CDI's Scala.js seam by `AsyncLocalStorage` (way 1). Needed only for direct style on Node.js (Q-S1). Met by CDI draft 0.40 and used since draft 0.14 (below).
* `SessionState.id` and `changeSessionId`: XR-S4, below.

**Built-in beans.** `HttpServletRequest` (request-scoped), `HttpSession` (request-scoped, the current request's session) and `ServletContext` (application-scoped), contributed by the module's extension as synthetic beans. The application injects the request in 37 files today (E-S1). They are traits, and their proxy shapes are registered through `cdiProxyShapes` by the module's build (CDI 12.4).

**The server in the container's lifecycle.** The module's extension observes `Startup` and `Shutdown`:

```scala
object Main:
  def main(args: Array[String]): Unit =
    SeContainerInitializer.newInstance().initialize()     // deploys, binds and serves; returns
```

It builds the deployment from discovery, lets `DeploymentCustomizer` and `HttpServerCustomizer` beans change the deployment and the server builder (as Validation's `ValidatorFactoryCustomizer` beans do, Val. 9.4), deploys, and starts listening. An application that wants to build its server by hand declares `@Produces HttpServer` or switches the automatic start off; the instance factory and the contexts work either way. Because the server starts at `Startup`, after `AfterDeploymentValidation`, the opt-in bootstrap at image build time (CDI ADR-C18) stays possible: no socket is opened in the image builder.

**Validation at build time.** The extension runs the deployment's checks of 8.2 at `AfterDeploymentValidation` and adds each problem as a CDI deployment problem. `cdiValidate` runs the bootstrap in a forked JVM at build time (CDI 12.5), so a duplicate mapping fails the build of the application, with no build task of this project's own. A deployment changed by a customizer that depends on the environment is validated as far as the customizer is deterministic, which CDI already demands of extensions.

**Events.** CDI fires `@Initialized`, `@BeforeDestroyed` and `@Destroyed` for the request and session scopes itself. The payload stays CDI's (the `SessionState`); an observer that wants the servlet objects injects them.

**XR-S4** (small): `SessionState.id` is fixed when the session begins; `changeSessionId` leaves it behind. Either the state's id is documented as the initial id, or it follows.

**As built in S5** **[V]** (E-S15, `docs/s5/report.md`). `ServletCdi(container).install(info)` adds the class instance factory, the set-up action and two listeners (sessions; the running deployment's context) to a deployment; `ServletCdiExtension`, found by CDI as every extension, adds the built-in beans and the build-time validation. Differences from the text above:

* **The built-in beans** are three synthetic beans of the extension, as planned, and a fourth that serves them: a request-scoped `CurrentRequest` into which the set-up action writes the request in its first turn, so that the request bean is created from the active request context in any turn, also on another execution inside the request's snapshot. This costs one request-scoped instance per request. `HttpSession` is that request's `getSession()`, so its first use creates the session, as `getSession()` does. When a deployment stops, the application-scoped `ServletContext` instance is destroyed, so that a later deployment on the same CDI container gets its own; two deployments running at once on one CDI container are not supported. The three API traits carry `@Described` (11.2), a marker that is `@reflect` and `@notInherited`, so that they are described without the container's implementations; their client proxies are generated in `scala-ee-servlet-cdi` (`reflectionProxyShapes`), and an application declares no shapes of its own. That needed one change to the API, RR-S1 (17.4).
* **Validation at build time** runs in a validation bootstrap only (`BootstrapMode.Validate`); in a run, `deploy()` validates as before. It validates what discovery finds in the whole registry (`Servlets.deployment.discover()`), with the module's instance factory, so a servlet whose dependency CDI cannot satisfy fails the build as W104 beside the container's own problems. An application that builds its deployment by hand is validated as far as its annotated classes go.
* **The server in the container's lifecycle** (`Startup`, `Shutdown`, `DeploymentCustomizer`, `HttpServerCustomizer`) was **not built** in S5; draft 0.12 builds it (below).
* **XR-S2** was still open in CDI, and the module documented both gaps; the conformance program showed them (`cdi-session-ends-during-async`, `cdi-session-created-in-request`). Closed in draft 0.14 (below).

**As built for XR-RS1** **[V]** (draft 0.12, `docs/xr-rs1/report.md`). The automatic start of the text above, Q-S10 as recommended:

```scala
object Main:
  def main(args: Array[String]): Unit =
    SeContainerInitializer().initialize()     // discovers, deploys, listens on 0.0.0.0:8080; returns
```

* **The observers.** The extension adds two synthetic observers in `AfterBeanDiscovery`: `Startup` at priority 5000, after the application's own observers (the default is 2500), and `Shutdown` at priority 0, before them, so that the server stops taking requests before the application's observers run and before any context ends. On the JVM `Shutdown` waits for the server's stop (its `ShutdownTimeout`); on Node.js it cannot wait.
* **What `Startup` does.** `Servlets.deployment.discover(packages*)`; `new ServletCdi(beanManager).install(info)` (the integration of S5, now constructible from the `BeanManager`, since `initialize` has not returned an `SeContainer` yet); every `DeploymentCustomizer` bean, by `priority`, smaller first, then by the full name of its bean class (1.1, A-S2; in no defined order before); `deploy()` and `start()` on a new container, behind a `PathHandler` when the deployment has a context path; `HttpServer.builder.addHttpListener(port, host).setHandler(…).onError(print)`, then every `HttpServerCustomizer` bean in the same order (the builder is immutable: a customizer returns the changed one; one that puts a handler in front of the deployment calls `builder.wrapHandler`, and of two the later is outermost, 1.1); `build().start()`. A bind that fails synchronously (the JVM) fails CDI's start; one that fails later (Node.js) is printed. The result is `ServletCdiExtension.running: Option[RunningServer]` (`server`, `deployment`, `listening`, `listeners`).
* **The settings and the off switch.** A bean of the final case class `ServerStartup(enabled = true, host = "0.0.0.0", port = 8080, packages = Nil)`, produced by the application (`@Produces def startup = ServerStartup(port = 9000)`), else `ServerStartup.Default`. `ServerStartup.Disabled`, or a bean of type `HttpServer` the application produces, switches the start off; the instance factory, the contexts and the built-in beans work either way with a deployment built by hand. The start is on by default, as Q-S10 recommends: a program that builds its server by hand, such as this project's CDI conformance program and Scala EE JAX-RS's, produces `ServerStartup.Disabled`.
* **Where it never starts.** In a validation bootstrap (`BootstrapMode.Validate`, which fires no `Startup`, and the check is repeated), and in the image builder (CDI ADR-C18), recognised by `org.graalvm.nativeimage.imagecode=buildtime`, the module's one piece of platform code.
* **Not built.** A switch by system property or configuration (the SE initializer's properties are not visible to an extension, and Scala.js has no system properties); more than one listener without a customizer; HTTPS without one (`addHttpsListener` in an `HttpServerCustomizer`).

**As built for XR-S1 and XR-S2** **[V]** (draft 0.14, E-S18; CDI draft 0.40, `ff713f4`, which met both requests). The table above, with CDI's additions:

* **A request of a session.** In its first turn, a request whose session exists enters it (`SessionContextController.enter(state)`) and keeps the `SessionRequest` with the request; every turn runs inside its `run`, and the turn in which the request ends leaves it, after the request context is deactivated (a `leave` inside a turn takes effect when the turn ends). An invalidation in between, from another request or from the session's timeout, waits for the request: the session-scoped beans are destroyed after the request's own beans, in the turn that ends it. A session invalidated before the request starts is not entered.
* **A session created inside a request.** The session listener begins the session's state and, when a request context is active (the request that called `getSession(true)`), attaches it (`attach(state)`): it is bound at once and is the session of the rest of the request, its later turns included, and it counts as running until the request context ends. A session created outside a request is only begun.
* **Later turns.** The snapshot is taken at the end of every turn that does not end the request, not only at the first, so that a session attached in a later turn is carried into the next one. Each later turn runs inside the session request's `run` and then inside the snapshot, which binds what the last turn left bound.
* **No context.** The first turn of every request and every suspension of direct style run inside `Contexts.unbound` (XR-S1 (1)); `ServletCdi.none`, the empty snapshot taken by convention when the integration was created, is removed, and with it the rule that the integration must be created where no context is active. `unbound` around every JSPI await is also the family's one device for a suspension (XR-S1 (2), CDI 7.5).
* **Shown** by the integration's conformance program, identical on HotSpot, in a native image and on Node.js linked to JavaScript and to WebAssembly: in `cdi-session-ends-during-async` the invalidated session's cart is destroyed after the asynchronous request, which still adds to it; in `cdi-session-created-in-request` and `cdi-instances` a request that creates its session uses session-scoped beans in the same request.

### 12.3 The JSON layer and the mapper

The container does not depend on either. `scala-ee-servlet-json` depends on `scala-ee-json` only and is small:

| Helper | Does |
|---|---|
| `exchange.receiveJson(): Future[Json]`, `request.json: Json` (blocking contracts) | Reads the body within the entity limit, decodes UTF-8, `Json.parse`; a syntax error becomes a 400 problem |
| `exchange.sendJson(json)`, `response.writeJson(json)` | `json.render`, with `Content-Type: application/json` |
| `Problem.respond(exchange, status, type, detail)` | An RFC 9457 problem document; the application builds such answers by hand today **(src)** |
| An error mapping for `JsonSyntaxException` and `JsonMappingException` | 400 with `problems.toJson` (JM 14.3, 16.5), if the mapper is on the class path: a second, tiny module `…-json-mapper`, or the REST layer's (Q-S9) |

What the mapper needs from a web layer, and where it comes from:

| The mapper (JM) | From this project |
|---|---|
| Text in, text out, "a glue that streams bytes converts at its edge" (15.1) | The helpers above. Documents are trees in memory (JM ADR-J04), so a JSON request is read whole in any case: contract B costs a JSON endpoint nothing |
| A request-scoped `EntityResolver` and `AccessControl` behind client proxies (16.3, A-J9) | An active request context for the whole request, asynchronous turns included (12.2) |
| A synchronous resolver on Node.js (R-J13) | The same question as Q-S1: with direct style the resolver may wait for a database; without, `prepare` needs its asynchronous entry point (A-J10) and the servlet contract C |
| `MessageBodyReader` and `Writer`, parameter converters, the exception mapper (16.5) | Not here: they are JAX-RS glue and belong to the REST layer (12.7) |

**XR-S5** to the mapper: none. `scala-ee-json` reads a `String`; whether it should also read bytes directly, to save the decoding copy on large bodies, is a measurement of S5, not a request yet.

**As built in S5** **[V]** (E-S15). `JsonHttp` holds the extensions of the table: `exchange.receiveJson(limits)` reads with the core's `receiveFullBytes` (within the entity limit) and fails its future with `JsonSyntaxException` on bad JSON; `request.json` reads the request's stream, so under contract A as the body arrives; `sendJson` and `writeJson` render compact. `Problem(status, title, detail, type, members)` builds the document (`type` defaults to `about:blank`, RFC 9457 4.2), `Problem.of(e)` the 400 for a syntax error with its line and column, and `Problem.respond` answers an exchange or a servlet response; on a servlet response it calls `reset()` first, so a problem replaces whatever the servlet had written, its writer included. The error mapping is the filter `JsonProblems`, which answers a `JsonSyntaxException` from the chain, also as the cause of a `ServletException`, while the response is uncommitted. The mapper's `JsonMappingException` is **not** mapped: the module depends on `scala-ee-json` only, and the mapper's mapping waits for Q-S9. The decoding copy was not measured: bodies of the conformance program are small, and the REST layer's spike is the place for it.

### 12.4 Validation

Validation has no part in the container, and this document proposes none. The meeting points are above it: a violation becomes a response in the mapper's problem form (JM 14.3), and method validation of resource parameters is a REST layer's feature. The container validates its own deployment by hand-written checks (8.2); pulling Validation in to check a handful of configuration values would make every servlet program carry its engine (JM 4.1 measured that cost for the browser). **XR-S6**: none.

### 12.5 Property

No dependency and no meeting point in the container. Two rules reach across:

* A model in a session is shared by the session's concurrent requests and belongs to one thread (9.3; Prop. 16).
* **XR-S3.** On Node.js with direct style, a `Property.batch`, a delivery or a mapper's phase 2 must not contain a suspension point: the propagation context is one per program there **(src)**, and a second request would enter it half-way. A database call inside a batch is the case to exclude. Proposed to Property: state the rule in its guide, and, if cheap, detect a context that is entered while another request's batch is open.

### 12.6 The ORM

The ORM is undecided (drafts 0.1 and 0.2). What meets it:

* **The same execution model.** The ORM plans "a virtual thread per request" on the JVM and direct style on Node.js through JSPI (ORM 10.1). Section 7 is built so that one request execution carries both: a session or transaction opened in a filter is open for the servlet on the same execution.
* **A unit of work per request** is a filter or a `RequestSetupAction` in the ORM's integration, not a feature of the container.
* **Q-O5 and Q-S1 meet.** Q-S1 is decided for this project (contracts B and C as the baseline, A in addition) so that it holds under either answer to Q-O5, which is open in the ORM's document. If the ORM's Node.js target requires WebAssembly with JSPI, every program that uses it is linked that way, and the container must run there. If the ORM falls back to a `Future` facade, servlets that use it on Node.js are asynchronous servlets.

### 12.7 A REST layer

Not designed here (N-S3), but the container must carry it. What a JAX-RS implementation takes from a servlet container, and where it is:

| A REST layer needs | Here |
|---|---|
| One servlet or filter mapped to a prefix, receiving every request below it | 8.4, 8.5 |
| The raw path, the headers, the body as a stream or as a whole | 8.8, 5.3 |
| Asynchronous responses (`AsyncResponse`, `CompletionStage` results) | 10.1, `completeWith` |
| Injection of the request and of request-scoped objects | 12.2 |
| Programmatic registration from an initializer | 8.2 |
| An in-process way to test | 6.4, the test kit |

A REST layer could also stand on the core alone, as RESTEasy's Undertow integration stands on the servlet layer but Vert.x-based ones do not. That choice is its architecture's; both floors are public (Q-S3).

### 12.8 The application

The migration is out of scope. For orientation, what each part of today's stack becomes:

| Today **(src)** | With Scala EE |
|---|---|
| Undertow's core, nine handlers | `scala-ee-http`; the handlers change imports and a few names (5.1); `Handlers.onWorkerThread` disappears (7.1) |
| `undertow-servlet`, three MCP servlets | `scala-ee-servlet`; the servlets change imports and null checks |
| Weld Servlet, the init parameter that keeps CDI contexts off `/mcp` | `scala-ee-servlet-cdi`; a path predicate on the set-up action |
| RESTEasy, 524 resource paths, the mapper's JAX-RS glue | A REST layer that does not exist yet |
| `undertow-websockets`, two endpoints | Q-S6 |
| Javet, Node.js inside the JVM for server-side rendering | Unchanged on the JVM. On Node.js the server *is* a Node.js program, and rendering could run in the same process; an observation, not a plan |

---

## 13. Platforms

| Platform | State in 1.0 | Notes |
|---|---|---|
| JVM (JDK 25) | supported | The engine of 6.2; contracts A, B, C |
| Native image | supported, tested first | `--exact-reachability-metadata`, no metadata file: components are found and created through Reflection, the engine uses sockets and virtual threads only **[V]** (A-S2, E-S5, E-S6, E-S9: virtual threads, TLS 1.3 with ALPN and CDI ran there in S0) |
| Node.js, Scala.js linked to JavaScript | supported | The engine of 6.3; contracts B and C. Works with every sibling as built; the container with CDI verified in S0 **[V]** (E-S9) |
| Node.js, Scala.js linked to WebAssembly with JSPI | supported in addition to the baseline, not a requirement **[D]** (Q-S1; E-S3). Draft 0.2 held it at **[E]** until S0; S0 verified it **[V]** (A-S3, A-S4, B-S5), and the owner confirmed lifting the **[E]** on 2026-12-06 | Contract A as well. Needs Node.js 25 or later, an ES module, a single module, no `@JSExport` (doc). Request-scoped beans across a suspension work through the engine's suspension primitive (7.4, way 2); a sibling that suspends on its own needs XR-S1. A turn per request costs 12 % on a small response (B-S5) |
| Browser | **[U]** | N-S9 |
| Scala Native | **[U]** | No rows in 1.0; nothing in the shared code prevents them (4.1) |
| Deno, Bun | **[U]**, untested | They implement `node:http` to a degree; nothing is done for or against them |

What the shared code must not rely on **[P]**:

* **Threads.** No `Thread`, no `ThreadLocal`, no `synchronized`, no `java.util.concurrent` beyond what Scala.js provides, outside the JVM's platform sources. Concurrent structures come from a platform object, as in CDI's runtime (CDI 13.3) **(src)**.
* **Time.** `System.nanoTime` and `System.currentTimeMillis` for measuring and stamping; no `java.time`; HTTP dates by the core's own formatter (5.2).
* **Randomness.** Session ids from the engine's generator (9.2), never `scala.util.Random`.
* **Files.** Only through `ResourceManager` and the multipart parser's temporary store, both platform SPIs.
* **Text.** Bytes to text through `Charset` with the guaranteed set (11.1). Percent-decoding, form decoding, cookie and header parsing are the core's own code, so that they are identical everywhere, rather than `java.net.URLDecoder` on one platform and `decodeURIComponent` on the other.
* **Order.** Header maps, parameter maps and attribute names iterate in insertion order, so that logs compare.
* **Regular expressions, reflection, class loading, services, resources**: none.

---

## 14. Security of the server itself

A server parses what strangers send. This section is about the server's own safety **[P]**; authentication and authorisation are Q-S7.

| Concern | Rule |
|---|---|
| Request smuggling | The JVM's parser is strict where RFC 9112 lets a recipient be: a request with both `Content-Length` and `Transfer-Encoding` is refused; duplicate or malformed `Content-Length` is refused; bare line feeds, spaces before the colon, obsolete line folding and control characters in names or values are refused; chunk sizes and extensions are bounded, the extensions of a body to 64 KiB together. Refused means 400 and the connection closed, for the head and for the body: a body whose framing breaks while a handler reads it, through the receiver or the blocking stream, fails every later read and closes the connection, so that nothing after it is read as a request (RFC 9112 6.3, 11.2; the parser review's F-1) |
| Limits, all with defaults | The request line, the header section, the number of headers, the entity size, the number of parameters, the number and size of parts, the depth nothing has (JSON's limits are the JSON layer's, JM 5.2), the number of sessions, the response bytes pending in the buffered contract (7.3) |
| Timeouts, all with defaults | Reading the head (slow loris), each read of the body, an idle kept-alive connection, a request as a whole (on the JVM it bounds the body's reading too), an asynchronous request (10.1), shutdown. Optional: the connections per listener (`MaxConnections`). No minimum body rate |
| Response splitting | Header names and values are checked when set (5.2) |
| Paths | `requestPath` is decoded once and normalised as Servlet 6.1 3.5.2 does: path parameters and empty segments other than the last are removed, dot segments resolved. A path that leaves its root, an encoded slash (unless `AllowEncodedSlash`) or backslash, an encoded dot segment, a dot or empty segment with parameters, a `..` that would remove an empty segment, a control character, encoded or not, and malformed UTF-8 are refused before any handler sees them. An absolute-form target's authority must be `Host`. The resource handler resolves against its root, checks the result is inside it, symbolic links included by option, and finds a file only under its name as stored |
| Errors | No stack trace, class name or version in a response by default; the server header is absent |
| Sessions | Ids from a cryptographic generator, never accepted from a client unless they exist; `changeSessionId` for fixation; cookie defaults of 9.2 |
| Proxies | Forwarded headers are ignored unless the peer is a configured proxy (5.4) |
| TLS | The platform's defaults; no protocol or cipher list of the project's own |

Node's engine inherits Node's parser and its limits; the table's first row is then Node's responsibility, and the limits are set on Node's server from the same options (6.3). S3 built the limits on parameters and parts (8.8: 1,000 parameters, 50 parts, 1,024 bytes of a part's head, each on the deployment; the sizes on the multipart configuration) and the cap on sessions (9.6); a deployment that sets one of the three numbers below zero is refused (W113). The wire tests of 18.3 send the same malformed requests to both engines. S0 sent them **[V]** (E-S6, E-S7): Undertow's core accepted 17 of the corpus's malformed requests that the prototype refuses, Node accepted ten, of which seven can be refused by the core from what `IncomingMessage` exposes (6.3).

The JVM's parser is the one piece of this project that is new code on an attack surface (R-S1). Until it has been through the comparison with Undertow, a fuzzing run and a review, the documented way to run the JVM's engine on the internet is behind a proxy that normalises requests, which is how the application runs today **(src)**.

**After S6** **[V]** (E-S16, `docs/s6/report.md`, `docs/differences-from-undertow.md`). Two of the three are done. The comparison: of the wire client's 124 cases Undertow's core answers 42 differently, and in each the engine is the stricter or the more exact (it refuses six transfer codings and nine chunked framings that Undertow serves, misreads or leaves hanging, and passes no path that leaves the root); none needed a fix. The fuzzing: 20,000 requests mutated from valid ones, no 500, no unknown status, no connection left open, after two defects it found were fixed (a chunked body cut off in a size line or trailer, and a body read that timed out, both answered 500; now 400 and 408). The review by someone other than the author is not done, so the rule above stands: behind a proxy until then. The proxy row of the table is `ProxyPeerAddressHandler` as built, and TLS is the platforms' defaults through `TlsConfiguration` (5.4, 5.5).

**After S7** (E-S17, E-S3). The owner decided on 2026-12-08 that an independent Claude session without the author's context reviews the parser, the head checks and the path handling against RFC 9112; until it, or someone else, has, the rule above stands, and the README, the guide and the release notes say so. The comparison with Undertow has two more cases, both of `block`: 43 of 126 differ, the new one a difference of the routes (`docs/differences-from-undertow.md`). `AllowEncodedSlash` is off by default; on, an encoded slash still never becomes a separator (5.5).

**After the parser review** **[V]** (draft 0.15, E-S19; `docs/parser-review/report.md`, `bc1c8b6`; `docs/parser-review/fixes.md`). The independent review is done. It found eleven findings: three high (F-1, a body framing error read through the blocking stream left the connection open, so the rest was parsed as the next request; F-2, empty segments in the decoded path passed URL-pattern filters and the `WEB-INF` check; F-3, on Windows and macOS the resource manager served a file under another spelling of its name), one medium each for path parameters (F-4) and the receiver's allocation of the declared length (F-5), five low and one for information (F-6 to F-11). The owner approved every fix as recommended (2026-12-08). All are fixed on both engines where they apply, and each but F-5 (memory) has a wire case or a conformance case that fails on the code the review saw: the core's wire client has 149 cases, the container's 75, and a new scenario shows resources found only by their stored names on four targets. The comparison with Undertow now lists 63 of 149 cases; in each new one the engine gives the answer the review asked for (`docs/differences-from-undertow.md`).

The rule above is met: the comparison, the fuzzing and the review are done, and F-1 to F-4, which the review named as the condition, are fixed with their probes in the wire corpus. **The JVM's engine may face the internet without a proxy.** A proxy stays recommended, for what this server does not do: rate limits per client, a minimum body rate (the request timeout bounds the whole body, 300 s by default), and limits on connections per client (`MaxConnections` caps a listener's). Left open by design: Node's engine cannot count the chunk extensions of a body, which Node does not expose (llhttp bounds a chunk's); an upgrade with `Expect: 100-continue` is refused rather than answered with 100 and 101.

---

## 15. Performance and budgets

### 15.1 Concept

**[P]** Everything that depends on the deployment is computed at deployment: the mapping tables, the filter chains per servlet and dispatcher type, the listener lists. A request allocates its exchange, its request and response facades, its header maps, and what the application asks for (parameters and cookies are parsed on first use). The path match is cached (8.4). No cache grows with what clients send.

The engines are measured against what they replace, not against records: the JVM's against Undertow with its servlet module on the same machine, Node's against a bare `node:http` handler.

### 15.2 Budgets

All are set after their first measurement, as the siblings do; until then they are directions. S0 measured three of them on one machine (28 processors, Windows, load generator on the same machine; `docs/s0/report.md` 3 and 6), and draft 0.3 proposes budgets from them **[P]**. A budget is a floor the phase's benchmark must keep; falling below it is a finding to explain, not an automatic failure.

| | What | Measured in S0 | Budget (proposed) | Phase |
|---|---|---|---|---|
| B-S1 | Requests per second and tail latency of a small servlet response on the JVM, keep-alive, against Undertow 2.4 with `undertow-servlet` | 0.74 of Undertow's core (301,644 against 409,197 req/s at 64 connections), 0.96 of its servlet path (294,839 against 307,404), p99 better in both (E-S6). S1, the core as built: 0.72 (294,018 against 406,282), p99 609 against 909 µs (E-S11). S2, the container as built against Undertow's servlet module: 0.92 (285,252 against 311,212) and 0.95 (283,161 against 297,278) in two runs, p99 626 against 1,734 µs and 651 against 1,916 µs (E-S12). S6, after TLS, the transform and the idle buffers (E-S16): the core 0.74 (300,582 against 403,695), p99 562 against 944 µs; the servlet path 0.95 (300,134 against 316,894), p99 588 against 1,767 µs. An earlier run the same hour is not counted: Undertow's first round had 63 errors from ports still in TIME_WAIT after B-S6 (`docs/s6/evidence/b-s1-disturbed-run.md`) | The core at least 0.7 of Undertow's core, the servlet path at least 0.9 of Undertow's, p99 no worse than Undertow's. The kill criterion stays a factor of three (18.1) | S1, S2, S6 |
| B-S2 | Start to first response in a native image, for a deployment of 50 servlets, CDI excluded | S2 (E-S12): 50 discovered servlets, a listening socket and a client on loopback: 15 to 17 ms from the process's start to the first response in seven runs, of which 3.5 to 4.0 ms are after `main` begins (discovery 1.9, deploy and start 0.1, the server and the first response 1.5 to 2.0). For comparison only: HotSpot 314 to 334 ms; Node.js on the in-memory engine 117 to 121 ms | **[D]** (the owner, 2026-12-06, E-S3): at most 50 ms from the process's start to the first response, on the machine of the measurement. It is three times what was measured, so that it finds a regression and not the machine's mood | S2 |
| B-S3 | Node's engine against a bare `node:http` handler: time per request, and the cost of copying bodies between JavaScript buffers and Scala arrays at 1 kB, 100 kB and 10 MB | Core 0.79, servlet 0.69 of `node:http` linked to JavaScript; 0.72 and 0.66 on WebAssembly. A 10 MB upload read whole: 134 ms on JavaScript, 156 to 241 ms on WebAssembly, against 8 ms in a bare handler (E-S7, E-S8). S1, the core as built: 0.71 on JavaScript, 0.646 on WebAssembly; a 10 MB body 6 to 14 ms above a bare handler on JavaScript, 43 to 47 on WebAssembly (E-S11). S3, the servlet path as built, two runs (E-S13): 0.636 and 0.632 of `node:http` on JavaScript, 0.587 and 0.580 on WebAssembly, with the core alone at 0.70 and 0.71, and at 0.66 and 0.64, in the same runs. The container costs 9 to 11 % of its core's throughput on JavaScript and 10 to 11 % on WebAssembly; it cost 18 % before S3 rebuilt the two places its profile named (8.8). After Q-S17 (E-S13, `docs/s3/report.md` 10), two runs: the servlet path 0.745 and 0.744 on JavaScript, 0.711 and 0.714 on WebAssembly; the core alone 0.82 to 0.84 and 0.75 to 0.76; a 10 MB body 3.0 ms above a bare handler on JavaScript and 32.1 ms on WebAssembly | The servlet path at least 0.65 of `node:http` on either backend: **missed in S3** (0.63 and 0.58), **met after Q-S17** (0.745 and 0.711). A 10 MB body read whole at most 15 ms above a bare `node:http` handler on the same run on JavaScript and 60 ms on WebAssembly (Q-S16, decided; it replaced "within 50 ms on JavaScript", which measured the loopback more than the receiver) (the copy itself takes 1.4 ms on JavaScript and 36 ms on WebAssembly, so the rest is the receiver's own) | S1, S3 |
| B-S4 | Allocation per request in the container beyond the core's exchange, for a servlet without a session | S2 (E-S12), in bytes, as HotSpot counts them for the request's thread: 2,008 bytes beyond the core's 3,448 with one servlet, 1,976 with 50, 1,800 for a path that no servlet maps, 2,000 with three filters on `/*`. The first measurement was about 9,900: the response buffer was allocated whole, and now grows from 256 bytes (8.8). After S3 (E-S13), two runs alike: 1,120 bytes with one servlet and with 50, 1,112 with three filters, 2,056 for a path that no servlet maps; the writer no longer creates the platform's encoder and its buffer (8.8), and an unmapped path now goes to the default servlet, which asks the resources before it answers 404. After Q-S17, whose header map no longer copies names to hash them: the core alone 1,944 bytes per request (was 3,448), the container 840 beyond it with one servlet and with 50, 864 with three filters (E-S13) | Independent of the deployment's size: met, the rows with a servlet differ by 8 bytes. As a number **[D]** (the owner, 2026-12-06, E-S3): at most 2.5 kB per request beyond the core's, measured in bytes, since the JVM counts bytes and not objects | S2 |
| B-S5 | The same on the WebAssembly backend with JSPI, with one suspension per request | A turn per request costs 12 % of throughput and 12 µs at the median, a suspension 2 % and 3 µs more; large uploads cost the same either way (E-S8). S4, the servlet path as built with `ServerOptions.DirectStyle` against contract B in the same program, three runs on a machine that was not quiet (E-S14): in every undisturbed round the turn and one suspension 7.9 % and 10.2 % at 64 connections, 8.9 % and 11.1 % at 4; the turn alone 5.9 % to 9.2 %; the disturbed rounds (a row with p99 above twice its p50) are listed in `docs/s4/report.md` 8 | The turn and one suspension together at most 15 % below contract B: **met** in every undisturbed round; to be confirmed on a quiet machine | S4 |
| B-S6 | 10,000 idle kept-alive connections on the JVM: memory | S6 (E-S16), heap used after two collections, per connection, against Undertow's core in the same run: 35.4 KiB against 2.0 KiB at first (two buffers of 16 KiB per connection), 4.0 KiB against 2.0 KiB after idle connections give up their buffers (6.2). Windows' working set grew by 43 KiB per connection, Undertow's by 2 KiB: the heap pages the 10,000 first requests touched stay in it; all 10,000 connections opened, a tenth of them answered again after 5 s idle | Information | S6 |

The numbers are from one machine with the load generator on it, the first round of each run (later rounds were disturbed); S6 was to repeat B-S1 on two machines before any budget is final. There is one machine; S6 repeated B-S1 on it (E-S16), so the budgets stand as measured there.

Benchmarks live in `…-bench`, are run on demand and are not part of the build's verification.

---

## 16. Decision records

Each record states the decision and the alternatives that lost. Every record is in the state *Proposed* unless it says *Accepted*: ADR-S01, ADR-S04 and ADR-S05 were accepted with Q-S3, Q-S2 and Q-S1, ADR-S08 with Q-S15 (E-S3).

**ADR-S01 — A new implementation after Undertow's design: a core of exchanges and handlers, the servlet container as handlers on it.** *Accepted* (Q-S3, the owner, 2026-12-06, E-S3).

* **Decision.** Sections 5 and 8. Undertow's layering, names and rules are kept where they do not expose XNIO; its code is not ported.
* **Rejected:**
  * Wrapping Undertow, with a Scala API over it. JVM only; XNIO and reflection in a native image; not what the request asks for.
  * A servlet container without a public core. The application uses the core directly (E-S1, F2), and Node's engine needs the seam anyway.
  * A new design that owes nothing to Undertow (a functional HTTP library with servlets as an adapter). It would cost the familiarity the request wants, as a CDI that ignored Weld would have.

**ADR-S02 — The Servlet 6.1 API in Scala types, legacy removed.** *Accepted* (Q-S4, Q-S8 decided by the owner, 2026-12-06, E-S3).

* **Decision.** Section 11.
* **Rejected:**
  * Implementing `jakarta.servlet`. A Java API with `Locale`, `Principal` and Java annotations; it cannot link on Scala.js and contradicts the family's rule.
  * A new API with other names. No experienced developer would find his way.

**ADR-S03 — One request, one execution; no I/O threads and no worker pool.** *Proposed.*

* **Decision.** Section 7.1: a virtual thread per connection on the JVM, the event loop on Node.js.
* **Rejected:**
  * Undertow's two pools on the JVM. They exist to avoid blocking platform threads; virtual threads remove the reason, and Node.js has no second pool to map them to.
  * An asynchronous-only core on the JVM too, for symmetry with Node.js. It would give up the simplest correct engine and the direct style the ORM plans for.

**ADR-S04 — An engine per platform behind one seam; on the JVM an engine of the project's own, on Node.js the platform's server.** *Accepted* (Q-S2, the owner, 2026-12-06, E-S3).

* **Decision.** Section 6.
* **Rejected:** see Q-S2: `jdk.httpserver` as the product's engine (no upgrade, little control); Undertow's core or Netty as the engine; a parser of the project's own on Node.js as well (identical behaviour, at the price of ignoring a hardened parser the platform brings).

**ADR-S05 — Three servlet contracts: blocking with streaming, blocking with a buffered body, asynchronous.** *Accepted* (Q-S1, the owner, 2026-12-06, E-S3).

* **Decision.** Section 7.3.
* **Rejected:**
  * An asynchronous-only servlet API, `service` returning a `Future`. It is no longer the Servlet API, and it taxes the JVM for Node's limit.
  * Requiring WebAssembly with JSPI on Node.js. It would make the whole platform depend on an assumption nobody has verified (A-S3).
  * Refusing synchronous servlets on Node.js. Contract B makes most of them work at the price of a limit they already have.

**ADR-S06 — Deployment in a closed world: programmatic, plus discovery through Reflection's registry.** *Proposed.*

* **Decision.** Section 8.2.
* **Rejected:** `web.xml`; scanning; discovery as an implicit default that a program cannot scope.

**ADR-S07 — Instances through an `InstanceFactory`; CDI is one factory, in a module of its own.** *Proposed.*

* **Decision.** 8.3, 12.2.
* **Rejected:**
  * CDI as a dependency of the container. A servlet program without injection would carry a container.
  * Making every web component a bean by a bean-defining annotation. A servlet without a scope has the container's lifecycle, which `Unmanaged` models exactly.

**ADR-S08 — Sessions in memory behind an SPI, in the core; cookies only; no passivation.** *Accepted* (Q-S15, the owner, 2026-12-06, E-S3).

* **Decision.** Sections 5.6 and 9: the SPI, the in-memory manager, the cookie configuration and the id generator are in `scala-ee-http`, as in Undertow (K12); the container's `HttpSession` is a view of the core's session.
* **Rejected:** sessions in the container only (drafts 0.1 to 0.3), which would leave the application's handlers without sessions; serialisable sessions (Refl. ADR-007); URL rewriting, which departs from a MUST of the specification (K35, 18.3); a replicated store in the product.

**ADR-S09 — An in-memory engine; conformance by logs on every platform; every difference from Undertow recorded.** *Proposed.*

* **Decision.** 6.4, 18.3.
* **Rejected:** the TCK (N-S2); testing through sockets only, which makes logs depend on timing and ports.

**ADR-S10 — No request-bound state in thread-locals of the container's own.** *Proposed.*

* **Decision.** 7.4: the exchange is an argument.
* **Rejected:** a `currentRequest` accessor. It would be one more piece of state that breaks across a suspension, and CDI's injection of the request already serves the need.

**ADR-S11 — Every turn of a request on the exchange's own execution; a suspension unbinds the request's contexts.** *Proposed* (new in draft 0.3, from S0, E-S9).

* **Decision.** 5.1 (`execute`), 7.1, 7.4 (way 2), 7.5, 10.2: `AsyncContext.start`, listener calls and the completion run as turns on the exchange's execution, handed over with `execute` when they are triggered from elsewhere; the engine's one suspension primitive awaits inside an empty CDI snapshot.
* **Rejected:**
  * A new virtual thread for `AsyncContext.start` (draft 0.2). CDI's request context is meant for one thread; activation and destruction would happen on different threads.
  * A request SPI in CDI so that a request may end anywhere (draft 0.2's XR-S2, request half). Not needed once the request ends where it began.
  * `AsyncLocalStorage` behind CDI's Scala.js seam (way 1) as the first answer. It works with `run`, but changes CDI and makes every suspension in the process pay for Node's async hooks; it stays the answer for siblings that suspend on their own (XR-S1).

---

## 17. Risks, assumptions and open questions

### 17.1 Risks

| Id | Risk | Likelihood, impact | Mitigation |
|---|---|---|---|
| R-S1 | The JVM's HTTP/1.1 parser is new code facing the internet: smuggling, slow requests, resource exhaustion | Medium, high | Strictness and limits by design (14); a corpus of malformed requests as tests, sent to Undertow as well; fuzzing in S6; behind a proxy until then, as decided with Q-S2. The review by an independent session found three high findings, all fixed with the rest in draft 0.15 (E-S19); a proxy stays recommended for rate limits |
| R-S2 | Direct style on Node.js rests on the WebAssembly backend and JSPI; Reflection's generated code, CDI's proxies or the mapper may not link or may be slow there | Low since S0, high for the direct-style row | S0 ran CDI's and Reflection's programs and the container with CDI on that backend, with the same results as on JavaScript, and measured it at 0.66 of `node:http` (E-S8, E-S9). The mapper's suite has not run there; S4 runs it. Contracts B and C do not depend on it (ADR-S05). **Closed in S4** (E-S14): the JSON mapper's conformance programs, the JSON layer's (11 scenarios) and the mapper's (42), print their golden files on WebAssembly with JSPI; its CDI and policy programs were not run there |
| R-S3 | Request-bound state in CDI and Property assumes a request does not suspend (7.4); on Node.js with direct style two requests could see each other's request-scoped beans | Reproduced in S0 without help (E-S9); low with the engine's primitive, high | Way 2 of 7.4 in the engine's suspension primitive, verified in S0; an interleaving test in the conformance suite (18.3); XR-S1 for siblings that suspend on their own; XR-S3 for Property, not exercised in S0 |
| R-S4 | The two engines differ in what they accept and how they answer malformed requests | Confirmed in S0: Node accepts ten of the corpus's malformed requests (E-S7), low | Recorded by the wire tests, documented as differences (6.3); the core repeats the seven head checks it can make from what Node exposes; the container's behaviour above the engine is shared code |
| R-S5 | The buffered contract hides a memory risk: large bodies and slow readers on Node.js | Medium, medium | The entity limit and the pending-output limit, both with defaults (7.3, 14); `@Streaming` for servlets that must not be buffered |
| R-S6 | The project is larger than it looks: HTTP/1.1, TLS, the whole Servlet API, two engines | High, medium | The scope cuts of 3.3 and 11.4; the phases deliver a usable core first (S1); what the application does not use is built last |
| R-S7 | Performance on the JVM behind Undertow by more than the application tolerates | Low, medium | Measured in S0: 0.74 of Undertow's core and 0.96 of its servlet path, with better tails (E-S6); budgets in 15.2; the engine is small enough to optimise; `jdk.httpserver` as a baseline |
| R-S8 | The API is frozen before the REST layer, its main consumer, exists | Medium, high | No freeze before a REST spike has run on it (S7); the seam of 6.1 stays internal. **Met in S7** (E-S17): Scala EE JAX-RS runs on the container on four hosts and its requests (XR-RS1) are answered; the freeze came after |
| R-S9 | CDI's contexts for asynchronous requests are designed for propagation between threads, not for a request whose lifetime the web module owns | Low for the request context, medium for the session context, medium | S0 against CDI as built (E-S9): the request context works when every request ends on its own execution (ADR-S11); the session context does not follow an asynchronous request or a session created mid-request, XR-S2. **Closed** in draft 0.14: CDI met XR-S2 in its draft 0.40, and the module uses it (12.2, E-S18) |
| R-S10 | Java library types the API keeps (`InputStream`, `PrintWriter`, `Charset`) are incomplete on Scala.js | Low, medium | Checked in S0 (A-S6, E-S5): they link with the methods the API uses; `Principal` and `Locale` do not exist there and are replaced by the API's own types |
| R-S11 | Names collide: `Cookie`, `HttpHandler`, `Headers` exist in the JDK's `jdk.httpserver` and in Undertow, which the application still imports during a migration | Medium, low | Different packages; Q-S13 |

### 17.2 Assumptions

| Id | Assumption | Verified in | Verdict (draft 0.3; A-S8 and A-S9 draft 0.13) |
|---|---|---|---|
| A-S1 | A blocking engine on virtual threads, one per connection, is within the budget of B-S1 against Undertow | S0 | **Verified**: 0.74 of Undertow's core, 0.96 of its servlet path, better p99 (E-S6) |
| A-S2 | Virtual threads, `ServerSocket` and `SSLSocket` work in a GraalVM 25 native image built with `--exact-reachability-metadata` and no metadata file | S0 | **Verified**: experiments 1, 2 and 5 ran in native images, TLS 1.3 with ALPN included (E-S5, E-S6, E-S9) |
| A-S3 | Scala.js's WebAssembly backend with JSPI runs the container, Reflection's registry and CDI on Node.js 26, with a `js.await` below a servlet's blocking read and no JavaScript frame in between | S0 | **Verified** (E-S8, E-S9), with two findings: the compiler crash of 7.1 and the copy cost of 15.2 |
| A-S4 | Request-bound state can follow a JSPI suspension, by one of the three ways of 7.4 | S0, with CDI | **Verified** for way 2 with CDI as built, and for the platform's half of way 1 (E-S9) |
| A-S5 | `Contexts.snapshot` and the controllers as built carry an asynchronous request that ends on another execution; if not, XR-S2 is a precondition | S0 | **Verified** for the request context, given ADR-S11; **refuted** for the session context, where XR-S2 is a precondition (E-S9) |
| A-S6 | The Java library types of 11.1 link on Scala.js with the methods the API uses; `java.security.Principal` does not exist there | S0 | **Verified**, and `java.util.Locale` does not exist there either (E-S5) |
| A-S7 | Node's `node:http` exposes what the seam needs: backpressure in both directions, `100-continue`, upgrade with the raw socket, per-request timeouts | S0 | **Verified** (E-S7, E-S8) |
| A-S8 | The application's three servlets and nine handlers can be moved with changes of imports, null checks and names only | S7 | **Verified, with additions** (E-S17): most changed lines are of the three kinds; eight more kinds, each mechanical once known (no IO threads, Undertow's dispatch of a `Runnable`, commit listeners as functions, cookies as values, the receiver's callbacks, futures from `start` and `stop`, the resource and response-code handlers' constructors, `getHostPort`). One is a trap: a `Runnable` dispatched in Undertow needs a second `dispatch()` here, or the exchange ends empty; the specs caught it (`docs/s7/report.md`, F-S7-1; the guide 9) |
| A-S9 | A REST layer needs nothing from the container beyond 12.7 | S7, by a spike | **Verified, with additions** (E-S17): the spike is Scala EE JAX-RS, whose server is a servlet on this container on four hosts. It asked for ten things (XR-RS1, 17.4), all answered by draft 0.13: seven built here (point 4 in the part that belongs here), three on its side (points 1, 2 and 3) |
| A-S10 | Every statement marked (k) holds against Undertow's sources and the specification's text | S0, step 1 | **Verified**: all 35 readings agree with the design's direction; six correct a detail (K2, K4, K15, K17, K18, K34), one records a departure from the specification (K35), one turns a remark into Q-S15 (K12) (E-S4) |

### 17.3 Questions for the owner

The first three shaped the design. The owner decided them on 2026-12-06 as recommended (E-S3); they are kept here with their options as the record of what was weighed, each followed by its decision. The others are in the table of 17.3.4. Q-S4, Q-S8 and Q-S15 to Q-S17 were decided as they came up; the rest, Q-S5 to Q-S7 and Q-S9 to Q-S14, the owner decided on 2026-12-08 as recommended (E-S3), so no question of this document is open.

#### 17.3.1 Q-S1 — How does blocking servlet code run on Node.js? *Decided: (c)*

**What is known.** `service` is synchronous, and a servlet's streams block (Spec ch. 2, 3). Node.js runs JavaScript on one thread that must not block. Scala.js 1.22 made its WebAssembly backend stable; with JSPI a `js.await` may suspend a whole WebAssembly stack, which gives direct style, under conditions: Node.js 25 or later, an ES module, a single module, no `@JSExport`, no JavaScript frame between `js.async` and `js.await` (doc, E-S2). The ORM's draft recommends exactly that for its own API, with a `Future` facade as the fallback, undecided (Q-O5); the mapper's resolver has the same question (R-J13). No sibling's suite has run on that backend. All three servlets of the application read their body whole, within a limit (E-S1).

**The options.**

| | Option | What it takes | What it means |
|---|---|---|---|
| (a) | **Direct style only**: Node.js means WebAssembly with JSPI; servlets block as on the JVM | A-S3 and A-S4 verified; XR-S1 in CDI | One way to write a servlet. The whole Node.js target stands on one backend and its conditions; programs for the JavaScript backend cannot run servlets |
| (b) | **Asynchronous only on Node.js**: synchronous servlets are refused there | Nothing new | Honest and small. Every servlet written for the JVM must be rewritten for Node.js; "one source" holds for asynchronous servlets only |
| (c) | **Buffered and asynchronous as the baseline, direct style in addition** (7.3) | Contract B in the container; (a)'s conditions only for programs that choose that backend | A synchronous servlet runs on both backends unless it must stream; streaming and blocking calls into other libraries need the WebAssembly backend or the asynchronous API. Three contracts to document instead of one |
| (d) | **A `Future`-returning servlet API everywhere** | A different API | Uniform, and no longer servlets; the JVM pays for Node's limit (ADR-S05) |

**Recommendation.** (c). The baseline needs nothing unverified and makes the common case, a request-response servlet with a bounded body, one source for every platform. Direct style is added where the program is linked for it, as an experimental row until S0 has shown A-S3 and A-S4. And decide it **together with Q-O5 and R-J13**: whether Node.js programs of the family are linked for WebAssembly with JSPI is one decision, and three documents now ask it separately. If the answer there is yes, direct style becomes the recommended form on Node.js and contract B the fallback for the JavaScript backend; if no, contract C is how a servlet waits for a database on Node.js.

**Decision** (the owner, 2026-12-06, E-S3) **[D]**: (c), as recommended. Contracts B and C are the baseline on every backend; contract A on Node.js is added on the WebAssembly backend with JSPI and stays **[E]** until S0 has verified A-S3 and A-S4. The ORM's Q-O5 and the mapper's R-J13 were not decided with it and stay open in their documents, which this project does not change. (c) holds under either answer; what follows from theirs is only which contract the guide recommends first on Node.js, as the paragraph above says.

**After S0** (draft 0.3): A-S3 and A-S4 are verified (17.2), so the condition the decision set for contract A is met. Draft 0.3 proposed to lift its **[E]** (13), and the owner confirmed it on 2026-12-06 **[D]** (E-S3): contract A on the WebAssembly backend is a supported addition, with request-scoped beans protected by the engine's suspension primitive (7.4, way 2). The decision itself is unchanged.

**What depends on it.** Sections 7, 10 and 13. XR-S1 and XR-S3. The size of S4. What the guide tells a developer first.

#### 17.3.2 Q-S2 — What does the JVM's engine stand on? *Decided: (a)*

**What is known.** The request asks for a new implementation modelled on Undertow. Undertow's own engine is XNIO, an I/O framework from before virtual threads. The family's rule is to use what the platform provides and build only what is missing. The JDK provides sockets, TLS, virtual threads, and a small HTTP server, `jdk.httpserver`, that speaks HTTP/1.1 without upgrade. The application runs behind an edge (2.2).

**The options.**

| | Option | For | Against |
|---|---|---|---|
| (a) | **An engine of the project's own** on `ServerSocket`, `SSLSocket` and virtual threads (6.2) | Full control of limits, timeouts, `100-continue`, upgrade; small; nothing but the JDK in a native image; the same rules of 5.1 implemented once | A parser of our own on an attack surface (R-S1); HTTP/2 would be ours to write |
| (b) | **`jdk.httpserver`** as the engine | No parser to write; in the JDK; works with virtual threads | No upgrade, so no WebSocket; coarse limits and timeouts; its behaviour is the JDK's to change; an API (`com.sun.net.httpserver`) outside `java.*` |
| (c) | **Undertow's core, or Netty**, as the engine under the new API | Mature, fast, HTTP/2 included | A wrapper, not a new implementation; a large dependency with its own threading, reflection and native-image configuration; nothing learned for Node.js |
| (d) | **(b) first, (a) later** | A core usable early | The seam is designed against the weaker engine first; work done twice |

**Recommendation.** (a), with (b) built as a throwaway second engine in S0, to measure (a) against and to prove the seam carries two engines. The engine of (a) is a few thousand lines because virtual threads make it a loop; the risk it carries is named, bounded by strictness and limits, and mitigated by running behind a proxy until it is hardened.

**Decision** (the owner, 2026-12-06, E-S3) **[D]**: (a), as recommended. `jdk.httpserver` is built in S0 as a throwaway second engine for comparison and is not a product; the JVM's engine is documented to run behind a proxy until the hardening of S6 (14).

**What depends on it.** Section 6.2 and 14. The size of S1. WebSocket (Q-S6) needs upgrade, which (b) cannot give. HTTP/2 (Q-S5).

#### 17.3.3 Q-S3 — Is the HTTP core a product of its own? *Decided: (a)*

**What is known.** Undertow's core and its servlet module are separate artifacts, since 2.4 separate projects (doc, E-S2). The application writes nine handlers against the core and wraps them around the servlet chain (E-S1). The mapper's project made the same split: `scala-ee-json` beside the mapper (JM 4.1, Q-J12).

**The options.**

| | Option | Consequence |
|---|---|---|
| (a) | **`scala-ee-http` is public**, with its own name, documentation and compatibility promise | The application's handlers have a home; a REST layer and a WebSocket module can choose their floor; two APIs to keep stable |
| (b) | **The core is internal** to `scala-ee-servlet` | One API. The application's handlers become filters, which can do most of the same, less directly; the wrapper points of 8.1 lose their meaning |
| (c) | **Public, but in a repository of its own** (`scala-ee-http`), as Undertow now does | Clean ownership; one more repository to release, against the owner's rule of one at a time |

**Recommendation.** (a): public, in this repository, as the JSON layer is in the mapper's.

**Decision** (the owner, 2026-12-06, E-S3) **[D]**: (a), as recommended. `scala-ee-http` is a public artifact of this repository with its own documentation and compatibility promise; `http.spi` stays internal in 1.0 (6.1). Its name is part of Q-S13, decided on 2026-12-08 as recommended (E-S3).

**What depends on it.** Section 4 and 5; the names (Q-S13); whether `http.spi` ever becomes API; the migration path of the application's handlers.

#### 17.3.4 Further questions

| Id | Question | Recommendation | Depends on it |
|---|---|---|---|
| Q-S4 | Which Servlet version is the model: 6.1 (Jakarta EE 11), or 6.2, which is in development for Jakarta EE 12 with no removals announced (doc, E-S2)? | **Decided 2026-12-06 (E-S3): 6.1.** 6.1, as CDI stays on 4.1 of the same platform (CDI Q-C11) and the application compiles against 6.1.0; review 6.2 before the API freeze, as CDI did with 5.0 | 11; the conformance suite's chapters |
| Q-S5 | HTTP/2 in 1.0? | **Decided 2026-12-08 (E-S3): as recommended.** No. HTTP/1.1 and TLS on both engines. On Node.js HTTP/2 is nearly free through `node:http2`'s compatibility API and may follow as **[E]**; on the JVM it is a second protocol implementation and waits for a need. The application speaks HTTP/1.1 to its edge | 6; R-S6 |
| Q-S6 | WebSocket: part of this project, a module of it, or a project of its own? And when? | **Decided 2026-12-08 (E-S3): as recommended.** A module of this repository, `scala-ee-websocket`, on the core's upgrade (5.1), after 1.0's servlet part is stable (S7 or later): shared code for the framing of RFC 6455, the platform's deflater for compression, the API after Jakarta WebSocket's annotated endpoints. Not `ws` from npm (G-S9). The application has two endpoints **Changed 2026-12-08 by the owner (the Anjunar stack plan's Q-AS2, 14:42):** a member of its own, `scala-ee-websocket`, on this repository's upgrade seam of 1.1 (10.8).
 | 10.5; the roadmap; whether the application can leave Undertow before it exists |
| Q-S7 | Security: does the container implement the specification's declarative security, `login`, `authenticate`, `isUserInRole`? | **Decided 2026-12-08 (E-S3): as recommended.** No. A seam only: an attachment `SecurityContext` that a handler or filter of the application sets, read by `request.userPrincipal`; `logout` invalidates it. Authentication mechanisms and constraints belong to a security member of the family that does not exist; the application uses none of the declarative part (E-S1). **Built so in draft 0.12** for XR-RS1, with the attachment named `Authentication` (principal, type, roles; `Authentication.Key`), set by a filter (`setAuthentication`) or by a core handler in front of the deployment; `userPrincipal`, `remoteUser`, `authType` and `isUserInRole` (`**` any authenticated user, `*` never) read it, `logout` removes it. Still not: `login`, `authenticate`, constraints, `@ServletSecurity`; decided by the owner on 2026-12-08 as recommended (E-S3) | 11.4; a later Scala EE Security |
| Q-S8 | Accessor style: parameterless getters as members (`request.method`), setters as assignments (`response.status = 404`), getters with parameters kept (`getHeader(name)`), as proposed in 11.1? Or Jakarta's names throughout (`getMethod()`, `setStatus(404)`)? | **Decided 2026-12-06 (E-S3): as proposed.** As proposed: it is what CDI's API does, and it reads as Scala. The price is that a ported servlet changes more than its imports. If ported code matters more than style, keep Jakarta's names throughout; a mix chosen name by name would be the worst of both | 11; A-S8; the effort of every migration |
| Q-S9 | Where does the glue between the mapper and HTTP live: a module of this project (`scala-ee-servlet-json-mapper`), of the mapper's, or of the REST layer? | **Decided 2026-12-08 (E-S3): as recommended.** The JSON helpers here (12.3), since they need `scala-ee-json` only; the mapper's glue in the REST layer, where views, parameters and entity types are known. Until that layer exists, the mapper's document keeps it in the application (JM 16.5) | 4.1, 12.3 |
| Q-S10 | Does the CDI module start the server by itself at `Startup` (12.2), or must the application start it? | **Decided 2026-12-08 (E-S3): as recommended.** By itself, with the customizer beans and an off switch; one line of `main`, as the application has today with RESTEasy's embedded server. **Built so in draft 0.12** for XR-RS1 (12.2): on by default, switched off by a `ServerStartup.Disabled` bean or a produced `HttpServer`; decided by the owner on 2026-12-08 as recommended (E-S3) | 12.2 |
| Q-S11 | Is the default character encoding of requests and responses UTF-8, against the specification's ISO-8859-1? | **Decided 2026-12-08 (E-S3): as recommended.** Yes, with a deployment setting for the old default (`DeploymentInfo.setDefaultEncoding`) | 8.8; one recorded difference |
| Q-S12 | The owner decided on 2026-12-05 that nothing is published until every member of the family is at 1.0. Does that rule include this project, which was not a project then? (The mapper asks the same, JM Q-J10.) | **Decided 2026-12-08 (E-S3): yes, this project is part of the joint 1.0**, as the list put to him recommended; the recommendation had changed from the one below, because Scala EE JAX-RS's server stands on this project and S7, which the one below waited for, is done. The rule is the owner's. The cost of including it: its 1.0 follows S7 and wants a REST spike first. The recommendation is the mapper's: publish the members that are at 1.0, add this one later | 18; when the finished members are published |
| Q-S13 | Names: project `scala-ee-servlet`; artifacts `scala-ee-http`, `scala-ee-servlet-api`, `scala-ee-servlet`, `-cdi`, `-json`, `-testkit`; packages `com.anjunar.scalaee.http` and `com.anjunar.scalaee.servlet`; Undertow's type names in the core (`HttpServerExchange`, `HttpHandler`)? | **Decided 2026-12-08 (E-S3): as recommended.** Accept: they follow the family and the model | everything that is published |
| Q-S14 | Should the buffered contract be available on the JVM as the default too, so that a servlet behaves identically everywhere, or is it Node's fallback only (7.3)? | **Decided 2026-12-08 (E-S3): as recommended.** Node's fallback, and an option per servlet on the JVM. Streaming is the better default where it is free | 7.3; G-S6 |
| Q-S15 | New in draft 0.3, from the survey (K12). Undertow keeps sessions in its core: `SessionManager`, the in-memory manager, the cookie configuration and the id generator are in `undertow-core`, so a handler without servlets has sessions. Should `scala-ee-http` do the same, with the container's `HttpSession` a view of the core's session? | Yes. The application's handlers are a public floor (Q-S3); a handler that needs a session should not need the servlet layer, and the container's `HttpSession`, CDI's session scope and the session listeners sit on top unchanged. **Decided** (the owner, 2026-12-06, E-S3) **[D]**: yes, as recommended; built in S1 | 5.6, 9; the size of S1 and S3; ADR-S08 |
| Q-S16 | New in draft 0.5, from S1 (`docs/s1/report.md` 8.3). B-S3 asks for a 10 MB body read whole within 50 ms on JavaScript, but a bare `node:http` handler alone took 15 to 92 ms for it between runs on one machine: the absolute figure measures the loopback and the load generator. State it as the cost above a bare handler on the same run? | **Decided** (the owner, 2026-12-06, E-S3): yes, at most 15 ms on JavaScript and 60 ms on WebAssembly above the bare handler for 10 MB (S1 measured 6 to 14 and 43 to 47) | B-S3, S2 |
| Q-S17 | New in draft 0.7, from S3 (`docs/s3/report.md` 8.1). B-S3's floor for the servlet path, 0.65 of a bare `node:http` handler, is missed: 0.63 on JavaScript and 0.58 on WebAssembly, while the core alone is at 0.70 and 0.65 and the container costs about a tenth of its core. S0's prototype had 0.69 and 0.66 with a core at 0.79 and 0.72; the core as built is slower than the prototype's, and S1 recorded that for WebAssembly. Three ways: (a) work on the core's Node engine, where the profile names the writing of the head (the headers grouped in a map and set one by one), the head checks and the copy of the header list, and measure again; (b) state the floor as two, the core against `node:http` and the container against its core, as Q-S16 did for the large body; (c) leave it as a recorded miss until S6's benchmarks | **Decided** (the owner, 2026-12-07, E-S3): (a), then (b) only if needed. Done: (a) met the floor, 0.745 and 0.711 (15.2), so (b) is not needed. The floor says what a user of the servlet path gets against plain Node.js, and that is worth keeping; the candidates are few and the wire check guards the engine. If the core then stays below about 0.72, 0.65 for the servlet path is not reachable with a container at a tenth, and the floor should be stated per layer | B-S3; S6's benchmarks |

### 17.4 Requirements on the sibling projects

* **XR-S1 CDI** (narrowed in draft 0.3; reproduction `exp5-jspi-unprotected`, E-S9). On Scala.js the active contexts must follow a request across a suspension. S0 showed that CDI's API as built is enough for the container's own suspensions (7.4, way 2). What remains, both additive: (1) a documented name for "run with no context active and restore afterwards", for example `Contexts.unbound[T](body: => T): T`, with a test in CDI's suite, instead of an empty snapshot taken by convention; (2) for siblings that call `js.await` themselves (the ORM's direct style), either one suspension primitive shared by the family, or CDI's Scala.js seam backed by `AsyncLocalStorage` entered with `run`, never `enterWith` (`exp5-jspi-way1-als`). Recommended: the shared primitive for 1.0. Needed for direct style on Node.js only (Q-S1). **Met** in CDI draft 0.40 (`ff713f4`, its E-C61): `Contexts.unbound`, and `unbound` around every JSPI await as the family's one device for a suspension, which answers (2); used here since draft 0.14 (12.2, E-S18).
* **XR-S2 CDI** (rewritten in draft 0.3). The request half is withdrawn: the request context needs nothing new once every request ends on its own execution (ADR-S11; `exp5-contract-c`, `exp5-jvm-threads`). The session half, two additive requests with reproductions: (1) an asynchronous request of a session counts as running until it ends, not only inside one `run` block, so that `invalidate` does not destroy the session's beans under it; for example `enter(state): SessionRequest` and `SessionRequest.leave()`, with `run` binding the handle per turn and destruction waiting for the last handle (`exp5-session-ends-during-async`); (2) a session begun inside a request becomes active for the rest of that request, for example `SessionContextController.attach(state)`, or a session created lazily on the first use of a session-scoped bean as Weld Servlet does (k: Weld's sources were not re-read) (`exp5-session-created-in-request`). Needed by S5. **Met** in CDI draft 0.40 (`ff713f4`, its E-C61): (1) `enter(state)` with `SessionRequest` (`run`, `leave`), (2) `attach(state)`; used here since draft 0.14 (12.2, E-S18).
* **XR-S3 Property.** The rule that no suspension point lies inside a batch, a delivery or anything that holds the propagation context, stated in the guide; optionally a guard. Needed for direct style on Node.js only.
* **XR-S4 CDI.** `SessionState.id` after `changeSessionId`: documented as the initial id, or made to follow.
* **XR-S5 JSON mapper.** None. Possibly later: `Json.parse` from bytes (12.3).
* **XR-S6 Validation.** None.
* **XR-S7 The ORM**, to its architecture: Q-O5 is decided in view of Q-S1, which this project has settled so that it holds under either answer (17.3.1); its unit of work per request is a filter or a set-up action of its own integration (12.6).
* **RR-S1 Reflection.** The mapper's RR-J3 (the generator stopping on a facade call) is avoided here by not describing the engine's module; a fix would lift that restriction. New in S5 (E-S15), small: a property whose setter takes another type than its getter returns (`def characterEncoding: Option[String]` with `def characterEncoding_=(encoding: String)`) gets a descriptor that does not compile (the generated setter call casts to the getter's type); with the setter left out by `@unreflected`, a trait that has it is not proxyable (R131). The API works around it: the request's setter is the method `setCharacterEncoding` (Jakarta's name), and `ServletResponse`'s `contentType_=` and `contentLength_=`, which no proxy needs, are `@unreflected`. Asked: such a property described with the setter's own parameter type, or reported by a diagnostic of its own.
* **XR-RS1, from Scala EE JAX-RS** (its 17.4, after its RS4), the points to this project, answered in draft 0.12 (`docs/xr-rs1/report.md`): (7) `Startup` and `DeploymentCustomizer`: **built** (12.2), with `HttpServerCustomizer`, `ServerStartup` and its off switch; JAX-RS's CDI module adds its servlet with a `DeploymentCustomizer` bean. (8) A failure in a later turn after the commit: **built**, the response ends unfinished in every turn (10.7). (9) The scheduler and the clock: **built**, `ServletRequest.scheduler` and `AsyncContext.schedule` (10.7). (10) Roles, a principal and a sign that the client left: **built**, `Authentication` and `isUserInRole` (Q-S7), `onError` with `ClientAbortException` on every engine (10.7). Points 1, 4, 5 and 6, **answered in draft 0.13** as the owner decided on 2026-12-08 (E-S3, `docs/s7/report.md`): (1) no shared artifact of values; JAX-RS's adapter passes a principal through when it implements both traits, in that repository. (4) The exchange's queue is not run inside `block`; `block` on the JVM waits for a later completion, bounded by the request timeout (10.7). (5) `ServerOptions.AllowEncodedSlash`, off by default (5.5). (6) `ServerOptions.AllowHalfOpen`, off by default (5.5). Points 2 and 3 were closed by JAX-RS.
* **XR-W2, from Scala EE WebSocket** (its 6.4 and requests table, 2026-12-08): `ServerOptions.WriteTimeout` for an upgraded connection on Node.js too, as the response's write has it, so that a client that takes nothing is ended without the idle time-out that also ends quiet ones. **Built** in draft 0.20 (6.3, E-S24); not blocking for the stack, which runs on the JVM. XR-W1, the upgrade seam, was A-S5 (draft 0.16).
* **A-S1 to A-S6, from the Anjunar stack plan** (`IdeaProjects/ANJUNAR-STACK-PLAN.md` 3, its audit's 6.6): the body limit of a handler in front kept (A-S1, `9820484`), the write time-out, `wrapHandler` and the customizers' order (A-S2, draft 0.18), an access log (A-S3, draft 0.19), a lingering close (A-S4, draft 0.17), the upgrade seam (A-S5, draft 0.16), the documents (A-S6, draft 0.21). All built.
* **A REST layer** is no sibling yet. It is this project's main consumer, and its first spike is a precondition of the API freeze (R-S8).

---

## 18. Roadmap and acceptance criteria

All of this section is **[P]**.

### 18.1 Survey and proof of concept S0

**Goal.** To replace knowledge by readings and assumptions by measurements before the product is designed in detail, as CDI's AP0 and the mapper's J0 did. S0's code is throwaway; its results revise this document.

**Step 1, the survey** (`docs/MATERIAL.md`): Undertow's core and servlet module read in source at the versions the application uses, and the Servlet 6.1 specification read by chapter, with every (k) of this document confirmed or corrected (A-S10); the application's handlers and servlets read in full; a list of the specification's requirements with "kept", "changed" or "dropped" for each.

**Step 2, the experiments.**

1. **One program, four targets.** A handler and a servlet, with a filter, a session and a multipart upload, on the in-memory engine: one log on HotSpot, in a native image without metadata, on Node.js linked to JavaScript, and on Node.js linked to WebAssembly with JSPI (A-S2, A-S6).
2. **The JVM's engine** as a prototype: HTTP/1.1 with keep-alive, chunking, `100-continue`, TLS, on virtual threads; a corpus of malformed requests; the same requests to Undertow; throughput and latency against Undertow and against a `jdk.httpserver` engine (A-S1, B-S1).
3. **Node's engine** as a prototype: backpressure in both directions, `100-continue`, upgrade; time per request against a bare `node:http` handler; the cost of body copies (A-S7, B-S3).
4. **Direct style on Node.js.** A servlet that reads its body in blocking style while a second request is served; Reflection's registry and CDI's container linked and run on the WebAssembly backend, with their own conformance programs (A-S3, B-S5).
5. **Request-bound state.** Two interleaved requests, each with a request-scoped bean: under contract C with snapshots on every platform; under direct style on Node.js with each of the three ways of 7.4 (A-S4, A-S5).
6. **CDI.** A servlet created through `Unmanaged`, a request-scoped and a session-scoped bean, an asynchronous request completed on another execution, with CDI as built (A-S5).

**Exit criteria.** The logs of experiment 1 are identical on all four targets, or the differences are understood and listed. The JVM prototype answers every request of the corpus as strictly as Undertow or more so. Each assumption of 17.2 that names S0 is marked verified or refuted, with its evidence. XR-S1 and XR-S2 are written as requests with a reproduction, or withdrawn.

**Kill criteria**, each of which sends the design back: virtual threads or TLS sockets do not work in the native image; the JVM prototype is more than three times slower than Undertow with no explanation that an optimisation removes; `node:http` cannot give the seam backpressure or upgrade; the family's stack does not link on the WebAssembly backend, which kills the direct-style row, not the project and not the baseline decided with Q-S1.

**Result** (2026-12-06, E-S10, `docs/s0/report.md`). **The exit criteria are met and no kill criterion was reached.** About 5,000 lines of throwaway Scala in `s0/`, one sbt build, six checks that compare logs with golden files, all passing on every target they name:

* Experiment 1: the same 179-line log on HotSpot, in a native image, on JavaScript and on WebAssembly (E-S5).
* Experiment 2: the JVM's engine refuses every malformed request of the corpus where Undertow's core accepts 17; 0.74 of Undertow's core and 0.96 of its servlet path (E-S6).
* Experiment 3: Node's engine with backpressure both ways, `100-continue`, upgrade, timeouts; Node accepts ten of the malformed requests; 0.69 of `node:http` for the servlet path on JavaScript (E-S7).
* Experiment 4: blocking reads under JSPI; CDI's and Reflection's programs print on WebAssembly what they print on JavaScript; B-S5 (E-S8).
* Experiments 5 and 6: servlets through `Unmanaged`, three scopes, contract C three ways, all on four targets; contract A protected by way 2; the session gaps of XR-S2 reproduced (E-S9).

What S0 changed in this document is listed in Appendix C under 0.3; what it left to S1 is the report's section 10.

### 18.2 Phases

| Phase | Content | Needs | Acceptance |
|---|---|---|---|
| S0 | The survey and the proof of concept | Reflection 1.0 and CDI as published locally | 18.1; `docs/MATERIAL.md`, `docs/s0/report.md`. **Done** (draft 0.3) |
| S1 | `scala-ee-http`: exchange, headers, cookies, receiver and sender, `execute`, the in-memory engine, the JVM's engine (HTTP/1.1), Node's engine with the core's head checks, `PathHandler`, `ResourceHandler`, redirect and response-code handlers, limits and timeouts; sessions (5.6): the SPI, the in-memory manager with expiry and its cap, the cookie configuration, the id generator, `SessionHandler` | S0 (Q-S2, Q-S3 and Q-S15 are decided) | The core's conformance programs identical on all targets; the wire tests on both engines; the malformed-request corpus; one of the application's handlers ported as a test; B-S1 and B-S3 within the budgets of 15.2, the receiver profiled for large bodies. **Done** (draft 0.5, `docs/s1/report.md`), with B-S3 on WebAssembly at 0.646 and its large-body budget open (Q-S16) |
| S2 | The container: the API, deployment and discovery, mapping, filters, listeners, the servlet context, request and response, error pages, dispatch; contracts A (JVM) and B | S1; Q-S4, Q-S8 | Conformance programs by chapter 2 to 6, 9, 11, 12; every deployment problem as a negative test; B-S2, B-S4. **Done** (draft 0.6, `docs/s2/report.md`): 50 scenarios identical on four targets, W101 to W111 each as a negative test, B-S1's servlet path at 0.92 and 0.95, B-S2 and B-S4 measured and their budgets set by the owner (15.2, E-S3) |
| S3 | `HttpSession` and the session listeners over the core's sessions, forms, multipart, encodings, the default servlet, welcome files | S2 | Chapter 7; uploads within and beyond the limits on both engines. **Done** (draft 0.7, `docs/s3/report.md`): chapter 7 in eight scenarios, 66 scenarios identical on four targets, 17 uploads and 20 other cases over sockets on both engines with six differences that follow from the contract, W112 and W113 each as a negative test, B-S4 measured again and kept. B-S3's servlet path was missed in S3 (0.63, 0.58) and met after Q-S17 by work on the core (0.745, 0.711; draft 0.8, 15.2) |
| S4 | Asynchronous processing, read and write listeners, upgrade; direct style on Node.js on the WebAssembly backend with JSPI (Q-S1; A-S3 and A-S4 verified in S0) | S3 | Asynchronous conformance programs with deterministic interleaving on the in-memory engine; the interleaving of two suspended requests with request-scoped beans (way 2); the mapper's suite on the WebAssembly backend; B-S5. **Done** (draft 0.9, `docs/s4/report.md`): eight new scenarios, 74 identical on four targets, two requests interleaved in all six orders; two suspended requests with their own request-scoped beans under way 2 with CDI as built; the mapper's suite (53 scenarios) identical on WebAssembly; B-S5 8 to 11 % in every undisturbed round; a fourth row in the container's wire check, `node-wasm-direct` |
| S5 | `scala-ee-servlet-cdi`, `scala-ee-servlet-json`, the test kit | S4; CDI 1.0; XR-S2 (the session half) for sessions over asynchronous requests and sessions created mid-request; XR-S1 (1) for the named empty snapshot, optional; `scala-ee-json` | The built-in beans; contexts over asynchronous requests; the scenarios of E-S9 as conformance programs; a duplicate mapping failing `cdiValidate`; a native image with CDI and no metadata. **Done** (draft 0.10, `docs/s5/report.md`): five CDI scenarios identical on four targets, the native image without metadata among them; the built-in beans; `cdiValidate` failing with W101 and W104 (`servletCdiValidateCheck`); XR-S2's two gaps documented, not closed; the server in the container's lifecycle not built |
| S6 | TLS on both engines, graceful shutdown, compression, the proxy handler; hardening: fuzzing the JVM's parser; the comparison with Undertow and `docs/differences-from-undertow.md`; benchmarks | S5 | B-S1, B-S6; every difference recorded and either accepted or fixed. **Done** (draft 0.11, `docs/s6/report.md`): TLS with the same 15 answers on the JVM and on Node.js with both backends (`tlsCheck`); the three handlers with conformance scenarios identical on four targets; 20,000 fuzzed requests without a finding after two fixes (`fuzzCheck`); 42 of 124 wire cases differ from Undertow's core, all listed and accepted (`undertowCheck`); B-S1 met (0.74 of the core, 0.95 of the servlet path, p99 better in both); B-S6 measured, 4 KiB of heap per idle connection after a fix, Undertow 2 KiB (`idleBenchCheck`). One machine only; the parser's review is not done (14) |
| S7 | A pilot (the application's three MCP servlets and its handlers, on a branch of the application, at the owner's word); a REST spike on the container; the API freeze, `apiCheck`, the guide | S6; the application | A-S8, A-S9; every **[E]** decided. **Done** (draft 0.13, `docs/s7/report.md`): the pilot as a copy that Git ignores, as the owner decided, 41 specs green, its result a patch; A-S8 and A-S9 verified with additions, the REST spike being Scala EE JAX-RS on the container; `apiCheck` without a problem; the guide; every **[E]** decided (6.1, Q-S5); the owner's questions decided; 1.0 prepared, not published |
| later | WebSocket (Q-S6); HTTP/2 (Q-S5); a `servletValidate` for builds without CDI | | |

The core is usable after S1, synchronous servlets on the JVM and on Node.js after S3. Nothing before S5 needs CDI. After S2 a servlet that needs no session, no form body and no parts already runs on every target.

### 18.3 Tests and conformance

* **Conformance programs** are `main` programs on the in-memory engine whose logs are compared with golden files on HotSpot, in a native image and on Node.js, as in the siblings (4.4). They are organised by chapter of the specification, each case naming the requirement it shows.
* **Wire tests** send bytes to a listening engine with a raw client and compare the bytes that come back, for both engines; the malformed-request corpus is among them. Expected differences between the engines are listed in one file, and a new one fails the build. Since S3 the container has a wire check of its own (`servletWireCheck`, `servlet-tests/wire/`): uploads within and beyond the limits, forms, sessions and the default servlet, 37 cases, with six differences that follow from the contract of 7.3.
* **The comparison with Undertow** (`spikes/undertow-compare`, JVM only, never published): the same deployment as Java servlets on Undertow, the same requests, the responses compared. `docs/differences-from-undertow.md` records every difference with its reason, as CDI's `differences-from-weld.md` does. Known already: UTF-8 as the default encoding (Q-S11, K34); no URL rewriting, a departure from a MUST of the specification (9.2, K35); no `web.xml`; headers changed after the response started throw, where Undertow's core drops them silently (5.1, K15). Added by S2, each shown by a case of the conformance program (`docs/s2/report.md` 6): every servlet is created when the deployment starts, not on its first request (8.2; Spec 2.3.1 allows it); a servlet whose `init` fails answers 404, 503 or 500 by the kind of failure (8.2); URL patterns are checked more strictly than Spec 12.2 (W103); `TRACE` answers 405 (8.8); a filter that two mappings select runs once in a chain (8.5); the error dispatch keeps the request's method, and the error attributes follow Tomcat where the specification leaves a choice (8.7); a body over the entity limit under contract B is answered with 413 by the core, past the error pages (8.7); the context path without its slash is redirected with 302 (8.4); an initializer is found by `@HandlesTypes` (8.2). Added by S3 (`docs/s3/report.md` 6): a body that is no form answers 400 and too many parameters 400, too many parts 413 (8.8); the query is decoded leniently, the form body strictly (8.8); `maxFileSize` bounds every part, fields included (8.8); `Part.write` moves a temporary file (8.8); no `SessionCookieConfig` (9.6); a `sessionCreated` that throws fails the request while the session exists (9.6); the attributes of an ending session are removed one by one when attribute listeners exist, as in Undertow (9.6); the default servlet lists no directory, and its copy into an include answers no conditional request (8.4); a directory resource on Node.js cannot be included until S4 (8.4). Not yet there, and no difference once their phase is done: asynchronous processing, upgrade and trailers (S4).
* **Interleaving tests** on the in-memory engine's scheduler: two requests whose turns alternate in every order, for sessions, asynchronous requests and, with CDI, contexts.
* **A scan of the class files** of shared code finds no thread, no reflection, no `java.time`, no `jakarta.` and no `javax.` (4.2). Since S2 it covers the API and the container as well as the core, and it finds volatile fields too.
* **`apiCheck`** guards the public API from 1.0 on.

---

## Appendix A — Evidence

| Id | Kind | What | Where |
|---|---|---|---|
| E-S1 | src, counts | How `anjunar-stack` (`38b80ce8`) uses Undertow, the Servlet API, JAX-RS and WebSocket: dependencies and versions, import counts, the calls on the exchange, the request and the session, the server's set-up, with the commands; findings F1 to F7. Counts are text counts and approximate | `docs/evidence/E-S1-usage-counts.txt` |
| E-S2 | doc | Public documentation and announcements read through a web search on 2026-12-06, in the author's words, not run: Undertow's architecture (workers, listeners, the handler chain; non-blocking handlers on I/O threads, blocking work dispatched to the worker pool); Undertow 2.4.0.Final of May 2026 and the move of its servlet and WebSocket code to the project `undertow-ee` (`io.undertow.ee`), 2.0.0.Final for Jakarta EE 11; Jakarta Servlet 6.2 planned for Jakarta EE 12 with no removals listed; Scala.js 1.22 declaring the WebAssembly backend stable, `js.async` and `js.await` on it requiring JSPI and Node.js 25. The sources are in Appendix B. Several are mailing-list posts and aggregator pages rather than primary documentation | Appendix B |
| E-S3 | rec | The owner's decisions: what was put to him, his answer in his words, and how it is recorded. 2026-12-06: Q-S1, Q-S2 and Q-S3 as recommended | `docs/evidence/E-S3-owner-decisions.md` |
| E-S4 | src, spec | S0's survey: 35 statements of drafts 0.1 and 0.2 read against Undertow's sources (`undertow-core` 2.4.3.Final, `io.undertow.ee:undertow-servlet` 2.0.2.Final), the Servlet 6.1 specification's AsciiDoc at `6.1.0-RELEASE` and the API's 6.1.0 sources, each confirmed or corrected with file and line (K1 to K35); the application's handlers and servlets in full; the specification's requirements by chapter with "kept", "changed" or "dropped" | `docs/MATERIAL.md` |
| E-S5 | run | Experiment 1: one program on HotSpot, in a native image, on JavaScript and on WebAssembly; the four logs, the summary, the native image's build log | `docs/s0/evidence/exp1/` |
| E-S6 | run, bench | Experiment 2: the JVM's engine on HotSpot and in a native image; the malformed-request corpus against Undertow's core and servlet path; B-S1 | `docs/s0/evidence/exp2/` |
| E-S7 | run, bench | Experiment 3: Node's engine on JavaScript and WebAssembly; the corpus against Node; B-S3 (two runs); the copies between buffers and arrays | `docs/s0/evidence/exp3/` |
| E-S8 | run, bench | Experiment 4: direct style under JSPI; CDI's and Reflection's programs on WebAssembly compared with JavaScript; B-S5 (two runs) | `docs/s0/evidence/exp4/` |
| E-S9 | run | Experiments 5 and 6: request-bound state and CDI as built, on four targets; the logs, the summary, `cdiReport` of the deployment | `docs/s0/evidence/exp5-6/` |
| E-S10 | rec | S0's report: results, verdicts, the requirements on CDI, how to reproduce, what S1 inherits | `docs/s0/report.md` |
| E-S11 | run, bench, rec | S1: the conformance logs of four targets, the wire logs of both engines and the corpus, the scans, B-S1 and B-S3 (runs 2 and 3), and S1's report | `docs/s1/` |
| E-S12 | run, bench, rec | S2: the container's conformance logs of four targets and the native image's build log, the scans of the core, the API and the container, B-S1's servlet path (two runs), the start probe (B-S2) and the allocation probe (B-S4), and S2's report | `docs/s2/` |
| E-S13 | run, bench, rec | S3: the container's conformance logs of four targets, the wire logs of the container on both engines (Node.js linked to JavaScript and to WebAssembly), the scans, B-S3's servlet path on Node.js before and after the container's two changes (three runs), the allocation probe (B-S4) after S3, and S3's report | `docs/s3/` |
| E-S14 | run, bench, rec | S4: the container's conformance logs of four targets with the asynchronous scenarios (the golden files), the wire check with the row `node-wasm-direct`, the CDI run of two suspended requests (way 2 and unprotected), the JSON mapper's conformance programs on WebAssembly at `f1b425a`, B-S5 (three runs), and S4's report | `docs/s4/` |
| E-S15 | run, rec | S5: the CDI integration's conformance logs of four targets (servlet-cdi-tests/golden/), the container's logs with the test kit's and the JSON helpers' scenarios, `cdiValidate` of servlet-cdi-broken failing with W101 and W104, and S5's report | `docs/s5/` |
| E-S16 | run, rec | S6: the TLS check's logs of three targets (http-tests/tls/), the conformance logs with the three handlers' scenarios, 20,000 fuzzed requests against the JVM's engine, the wire client against Undertow's core with every difference listed (http-tests/undertow/differences.txt), B-S1 of the core and the servlet path, B-S3, B-S6 before and after its fix, and S6's report | `docs/s6/`, `docs/differences-from-undertow.md` |
| E-S17 | run, rec | S7: the pilot's patch against the application (anjunar-stack 52314401) and its 41 specs, `apiCheck` against the last local build, the three conformance programs on four targets, the wire checks of the core and the container (with the first run of the container's that failed once on Node.js), the comparison with Undertow, 20,000 fuzzed requests, and S7's report | `docs/s7/` |
| E-S18 | run | CDI's answers to XR-S1 and XR-S2 (CDI draft 0.40, `ff713f4`) used by `scala-ee-servlet-cdi`: the changes of the integration's golden files with their reasons, and the checks run on the change | `docs/evidence/E-S18-cdi-requests-used.txt` |
| E-S19 | run, rec | The parser review's findings fixed: the review (`docs/parser-review/report.md`, its probes, their log and their log after the fixes), the fixes with the tests that show each (`docs/parser-review/fixes.md`), the changes of the golden files with their reasons, the checks run on the change and `apiCheck`'s summary | `docs/evidence/E-S19-parser-review-fixed.txt`, `docs/parser-review/` |
| E-S20 | run | The upgrade seam (A-S5 and F-AS10 of the Anjunar stack plan): the checks run on the change with their summaries, the new golden lines, and the two defects of `stop` with how they showed | `docs/evidence/E-S20-upgrade-seam.txt` |
| E-S21 | run | The flaky refusal of a large body (A-S4 of the Anjunar stack plan): a probe with a client that reads late, before and after the fix on both engines, the new wire case, the changed golden line and the checks run | `docs/evidence/E-S21-lingering-close.txt` |
| E-S22 | run | The write time-out, `wrapHandler` and the customizers' order (A-S2 of the Anjunar stack plan): the new wire and TLS cases on both engines, before (no time-out) and after, the Undertow comparison, the CDI scenario's order and wrapping, the checks run | `docs/evidence/E-S22-write-timeout.txt` |
| E-S23 | run | The access log (A-S3 of the Anjunar stack plan): the conformance scenario's lines on four targets, the design choices, the checks run | `docs/evidence/E-S23-access-log.txt` |
| E-S24 | run | The write time-out on Node's upgraded connections (XR-W2): the new wire and TLS cases on every engine, before the change on Node.js and after | `docs/evidence/E-S24-upgrade-write-timeout.txt` |
| E-S25 | run | The security review's SV-1 to SV-7 and WS-3 on Node.js: the wire case `reset-after-an-upgrade-request` on both engines; the scenarios `proxy-peer-address`, `encoding-handler`, `resource-handler`, `header-map`, `allowed-origins`, `ch3-multipart`, `ch10-default-servlet` and `protocol-upgrade` on four targets; two gzip encodings of one text in Chromium 156, of which the one with a member per part ended after the first (200 of 405 characters) | `docs/evidence/E-S25-security-review.txt` |
| E-S26 | run | Files compressed ahead: the scenarios `precompressed-resources` and `ch10-precompressed` on four targets, the blog's program on both engines (size, time to a usable page), the checks run | `docs/evidence/E-S26-precompressed.txt` |
| E-S27 | run, src | Two virtual threads on one socket on Windows: the JDK alone in every combination of threads, the wire server's three routes before and after, the cost of platform threads | `docs/evidence/E-S27-windows-threads.txt` |

Drafts 0.1 and 0.2 ran no experiment; draft 0.3 rests on S0 (E-S4 to E-S10), whose code is in `s0/` and is not published. The siblings' evidence it relies on, by id: E-C35 (the session scope through a web SPI), E-C45 (`Unmanaged`), E-C56 (contexts on Scala.js); E-J3 (the mapper's proof of concept, for the cost of Validation in a bundle and the generator's limit on facades); E-V12 (what does not link on Scala.js); E-O9 (Scala.js on WebAssembly, read, not run).

## Appendix B — Sources

Read on 2026-12-06 in the owner's working directory; none was changed.

| Source | Revision | Read |
|---|---|---|
| `scala-ee-cdi/docs/ARCHITECTURE.md` | draft 0.37 | 1, 2, 7, 12, 13; `scala-ee-cdi-api/…/context/Annotations.scala` (the controllers, `Contexts`); the Scala.js `Platform` of the runtime; `spi/Beans.scala` for the API's naming |
| `scala-ee-json-mapper/docs/ARCHITECTURE.md` | draft 0.5 | 1, 3, 4, 15 to 21 |
| `scala-ee-reflection/docs/guide/framework-authors.md` | 1.0 | whole |
| `scala-ee-property` | working tree | `core/…/internal/Context.scala` (how the propagation context is held); the project's rules |
| `scala-ee-orm/docs/ARCHITECTURE.md`, `docs/evidence/E-O9-platform-sources.md` | draft 0.2 | 10.1, Q-O5; whole |
| `anjunar/anjunar-stack` | `38b80ce8` | `ApplicationMain.scala`, `http/Handlers.scala`, the build's dependencies, and the counts of E-S1 |

Not read for drafts 0.1 and 0.2, and therefore marked (k) there: Undertow's sources; the text of the Jakarta Servlet 6.1 specification; the Scala EE Validation and Property architecture documents beyond what their siblings cite.

Read for draft 0.3 (S0's survey, E-S4; revisions and files are listed in `docs/MATERIAL.md`): `undertow-core` 2.4.3.Final and `io.undertow.ee:undertow-servlet` 2.0.2.Final in source; the Jakarta Servlet 6.1 specification's text and the API's sources; the application's handlers and servlets in full. Run, not only read: Reflection 1.0, CDI and its test program, and Reflection's link check, as published in the owner's local repository, on HotSpot, in a native image and on Node.js with both backends (E-S5 to E-S9). Weld's sources were not read; the two statements about Weld in XR-S2 are marked (k). The Validation and Property documents are still read only through their siblings' citations.

Public pages (E-S2):

* Undertow documentation, architecture overview and request lifecycle: <https://undertow.io/undertow-docs/undertow-docs-2.1.0/>, <https://undertow.io/undertow-docs/undertow-docs-2.0.0/undertow-request-lifecycle.html>
* Undertow 2.4.0 release thread: <https://groups.google.com/g/undertow-dev/c/oGpGGjFP8IQ>; the `undertow-ee` groups: <https://groups.google.com/g/undertow-dev/c/KbYfJVFFaZc>
* Jakarta Servlet 6.2: <https://jakarta.ee/specifications/servlet/6.2/>; Jakarta Servlet 6.1 specification: <https://jakarta.ee/specifications/servlet/6.1/jakarta-servlet-spec-6.1.pdf>
* Scala.js WebAssembly backend: <https://www.scala-js.org/doc/project/webassembly.html>; Scala.js 1.22.0: <https://www.scala-js.org/news/2026/06/20/announcing-scalajs-1.22.0/>; Scala.js 1.19.0 (`js.async`, `js.await`): <https://www.scala-js.org/news/2025/04/21/announcing-scalajs-1.19.0/>

## Appendix C — Change log

| Draft | Date | Change |
|---|---|---|
| 0.1 | 2026-12-06 | First draft, written at the owner's request from a survey of the application's use of Undertow (E-S1), the siblings' documents and public documentation (E-S2). Nothing is decided: fourteen questions are open, three of them the owner's decisions on which the design turns (Q-S1 to Q-S3). No experiment was run; Undertow's sources and the specification's text were not re-read, and what rests on the author's knowledge of them is marked (k). |
| 0.2 | 2026-12-06 | The owner decided Q-S1, Q-S2 and Q-S3 as recommended (E-S3, his "Ja alles gut so, genauso bauen"). Status; the markers' table (**[D]** now also cites E-S3); the header's names; 1 (the comparison table, the three decisions, the next step); 4.1 (the core public); 6.2 (the engine decided, behind a proxy until S6); 7.3 (the three contracts decided); 12.6 and 17.4 XR-S7 (Q-O5 stays open, Q-S1 holds under either answer); 13 (the JSPI row experimental until S0, not waiting for a decision); 16 (ADR-S01, ADR-S04, ADR-S05 *Accepted*); 17.1 R-S1, R-S2; 17.3 (each of the three with its decision); 18.1 kill criteria, 18.2 S1 and S4; Appendix A E-S3. Q-S4 to Q-S14 stay open. Nothing is built. |
| 0.3 | 2026-12-06 | S0 done (E-S4 to E-S10), started at the owner's word ("Wir können mit dem scala-ee-servlet anfangen"). Status and markers (**(spec)** added; every (k) about Undertow or the specification replaced by a reading); 1 and 2.1 (Undertow deploys programmatically, K2; sessions in its core, K12); 3.3; 5.1 (`execute`, `dispatch()` reduced to "stays open", rules from K15 and the experiments); 5.2, 5.3, 5.5; 6.2 and 6.3 (what S0 measured; Node's parser lenient on ten requests, the core's head checks); 7.1 (JSPI verified, the compiler pitfall, every turn on the exchange's execution); 7.4 (the three ways tried, way 2 chosen); 7.5, 10.1, 10.2 (`AsyncContext.start` no longer on a new virtual thread); 8, 9, 11 (readings cited; URL rewriting recorded as a departure from a MUST, K35; encoding defaults, K34; `ServletConnection`); 9.5 and 12.2 (what S0 found with CDI); 13 (native image verified; the JSPI row proposed out of **[E]**); 14 (the corpus); 15.2 (measurements and proposed budgets); 16 (ADR-S08 amended, ADR-S11 new); 17.1 risks, 17.2 verdicts, 17.3.1 the condition of Q-S1 met, 17.3.4 Q-S15 new; 17.4 XR-S1 narrowed, XR-S2 rewritten; 18.1 the result, 18.2 S1, S4, S5, 18.3; Appendices A and B. Nothing of the product is built; S0's code is throwaway. |
| 0.4 | 2026-12-06 | The owner approved S0's two open points ("Alle Punkte freigegeben", E-S3): Q-S15 decided, sessions in the core (status, 1, 2.1, 4.1, 4.3, a new 5.6 read against `io.undertow.server.session`, 9, ADR-S08 *Accepted*, 17.3.4, 18.2 S1 and S3); the JSPI row out of **[E]** (13, 17.3.1). Nothing is built. |
| 0.5 | 2026-12-06 | S1 done at the owner's word ("Alles ja so...", "Bitte mit S1 beginnen"), E-S11. Status; 5.1 (the exchange's state is three atomic flags, not a lock; `scheduler` and `executionContext`; the completion listeners run however an exchange ends, after a defect S1 found); 5.6 (`create` and `find` take the `SessionConfig`; expiry by a sweep and when a request names a session; the reason `Evicted`); 9 (the same); 15.2 (S1's measurements for B-S1 and B-S3); 17.3.4 (Q-S16 new); 18.2 (S1 done); Appendix A (E-S11). Committed locally at the owner's "committe mal alles" (`8dcf9e7`, `8b2cf28`); the report and this draft after them. |
| 0.6 | 2026-12-06 | S2 done at the owner's word ("jupp", passed on as "Bitte mit S2 beginnen"), E-S12; Q-S4 and Q-S8 decided before it ("ja passt beidex", `2e1e3de`). Status; 1 (the next step); 4.1 and 4.2 (the API depends on `scala-ee-http` for `Cookie`; the class-file scan covers the API and the container and finds volatile fields); 5.3 (`sendAndWait`, `fail` public, `reportError`); 8.2 (discovery as built: initializers found by `@HandlesTypes`; the problem codes W101 to W111; the second validation in `start()`; every servlet created at the start; what a failing `init` answers); 8.4 (the default servlet answers 404 until S3; the bounded cache; the redirect to the context root); 8.5 (a filter runs once in a chain); 8.7 (how a page is found, the default page, the attributes, 413 under contract B); 8.8 (what waits for S3 and S4; the buffer that grows; `TRACE`); 11.1 (annotations in Jakarta's two forms instead of a repeated parameter; `locales`; the API's own `EventListener`); 11.2, 11.3; 12.1 (how initializers are found); 15.2 (B-S1's servlet path, B-S2 and B-S4 measured, budgets for the last two proposed); 18.2 (S2 done); 18.3 (the differences S2 added); Appendix A (E-S12). The same day the owner set the two budgets as proposed (his "Das passt", E-S3): B-S2 at 50 ms, B-S4 at 2.5 kB per request (status, 15.2, 18.2). |
| 0.7 | 2026-12-07 | S3 done at the owner's word ("okay"; continued after the usage limit at his "dann mal weiter, das kontingent ist wieder da"), E-S13. Status; 1 (S3 done, the next step); 5.4 (`ResourceHandler.serve` is public); 8.2 (W112, W113); 8.4 (the default servlet as built: welcome pages as resources and then as servlets, the hidden directories, error pages, the copy into an include); 8.6 (the session listeners); 8.8 (form parameters, multipart with its limits, the writer that encodes three charsets itself); 9.6 (new: sessions as built, the deployment's store, the listeners, what a throwing listener does); 14 (the limits of forms and multipart); 15.2 (B-S3's servlet path measured and missed, B-S4 after S3); 17.3 (Q-S17, new: what to do about B-S3's floor); 18.2 (S3 done); 18.3 (the differences S3 added; the container's wire check); Appendix A (E-S13). In the core: the order in which a session ends and tells its listeners (9.6). |
| 0.8 | 2026-12-07 | Q-S17 decided by the owner as recommended ("alles okay =)", E-S3) and done: the core's Node engine and header map reworked (`docs/s3/report.md` 10), B-S3 met. Status; 1; 15.2 (B-S3 after Q-S17, B-S4 after it); 17.3 (Q-S17 decided); 18.2 (the S3 row). |
| 0.9 | 2026-12-07 | S4 done at the owner's word ("ja"; continued at his "dann mache mal mit scala-ee-servlet weiter"), E-S14. Status; 1 (S4 done, the next step); 7.1 (direct style as a server option, JSPI in every WebAssembly link); 7.3 (the default contract as built, W106 for asynchronous servlets); 7.4 (way 2 as built: the core's `Suspension` SPI); 10.6 (new: asynchronous processing, listeners and upgrade as built); 15.2 (B-S5 measured); 17.1 (R-S2 closed); 18.2 (S4 done); Appendix A (E-S14). |
| 0.10 | 2026-12-07 | S5 done, started on the coordinator's relay of the owner's "alles außer das orm", E-S15. Status; 1 (S5 done, the next step); 4.1 (the modules as built); 6.4 (the test kit as built); 11.2 (`@Described`, `setCharacterEncoding`); 12.2 and 12.3 (as built in S5); 17.4 (RR-S1 new: a property with a setter of another type); 18.2 (S5 done); Appendix A (E-S15). |
| 0.11 | 2026-12-07 | S6 done, started on the coordinator's relay of the owner's "alles außer das orm", E-S16. Status; 1 (S6 done, the next step); 5.1 (`BodyTransform` as built); 5.4 (the three handlers as built); 6.2 and 6.3 (TLS, idle buffers, the body readers' statuses); 14 (after S6: the comparison and the fuzzing done, the review not); 15.2 (B-S1 repeated, B-S6 measured); 18.2 (S6 done); Appendix A (E-S16). New document: `docs/differences-from-undertow.md`. |
| 0.12 | 2026-12-08 | Points 7 to 10 of XR-RS1, the request of Scala EE JAX-RS after its RS4, built at the owner's approval passed on by the coordinator (`docs/xr-rs1/report.md`). Status; 5.1 (the client gone: `isClientGone`, `ClientAbortException`); 6.1 (the seam watches the client, `watchClient`); 6.4 (`disconnect`); 10.7 new (a failure after the commit ends the response unfinished in every turn; `ServletRequest.scheduler`, `AsyncContext.schedule`; the client gone as `onError`); 11.1 and 11.4 (`Authentication`, `isUserInRole`); 12.2 (the automatic start as built: `DeploymentCustomizer`, `HttpServerCustomizer`, `ServerStartup`, `RunningServer`, `ServletCdi` from a `BeanManager`); 17.3 (Q-S7 and Q-S10 built as recommended, not yet decided); 17.4 (XR-RS1 answered: 7 to 10 built, 1, 4, 5 and 6 open). |
| 0.13 | 2026-12-08 | S7 done and 1.0 prepared locally, on the coordinator's relay "Bring scala-ee-servlet lokal auf 1.0" and the owner's "alles wie empfohlen" of 2026-12-08 (E-S3), E-S17. Status; 1 (S7 done, the next step); 5.5 (`AllowEncodedSlash`, `AllowHalfOpen` as built); 6.1 (the seam at the freeze: internal, `Scheduler` and `Cancellable` API); 10.7 (the half-close option; `block` with a later completion); 14 (after S7: the review decided, still to come; 43 of 126 cases differ from Undertow); 17.1 (R-S8 met); 17.2 (A-S8 and A-S9 verified with additions); 17.3 (Q-S5 to Q-S7 and Q-S9 to Q-S14 decided as recommended; Q-S12 with the changed recommendation); 17.4 (XR-RS1 points 1, 4, 5 and 6 answered); 18.2 (S7 done); Appendix A (E-S17). New documents: `README.md`, `CHANGELOG.md`, `docs/guide.md`, `docs/release.md`, `docs/s7/report.md`. |
| 0.14 | 2026-12-08 | CDI's answers to XR-S1 and XR-S2 used, on the coordinator's relay of CDI's draft 0.40 ("Bitte baue ServletCdi darauf um"), E-S18. Status; 9.5 (both gaps closed); 12.2 (the S0 notes and S5's XR-S2 note; as built for XR-S1 and XR-S2, new); 17.1 (R-S9 closed); 17.4 (XR-S1 and XR-S2 met); Appendix A (E-S18). `docs/release.md`: Reflection 1.0.1 before the publication, as the owner decided for the family (his decision 3 of 2026-12-08, passed on by the coordinator). |
| 0.15 | 2026-12-08 | The parser review's findings fixed, on the coordinator's relay of the owner's approval ("Alles wie empfohlen"; the proxy rule to stay until F-1 to F-4 are fixed), E-S19. Status; 1 (the review done, the next step); 5.5 (after the parser review: `MaxConnections`, the request timeout on the body, the decoded path, upgrade, status and length); 6.2 (the proxy recommended, no longer required); 14 (the smuggling, timeouts and paths rows; after the parser review, new: the proxy rule met, what is left); 17.1 (R-S1); Appendix A (E-S19). New documents: `docs/parser-review/fixes.md`; `docs/differences-from-undertow.md` and `CHANGELOG.md` updated; README, guide and release notes with the proxy recommended. |
| 0.16 | 2026-12-08 | The upgrade seam for `scala-ee-websocket`, A-S5 and F-AS10 of the Anjunar stack plan, on the coordinator's relay of the owner's approval, narrowed at his decision of 14:42 that WebSocket is a member of its own; E-S20. Status; 10.5 (a pointer to 10.8); 10.8 (new); 17.3 (Q-S6 changed); Appendix A (E-S20). Also A-S1 of the plan in 8.8's row of the body (`9820484`). `CHANGELOG.md`, the guide and `docs/differences-from-undertow.md` updated. |
| 0.17 | 2026-12-08 | A-S4 of the Anjunar stack plan, the flaky `stream-over-the-entity-limit`: the cause found and fixed with a lingering close on both engines, E-S21. Status; 6.2 and 6.3 (closing lingers); Appendix A (E-S21). `CHANGELOG.md` updated. |
| 0.18 | 2026-12-08 | A-S2 of the Anjunar stack plan: `ServerOptions.WriteTimeout` with `WriteTimeoutException` on both engines, `HttpServer.Builder.wrapHandler`, and an order for `DeploymentCustomizer` and `HttpServerCustomizer` beans by `priority`, E-S22. Status; 5.5; 6.2 and 6.3 (the write time-out); 12.2 (the order, wrapping the root); Appendix A (E-S22). `CHANGELOG.md` and the guide updated. |
| 0.19 | 2026-12-08 | A-S3 of the Anjunar stack plan: `AccessLogHandler` and `AccessLogReceiver`, `HttpServerExchange.responseBytesSent`, E-S23. Status; 5.1 (the exchange's listing); 5.4 (the table, the access log as built, the sentence on what is not built); Appendix A (E-S23). `CHANGELOG.md` and the guide updated. |
| 0.20 | 2026-12-08 | XR-W2 from Scala EE WebSocket: `ServerOptions.WriteTimeout` on Node's upgraded connections, E-S24. Status; 5.5; 6.3 (for an upgraded connection); 17.4 (XR-W2, and the Anjunar stack plan's A-S items as requests received); Appendix A (E-S24). `CHANGELOG.md` and the guide updated. |
| 0.21 | 2026-12-08 | A-S6 of the Anjunar stack plan and F-AS11 of its audit: documents only. Status; header ("Builds on", "Not in scope"); 5.4 (the resource managers); 6.5 (files as sent); `docs/release.md` (Q-S12 decided, 1.0.0 published) and the README (its status) too. |
| 0.22 | 2026-12-12 | The family's security review, on the owner's word ("Bitte alles beheben"), E-S25. Status; 5.4 (the proxy handler and gzip as built, `AllowedOrigins`); Appendix A. `CHANGELOG.md`, the guide and `docs/differences-from-undertow.md` too. |
| 0.23 | 2026-12-22 | 1.2 on `master` (E-S26): files compressed ahead, `ResourceManager.precompressed` and `Resource.encodings`. Status; 5.4 (the table, "Files compressed ahead"); Appendix A (E-S26). `CHANGELOG.md`, the guide and `docs/differences-from-undertow.md` too. |
| 0.24 | 2026-12-23 | Two threads on one socket on Windows (E-S27): the engine's reading threads are platform threads there. Status; 6.2; 7.1; Appendix A (E-S27). |
