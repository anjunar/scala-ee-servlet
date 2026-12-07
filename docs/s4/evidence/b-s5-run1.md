# S4: B-S5, the servlet path on Node.js linked to WebAssembly with JSPI: contract B against direct style

Node.js v26.4.0, 28 processors, Windows 11; load from a JVM on the same machine; warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; one program linked with fullLinkJS. A 13-byte text/plain servlet response over kept-alive connections. `servlet-wasm-b` is contract B without a turn of its own; `servlet-wasm-turn` is `ServerOptions.DirectStyle`, a `js.async` turn per request under contract A, never suspending; `servlet-wasm-direct` the same with one suspension per request (an orphan `js.await` on a settled promise, as in S0). The budget is judged on the first round.

```
round 1 servlet-wasm-b         64 conns      42.919 req/s  p50  1465,0 µs  p90  1614,0 µs  p99   1887,0 µs  p99.9   3420,0 µs  max     5,0 ms  errors 0
round 1 servlet-wasm-turn      64 conns      40.374 req/s  p50  1551,0 µs  p90  1702,0 µs  p99   2131,0 µs  p99.9   3339,0 µs  max     6,0 ms  errors 0
round 1 servlet-wasm-direct    64 conns      39.519 req/s  p50  1585,0 µs  p90  1727,0 µs  p99   2099,0 µs  p99.9   3352,0 µs  max     4,0 ms  errors 0
round 2 servlet-wasm-b         64 conns      33.748 req/s  p50  1651,0 µs  p90  2619,0 µs  p99   5407,0 µs  p99.9  10246,0 µs  max    39,0 ms  errors 0
round 2 servlet-wasm-turn      64 conns      34.648 req/s  p50  1624,0 µs  p90  2343,0 µs  p99   5277,0 µs  p99.9   8534,0 µs  max    13,1 ms  errors 0
round 2 servlet-wasm-direct    64 conns      27.024 req/s  p50  1823,0 µs  p90  3709,0 µs  p99   7204,0 µs  p99.9  38116,0 µs  max   125,5 ms  errors 0
round 3 servlet-wasm-b          4 conns      45.471 req/s  p50    85,0 µs  p90    89,0 µs  p99    168,0 µs  p99.9    259,0 µs  max     1,9 ms  errors 0
round 3 servlet-wasm-turn       4 conns      41.914 req/s  p50    92,0 µs  p90    97,0 µs  p99    163,0 µs  p99.9    399,0 µs  max     2,0 ms  errors 0
round 3 servlet-wasm-direct     4 conns      41.439 req/s  p50    93,0 µs  p90    98,0 µs  p99    162,0 µs  p99.9    400,0 µs  max     2,8 ms  errors 0
```

Round 1: the turn costs 5,9 % of contract B's throughput, the turn and one suspension 7,9 %; p50 1465, 1551 and 1585 µs.
Round 2: -2,7 % and 19,9 %; round 3 (4 connections): 7,8 % and 8,9 %.
