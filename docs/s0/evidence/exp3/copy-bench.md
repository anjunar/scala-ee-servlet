# S0 experiment 3: B-S3, copying bodies between JavaScript buffers and Scala arrays

v26.4.0, Bytes.toScala (Int8Array.toArray) and Bytes.toJS (toTypedArray), fullLinkJS, after a warm-up.

JavaScript backend:
```
copy      1024 bytes: JavaScript to Scala        0.4 µs (    2622 MB/s), Scala to JavaScript        0.4 µs (    2783 MB/s) [461373440]
copy    102400 bytes: JavaScript to Scala       33.2 µs (    2944 MB/s), Scala to JavaScript       34.7 µs (    2818 MB/s) [461209600]
copy  10485760 bytes: JavaScript to Scala     1340.2 µs (    7462 MB/s), Scala to JavaScript     1389.4 µs (    7197 MB/s) [461373440]
```

WebAssembly backend:
```
copy      1024 bytes: JavaScript to Scala        3.7 µs (     265 MB/s), Scala to JavaScript        4.3 µs (     229 MB/s) [461373440]
copy    102400 bytes: JavaScript to Scala      359.2 µs (     272 MB/s), Scala to JavaScript      396.0 µs (     247 MB/s) [461209600]
copy  10485760 bytes: JavaScript to Scala    36187.2 µs (     276 MB/s), Scala to JavaScript    37862.1 µs (     264 MB/s) [461373440]
```
