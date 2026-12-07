# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core

Java 25.0.4.1, Undertow 2.4.3.Final, 28 processors, Windows 11; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads. The budget is judged on the first round, as in S0 (15.2).

```
round 1 scala-ee-http    64 conns     298.238 req/s  p50   202,0 µs  p90   345,0 µs  p99    570,0 µs  p99.9    861,0 µs  max     4,4 ms  errors 0
round 1 undertow-core    64 conns      45.860 req/s  p50    20,0 µs  p90    22,0 µs  p99     39,0 µs  p99.9     88,0 µs  max     2,3 ms  errors 63
round 2 scala-ee-http    64 conns     293.679 req/s  p50   201,0 µs  p90   339,0 µs  p99    553,0 µs  p99.9    855,0 µs  max   422,1 ms  errors 0
round 2 undertow-core    64 conns     410.548 req/s  p50    84,0 µs  p90   297,0 µs  p99   1052,0 µs  p99.9   2802,0 µs  max   212,7 ms  errors 0
round 3 scala-ee-http     4 conns     126.979 req/s  p50    30,0 µs  p90    39,0 µs  p99     52,0 µs  p99.9     97,0 µs  max     2,2 ms  errors 0
round 3 undertow-core     4 conns     159.387 req/s  p50    24,0 µs  p90    26,0 µs  p99     38,0 µs  p99.9     75,0 µs  max     2,0 ms  errors 0
```

Round 1: 6,50 of Undertow's core throughput; p99 570 µs against 39 µs.
