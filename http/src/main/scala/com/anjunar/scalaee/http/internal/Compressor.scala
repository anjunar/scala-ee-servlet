package com.anjunar.scalaee.http.internal

/** A gzip stream (RFC 1952) for `EncodingHandler` (5.4), from the platform's deflater: `part` returns what can be sent
  * after `bytes`, flushed so that a streamed response reaches the client part by part, `end` what ends the stream. The
  * bytes differ by platform; what they decompress to does not.
  */
private[http] trait Compressor:
  def part(bytes: Array[Byte]): Array[Byte]
  def end(): Array[Byte]
