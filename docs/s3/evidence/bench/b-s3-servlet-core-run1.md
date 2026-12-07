# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The Scala.js programs are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios are judged on the first round, as in S1 (15.2).

```
round 1 node-http                64 conns      63.475 req/s  p50   989,0 µs  p90  1084,0 µs  p99   1245,0 µs  p99.9   2043,0 µs  max     3,6 ms  errors 0
round 1 scala-ee-http-js         64 conns      52.117 req/s  p50  1204,0 µs  p90  1319,0 µs  p99   1501,0 µs  p99.9   2093,0 µs  max     3,4 ms  errors 0
round 1 scala-ee-servlet-js      64 conns      47.258 req/s  p50  1326,0 µs  p90  1461,0 µs  p99   1666,0 µs  p99.9   2046,0 µs  max     3,2 ms  errors 0
round 1 scala-ee-http-wasm       64 conns      47.884 req/s  p50  1312,0 µs  p90  1438,0 µs  p99   1631,0 µs  p99.9   2250,0 µs  max     3,9 ms  errors 0
round 1 scala-ee-servlet-wasm    64 conns      45.150 req/s  p50  1390,0 µs  p90  1524,0 µs  p99   1732,0 µs  p99.9   2446,0 µs  max     4,4 ms  errors 0
round 2 node-http                64 conns      63.391 req/s  p50   989,0 µs  p90  1083,0 µs  p99   1242,0 µs  p99.9   2041,0 µs  max     5,5 ms  errors 0
round 2 scala-ee-http-js         64 conns      52.671 req/s  p50  1186,0 µs  p90  1314,0 µs  p99   1538,0 µs  p99.9   2246,0 µs  max     4,1 ms  errors 0
round 2 scala-ee-servlet-js      64 conns      46.863 req/s  p50  1332,0 µs  p90  1481,0 µs  p99   1731,0 µs  p99.9   2369,0 µs  max     8,5 ms  errors 0
round 2 scala-ee-http-wasm       64 conns      48.088 req/s  p50  1299,0 µs  p90  1439,0 µs  p99   1682,0 µs  p99.9   2208,0 µs  max     4,0 ms  errors 0
round 2 scala-ee-servlet-wasm    64 conns      44.291 req/s  p50  1404,0 µs  p90  1569,0 µs  p99   1887,0 µs  p99.9   4333,0 µs  max     9,8 ms  errors 0
round 3 node-http                 4 conns      53.866 req/s  p50    62,0 µs  p90    94,0 µs  p99    263,0 µs  p99.9    659,0 µs  max    15,0 ms  errors 0
round 3 scala-ee-http-js          4 conns      48.223 req/s  p50    72,0 µs  p90    91,0 µs  p99    253,0 µs  p99.9    687,0 µs  max     2,3 ms  errors 0
round 3 scala-ee-servlet-js       4 conns      48.371 req/s  p50    79,0 µs  p90    85,0 µs  p99    175,0 µs  p99.9    273,0 µs  max     1,7 ms  errors 0
round 3 scala-ee-http-wasm        4 conns      49.655 req/s  p50    77,0 µs  p90    82,0 µs  p99    161,0 µs  p99.9    283,0 µs  max     1,1 ms  errors 0
round 3 scala-ee-servlet-wasm     4 conns      46.132 req/s  p50    83,0 µs  p90    89,0 µs  p99    179,0 µs  p99.9    287,0 µs  max     1,1 ms  errors 0
```

Round 1: the servlet path 0,745 of node:http on JavaScript and 0,711 on WebAssembly; the core alone 0,821 and 0,754. The servlet path is 0,907 of its core on JavaScript and 0,943 on WebAssembly.
Round 2: 0,739 and 0,699; round 3 (4 connections): 0,898 and 0,856.
