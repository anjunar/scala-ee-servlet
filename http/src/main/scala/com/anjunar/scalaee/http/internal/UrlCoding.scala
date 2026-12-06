package com.anjunar.scalaee.http.internal

import java.nio.charset.StandardCharsets.UTF_8

/** Percent-decoding as UTF-8, the core's own so that every platform decodes alike (docs/ARCHITECTURE.md 13, "Text"). */
object UrlCoding:
  def decode(s: String, plusAsSpace: Boolean): String =
    if s.indexOf('%') < 0 && !(plusAsSpace && s.indexOf('+') >= 0) then s
    else
      val out = new java.io.ByteArrayOutputStream(s.length)
      var i   = 0
      while i < s.length do
        val c = s.charAt(i)
        if c == '%' then
          if i + 2 >= s.length then throw new IllegalArgumentException(s"truncated escape in '$s'")
          val h = Character.digit(s.charAt(i + 1), 16)
          val l = Character.digit(s.charAt(i + 2), 16)
          if h < 0 || l < 0 then throw new IllegalArgumentException(s"illegal escape in '$s'")
          out.write(h * 16 + l)
          i += 3
        else if c == '+' && plusAsSpace then
          out.write(' ')
          i += 1
        else if c < 0x80 then
          out.write(c.toInt)
          i += 1
        else
          val end   = if Character.isHighSurrogate(c) && i + 1 < s.length then i + 2 else i + 1
          val bytes = s.substring(i, end).getBytes(UTF_8)
          out.write(bytes, 0, bytes.length)
          i = end
      new String(out.toByteArray, UTF_8)

  /** Percent-encoding of a path segment or a query component as UTF-8: unreserved characters stay (RFC 3986 2.3). */
  def encode(s: String): String =
    val bytes = s.getBytes(UTF_8)
    val b     = new java.lang.StringBuilder(bytes.length)
    var i     = 0
    while i < bytes.length do
      val v = bytes(i) & 0xff
      val c = v.toChar
      if (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || Ascii.isDigit(c) || c == '-' || c == '.' || c == '_' || c == '~'
      then b.append(c)
      else b.append('%').append("0123456789ABCDEF".charAt(v >> 4)).append("0123456789ABCDEF".charAt(v & 15))
      i += 1
    b.toString

  /** `a=b&c=d&c=e`: names and values decoded, `+` as a space, order kept, repeated names collected. */
  def parseQuery(q: String): Seq[(String, String)] =
    if q.isEmpty then Nil
    else
      q.split('&').toSeq.filter(_.nonEmpty).map { p =>
        val i = p.indexOf('=')
        if i < 0 then decode(p, true) -> "" else decode(p.substring(0, i), true) -> decode(p.substring(i + 1), true)
      }
