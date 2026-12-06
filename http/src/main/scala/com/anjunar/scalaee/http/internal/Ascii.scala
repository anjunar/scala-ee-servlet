package com.anjunar.scalaee.http.internal

/** ASCII-only text helpers. `String.toLowerCase` without a `Locale` depends on the JVM's default locale, and `Locale`
  * does not link on Scala.js without a further library (docs/ARCHITECTURE.md 11.1, 13).
  */
object Ascii:
  def lower(s: String): String =
    var i = 0
    while i < s.length && !isUpper(s.charAt(i)) do i += 1
    if i == s.length then s
    else
      val b = new java.lang.StringBuilder(s.length)
      b.append(s, 0, i)
      while i < s.length do
        val c = s.charAt(i)
        b.append(if isUpper(c) then (c + 32).toChar else c)
        i += 1
      b.toString

  def equalsIgnoreCase(a: String, b: String): Boolean =
    a.length == b.length && {
      var i  = 0
      var eq = true
      while eq && i < a.length do
        eq = lowerChar(a.charAt(i)) == lowerChar(b.charAt(i))
        i += 1
      eq
    }

  def lowerChar(c: Char): Char = if isUpper(c) then (c + 32).toChar else c
  def isUpper(c: Char): Boolean = c >= 'A' && c <= 'Z'
  def isDigit(c: Char): Boolean = c >= '0' && c <= '9'
  def isHex(c: Char): Boolean   = isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')

  private val Separators = "()<>@,;:\\\"/[]?={} \t"

  /** A token of RFC 9110 5.6.2: visible ASCII without separators. */
  def isToken(s: String): Boolean =
    s.nonEmpty && {
      var i  = 0
      var ok = true
      while ok && i < s.length do
        val c = s.charAt(i)
        ok = c > 32 && c < 127 && Separators.indexOf(c.toInt) < 0
        i += 1
      ok
    }

  /** Trims spaces and horizontal tabs (RFC 9110's OWS), nothing else. */
  def trimOws(s: String): String =
    var a = 0
    var e = s.length
    while a < e && (s.charAt(a) == ' ' || s.charAt(a) == '\t') do a += 1
    while e > a && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t') do e -= 1
    s.substring(a, e)

  /** The elements of a comma-separated header list (RFC 9110 5.6.1), trimmed, empty ones dropped. */
  def list(values: Seq[String]): Seq[String] =
    values.flatMap(_.split(',')).map(trimOws).filter(_.nonEmpty)
