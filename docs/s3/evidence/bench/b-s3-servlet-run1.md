# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The Scala.js programs are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios are judged on the first round, as in S1 (15.2).

```
round 1 node-http                64 conns      60.241 req/s  p50  1013,0 µs  p90  1157,0 µs  p99   1962,0 µs  p99.9   4084,0 µs  max     8,4 ms  errors 0
round 1 scala-ee-http-js         64 conns      41.989 req/s  p50  1449,0 µs  p90  1704,0 µs  p99   2822,0 µs  p99.9   5272,0 µs  max     8,3 ms  errors 0
round 1 scala-ee-servlet-js      64 conns      38.342 req/s  p50  1629,0 µs  p90  1833,0 µs  p99   2161,0 µs  p99.9   2860,0 µs  max     4,9 ms  errors 0
round 1 scala-ee-http-wasm       64 conns      39.627 req/s  p50  1574,0 µs  p90  1764,0 µs  p99   2146,0 µs  p99.9   3248,0 µs  max     5,6 ms  errors 0
round 1 scala-ee-servlet-wasm    64 conns      35.332 req/s  p50  1767,0 µs  p90  1988,0 µs  p99   2350,0 µs  p99.9   3108,0 µs  max    13,3 ms  errors 0
round 2 node-http                64 conns      61.622 req/s  p50  1013,0 µs  p90  1127,0 µs  p99   1366,0 µs  p99.9   2169,0 µs  max     4,3 ms  errors 0
round 2 scala-ee-http-js         64 conns      41.864 req/s  p50  1461,0 µs  p90  1713,0 µs  p99   2536,0 µs  p99.9   4829,0 µs  max    16,6 ms  errors 0
round 2 scala-ee-servlet-js      64 conns      32.447 req/s  p50  1758,0 µs  p90  2516,0 µs  p99   5413,0 µs  p99.9   8315,0 µs  max    20,2 ms  errors 0
round 2 scala-ee-http-wasm       64 conns      39.437 req/s  p50  1577,0 µs  p90  1778,0 µs  p99   2240,0 µs  p99.9   3653,0 µs  max     5,8 ms  errors 0
round 2 scala-ee-servlet-wasm    64 conns      14.178 req/s  p50  2003,0 µs  p90  8141,0 µs  p99  43749,0 µs  p99.9  81362,0 µs  max   111,3 ms  errors 0
round 3 node-http                 4 conns      64.264 req/s  p50    59,0 µs  p90    64,0 µs  p99    144,0 µs  p99.9    229,0 µs  max     1,2 ms  errors 0
round 3 scala-ee-http-js          4 conns      46.026 req/s  p50    82,0 µs  p90    89,0 µs  p99    174,0 µs  p99.9    270,0 µs  max     1,8 ms  errors 0
round 3 scala-ee-servlet-js       4 conns      34.153 req/s  p50    97,0 µs  p90   144,0 µs  p99    446,0 µs  p99.9   1032,0 µs  max    31,8 ms  errors 0
round 3 scala-ee-http-wasm        4 conns      26.822 req/s  p50    95,0 µs  p90   199,0 µs  p99    901,0 µs  p99.9   5760,0 µs  max    31,1 ms  errors 0
round 3 scala-ee-servlet-wasm     4 conns      35.365 req/s  p50   102,0 µs  p90   120,0 µs  p99    286,0 µs  p99.9    883,0 µs  max    34,3 ms  errors 0
```

Round 1: the servlet path 0,636 of node:http on JavaScript and 0,587 on WebAssembly; the core alone 0,697 and 0,658. The servlet path is 0,913 of its core on JavaScript and 0,892 on WebAssembly.
Round 2: 0,527 and 0,230; round 3 (4 connections): 0,531 and 0,550.
