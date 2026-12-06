# S2: B-S1's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on the JVM's engine against Undertow's servlet module

Java 25.0.4.1, Undertow 2.4.3.Final with undertow-servlet (io.undertow.ee) 2.0.2.Final, 28 processors, Windows 11; servers and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections. The budget is judged on the first round, as in S0 and S1 (15.2).

```
round 1 scala-ee-servlet    64 conns     283.161 req/s  p50   211,0 µs  p90   366,0 µs  p99    651,0 µs  p99.9   1097,0 µs  max    36,3 ms  errors 0
round 1 undertow-servlet    64 conns     297.278 req/s  p50    91,0 µs  p90   479,0 µs  p99   1916,0 µs  p99.9   3753,0 µs  max    25,4 ms  errors 0
round 2 scala-ee-servlet    64 conns     282.770 req/s  p50   210,0 µs  p90   379,0 µs  p99    666,0 µs  p99.9   1005,0 µs  max     4,5 ms  errors 0
round 2 undertow-servlet    64 conns     298.212 req/s  p50    89,0 µs  p90   462,0 µs  p99   1988,0 µs  p99.9   3957,0 µs  max   108,5 ms  errors 0
round 3 scala-ee-servlet     4 conns     119.377 req/s  p50    31,0 µs  p90    42,0 µs  p99     61,0 µs  p99.9    113,0 µs  max     3,1 ms  errors 0
round 3 undertow-servlet     4 conns     118.856 req/s  p50    30,0 µs  p90    45,0 µs  p99     68,0 µs  p99.9    115,0 µs  max     2,6 ms  errors 0
```

Round 1: 0,95 of Undertow's servlet path; p99 651 µs against 1916 µs.
