# S2: B-S1's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on the JVM's engine against Undertow's servlet module

Java 25.0.4.1, Undertow 2.4.3.Final with undertow-servlet (io.undertow.ee) 2.0.2.Final, 28 processors, Windows 11; servers and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The budget is judged on the first round, as in S0 and S1 (15.2).

```
round 1 scala-ee-servlet    64 conns     285.252 req/s  p50   211,0 µs  p90   365,0 µs  p99    626,0 µs  p99.9    994,0 µs  max     7,0 ms  errors 0
round 1 undertow-servlet    64 conns     311.212 req/s  p50    88,0 µs  p90   482,0 µs  p99   1734,0 µs  p99.9   3327,0 µs  max    63,5 ms  errors 0
round 2 scala-ee-servlet    64 conns     282.556 req/s  p50   214,0 µs  p90   368,0 µs  p99    625,0 µs  p99.9    982,0 µs  max    13,3 ms  errors 0
round 2 undertow-servlet    64 conns     304.704 req/s  p50    92,0 µs  p90   480,0 µs  p99   1776,0 µs  p99.9   3312,0 µs  max    21,4 ms  errors 0
round 3 scala-ee-servlet     4 conns     113.283 req/s  p50    33,0 µs  p90    45,0 µs  p99     68,0 µs  p99.9    108,0 µs  max     3,2 ms  errors 0
round 3 undertow-servlet     4 conns     124.648 req/s  p50    29,0 µs  p90    43,0 µs  p99     62,0 µs  p99.9    108,0 µs  max     2,8 ms  errors 0
```

Round 1: 0,92 of Undertow's servlet path; p99 626 µs against 1734 µs.
