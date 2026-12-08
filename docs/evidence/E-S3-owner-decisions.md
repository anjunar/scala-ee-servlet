# E-S3: the owner's decisions

Recorded on 2026-12-06. Each entry gives what was put to the owner, his answer in his own words, and what the
architecture document made of it.

## 2026-12-06: Q-S1, Q-S2, Q-S3

**What was put to him.** Draft 0.1 of `docs/ARCHITECTURE.md` (17.3) with its three questions, in the project chat
summarised as follows (the coordinator's words, in German):

> Der Architekturentwurf für scala-ee-servlet steht: ein eigener HTTP-Kern plus Servlet-Container nach
> Undertow-Vorbild, auf der JVM mit virtuellen Threads, auf Node.js über `node:http`. Drei Entscheidungen liegen bei
> dir:
>
> 1. **Blockierende Servlets auf Node.js:** Empfehlung ist, den Request-Body vorher zu puffern und daneben die
>    asynchrone API anzubieten. Das gilt dann für ORM und Mapper gleich mit.
> 2. **JVM-Engine:** Empfehlung ist eine eigene Engine, anfangs nur hinter einem Proxy.
> 3. **HTTP-Kern als eigenes Artefakt:** Empfehlung ja, wie `scala-ee-json`.
>
> Gut zu wissen: anjunar nutzt fast nur JAX-RS, also ersetzt das Undertow, nicht RESTEasy.

**His answer** (2026-12-06, 10:11 UTC, in reply to that summary):

> Ja alles gut so, genauso bauen

**Recorded as.**

| Question | Decision | Sections |
|---|---|---|
| Q-S1 | Option (c), as recommended: on Node.js a synchronous servlet runs with its request body buffered (contract B), beside the Servlet API's asynchronous processing (contract C), on every backend; direct style with streaming (contract A) is added on the WebAssembly backend with JSPI, experimental until S0 has verified it | 7.3, 10, 13; ADR-S05 accepted |
| Q-S2 | Option (a), as recommended: an engine of the project's own on the JDK's sockets and virtual threads, HTTP/1.1 and TLS; `jdk.httpserver` only as a throwaway second engine in S0, for comparison; run behind a proxy until the hardening of S6 | 6.2, 14; ADR-S04 accepted |
| Q-S3 | Option (a), as recommended: the HTTP core is the public artifact `scala-ee-http`, in this repository | 4.1, 5; ADR-S01 accepted |

**What was not decided with it.**

* The summary's sentence "Das gilt dann für ORM und Mapper gleich mit" goes further than the document: draft 0.1
  recommended deciding Q-S1 *together with* the ORM's Q-O5 and the mapper's R-J13, not deciding those. They remain
  open in their own documents, which this project does not change. Option (c) holds under either answer; what
  follows from theirs is only which contract the guide recommends first on Node.js (17.3.1).
* Q-S4 to Q-S14 were not shown in the summary. They stay open; the document proceeds on their recommendations as
  working assumptions.
* "genauso bauen" is read as the go-ahead for the design. When S0 starts is asked separately, because the owner works
  on one repository at a time and the JSON mapper's phase J4 is under way.

## 2026-12-06: Q-S15 and the JSPI row, after S0

**What was put to him.** S0's result (`docs/s0/report.md`, draft 0.3 of `docs/ARCHITECTURE.md`), with two points for
his approval: the new question Q-S15 (17.3.4: sessions in the core, `scala-ee-http`, as in Undertow; recommended yes,
before S1) and lifting the **[E]** of the JSPI row in section 13, since S0 met the condition the Q-S1 decision set
(A-S3 and A-S4 verified). The coordinator collected these with points of other projects into one numbered list in the
project chat and asked for his OK on points 1 to 7.

**His answer** (2026-12-06, 12:23 UTC, in reply to the coordinator's reminder that points 1 to 7 still waited for his
OK):

> Alle Punkte freigegeben

**Recorded as.**

| Question | Decision | Sections |
|---|---|---|
| Q-S15 | Yes, as recommended: the session SPI, the in-memory manager, the cookie configuration and the id generator belong to `scala-ee-http` and are built in S1; the container's `HttpSession`, the session listeners and CDI's session scope sit on top | 5.6, 9, 18.2; ADR-S08 accepted |
| The JSPI row (Q-S1's condition) | Confirmed: contract A on Node.js linked to WebAssembly with JSPI leaves **[E]** and is a supported addition to the baseline, not a requirement | 7.1, 13, 17.3.1 |

**What was not decided with it.**

* The list itself was the coordinator's, written in its own words; this record relies on the coordinator's statement
  that its points included these two. The thread did not see the list.
* When S1 starts is not decided: the owner works on one repository at a time, and starts phases himself.
* XR-S1 and XR-S2 are requests to CDI, not decisions of this project; CDI's owner is the same person, and they wait for
  S5.

## 2026-12-06: Q-S16, the large-body budget of B-S3

**Put to him** by the coordinator, from S1's report (8.3): measure B-S3's 10 MB body read whole as the cost above a
bare `node:http` handler on the same run, at most 15 ms on JavaScript and 60 ms on WebAssembly, instead of 50 ms
absolute on JavaScript, which a bare handler alone missed in one run.

**His answer** (2026-12-06, 18:20 UTC, in reply to the coordinator's summary that also announced PP3 of the Property
Policy):

> dann mal los

**Recorded as.** Q-S16 decided as recommended, on the coordinator's reading of his answer (the message he replied to
held two points; the coordinator passed it on as the answer to Q-S16). B-S3's large-body budget is the cost above a
bare handler on the same run: at most 15 ms on JavaScript and 60 ms on WebAssembly for 10 MB. Sections 15.2, 17.3.4;
`benchCheck` judges it so. Not decided with it: when S2 starts.

## 2026-12-06: Q-S4 and Q-S8, the model and the accessor style

**Put to him** by the coordinator, when S2 started: Servlet 6.1 (Jakarta EE 11) as the model, since the application
compiles against it and CDI stays on the same platform; accessors in Scala style, `request.method` instead of
`getMethod()` and `response.status = 404` instead of `setStatus(404)`, getters with parameters such as
`getHeader(name)` kept, at the price that a ported servlet changes more than its imports.

**His answer** (2026-12-06, 18:27 UTC):

> ja passt beidex

**Recorded as.**

| Question | Decision | Sections |
|---|---|---|
| Q-S4 | Servlet 6.1 (Jakarta EE 11) is the model; 6.2 is reviewed before the API freeze | 11; the conformance programs' chapters |
| Q-S8 | As proposed in 11.1: parameterless getters as members, setters as assignments, getters with parameters keep their names | 11; A-S8 |

ADR-S02 is accepted with them. Not decided with it: nothing else; S2 was started by his "jupp" a minute earlier.

## 2026-12-06: the budgets B-S2 and B-S4, after S2

**Put to him** by the coordinator, from S2's report (7.2, 7.3), in the coordinator's words: "Offen sind zwei Budgets,
die mit viel Luft gemessen wurden: 50 ms für B-S2 (gemessen 15 ms) und 2,5 kB pro Request für B-S4 (gemessen 2 kB).
Passen die so?"

**His answer** (2026-12-06, 19:34 UTC, in reply to that message):

> Das passt

**Recorded as.**

| Budget | Decision | Sections |
|---|---|---|
| B-S2 | At most 50 ms from the process's start to the first response, in a native image with 50 discovered servlets, on the machine of the measurement (measured: 15 to 17 ms) | 15.2 |
| B-S4 | At most 2.5 kB allocated per request beyond the core's, measured in bytes, and independent of the deployment's size (measured: 1.8 to 2.0 kB) | 15.2 |

Not decided with it: when S3 starts.

## 2026-12-06: the start of S3

**Put to him** by the coordinator: "Die Budgets sind eingetragen. Soll scala-ee-servlet mit S3 weitermachen? Das wären
HttpSession, Formulare, Multipart und das Default-Servlet mit Welcome-Files."

**His answer** (2026-12-06, 19:35 UTC, in reply to that message):

> okay

**Recorded as.** S3 (18.2) starts. Nothing else is decided with it.

The work was interrupted once by the usage limit of the session that did it, with the sessions, the forms, multipart and
the default servlet written and the conformance program not yet run on four targets. His word to go on (2026-12-07,
00:00 UTC, passed on by the coordinator as "Falls S3 (HttpSession, Formulare, Multipart, Default-Servlet) noch nicht
fertig ist, bitte dort weitermachen"):

> dann mal weiter, das kontingent ist wieder da

**Recorded as.** S3 goes on where it stopped; nothing else is decided with it. S3's report is `docs/s3/report.md`.

## 2026-12-07: the commit of S3, Q-S17, and what comes next

**Put to him** by the coordinator, first that S3 was done and asked for a local commit ("S3 ist fertig und alle
Prüfungen sind grün. Darf ich lokal committen?"), answered at 00:59 UTC:

> Alles okay. scalajs-ui und scala-jfx werden aber eine komplette neuimplementation oder?

then Q-S17 (`ARCHITECTURE.md` 17.3) with its recommendation, in the coordinator's words: "Die Empfehlung ist, zuerst
die Node-Engine im Core zu optimieren und die Grenze nur dann pro Schicht festzulegen, wenn es danach immer noch nicht
reicht. Ist das okay, und soll danach S4 starten?", answered at 01:01 UTC:

> alles okay =)

**Recorded as.** S3 committed locally (`0e47971`), not pushed. Q-S17 decided as recommended: the core's Node engine is
worked on first and B-S3 measured again; if the servlet path still misses 0.65, the floor is stated per layer. S4 starts
after that. (His question about scalajs-ui and scala-jfx belongs to another repository and is not recorded here.)

## 2026-12-08: S7, XR-RS1's open points, Q-S5 to Q-S14

**Put to him** in one list of sixteen points, each with its recommendation, in this thread's words (2026-12-08, 05:03
UTC, in German): XR-RS1 point 1 (no shared artifact; JAX-RS's adapter passes a principal through), point 4 (the queue
not run inside `block`; `block` on the JVM made to wait for a later completion), point 5 (`ServerOptions.AllowEncodedSlash`,
off by default), point 6 (`ServerOptions.AllowHalfOpen`, off by default); Q-S5 (no HTTP/2 in 1.0), Q-S6 (WebSocket after
1.0 as `scala-ee-websocket`), Q-S7 (confirm the `Authentication` seam as built), Q-S9 (the mapper's glue in the JAX-RS
module), Q-S10 (confirm the start at `Startup`, on by default, off with `ServerStartup.Disabled`), Q-S11 (UTF-8), Q-S12
(this project in the joint 1.0), Q-S13 (the names as they are), Q-S14 (the buffered contract an option per servlet);
the parser's review by an independent Claude session, "behind a proxy only" in the documentation until then; the pilot
as a copy under `pilot/` that Git ignores, with a patch as its result and `anjunar-stack` untouched; Servlet 6.2 read,
nothing to change for the freeze. It closed: "Ein „alle wie empfohlen“ reicht."

His answer at 05:45 UTC, which the coordinator relayed as applying to the whole list:

> alles wie empfohlen

**Recorded as.** All sixteen decided as recommended, `ARCHITECTURE.md` draft 0.13 (17.3.4, 17.4, 18.2) and
`docs/s7/report.md` 3. The review of the parser is to be started by the coordinator, which alone starts threads.

## 2026-12-08: the parser review's fixes and the proxy rule

The independent review of the parser (`docs/parser-review/report.md`, `bc1c8b6`) recommended a fix for each of its
eleven findings and asked that "behind a proxy only" stay in the documentation until F-1 to F-4 are fixed. The
coordinator relayed his answer at 08:27 UTC:

> Alles wie empfohlen, aber die Budgets dürfen ruhig höher sein, es ist schon klein genug

**Recorded as.** Every fix as recommended, built in draft 0.15 (`docs/parser-review/fixes.md`, E-S19). No budget of this repository
was changed for the remark on budgets, which is not about the review.

After the fixes the documentation said "a proxy recommended" instead of "behind a proxy only", and the coordinator
asked him whether to keep the stricter rule. His answer at 09:42 UTC:

> Nein wir brauchen die strengere regel nicht

**Recorded as.** The JVM's engine may face the internet without a proxy; a proxy stays recommended for rate limits and
slow clients (`ARCHITECTURE.md` 14, README, guide, release notes), as written in draft 0.15.
