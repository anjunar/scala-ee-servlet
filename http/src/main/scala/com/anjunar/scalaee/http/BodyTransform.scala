package com.anjunar.scalaee.http

/** A transformation of the response body (docs/ARCHITECTURE.md 5.4), set with `exchange.setResponseTransform`: what
  * Undertow does with a conduit wrapper, here three calls. `begin` runs at the commit, after the commit listeners,
  * while the headers can still change, and says whether the transformation applies; if it does, the response is
  * chunked, every part of the body passes through `part`, and `end` gives the bytes that end it.
  */
trait BodyTransform:
  def begin(exchange: HttpServerExchange, contentLength: Option[Long]): Boolean
  def part(bytes: Array[Byte]): Array[Byte]
  def end(): Array[Byte]
