# S4: B-S5, the servlet path on Node.js linked to WebAssembly with JSPI: contract B against direct style

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; one program linked with fullLinkJS. A 13-byte text/plain servlet response over kept-alive connections. `servlet-wasm-b` is contract B without a turn of its own; `servlet-wasm-turn` is `ServerOptions.DirectStyle`, a `js.async` turn per request under contract A, never suspending; `servlet-wasm-direct` the same with one suspension per request (an orphan `js.await` on a settled promise, as in S0). The budget is judged on the first round.

```
round 1 servlet-wasm-b         64 conns      44.606 req/s  p50  1401,0 µs  p90  1546,0 µs  p99   1842,0 µs  p99.9   2684,0 µs  max     6,3 ms  errors 0
round 1 servlet-wasm-turn      64 conns      40.045 req/s  p50  1555,0 µs  p90  1743,0 µs  p99   2204,0 µs  p99.9   3526,0 µs  max    11,6 ms  errors 0
round 1 servlet-wasm-direct    64 conns      28.876 req/s  p50  1897,0 µs  p90  3211,0 µs  p99   6296,0 µs  p99.9  12440,0 µs  max    48,8 ms  errors 0
round 2 servlet-wasm-b         64 conns      43.591 req/s  p50  1419,0 µs  p90  1590,0 µs  p99   2143,0 µs  p99.9   3866,0 µs  max     6,2 ms  errors 0
round 2 servlet-wasm-turn      64 conns      34.068 req/s  p50  1624,0 µs  p90  2555,0 µs  p99   4881,0 µs  p99.9   7047,0 µs  max    11,9 ms  errors 0
round 2 servlet-wasm-direct    64 conns      39.163 req/s  p50  1585,0 µs  p90  1776,0 µs  p99   2349,0 µs  p99.9   3772,0 µs  max     8,0 ms  errors 0
round 3 servlet-wasm-b          4 conns      46.481 req/s  p50    83,0 µs  p90    87,0 µs  p99    162,0 µs  p99.9    241,0 µs  max     1,9 ms  errors 0
round 3 servlet-wasm-turn       4 conns      42.191 req/s  p50    91,0 µs  p90    96,0 µs  p99    156,0 µs  p99.9    403,0 µs  max     2,7 ms  errors 0
round 3 servlet-wasm-direct     4 conns      41.304 req/s  p50    93,0 µs  p90    98,0 µs  p99    163,0 µs  p99.9    395,0 µs  max     2,0 ms  errors 0
```

Round 1: the turn costs 10,2 % of contract B's throughput, the turn and one suspension 35,3 %; p50 1401, 1555 and 1897 µs.
Round 2: 21,8 % and 10,2 %; round 3 (4 connections): 9,2 % and 11,1 %.
