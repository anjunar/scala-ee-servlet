# S1: B-S3, Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s. The Scala.js programs are linked with fullLinkJS. The ratios are judged on the first round.

A 13-byte text/plain response over kept-alive connections:

```
round 1 node-http            64 conns      64.126 req/s  p50   981,0 µs  p90  1060,0 µs  p99   1196,0 µs  p99.9   1758,0 µs  max     3,2 ms  errors 0
round 1 scala-ee-http-js     64 conns      52.407 req/s  p50  1196,0 µs  p90  1310,0 µs  p99   1547,0 µs  p99.9   2583,0 µs  max     5,6 ms  errors 0
round 1 scala-ee-http-wasm   64 conns      48.668 req/s  p50  1289,0 µs  p90  1409,0 µs  p99   1621,0 µs  p99.9   3142,0 µs  max     7,9 ms  errors 0
round 2 node-http            64 conns      62.934 req/s  p50   996,0 µs  p90  1084,0 µs  p99   1258,0 µs  p99.9   2111,0 µs  max     6,7 ms  errors 0
round 2 scala-ee-http-js     64 conns      52.722 req/s  p50  1189,0 µs  p90  1301,0 µs  p99   1492,0 µs  p99.9   2370,0 µs  max     3,7 ms  errors 0
round 2 scala-ee-http-wasm   64 conns      48.737 req/s  p50  1287,0 µs  p90  1409,0 µs  p99   1605,0 µs  p99.9   2377,0 µs  max     4,7 ms  errors 0
round 3 node-http             4 conns      65.806 req/s  p50    58,0 µs  p90    61,0 µs  p99    125,0 µs  p99.9    208,0 µs  max     1,8 ms  errors 0
round 3 scala-ee-http-js      4 conns      53.747 req/s  p50    70,0 µs  p90    76,0 µs  p99    150,0 µs  p99.9    284,0 µs  max     1,9 ms  errors 0
round 3 scala-ee-http-wasm    4 conns      49.551 req/s  p50    78,0 µs  p90    82,0 µs  p99    154,0 µs  p99.9    223,0 µs  max     2,1 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (`receiveFullBytes`):

```
node-http               1024 bytes x  4000:       37,5 µs per request,     26,1 MB/s
scala-ee-http-js        1024 bytes x  4000:       41,4 µs per request,     23,6 MB/s
scala-ee-http-wasm      1024 bytes x  4000:       52,9 µs per request,     18,5 MB/s
node-http             102400 bytes x  1000:       90,4 µs per request,   1080,6 MB/s
scala-ee-http-js      102400 bytes x  1000:      191,2 µs per request,    510,8 MB/s
scala-ee-http-wasm    102400 bytes x  1000:      513,0 µs per request,    190,4 MB/s
node-http           10485760 bytes x    30:   125062,5 µs per request,     80,0 MB/s
scala-ee-http-js    10485760 bytes x    30:   124270,7 µs per request,     80,5 MB/s
scala-ee-http-wasm  10485760 bytes x    30:   155464,4 µs per request,     64,3 MB/s
```

Round 1: the core 0,82 of node:http on JavaScript, 0,76 on WebAssembly. A 10 MB upload read whole: 124,3 ms on JavaScript, 155,5 ms on WebAssembly, 125,1 ms in the bare handler.
