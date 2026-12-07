# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core

Java 25.0.4.1, Undertow 2.4.3.Final, 28 processors, Windows 11; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads. The budget is judged on the first round, as in S0 (15.2).

```
round 1 scala-ee-http    64 conns     294.452 req/s  p50   202,0 µs  p90   357,0 µs  p99    631,0 µs  p99.9   1073,0 µs  max    23,7 ms  errors 0
round 1 undertow-core    64 conns     405.971 req/s  p50    81,0 µs  p90   293,0 µs  p99   1183,0 µs  p99.9   4064,0 µs  max   101,0 ms  errors 0
round 2 scala-ee-http    64 conns     280.257 req/s  p50   211,0 µs  p90   378,0 µs  p99    725,0 µs  p99.9   1648,0 µs  max   127,6 ms  errors 0
round 2 undertow-core    64 conns     407.909 req/s  p50    91,0 µs  p90   288,0 µs  p99   1042,0 µs  p99.9   3899,0 µs  max    28,5 ms  errors 0
round 3 scala-ee-http     4 conns      90.826 req/s  p50    37,0 µs  p90    68,0 µs  p99    101,0 µs  p99.9    183,0 µs  max    31,2 ms  errors 0
round 3 undertow-core     4 conns     119.962 req/s  p50    27,0 µs  p90    51,0 µs  p99     69,0 µs  p99.9    113,0 µs  max    36,2 ms  errors 0
```

Round 1: 0,73 of Undertow's core throughput; p99 631 µs against 1183 µs.
