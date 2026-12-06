# S0 experiment 2: B-S1, a 13-byte text/plain response over kept-alive connections

Java 25.0.4.1, 28 processors, Windows; server and load generator are separate JVMs on the same machine (-Xms1g -Xmx1g each); warm-up 8 s, measured 12 s; rounds with 64, 64, 4 connections; the load generator's threads are platform threads.

```
round 1 s0-core                          64 conns     301.644 req/s  p50   201,0 µs  p90   348,0 µs  p99    603,0 µs  p99.9    954,0 µs  max    10,0 ms  errors 0
round 1 undertow-core                    64 conns     409.197 req/s  p50    75,0 µs  p90   346,0 µs  p99   1160,0 µs  p99.9   2755,0 µs  max   105,0 ms  errors 0
round 1 s0-servlet                       64 conns     294.839 req/s  p50   204,0 µs  p90   356,0 µs  p99    640,0 µs  p99.9   1134,0 µs  max    14,7 ms  errors 0
round 1 undertow-servlet                 64 conns     307.404 req/s  p50    90,0 µs  p90   445,0 µs  p99   1780,0 µs  p99.9   3779,0 µs  max   220,1 ms  errors 0
round 1 s0-servlet-on-jdk-httpserver     64 conns     148.527 req/s  p50   335,0 µs  p90   789,0 µs  p99   1963,0 µs  p99.9   3250,0 µs  max    51,5 ms  errors 0
round 1 jdk-httpserver                   64 conns      97.417 req/s  p50   569,0 µs  p90  1043,0 µs  p99   2197,0 µs  p99.9   3798,0 µs  max    17,9 ms  errors 0
round 2 s0-core                          64 conns     141.305 req/s  p50   296,0 µs  p90   551,0 µs  p99   2646,0 µs  p99.9  20804,0 µs  max    90,4 ms  errors 0
round 2 undertow-core                    64 conns     176.418 req/s  p50    64,0 µs  p90   187,0 µs  p99   1673,0 µs  p99.9  64813,0 µs  max   418,8 ms  errors 0
round 2 s0-servlet                       64 conns     132.817 req/s  p50   285,0 µs  p90   555,0 µs  p99   2545,0 µs  p99.9  26494,0 µs  max    90,7 ms  errors 0
round 2 undertow-servlet                 64 conns     118.156 req/s  p50    78,0 µs  p90   167,0 µs  p99   1564,0 µs  p99.9 133766,0 µs  max   724,3 ms  errors 0
round 2 s0-servlet-on-jdk-httpserver     64 conns      95.253 req/s  p50   580,0 µs  p90  1068,0 µs  p99   2230,0 µs  p99.9   3513,0 µs  max    18,7 ms  errors 0
round 2 jdk-httpserver                   64 conns      99.199 req/s  p50   563,0 µs  p90  1011,0 µs  p99   2166,0 µs  p99.9   3243,0 µs  max    13,7 ms  errors 0
round 3 s0-core                           4 conns      52.949 req/s  p50    70,0 µs  p90    99,0 µs  p99    160,0 µs  p99.9    423,0 µs  max     9,7 ms  errors 0
round 3 undertow-core                     4 conns      68.624 req/s  p50    55,0 µs  p90    69,0 µs  p99    105,0 µs  p99.9    234,0 µs  max     7,3 ms  errors 0
round 3 s0-servlet                        4 conns      51.159 req/s  p50    75,0 µs  p90    98,0 µs  p99    138,0 µs  p99.9    242,0 µs  max    11,3 ms  errors 0
round 3 undertow-servlet                  4 conns      53.597 req/s  p50    71,0 µs  p90    93,0 µs  p99    123,0 µs  p99.9    201,0 µs  max    10,8 ms  errors 0
round 3 s0-servlet-on-jdk-httpserver      4 conns      42.570 req/s  p50    88,0 µs  p90   126,0 µs  p99    185,0 µs  p99.9    282,0 µs  max     6,3 ms  errors 0
round 3 jdk-httpserver                    4 conns      43.558 req/s  p50    87,0 µs  p90   121,0 µs  p99    178,0 µs  p99.9    273,0 µs  max     5,5 ms  errors 0
```
