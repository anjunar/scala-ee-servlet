package com.anjunar.scalaee.http

import com.anjunar.scalaee.http.internal.Ascii

/** Dates in HTTP headers (RFC 9110 5.6.7), the core's own formatter: `java.time` needs a further library on Scala.js
  * (docs/ARCHITECTURE.md 5.2). Writes the IMF-fixdate `Sun, 06 Nov 1994 08:49:37 GMT`; reads it and the two obsolete
  * forms a recipient must accept, RFC 850 and asctime.
  */
object HttpDate:
  private val Days   = Array("Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed") // 1970-01-01 was a Thursday
  private val Months = Array("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
  private val LongDays = Array("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
  /** The last date formatted for a response, by second: one formatting a second, as Undertow's `DateUtils` caches it. */
  private final class Cached(val second: Long, val text: String)
  private val cached = new java.util.concurrent.atomic.AtomicReference[Cached](new Cached(Long.MinValue, ""))

  /** `format` for the `Date` of a response, cached by second. */
  def current(epochMillis: Long): String =
    val second = Math.floorDiv(epochMillis, 1000L)
    val c      = cached.get
    if c.second == second then c.text
    else
      val text = format(epochMillis)
      cached.set(new Cached(second, text))
      text

  /** Days since 1970-01-01 of a civil date (Howard Hinnant's algorithm). */
  private def daysFromCivil(y0: Long, m: Int, d: Int): Long =
    val y   = if m <= 2 then y0 - 1 else y0
    val era = (if y >= 0 then y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (if m > 2 then m - 3 else m + 9) + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    era * 146097 + doe - 719468

  /** (year, month 1-12, day) of days since 1970-01-01. */
  private def civilFromDays(z0: Long): (Long, Int, Int) =
    val z   = z0 + 719468
    val era = (if z >= 0 then z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y   = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp  = (5 * doy + 2) / 153
    val d   = (doy - (153 * mp + 2) / 5 + 1).toInt
    val m   = (if mp < 10 then mp + 3 else mp - 9).toInt
    (if m <= 2 then y + 1 else y, m, d)

  private def two(b: java.lang.StringBuilder, n: Int): Unit =
    if n < 10 then b.append('0')
    b.append(n)

  /** The IMF-fixdate of `epochMillis`, truncated to the second. */
  def format(epochMillis: Long): String =
    val seconds = Math.floorDiv(epochMillis, 1000L)
    val days    = Math.floorDiv(seconds, 86400L)
    val secOfDay = (seconds - days * 86400L).toInt
    val (y, m, d) = civilFromDays(days)
    val b = new java.lang.StringBuilder(29)
    b.append(Days(Math.floorMod(days, 7L).toInt)).append(", ")
    two(b, d)
    b.append(' ').append(Months(m - 1)).append(' ')
    val ys = y.toString
    var pad = 4 - ys.length
    while pad > 0 do { b.append('0'); pad -= 1 }
    b.append(ys).append(' ')
    two(b, secOfDay / 3600)
    b.append(':')
    two(b, secOfDay / 60 % 60)
    b.append(':')
    two(b, secOfDay % 60)
    b.append(" GMT")
    b.toString

  /** The time of a request in an access log, Apache's `%t`: `[06/Nov/1994:08:49:37 +0000]`, in UTC, as the core knows
    * no time zones (5.2). For `AccessLogHandler` (1.1).
    */
  private[http] def accessLog(epochMillis: Long): String =
    val seconds  = Math.floorDiv(epochMillis, 1000L)
    val days     = Math.floorDiv(seconds, 86400L)
    val secOfDay = (seconds - days * 86400L).toInt
    val (y, m, d) = civilFromDays(days)
    val b = new java.lang.StringBuilder(28)
    b.append('[')
    two(b, d)
    b.append('/').append(Months(m - 1)).append('/')
    val ys  = y.toString
    var pad = 4 - ys.length
    while pad > 0 do { b.append('0'); pad -= 1 }
    b.append(ys).append(':')
    two(b, secOfDay / 3600)
    b.append(':')
    two(b, secOfDay / 60 % 60)
    b.append(':')
    two(b, secOfDay % 60)
    b.append(" +0000]")
    b.toString

  private def month(s: String): Int = Months.indexOf(s) + 1

  private def num(s: String): Int =
    if s.isEmpty || !s.forall(Ascii.isDigit) then -1 else s.toInt

  private def time(s: String): Int =
    val p = s.split(':')
    if p.length != 3 || p.exists(_.length != 2) then -1
    else
      val h = num(p(0)); val mi = num(p(1)); val se = num(p(2))
      if h < 0 || h > 23 || mi < 0 || mi > 59 || se < 0 || se > 60 then -1 else h * 3600 + mi * 60 + se

  private def millis(y: Int, m: Int, d: Int, t: Int): Option[Long] =
    if y < 0 || m < 1 || m > 12 || d < 1 || d > 31 || t < 0 then scala.None
    else Some((daysFromCivil(y.toLong, m, d) * 86400L + t) * 1000L)

  /** Reads an HTTP date; `None` for anything else, which a recipient treats as no date. */
  def parse(text: String): Option[Long] =
    val s = Ascii.trimOws(text)
    val p = s.split(' ').filter(_.nonEmpty)
    if s.length == 29 && p.length == 6 && p(0).endsWith(",") && Days.contains(p(0).dropRight(1)) && p(5) == "GMT" then
      if p(1).length != 2 || p(3).length != 4 then scala.None
      else millis(num(p(3)), month(p(2)), num(p(1)), time(p(4)))
    else if p.length == 4 && p(0).endsWith(",") && LongDays.contains(p(0).dropRight(1)) && p(3) == "GMT" then
      // RFC 850: Sunday, 06-Nov-94 08:49:37 GMT; a two-digit year more than 50 years ahead is in the past (RFC 9110).
      val dmy = p(1).split('-')
      if dmy.length != 3 || dmy(0).length != 2 || dmy(2).length != 2 then scala.None
      else
        val yy = num(dmy(2))
        val y  = if yy < 0 then -1 else if yy >= 70 then 1900 + yy else 2000 + yy
        millis(y, month(dmy(1)), num(dmy(0)), time(p(2)))
    else if p.length == 5 && Days.contains(p(0)) then
      // asctime: Sun Nov  6 08:49:37 1994
      millis(num(p(4)), month(p(1)), num(p(2)), time(p(3)))
    else scala.None
