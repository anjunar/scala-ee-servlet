package com.anjunar.scalaee.http

import com.anjunar.scalaee.http.internal.Ascii

/** The `SameSite` attribute (RFC 6265bis 4.1.2.7). */
enum SameSite(val text: String):
  case Strict extends SameSite("Strict")
  case Lax    extends SameSite("Lax")
  case None   extends SameSite("None")

/** A cookie, immutable, with the attributes of RFC 6265 and its successors, and a list for attributes not known yet, as
  * Servlet 6.0 added (docs/ARCHITECTURE.md 5.2, K24). Rendering and parsing are the core's own code, identical on every
  * platform.
  */
final case class Cookie(
    name: String,
    value: String,
    path: Option[String] = scala.None,
    domain: Option[String] = scala.None,
    maxAge: Option[Long] = scala.None,
    /** Milliseconds since the epoch; rendered as an HTTP date. */
    expires: Option[Long] = scala.None,
    secure: Boolean = false,
    httpOnly: Boolean = false,
    sameSite: Option[SameSite] = scala.None,
    partitioned: Boolean = false,
    attributes: Seq[(String, String)] = Nil
):
  def withPath(p: String): Cookie            = copy(path = Some(p))
  def withDomain(d: String): Cookie          = copy(domain = Some(d))
  def withMaxAge(seconds: Long): Cookie      = copy(maxAge = Some(seconds))
  def withSecure(s: Boolean): Cookie         = copy(secure = s)
  def withHttpOnly(h: Boolean): Cookie       = copy(httpOnly = h)
  def withSameSite(s: SameSite): Cookie      = copy(sameSite = Some(s))
  def withPartitioned(p: Boolean): Cookie    = copy(partitioned = p)
  def withAttribute(n: String, v: String): Cookie = copy(attributes = attributes.filterNot(_._1 == n) :+ (n -> v))

  /** The value of a `Set-Cookie` header. Throws for a name, value or attribute that cannot be written safely. */
  def render: String =
    Cookie.checkName(name)
    Cookie.checkValue(value)
    val b = new java.lang.StringBuilder(64)
    b.append(name).append('=').append(value)
    path.foreach(p => b.append("; Path=").append(Cookie.checkAttribute("Path", p)))
    domain.foreach(d => b.append("; Domain=").append(Cookie.checkAttribute("Domain", d)))
    maxAge.foreach(a => b.append("; Max-Age=").append(a))
    expires.foreach(e => b.append("; Expires=").append(HttpDate.format(e)))
    if secure then b.append("; Secure")
    if httpOnly then b.append("; HttpOnly")
    sameSite.foreach(s => b.append("; SameSite=").append(s.text))
    if partitioned then b.append("; Partitioned")
    attributes.foreach { (k, v) =>
      Cookie.checkName(k)
      b.append("; ").append(k)
      if v.nonEmpty then b.append('=').append(Cookie.checkAttribute(k, v))
    }
    b.toString

object Cookie:
  private def isCookieOctet(c: Char): Boolean =
    c == 0x21 || (c >= 0x23 && c <= 0x2b) || (c >= 0x2d && c <= 0x3a) || (c >= 0x3c && c <= 0x5b) || (c >= 0x5d && c <= 0x7e)

  private def checkName(n: String): Unit =
    if !Ascii.isToken(n) then throw new IllegalArgumentException(s"illegal cookie name '$n'")

  /** RFC 6265 4.1.1: cookie-octets, optionally in double quotes. */
  private def checkValue(v: String): Unit =
    val inner = if v.length >= 2 && v.startsWith("\"") && v.endsWith("\"") then v.substring(1, v.length - 1) else v
    if !inner.forall(isCookieOctet) then throw new IllegalArgumentException(s"illegal character in the cookie value '$v'")

  private def checkAttribute(name: String, v: String): String =
    if v.exists(c => c < 0x20 || c == 0x7f || c == ';') then
      throw new IllegalArgumentException(s"illegal character in the cookie attribute $name")
    v

  /** The `Cookie` request header, `a=b; c="d"`: pairs in order, quotes removed, pairs without `=` or with an illegal
    * name dropped (RFC 6265 5.4 is lenient on the server's side; nothing here throws on what a client sends).
    */
  def parseHeader(header: String): Seq[(String, String)] =
    val out = Seq.newBuilder[(String, String)]
    for part <- header.split(';') do
      val p = Ascii.trimOws(part)
      val i = p.indexOf('=')
      if i > 0 then
        val n = Ascii.trimOws(p.substring(0, i))
        var v = Ascii.trimOws(p.substring(i + 1))
        if v.length >= 2 && v.startsWith("\"") && v.endsWith("\"") then v = v.substring(1, v.length - 1)
        if Ascii.isToken(n) then out += n -> v
    out.result()

  /** Every cookie of a request's `Cookie` headers, in order; the first wins for a repeated name in `requestCookies`. */
  def parseHeaders(values: Seq[String]): Seq[(String, String)] = values.flatMap(parseHeader)
