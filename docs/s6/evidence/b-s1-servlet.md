# S2: B-S1's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on the JVM's engine against Undertow's servlet module

Java 25.0.4.1, Undertow 2.4.3.Final with undertow-servlet (io.undertow.ee) 2.0.2.Final, 28 processors, Windows 11; servers and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The budget is judged on the first round, as in S0 and S1 (15.2).

```
round 1 scala-ee-servlet    64 conns     300.134 req/s  p50   201,0 µs  p90   347,0 µs  p99    588,0 µs  p99.9    893,0 µs  max     6,2 ms  errors 0
round 1 undertow-servlet    64 conns     316.894 req/s  p50    86,0 µs  p90   455,0 µs  p99   1767,0 µs  p99.9   3447,0 µs  max    93,4 ms  errors 0
round 2 scala-ee-servlet    64 conns     301.136 req/s  p50   203,0 µs  p90   340,0 µs  p99    560,0 µs  p99.9    849,0 µs  max     4,3 ms  errors 0
round 2 undertow-servlet    64 conns     322.150 req/s  p50    85,0 µs  p90   422,0 µs  p99   1869,0 µs  p99.9   3906,0 µs  max   144,0 ms  errors 0
round 3 scala-ee-servlet     4 conns     125.556 req/s  p50    30,0 µs  p90    39,0 µs  p99     53,0 µs  p99.9     88,0 µs  max     1,8 ms  errors 0
round 3 undertow-servlet     4 conns     132.396 req/s  p50    28,0 µs  p90    40,0 µs  p99     53,0 µs  p99.9     86,0 µs  max     2,0 ms  errors 0
```

Round 1: 0,95 of Undertow's servlet path; p99 588 µs against 1767 µs.
