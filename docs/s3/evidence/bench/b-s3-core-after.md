# S1: B-S3, Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s. The Scala.js programs are linked with fullLinkJS. The ratios are judged on the first round.

A 13-byte text/plain response over kept-alive connections:

```
round 1 node-http            64 conns      49.295 req/s  p50  1087,0 µs  p90  1774,0 µs  p99   4261,0 µs  p99.9   8740,0 µs  max    40,1 ms  errors 0
round 1 scala-ee-http-js     64 conns      52.558 req/s  p50  1190,0 µs  p90  1318,0 µs  p99   1530,0 µs  p99.9   2097,0 µs  max     3,3 ms  errors 0
round 1 scala-ee-http-wasm   64 conns      39.882 req/s  p50  1393,0 µs  p90  1958,0 µs  p99   4968,0 µs  p99.9  11204,0 µs  max    44,2 ms  errors 0
round 2 node-http            64 conns      50.444 req/s  p50  1082,0 µs  p90  1649,0 µs  p99   4060,0 µs  p99.9   7891,0 µs  max    49,3 ms  errors 0
round 2 scala-ee-http-js     64 conns      51.988 req/s  p50  1200,0 µs  p90  1327,0 µs  p99   1588,0 µs  p99.9   3075,0 µs  max     7,2 ms  errors 0
round 2 scala-ee-http-wasm   64 conns      41.778 req/s  p50  1356,0 µs  p90  1785,0 µs  p99   4566,0 µs  p99.9   9690,0 µs  max    44,2 ms  errors 0
round 3 node-http             4 conns      55.200 req/s  p50    61,0 µs  p90    88,0 µs  p99    239,0 µs  p99.9    656,0 µs  max    40,0 ms  errors 0
round 3 scala-ee-http-js      4 conns      45.078 req/s  p50    74,0 µs  p90   111,0 µs  p99    315,0 µs  p99.9    876,0 µs  max     8,5 ms  errors 0
round 3 scala-ee-http-wasm    4 conns      49.465 req/s  p50    77,0 µs  p90    83,0 µs  p99    159,0 µs  p99.9    268,0 µs  max     1,4 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (`receiveFullBytes`):

```
node-http               1024 bytes x  4000:       38,5 µs per request,     25,4 MB/s
scala-ee-http-js        1024 bytes x  4000:       42,2 µs per request,     23,1 MB/s
scala-ee-http-wasm      1024 bytes x  4000:       51,5 µs per request,     18,9 MB/s
node-http             102400 bytes x  1000:      122,1 µs per request,    799,7 MB/s
scala-ee-http-js      102400 bytes x  1000:      193,9 µs per request,    503,7 MB/s
scala-ee-http-wasm    102400 bytes x  1000:      528,2 µs per request,    184,9 MB/s
node-http           10485760 bytes x    30:   107815,1 µs per request,     92,8 MB/s
scala-ee-http-js    10485760 bytes x    30:   110814,6 µs per request,     90,2 MB/s
scala-ee-http-wasm  10485760 bytes x    30:   139927,3 µs per request,     71,5 MB/s
```

Round 1: the core 1,07 of node:http on JavaScript, 0,81 on WebAssembly. A 10 MB upload read whole: 110,8 ms on JavaScript, 139,9 ms on WebAssembly, 107,8 ms in the bare handler.
