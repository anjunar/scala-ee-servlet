# S1: B-S3, Node's engine against a bare node:http handler

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s. The Scala.js programs are linked with fullLinkJS. The ratios are judged on the first round.

A 13-byte text/plain response over kept-alive connections:

```
round 1 node-http            64 conns      23.885 req/s  p50  2488,0 µs  p90  3399,0 µs  p99   7203,0 µs  p99.9  11597,0 µs  max    19,7 ms  errors 0
round 1 scala-ee-http-js     64 conns      16.088 req/s  p50  3719,0 µs  p90  5217,0 µs  p99  10977,0 µs  p99.9  16733,0 µs  max    20,1 ms  errors 0
round 1 scala-ee-http-wasm   64 conns      14.796 req/s  p50  4162,0 µs  p90  5116,0 µs  p99   9775,0 µs  p99.9  16315,0 µs  max    20,8 ms  errors 0
round 2 node-http            64 conns      23.802 req/s  p50  2461,0 µs  p90  3368,0 µs  p99   8011,0 µs  p99.9  12770,0 µs  max    19,5 ms  errors 0
round 2 scala-ee-http-js     64 conns      16.280 req/s  p50  3732,0 µs  p90  4814,0 µs  p99   9486,0 µs  p99.9  16472,0 µs  max    23,9 ms  errors 0
round 2 scala-ee-http-wasm   64 conns      14.928 req/s  p50  4150,0 µs  p90  5180,0 µs  p99   9648,0 µs  p99.9  14645,0 µs  max    22,8 ms  errors 0
round 3 node-http             4 conns      25.893 req/s  p50   141,0 µs  p90   167,0 µs  p99    409,0 µs  p99.9    987,0 µs  max     9,8 ms  errors 0
round 3 scala-ee-http-js      4 conns      16.113 req/s  p50   208,0 µs  p90   329,0 µs  p99    838,0 µs  p99.9   2605,0 µs  max     9,5 ms  errors 0
round 3 scala-ee-http-wasm    4 conns      15.206 req/s  p50   228,0 µs  p90   326,0 µs  p99    894,0 µs  p99.9   2460,0 µs  max    12,4 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (`receiveFullBytes`):

```
node-http               1024 bytes x  4000:       74,8 µs per request,     13,1 MB/s
scala-ee-http-js        1024 bytes x  4000:       75,4 µs per request,     13,0 MB/s
scala-ee-http-wasm      1024 bytes x  4000:       91,7 µs per request,     10,7 MB/s
node-http             102400 bytes x  1000:      214,0 µs per request,    456,4 MB/s
scala-ee-http-js      102400 bytes x  1000:      314,3 µs per request,    310,7 MB/s
scala-ee-http-wasm    102400 bytes x  1000:      667,1 µs per request,    146,4 MB/s
node-http           10485760 bytes x    30:    24418,6 µs per request,    409,5 MB/s
scala-ee-http-js    10485760 bytes x    30:    30058,3 µs per request,    332,7 MB/s
scala-ee-http-wasm  10485760 bytes x    30:    67196,6 µs per request,    148,8 MB/s
```

Round 1: the core 0,67 of node:http on JavaScript, 0,62 on WebAssembly. A 10 MB upload read whole: 30,1 ms on JavaScript, 67,2 ms on WebAssembly, 24,4 ms in the bare handler.
