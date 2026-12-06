# S0 experiment 3: B-S3, Node's engine against a bare node:http handler

v26.4.0, 28 processors, Windows; load from a JVM on the same machine; warm-up 8 s, measured 12 s.

A 13-byte text/plain response over kept-alive connections:

```
node-http          64 conns      63.691 req/s  p50   982,0 µs  p90  1088,0 µs  p99   1282,0 µs  p99.9   1763,0 µs  max     4,9 ms  errors 0
s0-core-js         64 conns      50.163 req/s  p50  1248,0 µs  p90  1378,0 µs  p99   1577,0 µs  p99.9   1931,0 µs  max     4,0 ms  errors 0
s0-servlet-js      64 conns      44.052 req/s  p50  1420,0 µs  p90  1579,0 µs  p99   1813,0 µs  p99.9   2320,0 µs  max     4,7 ms  errors 0
s0-core-wasm       64 conns      45.933 req/s  p50  1363,0 µs  p90  1509,0 µs  p99   1710,0 µs  p99.9   2091,0 µs  max     3,6 ms  errors 0
s0-servlet-wasm    64 conns      41.847 req/s  p50  1491,0 µs  p90  1659,0 µs  p99   1877,0 µs  p99.9   2664,0 µs  max     4,2 ms  errors 0
node-http          64 conns      63.743 req/s  p50   983,0 µs  p90  1082,0 µs  p99   1238,0 µs  p99.9   1882,0 µs  max     4,5 ms  errors 0
s0-core-js         64 conns      36.636 req/s  p50  1268,0 µs  p90  3396,0 µs  p99   5904,0 µs  p99.9  10634,0 µs  max    45,5 ms  errors 0
s0-servlet-js      64 conns      11.889 req/s  p50  4206,0 µs  p90 11336,0 µs  p99  19707,0 µs  p99.9  29869,0 µs  max    79,4 ms  errors 0
s0-core-wasm       64 conns      12.905 req/s  p50  3938,0 µs  p90 10856,0 µs  p99  19023,0 µs  p99.9  32393,0 µs  max    74,6 ms  errors 0
s0-servlet-wasm    64 conns      11.392 req/s  p50  4430,0 µs  p90 12411,0 µs  p99  20628,0 µs  p99.9  32931,0 µs  max    91,1 ms  errors 0
node-http           4 conns      20.371 req/s  p50   144,0 µs  p90   254,0 µs  p99    818,0 µs  p99.9   3199,0 µs  max    15,0 ms  errors 0
s0-core-js          4 conns      15.618 req/s  p50   184,0 µs  p90   311,0 µs  p99   1479,0 µs  p99.9   4386,0 µs  max    41,7 ms  errors 0
s0-servlet-js       4 conns      13.468 req/s  p50   219,0 µs  p90   368,0 µs  p99   1486,0 µs  p99.9   4991,0 µs  max    32,8 ms  errors 0
s0-core-wasm        4 conns      12.875 req/s  p50   245,0 µs  p90   389,0 µs  p99   1764,0 µs  p99.9   5518,0 µs  max    24,5 ms  errors 0
s0-servlet-wasm     4 conns      11.422 req/s  p50   227,0 µs  p90   503,0 µs  p99   1966,0 µs  p99.9   5286,0 µs  max    31,5 ms  errors 0
```

Uploads on one kept-alive connection, the body read whole by the handler (the receiver's `receiveFullBytes`, one copy per chunk into a Scala array):

```
node-http           1024 bytes x  4000:      110,2 µs per request,      8,9 MB/s
s0-echo-js          1024 bytes x  4000:      110,1 µs per request,      8,9 MB/s
s0-echo-wasm        1024 bytes x  4000:      103,0 µs per request,      9,5 MB/s
node-http         102400 bytes x  1000:      391,5 µs per request,    249,5 MB/s
s0-echo-js        102400 bytes x  1000:      532,5 µs per request,    183,4 MB/s
s0-echo-wasm      102400 bytes x  1000:      765,7 µs per request,    127,5 MB/s
node-http       10485760 bytes x    30:     8329,8 µs per request,   1200,5 MB/s
s0-echo-js      10485760 bytes x    30:   133722,8 µs per request,     74,8 MB/s
s0-echo-wasm    10485760 bytes x    30:   240555,2 µs per request,     41,6 MB/s
```
