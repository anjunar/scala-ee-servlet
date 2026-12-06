# S0 experiment 4: B-S5, direct style on WebAssembly with JSPI

v26.4.0, 28 processors, Windows; load from a JVM on the same machine; warm-up 8 s, measured 12 s. `s0-servlet-wasm` is experiment 3's hello servlet (contract B, no turn of its own); `s0-servlet-turn` the same servlet under contract A in a `js.async` turn per request, never suspending; `s0-servlet-direct` the same with one suspension per request (an orphan `js.await` on a resolved promise).

A 13-byte text/plain response over kept-alive connections:

```
s0-servlet-wasm      64 conns      10.939 req/s  p50  4774,0 µs  p90  8349,0 µs  p99  28032,0 µs  p99.9 118943,0 µs  max   180,7 ms  errors 0
s0-servlet-turn      64 conns       2.548 req/s  p50  5977,0 µs  p90 61032,0 µs  p99 200000,0 µs  p99.9 200000,0 µs  max   712,0 ms  errors 0
s0-servlet-direct    64 conns       3.400 req/s  p50  6099,0 µs  p90 34340,0 µs  p99 200000,0 µs  p99.9 200000,0 µs  max   319,7 ms  errors 0
s0-servlet-wasm      64 conns      10.218 req/s  p50  4718,0 µs  p90  7219,0 µs  p99  32055,0 µs  p99.9 200000,0 µs  max   373,5 ms  errors 0
s0-servlet-turn      64 conns       7.678 req/s  p50  5430,0 µs  p90 12543,0 µs  p99  67568,0 µs  p99.9 200000,0 µs  max   709,7 ms  errors 0
s0-servlet-direct    64 conns       1.567 req/s  p50  8958,0 µs  p90 91732,0 µs  p99 200000,0 µs  p99.9 200000,0 µs  max   818,0 ms  errors 0
s0-servlet-wasm       4 conns      11.269 req/s  p50   236,0 µs  p90   380,0 µs  p99   1323,0 µs  p99.9  21045,0 µs  max   224,6 ms  errors 0
s0-servlet-turn       4 conns      10.987 req/s  p50   268,0 µs  p90   440,0 µs  p99   1529,0 µs  p99.9  12811,0 µs  max    74,8 ms  errors 0
s0-servlet-direct     4 conns       3.933 req/s  p50   296,0 µs  p90   658,0 µs  p99  17432,0 µs  p99.9  68448,0 µs  max   190,6 ms  errors 0
```

Uploads on one kept-alive connection: experiment 3's receiver (`s0-echo-wasm`) against a servlet reading in blocking style (`s0-echo-direct`, a suspension per chunk not yet arrived):

```
s0-echo-wasm        1024 bytes x  4000:      118,0 µs per request,      8,3 MB/s
s0-echo-direct      1024 bytes x  4000:      350,1 µs per request,      2,8 MB/s
s0-echo-wasm      102400 bytes x  1000:     1705,6 µs per request,     57,3 MB/s
s0-echo-direct    102400 bytes x  1000:     2024,4 µs per request,     48,2 MB/s
s0-echo-wasm    10485760 bytes x    30:   532976,9 µs per request,     18,8 MB/s
s0-echo-direct  10485760 bytes x    30:   226680,3 µs per request,     44,1 MB/s
```
