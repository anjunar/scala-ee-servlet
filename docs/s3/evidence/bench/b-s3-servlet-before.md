# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The Scala.js programs are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios are judged on the first round, as in S1 (15.2).

```
round 1 node-http                64 conns      60.286 req/s  p50  1034,0 µs  p90  1157,0 µs  p99   1505,0 µs  p99.9   2427,0 µs  max     4,3 ms  errors 0
round 1 scala-ee-http-js         64 conns      42.566 req/s  p50  1463,0 µs  p90  1651,0 µs  p99   2074,0 µs  p99.9   3505,0 µs  max     8,0 ms  errors 0
round 1 scala-ee-servlet-js      64 conns      34.858 req/s  p50  1800,0 µs  p90  2019,0 µs  p99   2426,0 µs  p99.9   3369,0 µs  max     6,4 ms  errors 0
round 1 scala-ee-http-wasm       64 conns      39.418 req/s  p50  1588,0 µs  p90  1778,0 µs  p99   2127,0 µs  p99.9   2776,0 µs  max     5,4 ms  errors 0
round 1 scala-ee-servlet-wasm    64 conns       8.745 req/s  p50  6450,0 µs  p90 13011,0 µs  p99  21811,0 µs  p99.9  32433,0 µs  max    78,8 ms  errors 0
round 2 node-http                64 conns      18.440 req/s  p50  2849,0 µs  p90  6658,0 µs  p99  12263,0 µs  p99.9  19041,0 µs  max    51,4 ms  errors 0
round 2 scala-ee-http-js         64 conns      36.149 req/s  p50  1458,0 µs  p90  1784,0 µs  p99   7834,0 µs  p99.9  18261,0 µs  max    41,4 ms  errors 0
round 2 scala-ee-servlet-js      64 conns      35.333 req/s  p50  1763,0 µs  p90  1992,0 µs  p99   2534,0 µs  p99.9   4651,0 µs  max     8,8 ms  errors 0
round 2 scala-ee-http-wasm       64 conns      39.443 req/s  p50  1586,0 µs  p90  1777,0 µs  p99   2111,0 µs  p99.9   2759,0 µs  max     3,5 ms  errors 0
round 2 scala-ee-servlet-wasm    64 conns      32.253 req/s  p50  1940,0 µs  p90  2182,0 µs  p99   2571,0 µs  p99.9   3179,0 µs  max     7,0 ms  errors 0
round 3 node-http                 4 conns      64.280 req/s  p50    59,0 µs  p90    64,0 µs  p99    137,0 µs  p99.9    202,0 µs  max     1,6 ms  errors 0
round 3 scala-ee-http-js          4 conns      45.543 req/s  p50    82,0 µs  p90    90,0 µs  p99    186,0 µs  p99.9    298,0 µs  max     1,3 ms  errors 0
round 3 scala-ee-servlet-js       4 conns      36.597 req/s  p50   102,0 µs  p90   113,0 µs  p99    240,0 µs  p99.9    537,0 µs  max     2,7 ms  errors 0
round 3 scala-ee-http-wasm        4 conns      40.386 req/s  p50    93,0 µs  p90   103,0 µs  p99    209,0 µs  p99.9    336,0 µs  max     1,4 ms  errors 0
round 3 scala-ee-servlet-wasm     4 conns      33.571 req/s  p50   113,0 µs  p90   125,0 µs  p99    238,0 µs  p99.9    378,0 µs  max     2,6 ms  errors 0
```

Round 1: the servlet path 0,578 of node:http on JavaScript and 0,145 on WebAssembly; the core alone 0,706 and 0,654. The servlet path is 0,819 of its core on JavaScript and 0,222 on WebAssembly.
Round 2: 1,916 and 1,749; round 3 (4 connections): 0,569 and 0,522.
