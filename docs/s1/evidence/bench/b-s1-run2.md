# S1: B-S1, a 13-byte text/plain response over kept-alive connections, the JVM's engine against Undertow's core

Java 25.0.4.1, Undertow 2.4.3.Final, 28 processors, Windows 11; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads. The budget is judged on the first round, as in S0 (15.2).

```
round 1 scala-ee-http    64 conns     134.960 req/s  p50   329,0 µs  p90   655,0 µs  p99   7084,0 µs  p99.9  14469,0 µs  max    45,9 ms  errors 0
round 1 undertow-core    64 conns     180.495 req/s  p50    74,0 µs  p90   290,0 µs  p99   1783,0 µs  p99.9  37846,0 µs  max  1342,9 ms  errors 0
round 2 scala-ee-http    64 conns     139.418 req/s  p50   314,0 µs  p90   618,0 µs  p99   6732,0 µs  p99.9  13835,0 µs  max    37,2 ms  errors 0
round 2 undertow-core    64 conns     181.138 req/s  p50    66,0 µs  p90   226,0 µs  p99    885,0 µs  p99.9  81568,0 µs  max   878,9 ms  errors 0
round 3 scala-ee-http     4 conns      59.648 req/s  p50    65,0 µs  p90    82,0 µs  p99    117,0 µs  p99.9    184,0 µs  max     3,0 ms  errors 0
round 3 undertow-core     4 conns      74.207 req/s  p50    53,0 µs  p90    61,0 µs  p99     80,0 µs  p99.9    145,0 µs  max     3,5 ms  errors 0
```

Round 1: 0,75 of Undertow's core throughput; p99 7084 µs against 1783 µs.
