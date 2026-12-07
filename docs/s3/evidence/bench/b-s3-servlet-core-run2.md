# S3: B-S3's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The Scala.js programs are linked with fullLinkJS. The rows scala-ee-http-* are the core's handler alone, for the container's share. The ratios are judged on the first round, as in S1 (15.2).

```
round 1 node-http                64 conns      62.866 req/s  p50   994,0 µs  p90  1098,0 µs  p99   1311,0 µs  p99.9   1900,0 µs  max     5,5 ms  errors 0
round 1 scala-ee-http-js         64 conns      52.852 req/s  p50  1182,0 µs  p90  1311,0 µs  p99   1567,0 µs  p99.9   2086,0 µs  max     3,3 ms  errors 0
round 1 scala-ee-servlet-js      64 conns      46.749 req/s  p50  1333,0 µs  p90  1489,0 µs  p99   1788,0 µs  p99.9   3317,0 µs  max     6,3 ms  errors 0
round 1 scala-ee-http-wasm       64 conns      47.913 req/s  p50  1304,0 µs  p90  1452,0 µs  p99   1705,0 µs  p99.9   2306,0 µs  max     3,7 ms  errors 0
round 1 scala-ee-servlet-wasm    64 conns      44.894 req/s  p50  1394,0 µs  p90  1541,0 µs  p99   1803,0 µs  p99.9   2428,0 µs  max     6,0 ms  errors 0
round 2 node-http                64 conns      62.096 req/s  p50  1008,0 µs  p90  1112,0 µs  p99   1292,0 µs  p99.9   1900,0 µs  max     4,5 ms  errors 0
round 2 scala-ee-http-js         64 conns      52.623 req/s  p50  1190,0 µs  p90  1312,0 µs  p99   1518,0 µs  p99.9   2218,0 µs  max     3,5 ms  errors 0
round 2 scala-ee-servlet-js      64 conns      46.395 req/s  p50  1346,0 µs  p90  1486,0 µs  p99   1735,0 µs  p99.9   3254,0 µs  max    14,5 ms  errors 0
round 2 scala-ee-http-wasm       64 conns      48.453 req/s  p50  1294,0 µs  p90  1426,0 µs  p99   1642,0 µs  p99.9   2361,0 µs  max     6,7 ms  errors 0
round 2 scala-ee-servlet-wasm    64 conns      12.419 req/s  p50  4186,0 µs  p90 10494,0 µs  p99  18779,0 µs  p99.9  24855,0 µs  max    36,8 ms  errors 0
round 3 node-http                 4 conns      17.880 req/s  p50   165,0 µs  p90   274,0 µs  p99   1174,0 µs  p99.9   3550,0 µs  max     9,6 ms  errors 0
round 3 scala-ee-http-js          4 conns      16.563 req/s  p50   181,0 µs  p90   300,0 µs  p99   1049,0 µs  p99.9   3624,0 µs  max    11,1 ms  errors 0
round 3 scala-ee-servlet-js       4 conns      14.202 req/s  p50   212,0 µs  p90   336,0 µs  p99   1508,0 µs  p99.9   4621,0 µs  max    11,5 ms  errors 0
round 3 scala-ee-http-wasm        4 conns      41.299 req/s  p50    77,0 µs  p90   135,0 µs  p99    331,0 µs  p99.9   1548,0 µs  max     9,3 ms  errors 0
round 3 scala-ee-servlet-wasm     4 conns      12.942 req/s  p50   222,0 µs  p90   378,0 µs  p99   1963,0 µs  p99.9   6067,0 µs  max    13,1 ms  errors 0
```

Round 1: the servlet path 0,744 of node:http on JavaScript and 0,714 on WebAssembly; the core alone 0,841 and 0,762. The servlet path is 0,885 of its core on JavaScript and 0,937 on WebAssembly.
Round 2: 0,747 and 0,200; round 3 (4 connections): 0,794 and 0,724.
