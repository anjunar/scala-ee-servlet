# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The Scala.js programs are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios are judged on the first round, as in S1 (15.2).

```
round 1 node-http                64 conns      62.892 req/s  p50   994,0 µs  p90  1099,0 µs  p99   1294,0 µs  p99.9   1829,0 µs  max     3,6 ms  errors 0
round 1 scala-ee-http-js         64 conns      44.862 req/s  p50  1395,0 µs  p90  1541,0 µs  p99   1760,0 µs  p99.9   2274,0 µs  max     5,3 ms  errors 0
round 1 scala-ee-servlet-js      64 conns      39.732 req/s  p50  1572,0 µs  p90  1743,0 µs  p99   2024,0 µs  p99.9   2772,0 µs  max     5,1 ms  errors 0
round 1 scala-ee-http-wasm       64 conns      40.482 req/s  p50  1539,0 µs  p90  1723,0 µs  p99   2178,0 µs  p99.9   3370,0 µs  max     5,1 ms  errors 0
round 1 scala-ee-servlet-wasm    64 conns      36.461 req/s  p50  1715,0 µs  p90  1908,0 µs  p99   2253,0 µs  p99.9   2687,0 µs  max     4,9 ms  errors 0
round 2 node-http                64 conns      63.332 req/s  p50   987,0 µs  p90  1093,0 µs  p99   1284,0 µs  p99.9   2049,0 µs  max     3,9 ms  errors 0
round 2 scala-ee-http-js         64 conns      36.531 req/s  p50  1402,0 µs  p90  1643,0 µs  p99   9701,0 µs  p99.9  21313,0 µs  max    52,6 ms  errors 0
round 2 scala-ee-servlet-js      64 conns      15.101 req/s  p50  3861,0 µs  p90  7559,0 µs  p99  20422,0 µs  p99.9  50762,0 µs  max   112,6 ms  errors 0
round 2 scala-ee-http-wasm       64 conns      11.283 req/s  p50  4297,0 µs  p90 12754,0 µs  p99  20613,0 µs  p99.9  49311,0 µs  max   118,4 ms  errors 0
round 2 scala-ee-servlet-wasm    64 conns      10.464 req/s  p50  4820,0 µs  p90 13851,0 µs  p99  23261,0 µs  p99.9  36594,0 µs  max   108,3 ms  errors 0
round 3 node-http                 4 conns      16.331 req/s  p50   186,0 µs  p90   345,0 µs  p99   1749,0 µs  p99.9   3658,0 µs  max    14,0 ms  errors 0
round 3 scala-ee-http-js          4 conns      12.191 req/s  p50   207,0 µs  p90   540,0 µs  p99   1890,0 µs  p99.9   4463,0 µs  max    23,3 ms  errors 0
round 3 scala-ee-servlet-js       4 conns      31.966 req/s  p50    93,0 µs  p90   229,0 µs  p99    459,0 µs  p99.9   2257,0 µs  max    22,9 ms  errors 0
round 3 scala-ee-http-wasm        4 conns      41.867 req/s  p50    91,0 µs  p90    99,0 µs  p99    194,0 µs  p99.9    304,0 µs  max     2,3 ms  errors 0
round 3 scala-ee-servlet-wasm     4 conns      37.571 req/s  p50   101,0 µs  p90   110,0 µs  p99    219,0 µs  p99.9    337,0 µs  max     2,0 ms  errors 0
```

Round 1: the servlet path 0,632 of node:http on JavaScript and 0,580 on WebAssembly; the core alone 0,713 and 0,644. The servlet path is 0,886 of its core on JavaScript and 0,901 on WebAssembly.
Round 2: 0,238 and 0,165; round 3 (4 connections): 1,957 and 2,301.
