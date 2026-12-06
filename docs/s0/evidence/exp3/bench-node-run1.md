# S0 experiment 3: B-S3, Node's engine against a bare node:http handler

v26.4.0, 28 processors, Windows; load from a JVM on the same machine; warm-up 8 s, measured 12 s.

A 13-byte text/plain response over kept-alive connections:

```
node-http          64 conns      60.843 req/s  p50  1011,0 µs  p90  1151,0 µs  p99   1759,0 µs  p99.9   3272,0 µs  max     7,5 ms  errors 0
s0-core-js         64 conns      47.657 req/s  p50  1295,0 µs  p90  1479,0 µs  p99   2130,0 µs  p99.9   3819,0 µs  max    11,4 ms  errors 0
s0-servlet-js      64 conns      42.442 req/s  p50  1473,0 µs  p90  1646,0 µs  p99   1952,0 µs  p99.9   2800,0 µs  max     5,8 ms  errors 0
s0-core-wasm       64 conns      44.983 req/s  p50  1383,0 µs  p90  1548,0 µs  p99   1887,0 µs  p99.9   4190,0 µs  max    10,7 ms  errors 0
s0-servlet-wasm    64 conns      25.506 req/s  p50  1992,0 µs  p90  4342,0 µs  p99   6973,0 µs  p99.9  10670,0 µs  max    38,5 ms  errors 0
node-http          64 conns      57.516 req/s  p50  1027,0 µs  p90  1220,0 µs  p99   2894,0 µs  p99.9   5749,0 µs  max    17,2 ms  errors 0
s0-core-js         64 conns      11.520 req/s  p50  1979,0 µs  p90 14490,0 µs  p99  44170,0 µs  p99.9  70346,0 µs  max   122,5 ms  errors 0
s0-servlet-js      64 conns      41.549 req/s  p50  1487,0 µs  p90  1698,0 µs  p99   2394,0 µs  p99.9   5396,0 µs  max    10,4 ms  errors 0
s0-core-wasm       64 conns      39.788 req/s  p50  1424,0 µs  p90  1925,0 µs  p99   4602,0 µs  p99.9   9634,0 µs  max    57,6 ms  errors 0
s0-servlet-wasm    64 conns      29.143 req/s  p50  1731,0 µs  p90  3493,0 µs  p99   6989,0 µs  p99.9  25220,0 µs  max    36,4 ms  errors 0
node-http           4 conns      59.348 req/s  p50    60,0 µs  p90    72,0 µs  p99    183,0 µs  p99.9    536,0 µs  max    20,0 ms  errors 0
s0-core-js          4 conns      30.058 req/s  p50    78,0 µs  p90   161,0 µs  p99    481,0 µs  p99.9   9025,0 µs  max    42,3 ms  errors 0
s0-servlet-js       4 conns      32.374 req/s  p50    88,0 µs  p90   156,0 µs  p99    562,0 µs  p99.9   4380,0 µs  max    27,0 ms  errors 0
s0-core-wasm        4 conns      32.343 req/s  p50    82,0 µs  p90   156,0 µs  p99    404,0 µs  p99.9   4247,0 µs  max    52,8 ms  errors 0
s0-servlet-wasm     4 conns      30.462 req/s  p50    93,0 µs  p90   162,0 µs  p99    629,0 µs  p99.9   4386,0 µs  max    52,4 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (the receiver's `receiveFullBytes`, one copy per chunk into a Scala array):

```
node-http           1024 bytes x  4000:      119,5 µs per request,      8,2 MB/s
s0-echo-js          1024 bytes x  4000:      112,1 µs per request,      8,7 MB/s
s0-echo-wasm        1024 bytes x  4000:       96,3 µs per request,     10,1 MB/s
node-http         102400 bytes x  1000:      171,2 µs per request,    570,6 MB/s
s0-echo-js        102400 bytes x  1000:      357,9 µs per request,    272,9 MB/s
s0-echo-wasm      102400 bytes x  1000:     1049,5 µs per request,     93,1 MB/s
node-http       10485760 bytes x    30:   110082,7 µs per request,     90,8 MB/s
s0-echo-js      10485760 bytes x    30:   186198,2 µs per request,     53,7 MB/s
s0-echo-wasm    10485760 bytes x    30:   188010,5 µs per request,     53,2 MB/s
```
