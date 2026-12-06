# S0 experiment 4: B-S5, direct style on WebAssembly with JSPI

v26.4.0, 28 processors, Windows; load from a JVM on the same machine; warm-up 8 s, measured 12 s. `s0-servlet-wasm` is experiment 3's hello servlet (contract B, no turn of its own); `s0-servlet-turn` the same servlet under contract A in a `js.async` turn per request, never suspending; `s0-servlet-direct` the same with one suspension per request (an orphan `js.await` on a resolved promise).

A 13-byte text/plain response over kept-alive connections:

```
s0-servlet-wasm      64 conns      41.338 req/s  p50  1511,0 µs  p90  1689,0 µs  p99   1958,0 µs  p99.9   2468,0 µs  max     3,6 ms  errors 0
s0-servlet-turn      64 conns      36.259 req/s  p50  1713,0 µs  p90  1959,0 µs  p99   2552,0 µs  p99.9   3527,0 µs  max     4,7 ms  errors 0
s0-servlet-direct    64 conns      35.583 req/s  p50  1747,0 µs  p90  1969,0 µs  p99   2586,0 µs  p99.9   3523,0 µs  max     4,2 ms  errors 0
s0-servlet-wasm      64 conns      42.009 req/s  p50  1486,0 µs  p90  1652,0 µs  p99   1917,0 µs  p99.9   2401,0 µs  max     4,9 ms  errors 0
s0-servlet-turn      64 conns      36.340 req/s  p50  1710,0 µs  p90  1943,0 µs  p99   2530,0 µs  p99.9   3652,0 µs  max     4,6 ms  errors 0
s0-servlet-direct    64 conns      35.625 req/s  p50  1742,0 µs  p90  1965,0 µs  p99   2583,0 µs  p99.9   3549,0 µs  max     4,7 ms  errors 0
s0-servlet-wasm       4 conns      42.510 req/s  p50    89,0 µs  p90    96,0 µs  p99    192,0 µs  p99.9    315,0 µs  max     2,0 ms  errors 0
s0-servlet-turn       4 conns      37.689 req/s  p50   101,0 µs  p90   109,0 µs  p99    224,0 µs  p99.9    438,0 µs  max     2,2 ms  errors 0
s0-servlet-direct     4 conns      36.722 req/s  p50   104,0 µs  p90   111,0 µs  p99    206,0 µs  p99.9    418,0 µs  max     1,7 ms  errors 0
```

Uploads on one kept-alive connection: experiment 3's receiver (`s0-echo-wasm`) against a servlet reading in blocking style (`s0-echo-direct`, a suspension per chunk not yet arrived):

```
s0-echo-wasm        1024 bytes x  4000:       62,0 µs per request,     15,7 MB/s
s0-echo-direct      1024 bytes x  4000:      110,3 µs per request,      8,9 MB/s
s0-echo-wasm      102400 bytes x  1000:      550,5 µs per request,    177,4 MB/s
s0-echo-direct    102400 bytes x  1000:      532,6 µs per request,    183,4 MB/s
s0-echo-wasm    10485760 bytes x    30:   155735,1 µs per request,     64,2 MB/s
s0-echo-direct  10485760 bytes x    30:   174461,7 µs per request,     57,3 MB/s
```
