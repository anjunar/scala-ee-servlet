# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core

Java 25.0.4.1, Undertow 2.4.3.Final, 28 processors, Windows 11; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads. The budget is judged on the first round, as in S0 (15.2).

```
round 1 scala-ee-http    64 conns     300.582 req/s  p50   201,0 µs  p90   341,0 µs  p99    562,0 µs  p99.9    835,0 µs  max     4,3 ms  errors 0
round 1 undertow-core    64 conns     403.695 req/s  p50    82,0 µs  p90   346,0 µs  p99    944,0 µs  p99.9   2139,0 µs  max    15,8 ms  errors 0
round 2 scala-ee-http    64 conns     301.625 req/s  p50   201,0 µs  p90   341,0 µs  p99    554,0 µs  p99.9    814,0 µs  max     4,8 ms  errors 0
round 2 undertow-core    64 conns     398.904 req/s  p50    91,0 µs  p90   337,0 µs  p99    763,0 µs  p99.9   1578,0 µs  max    19,7 ms  errors 0
round 3 scala-ee-http     4 conns     126.465 req/s  p50    30,0 µs  p90    39,0 µs  p99     51,0 µs  p99.9     79,0 µs  max     1,9 ms  errors 0
round 3 undertow-core     4 conns     159.157 req/s  p50    24,0 µs  p90    26,0 µs  p99     39,0 µs  p99.9     69,0 µs  max     1,8 ms  errors 0
```

Round 1: 0,74 of Undertow's core throughput; p99 562 µs against 944 µs.
