# S1: B-S3, Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s. The Scala.js programs are linked with fullLinkJS. The ratios are judged on the first round.

A 13-byte text/plain response over kept-alive connections:

```
round 1 node-http            64 conns      63.319 req/s  p50   990,0 µs  p90  1088,0 µs  p99   1273,0 µs  p99.9   1791,0 µs  max     2,4 ms  errors 0
round 1 scala-ee-http-js     64 conns      44.937 req/s  p50  1395,0 µs  p90  1536,0 µs  p99   1740,0 µs  p99.9   2275,0 µs  max     3,1 ms  errors 0
round 1 scala-ee-http-wasm   64 conns      40.887 req/s  p50  1531,0 µs  p90  1691,0 µs  p99   1927,0 µs  p99.9   2435,0 µs  max     6,1 ms  errors 0
round 2 node-http            64 conns      63.128 req/s  p50   993,0 µs  p90  1089,0 µs  p99   1270,0 µs  p99.9   2000,0 µs  max     6,5 ms  errors 0
round 2 scala-ee-http-js     64 conns      45.296 req/s  p50  1385,0 µs  p90  1519,0 µs  p99   1708,0 µs  p99.9   2155,0 µs  max     8,4 ms  errors 0
round 2 scala-ee-http-wasm   64 conns      41.284 req/s  p50  1519,0 µs  p90  1670,0 µs  p99   1892,0 µs  p99.9   2286,0 µs  max     5,4 ms  errors 0
round 3 node-http             4 conns      65.559 req/s  p50    58,0 µs  p90    61,0 µs  p99    127,0 µs  p99.9    228,0 µs  max     1,8 ms  errors 0
round 3 scala-ee-http-js      4 conns      46.535 req/s  p50    82,0 µs  p90    87,0 µs  p99    166,0 µs  p99.9    252,0 µs  max     1,9 ms  errors 0
round 3 scala-ee-http-wasm    4 conns      42.048 req/s  p50    91,0 µs  p90    97,0 µs  p99    178,0 µs  p99.9    271,0 µs  max     2,9 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (`receiveFullBytes`):

```
node-http               1024 bytes x  4000:       37,7 µs per request,     25,9 MB/s
scala-ee-http-js        1024 bytes x  4000:       47,0 µs per request,     20,8 MB/s
scala-ee-http-wasm      1024 bytes x  4000:       62,0 µs per request,     15,7 MB/s
node-http             102400 bytes x  1000:      112,9 µs per request,    865,2 MB/s
scala-ee-http-js      102400 bytes x  1000:      194,4 µs per request,    502,3 MB/s
scala-ee-http-wasm    102400 bytes x  1000:      531,9 µs per request,    183,6 MB/s
node-http           10485760 bytes x    30:    91603,4 µs per request,    109,2 MB/s
scala-ee-http-js    10485760 bytes x    30:    97711,2 µs per request,    102,3 MB/s
scala-ee-http-wasm  10485760 bytes x    30:   137302,2 µs per request,     72,8 MB/s
```

Round 1: the core 0,71 of node:http on JavaScript, 0,65 on WebAssembly. A 10 MB upload read whole: 97,7 ms on JavaScript, 137,3 ms on WebAssembly, 91,6 ms in the bare handler.
