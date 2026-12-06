package com.anjunar.scalaee.http.tests

/** The test programs of `scala-ee-http`, one entry point for every platform (a Scala.js program has one main):
  *
  *   - no argument: the conformance program (docs/ARCHITECTURE.md 18.3) on the in-memory engine;
  *   - `wire-server`: the wire server on the platform's engine, for `wireCheck`;
  *   - `wire-client <port>`: the wire tests and the corpus against a running wire server (JVM);
  *   - `bench-server`: the benchmark server on the platform's engine (B-S1, B-S3).
  */
object Main:
  def main(args: Array[String]): Unit =
    Args.of(args) match
      case Seq()                     => ConformanceProgram.run()
      case Seq("wire-server")        => WireServer.run(bench = false)
      case Seq("bench-server")       => WireServer.run(bench = true)
      case Seq("wire-client", port)  => PlatformTests.wireClient(port.toInt)
      case other                     => throw new IllegalArgumentException(s"unknown arguments ${other.mkString(" ")}")
