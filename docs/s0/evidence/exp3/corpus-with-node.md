# S0 experiments 2 and 3: the malformed-request corpus

Java 25.0.4.1; Undertow 2.4.3.Final; Node.js v26.4.0; 98 requests, each on a new connection.
A cell is the statuses answered in order, then `close` if the server closed the connection, `reset` if it reset it, `none` if nothing was answered. `accepted` means a final status of 2xx for every request on the connection. The verdict compares `s0-core` (the JVM engine) with `undertow-core`; `s0-node` is Node's engine of experiment 3, `node-http` a bare `node:http` handler.

| Group | Request | s0-core | undertow-core | jdk-httpserver | s0-node | node-http | Verdict |
|---|---|---|---|---|---|---|---|
| valid | `get` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `head` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `post-content-length` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `post-chunked` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `chunk-extension-and-trailer` | 200 | 200 | none close | 200 | 200 | ok |
| valid | `transfer-encoding-case` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `content-length-zero` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `pipelined` | 200,200 | 200,200 | 200,200 | 200,200 | 200,200 | ok |
| valid | `http-1.0-without-host` | 200 close | 200 close | 200 close | 200 close | 200 close | ok |
| valid | `absolute-form` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `options-asterisk` | 200 | 200 | 404 close | 200 | 200 | ok |
| valid | `one-empty-line-first` | 200 | 400 close | 200 | 200 | 200 | ok |
| valid | `http-1.2-as-1.1` (RFC 9110 2.5: a higher minor version is read as the highest implemented) | 200 | 200 | 200 | 400 close | 400 close | ok |
| valid | `obs-text-in-value` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `white-space-around-value` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `empty-value` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `expect-100-body-sent-at-once` | 200 close | 200 | 100,200 | 100,200 | 100,200 | ok |
| valid | `dot-segment-inside-root` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `encoded-letter` | 200 | 200 | 200 | 200 | 200 | ok |
| valid | `connection-close` | 200 close | 200 close | 200 close | 200 close | 200 close | ok |
| malformed | `content-length-and-chunked` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `cl-te-smuggling` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `two-equal-content-lengths` (RFC 9112 6.3 lets a recipient accept equal values) | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `two-different-content-lengths` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `content-length-list` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `content-length-negative` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `content-length-plus` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `content-length-hex` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `content-length-inner-space` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `content-length-overflow` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `te-gzip-then-chunked` (501 Not Implemented is the RFC's answer) | 501 close | 200 | 501 close | 200 | 200 | stricter than Undertow |
| malformed | `te-chunked-then-gzip` | 400 close | 200 | 501 close | 400 close | 400 close | stricter than Undertow |
| malformed | `te-unknown` | 400 close | 200 | 501 close | 400 close | 400 close | stricter than Undertow |
| malformed | `te-identity` | 400 close | none | 501 close | 400 close | 400 close | both refuse |
| malformed | `te-chunked-twice` | 400 close | 400 close | 501 close | 400 close | 400 close | both refuse |
| malformed | `te-in-http-1.0` | 400 close | 200 close | 200 close | 200 close | 200 close | stricter than Undertow |
| malformed | `te-xchunked` | 400 close | 200 | 501 close | 400 close | 400 close | stricter than Undertow |
| malformed | `te-vertical-tab` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `te-space-before-colon` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `chunk-size-not-hex` | 400 close | none close | none close | 400 close | 400 close | both refuse |
| malformed | `chunk-size-overflow` | 400 close | none close | none close | 400 close | 400 close | both refuse |
| malformed | `chunk-size-negative` | 400 close | none close | none close | 400 close | 400 close | both refuse |
| malformed | `chunk-data-without-crlf` | 400 close | none | none close | 400 close | 400 close | both refuse |
| malformed | `chunk-lines-with-bare-lf` | 400 close | 200 | none | 400 close | 400 close | stricter than Undertow |
| malformed | `chunk-extension-control` | 400 close | 200 | 200 | 400 close | 400 close | stricter than Undertow |
| malformed | `chunk-extension-10k` | 400 close | 200 | none close | 200 | 200 | stricter than Undertow |
| malformed | `request-line-bare-lf` | 400 close | 400 close | none | 400 close | 400 close | both refuse |
| malformed | `request-line-two-spaces` | 400 close | 400 close | 404 close | 200 | 200 | both refuse |
| malformed | `request-line-tab` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `request-line-trailing-space` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `version-lower-case` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `version-2.0` (505 is the RFC's answer) | 505 close | 400 close | 200 | 200 close | 200 close | both refuse |
| malformed | `version-0.9` | 505 close | none close +garbage | 200 | 200 close | 200 close | both refuse |
| malformed | `version-garbage` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `method-not-a-token` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `method-empty` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `target-with-space` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `target-control-character` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `target-raw-non-ascii` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `target-fragment` | 400 close | 400 close | 200 | 400 close | 200 | both refuse |
| malformed | `target-relative` | 400 close | 400 close | 404 close | 400 close | 400 close | both refuse |
| malformed | `target-asterisk-with-get` | 400 close | 400 close | 404 close | 400 close | 200 | both refuse |
| malformed | `target-authority-form` | 400 close | 200 close | none close | none close | none close | stricter than Undertow |
| malformed | `path-leaves-root` | 400 close | 200 | 200 | 400 close | 200 | stricter than Undertow |
| malformed | `path-leaves-root-encoded` | 400 close | 200 | 200 | 400 close | 200 | stricter than Undertow |
| malformed | `path-encoded-slash` | 400 close | 200 | 200 | 400 close | 200 | stricter than Undertow |
| malformed | `path-encoded-nul` | 400 close | 200 | 200 | 400 close | 200 | stricter than Undertow |
| malformed | `path-bad-escape` | 400 close | 400 close | 400 close | 400 close | 200 | both refuse |
| malformed | `path-backslash` | 400 close | 400 close | 400 close | 400 close | 200 | both refuse |
| malformed | `request-line-20k` (414 above the limit; Undertow's default limit is higher) | 414 close | 200 | 200 | 431 close | 431 close | stricter than Undertow |
| malformed | `header-bare-lf` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `header-bare-cr` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `header-space-before-colon` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `header-obs-fold` | 400 close | 200 | 200 | 400 close | 400 close | stricter than Undertow |
| malformed | `header-nul` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `header-del` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `header-name-with-space` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `header-name-not-a-token` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `header-empty-name` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `header-without-colon` | 400 close | 400 close | 400 close | 400 close | 400 close | both refuse |
| malformed | `host-missing` | 400 close | 400 close | 200 | 400 close | 400 close | both refuse |
| malformed | `host-twice` | 400 close | 400 close | 200 | 200 | 200 | both refuse |
| malformed | `host-with-space` | 400 close | 400 close | 200 | 200 | 200 | both refuse |
| malformed | `host-with-userinfo` | 400 close | 400 close | 200 | 200 | 200 | both refuse |
| malformed | `header-value-70k` (431 above the limit) | 431 close | 200 | 200 | 431 reset | none reset | stricter than Undertow |
| malformed | `headers-300` (431 above the limit) | 431 close | 400 close | none close | 200 | 200 | both refuse |
| malformed | `expect-unknown` (417 is the RFC's answer) | 417 close | 200 | 200 | 417 | 417 | stricter than Undertow |
| malformed | `end-inside-the-head` | none close | none close | 200 close | 400 close | 400 close | both refuse |
| malformed | `body-shorter-than-content-length` | 400 close | 500 close | none close | 400 close | 400 close | both refuse |
| malformed | `end-inside-a-chunk` | 400 close | none close | none close | 400 close | 400 close | both refuse |
| either | `chunk-size-trailing-space` | 400 close | 200 | none close | 400 close | 400 close | we refuse |
| either | `ten-empty-lines-first` | 400 close | 400 close | 200 | 200 | 200 | same |
| either | `content-length-leading-zeros` | 200 | 200 | 200 | 200 | 200 | same |
| either | `te-trailing-comma` | 200 | 200 | 501 close | 400 close | 400 close | same |
| either | `expect-100-in-http-1.0` | 200 close | 200 close | 100,200 close | 200 close | 200 close | same |
| either | `content-length-in-trailer` | 200 | 200 | none close | 400 close | 400 close | same |
| either | `absolute-form-other-host` | 200 | 400 close | 200 | 200 | 200 | we accept |
| either | `get-with-body` | 200 | 200 | 200 | 200 | 200 | same |

Problems (a valid request refused, or a malformed one accepted by the JVM engine): 0
