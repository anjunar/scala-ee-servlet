# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core

Java 25.0.4.1, Undertow 2.4.3.Final, 28 processors, Windows 11; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads. The budget is judged on the first round, as in S0 (15.2).

```
round 1 scala-ee-http    64 conns     294.018 req/s  p50   203,0 µs  p90   355,0 µs  p99    609,0 µs  p99.9    954,0 µs  max    35,3 ms  errors 0
round 1 undertow-core    64 conns     406.282 req/s  p50    91,0 µs  p90   318,0 µs  p99    909,0 µs  p99.9   2189,0 µs  max    41,6 ms  errors 0
round 2 scala-ee-http    64 conns     295.209 req/s  p50   204,0 µs  p90   353,0 µs  p99    589,0 µs  p99.9    890,0 µs  max     6,4 ms  errors 0
round 2 undertow-core    64 conns     399.941 req/s  p50    83,0 µs  p90   340,0 µs  p99    951,0 µs  p99.9   2367,0 µs  max    27,6 ms  errors 0
round 3 scala-ee-http     4 conns     120.470 req/s  p50    31,0 µs  p90    42,0 µs  p99     60,0 µs  p99.9    103,0 µs  max     2,9 ms  errors 0
round 3 undertow-core     4 conns     155.065 req/s  p50    25,0 µs  p90    27,0 µs  p99     42,0 µs  p99.9     83,0 µs  max     2,1 ms  errors 0
```

Round 1: 0,72 of Undertow's core throughput; p99 609 µs against 909 µs.
