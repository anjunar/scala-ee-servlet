package com.anjunar.scalaee.http.tests

import com.anjunar.scalaee.http.TlsConfiguration

/** The test programs of `scala-ee-http`, one entry point for every platform (a Scala.js program has one main):
  *
  *   - no argument: the conformance program (docs/ARCHITECTURE.md 18.3) on the in-memory engine;
  *   - `wire-server`: the wire server on the platform's engine, for `wireCheck`;
  *   - `wire-client <port>`: the wire tests and the corpus against a running wire server (JVM);
  *   - `wire-server tls <dir>`, `tls-client <port> <dir>`: the same server over TLS with the key material of `<dir>`, and
  *     the TLS check's client (JVM), for `tlsCheck` (S6);
  *   - `fuzz <cases> <seed> <dir>`: the hardening of S6, mutated requests against the JVM's engine (JVM);
  *   - `bench-server`: the benchmark server on the platform's engine (B-S1, B-S3).
  */
object Main:
  def main(args: Array[String]): Unit =
    Args.of(args) match
      case Seq()                     => ConformanceProgram.run()
      case Seq("wire-server")        => WireServer.run(bench = false)
      case Seq("bench-server")       => WireServer.run(bench = true)
      case Seq("wire-server", "tls", dir) =>
        WireServer.run(bench = false, tls = Some(TlsConfiguration.pem(PlatformTests.readText(dir + "/cert.pem"), PlatformTests.readText(dir + "/key.pem"))))
      case Seq("tls-client", port, dir) => PlatformTests.tlsClient(port.toInt, dir)
      case Seq("wire-client", port)  => PlatformTests.wireClient(port.toInt)
      case Seq("fuzz", cases, seed, out) => PlatformTests.fuzz(cases.toInt, seed.toLong, out)
      case other                     => throw new IllegalArgumentException(s"unknown arguments ${other.mkString(" ")}")
