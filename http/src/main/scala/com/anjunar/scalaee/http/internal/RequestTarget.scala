package com.anjunar.scalaee.http.internal

import scala.collection.mutable

import com.anjunar.scalaee.http.HttpStatusException

/** The request target (RFC 9112 3.2) taken apart, refusing what docs/ARCHITECTURE.md 14 refuses. Shared, so that every
  * engine refuses the same paths: Node's parser leaves them to the core (E-S7).
  *
  * @param rawPath the path as sent, from the origin form or out of the absolute form
  * @param query   the query as sent, without `?`
  * @param path    the path decoded and normalised as Servlet 6.1 3.5.2 does: path parameters removed, dot segments
  *                removed, empty segments other than the last removed
  */
final case class RequestTarget(rawPath: String, query: String, path: String)

object RequestTarget:
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)

  /** @param host              the request's `Host` field: an absolute-form target's authority must be the same (RFC 9112
    *                          3.2.2; the parser review's F-6)
    * @param allowEncodedSlash `ServerOptions.AllowEncodedSlash` (XR-RS1 point 5): an encoded `/` is let through and kept
    *                          encoded in the decoded path, with every `%` there written `%25` (Servlet 6.1 3.5.2, step 8)
    */
  def parse(method: String, target: String, host: Option[String], allowEncodedSlash: Boolean): RequestTarget =
    if target == "*" then
      if method == "OPTIONS" then RequestTarget("*", "", "*") else bad("asterisk form outside OPTIONS")
    else
      val origin =
        if target.startsWith("/") then target
        else
          val l = Ascii.lower(target)
          // RFC 9112 3.2.2: a server MUST accept the absolute form.
          if l.startsWith("http://") || l.startsWith("https://") then
            val rest      = target.substring(target.indexOf("//") + 2)
            val at        = rest.indexWhere(c => c == '/' || c == '?' || c == '#')
            val authority = if at < 0 then rest else rest.substring(0, at)
            checkAuthority(authority, host)
            if at < 0 then "/" else if rest.charAt(at) != '/' then "/" + rest.substring(at) else rest.substring(at)
          else bad("request target in neither origin nor absolute form")
      if origin.indexOf('#') >= 0 then bad("fragment in the request target")
      var i = 0
      while i < origin.length do
        val c = origin.charAt(i)
        if c <= 0x20 || c >= 0x7f then bad("illegal character in the request target")
        i += 1
      val q       = origin.indexOf('?')
      val rawPath = if q < 0 then origin else origin.substring(0, q)
      val query   = if q < 0 then "" else origin.substring(q + 1)
      if rawPath.indexOf('\\') >= 0 then bad("backslash in the path")
      val slashes = escapes(rawPath, path = true, allowEncodedSlash)
      escapes(query, path = false, allowEncodedSlash)
      RequestTarget(rawPath, query, decodePath(rawPath, slashes))

  /** RFC 9112 3.2.2: with a target in absolute form the origin server uses the target's authority, not `Host`. This one
    * requires both to name the same host, as Undertow does, so that nothing behind it can read them differently: an
    * empty authority, user info, or another host or port than `Host`'s is refused (F-6).
    */
  private def checkAuthority(authority: String, host: Option[String]): Unit =
    if authority.isEmpty then bad("empty authority in an absolute-form target")
    if authority.indexOf('@') >= 0 then bad("user info in an absolute-form target")
    if !authority.forall(HeadChecks.isHostChar) then bad("malformed authority in an absolute-form target")
    host match
      case Some(h) if Ascii.equalsIgnoreCase(h, authority) => ()
      case _ => bad("the authority of an absolute-form target differs from Host")

  private def hex(c: Char): Int = Character.digit(c, 16)

  /** Checks the escapes of `s`; true if a path holds an encoded slash that `allowEncodedSlash` lets through. */
  private def escapes(s: String, path: Boolean, allowEncodedSlash: Boolean): Boolean =
    var slash = false
    var i     = s.indexOf('%')
    while i >= 0 do
      if i + 2 >= s.length || hex(s.charAt(i + 1)) < 0 || hex(s.charAt(i + 2)) < 0 then bad("malformed percent escape")
      val b = hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2))
      if b == 0 then bad("encoded NUL")
      if path && b == '\\' then bad("encoded slash or backslash in the path")
      if path && b == '/' then
        if allowEncodedSlash then slash = true else bad("encoded slash or backslash in the path")
      i = s.indexOf('%', i + 3)
    slash

  /** The decoded path (Servlet 6.1 3.5.2, the parser review's F-2, F-4 and F-7), segment by segment:
    *
    *  - path parameters, from the first `;` of a segment as sent, are removed (step 4); a dot segment or an empty
    *    segment with parameters is refused (step 10);
    *  - a segment is decoded as UTF-8; malformed UTF-8 or a control character, encoded or not, is refused (step 10);
    *  - dot segments are removed (step 7, RFC 3986 5.2.4); one written encoded is refused, and so is a path that leaves
    *    its root;
    *  - a `..` that would remove an empty segment is refused (step 10 for a container that keeps them), so that a layer
    *    that merges slashes before it removes dot segments and one that does not cannot read the path differently;
    *  - empty segments other than the last are removed (step 6): `//a//b/` is `/a/b/`.
    *
    * With `keepSlashes` a decoded `/` is written `%2F` again and every `%` `%25`, so that the decoded path keeps its
    * segments and stays unambiguous (step 8).
    */
  private def decodePath(rawPath: String, keepSlashes: Boolean): String =
    if rawPath.indexOf('%') < 0 && rawPath.indexOf(';') < 0 && rawPath.indexOf('.') < 0 && rawPath.indexOf("//") < 0 then
      rawPath
    else
      val raw     = rawPath.split("/", -1)
      val out     = mutable.ArrayBuffer.empty[String]
      var dotLast = false
      var i       = 1
      while i < raw.length do
        val seg    = raw(i)
        val semi   = seg.indexOf(';')
        val name   = if semi < 0 then seg else seg.substring(0, semi)
        val params = semi >= 0
        val dec    = decodeSegment(name, keepSlashes)
        if dec == "." || dec == ".." then
          if name != dec then bad("encoded dot segment")
          if params then bad("dot segment with path parameters")
          if dec == ".." then
            if out.isEmpty then bad("the path leaves its root")
            if out.last.isEmpty then bad("a dot segment that removes an empty segment")
            out.remove(out.size - 1)
          dotLast = true
        else
          if dec.isEmpty && params then bad("empty segment with path parameters")
          out += dec
          dotLast = false
        i += 1
      val b    = new java.lang.StringBuilder(rawPath.length)
      val last = out.size - 1
      var j    = 0
      while j <= last do
        val s = out(j)
        if s.nonEmpty || j == last then b.append('/').append(s)
        j += 1
      if b.length == 0 then "/"
      else
        if dotLast && b.charAt(b.length - 1) != '/' then b.append('/')
        b.toString

  /** One segment decoded: strict UTF-8, no control character (C0, DEL, C1). */
  private def decodeSegment(name: String, keepSlashes: Boolean): String =
    if name.indexOf('%') < 0 then name // the target's characters were checked: printable ASCII
    else
      val bytes = new Array[Byte](name.length)
      var n     = 0
      var i     = 0
      while i < name.length do
        val c = name.charAt(i)
        if c == '%' then
          bytes(n) = (hex(name.charAt(i + 1)) * 16 + hex(name.charAt(i + 2))).toByte
          i += 3
        else
          bytes(n) = c.toByte
          i += 1
        n += 1
      if !Utf8.valid(bytes, n) then bad("malformed UTF-8 in the path")
      val d = new String(bytes, 0, n, java.nio.charset.StandardCharsets.UTF_8)
      var k = 0
      while k < d.length do
        val c = d.charAt(k)
        if c < 0x20 || (c >= 0x7f && c <= 0x9f) then bad("control character in the path")
        k += 1
      if keepSlashes && (d.indexOf('%') >= 0 || d.indexOf('/') >= 0) then d.replace("%", "%25").replace("/", "%2F")
      else d

/** Strict UTF-8 (RFC 3629): no overlong form, no surrogate, nothing above U+10FFFF, no sequence cut short. */
private[internal] object Utf8:
  def valid(b: Array[Byte], n: Int): Boolean =
    var i = 0
    while i < n do
      val c = b(i) & 0xff
      if c < 0x80 then i += 1
      else
        val (len, lo, hi) =
          if c >= 0xc2 && c <= 0xdf then (2, 0x80, 0xbf)
          else if c == 0xe0 then (3, 0xa0, 0xbf)
          else if (c >= 0xe1 && c <= 0xec) || c == 0xee || c == 0xef then (3, 0x80, 0xbf)
          else if c == 0xed then (3, 0x80, 0x9f)
          else if c == 0xf0 then (4, 0x90, 0xbf)
          else if c >= 0xf1 && c <= 0xf3 then (4, 0x80, 0xbf)
          else if c == 0xf4 then (4, 0x80, 0x8f)
          else return false
        if i + len > n then return false
        val second = b(i + 1) & 0xff
        if second < lo || second > hi then return false
        var k = 2
        while k < len do
          val x = b(i + k) & 0xff
          if x < 0x80 || x > 0xbf then return false
          k += 1
        i += len
    true
