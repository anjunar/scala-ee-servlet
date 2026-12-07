# S6: B-S6 before the fix, 10000 idle kept-alive connections on the JVM

The first run of `idleBenchCheck`, before idle connections gave up their buffers (`docs/s6/report.md` 5). Same setup as `b-s6.md`.

```
scala-ee-http  opened 10000 of 10000 in 1127 ms, 0 failed; before: heap=3626680 threads=0 ws=145124 KiB; after: heap=366206344 threads=0 ws=816964 KiB
scala-ee-http  per connection: heap 35,4 KiB, working set 67,2 KiB; 1000 of 1000 probed connections answered again
undertow-core  opened 10000 of 10000 in 2272 ms, 0 failed; before: heap=5566896 threads=31 ws=205004 KiB; after: heap=26054872 threads=31 ws=225448 KiB
undertow-core  per connection: heap 2,0 KiB, working set 2,0 KiB; 1000 of 1000 probed connections answered again
```
