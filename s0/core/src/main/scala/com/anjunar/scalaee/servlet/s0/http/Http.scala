package com.anjunar.scalaee.servlet.s0.http

import scala.collection.mutable

/** S0's HTTP core (ARCHITECTURE.md 5): throwaway code that shows the shape of 5.1 to 5.3 on every platform. */

/** ASCII-only case folding: `String.toLowerCase` without a `Locale` depends on the JVM's default locale, and `Locale`
  * does not link on Scala.js without a further library (11.1).
  */
object Ascii:
  def lower(s: String): String =
    var i = 0
    while i < s.length && !(s.charAt(i) >= 'A' && s.charAt(i) <= 'Z') do i += 1
    if i == s.length then s
    else
      val b = new java.lang.StringBuilder(s.length)
      var j = 0
      while j < s.length do
        val c = s.charAt(j)
        b.append(if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)
        j += 1
      b.toString

  def isToken(s: String): Boolean =
    s.nonEmpty && s.forall(c => c > 32 && c < 127 && "()<>@,;:\\\"/[]?={} \t".indexOf(c) < 0)

/** 5.2: names without case, insertion order, names written as first given; values checked when set. */
final class HeaderMap:
  private val entries = mutable.LinkedHashMap.empty[String, (String, mutable.ArrayBuffer[String])]
  private var frozenBy: Option[String] = None

  /** After the response has started, every change throws (5.1 rule 3, this design's rule; Undertow drops it, K15). */
  def freeze(reason: String): Unit = frozenBy = Some(reason)
  def isFrozen: Boolean             = frozenBy.isDefined

  private def check(name: String, value: String): Unit =
    frozenBy.foreach(r => throw new IllegalStateException(s"header '$name' changed after $r"))
    if !Ascii.isToken(name) then throw new IllegalArgumentException(s"illegal header name '$name'")
    if value.exists(c => c == '\r' || c == '\n' || c == '\u0000') then
      throw new IllegalArgumentException(s"illegal character in the value of header '$name'")

  def get(name: String): Option[String]   = entries.get(Ascii.lower(name)).flatMap(_._2.headOption)
  def getAll(name: String): Seq[String]   = entries.get(Ascii.lower(name)).fold(Seq.empty[String])(_._2.toSeq)
  def contains(name: String): Boolean     = entries.contains(Ascii.lower(name))
  def names: Seq[String]                  = entries.valuesIterator.map(_._1).toSeq
  def toSeq: Seq[(String, String)]        = entries.valuesIterator.flatMap((n, vs) => vs.map(n -> _)).toSeq
  def size: Int                           = entries.size

  def put(name: String, value: String): Unit =
    check(name, value)
    entries.update(Ascii.lower(name), (entries.get(Ascii.lower(name)).fold(name)(_._1), mutable.ArrayBuffer(value)))

  def add(name: String, value: String): Unit =
    check(name, value)
    entries.get(Ascii.lower(name)) match
      case Some((_, vs)) => vs += value
      case None          => entries.update(Ascii.lower(name), (name, mutable.ArrayBuffer(value)))

  def remove(name: String): Unit =
    frozenBy.foreach(r => throw new IllegalStateException(s"header '$name' removed after $r"))
    entries.remove(Ascii.lower(name))

/** 5.2: an immutable value with the attributes of RFC 6265bis, and a map for attributes not known yet. */
final case class Cookie(
    name: String,
    value: String,
    path: Option[String] = None,
    domain: Option[String] = None,
    maxAge: Option[Int] = None,
    secure: Boolean = false,
    httpOnly: Boolean = false,
    sameSite: Option[String] = None,
    partitioned: Boolean = false,
    attributes: Seq[(String, String)] = Nil
):
  def render: String =
    val b = new java.lang.StringBuilder
    b.append(name).append('=').append(value)
    path.foreach(p => b.append("; Path=").append(p))
    domain.foreach(d => b.append("; Domain=").append(d))
    maxAge.foreach(a => b.append("; Max-Age=").append(a))
    if secure then b.append("; Secure")
    if httpOnly then b.append("; HttpOnly")
    sameSite.foreach(s => b.append("; SameSite=").append(s))
    if partitioned then b.append("; Partitioned")
    attributes.foreach((k, v) => b.append("; ").append(k).append(if v.isEmpty then "" else "=" + v))
    b.toString

object Cookie:
  /** The `Cookie` request header: `a=b; c=d`. Pairs without `=` are ignored. */
  def parseHeader(header: String): Seq[(String, String)] =
    header.split(';').toSeq.map(_.trim).filter(_.contains('=')).map { p =>
      val i = p.indexOf('=')
      p.substring(0, i).trim -> p.substring(i + 1).trim.stripPrefix("\"").stripSuffix("\"")
    }

final class AttachmentKey[T](val name: String):
  override def toString: String = s"AttachmentKey($name)"

object StatusCodes:
  def reason(code: Int): String = code match
    case 100 => "Continue"
    case 101 => "Switching Protocols"
    case 200 => "OK"
    case 201 => "Created"
    case 202 => "Accepted"
    case 204 => "No Content"
    case 301 => "Moved Permanently"
    case 302 => "Found"
    case 303 => "See Other"
    case 304 => "Not Modified"
    case 307 => "Temporary Redirect"
    case 308 => "Permanent Redirect"
    case 400 => "Bad Request"
    case 403 => "Forbidden"
    case 404 => "Not Found"
    case 405 => "Method Not Allowed"
    case 408 => "Request Timeout"
    case 411 => "Length Required"
    case 413 => "Content Too Large"
    case 414 => "URI Too Long"
    case 415 => "Unsupported Media Type"
    case 417 => "Expectation Failed"
    case 431 => "Request Header Fields Too Large"
    case 500 => "Internal Server Error"
    case 501 => "Not Implemented"
    case 503 => "Service Unavailable"
    case 505 => "HTTP Version Not Supported"
    case _   => "Unknown"

/** A request the server refuses with `status`: from an engine's parser or body decoder (400, 414, 431, 501, 505, 417,
  * 408) or from a limit (413). `HttpServerExchange.fail` answers it with its status (5.1 rule 5).
  */
class HttpStatusException(val status: Int, message: String) extends java.io.IOException(message)

/** Thrown by the receiver when the body exceeds `maxEntitySize`; answered with 413 (5.1 rule 5, Undertow's K17). */
final class RequestTooBigException(limit: Long) extends HttpStatusException(413, s"request body exceeds $limit bytes")

/** Percent-decoding of a path or a form value as UTF-8 (Spec 12.1: the request URL is decoded as UTF-8). */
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
        else
          val bytes = c.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8)
          out.write(bytes, 0, bytes.length)
          i += 1
      new String(out.toByteArray, java.nio.charset.StandardCharsets.UTF_8)

  def parseQuery(q: String): Seq[(String, String)] =
    if q.isEmpty then Nil
    else
      q.split('&').toSeq.filter(_.nonEmpty).map { p =>
        val i = p.indexOf('=')
        if i < 0 then decode(p, true) -> "" else decode(p.substring(0, i), true) -> decode(p.substring(i + 1), true)
      }
