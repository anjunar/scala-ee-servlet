# S6: B-S6, 10000 idle kept-alive connections on the JVM

Java 25.0.4.1, Undertow 2.4.3.Final, Windows 11; each server in a JVM of its own (-Xms1g -Xmx1g), the client in a third. Each connection sends one `GET /hello`, reads its answer and stays open. Heap: used after two collections, reported by the server; working set: Windows'.

```
scala-ee-http  opened 10000 of 10000 in 1017 ms, 0 failed; before: heap=3611672 threads=0 ws=145488 KiB; after: heap=44799432 threads=0 ws=576564 KiB
scala-ee-http  per connection: heap 4,0 KiB, working set 43,1 KiB; 1000 of 1000 probed connections answered again
undertow-core  opened 10000 of 10000 in 2033 ms, 0 failed; before: heap=5567464 threads=31 ws=201944 KiB; after: heap=26062360 threads=31 ws=222740 KiB
undertow-core  per connection: heap 2,0 KiB, working set 2,1 KiB; 1000 of 1000 probed connections answered again
```
