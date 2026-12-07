# S4: B-S5, the servlet path on Node.js linked to WebAssembly with JSPI: contract B against direct style

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; one program linked with fullLinkJS. A 13-byte text/plain servlet response over kept-alive connections. `servlet-wasm-b` is contract B without a turn of its own; `servlet-wasm-turn` is `ServerOptions.DirectStyle`, a `js.async` turn per request under contract A, never suspending; `servlet-wasm-direct` the same with one suspension per request (an orphan `js.await` on a settled promise, as in S0). The budget is judged on the first round.

```
round 1 servlet-wasm-b         64 conns      44.281 req/s  p50  1416,0 µs  p90  1547,0 µs  p99   1775,0 µs  p99.9   2964,0 µs  max     4,7 ms  errors 0
round 1 servlet-wasm-turn      64 conns      28.738 req/s  p50  1841,0 µs  p90  3187,0 µs  p99   7058,0 µs  p99.9  24191,0 µs  max    75,7 ms  errors 0
round 1 servlet-wasm-direct    64 conns      34.829 req/s  p50  1637,0 µs  p90  2235,0 µs  p99   4811,0 µs  p99.9   7888,0 µs  max    18,4 ms  errors 0
round 2 servlet-wasm-b         64 conns      38.792 req/s  p50  1459,0 µs  p90  1801,0 µs  p99   4416,0 µs  p99.9  23569,0 µs  max    67,9 ms  errors 0
round 2 servlet-wasm-turn      64 conns      32.129 req/s  p50  1627,0 µs  p90  2821,0 µs  p99   6409,0 µs  p99.9  12832,0 µs  max    35,2 ms  errors 0
round 2 servlet-wasm-direct    64 conns      30.752 req/s  p50  1689,0 µs  p90  2929,0 µs  p99   6585,0 µs  p99.9  25622,0 µs  max    55,7 ms  errors 0
round 3 servlet-wasm-b          4 conns      39.438 req/s  p50    85,0 µs  p90   108,0 µs  p99    311,0 µs  p99.9   1049,0 µs  max    49,9 ms  errors 0
round 3 servlet-wasm-turn       4 conns      42.211 req/s  p50    91,0 µs  p90    96,0 µs  p99    156,0 µs  p99.9    408,0 µs  max     2,0 ms  errors 0
round 3 servlet-wasm-direct     4 conns      41.180 req/s  p50    94,0 µs  p90    99,0 µs  p99    156,0 µs  p99.9    408,0 µs  max     1,9 ms  errors 0
```

Round 1: the turn costs 35,1 % of contract B's throughput, the turn and one suspension 21,3 %; p50 1416, 1841 and 1637 µs.
Round 2: 17,2 % and 20,7 %; round 3 (4 connections): -7,0 % and -4,4 %.
