package com.anjunar.scalaee.http.internal

import scala.collection.mutable

import com.anjunar.scalaee.http.HttpStatusException

/** The request target (RFC 9112 3.2) taken apart, refusing what docs/ARCHITECTURE.md 14 refuses. Shared, so that every
  * engine refuses the same paths: Node's parser leaves them to the core (E-S7).
  *
  * @param rawPath the path as sent, from the origin form or out of the absolute form
  * @param query   the query as sent, without `?`
  * @param path    the path decoded and normalised
  */
final case class RequestTarget(rawPath: String, query: String, path: String)

object RequestTarget:
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)

  /** @param allowEncodedSlash `ServerOptions.AllowEncodedSlash` (XR-RS1 point 5): an encoded `/` is let through and kept
    *                          encoded in the decoded path, with every `%` there written `%25` (Servlet 6.1 3.5.2, step 8)
    */
  def parse(method: String, target: String, allowEncodedSlash: Boolean = false): RequestTarget =
    if target == "*" then
      if method == "OPTIONS" then RequestTarget("*", "", "*") else bad("asterisk form outside OPTIONS")
    else
      val origin =
        if target.startsWith("/") then target
        else
          val l = Ascii.lower(target)
          // RFC 9112 3.2.2: a server MUST accept the absolute form.
          if l.startsWith("http://") || l.startsWith("https://") then
            val rest = target.substring(target.indexOf("//") + 2)
            val at   = rest.indexWhere(c => c == '/' || c == '?')
            if at < 0 then "/" else if rest.charAt(at) == '?' then "/" + rest.substring(at) else rest.substring(at)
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
      val normal = normalise(rawPath)
      RequestTarget(rawPath, query, if slashes then decodeKeepingSlashes(normal) else UrlCoding.decode(normal, plusAsSpace = false))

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

  /** The path decoded segment by segment, a decoded `/` written `%2F` again and every `%` `%25`, so that the decoded
    * path keeps its segments and stays unambiguous (Servlet 6.1 3.5.2, step 8).
    */
  private def decodeKeepingSlashes(normal: String): String =
    normal
      .split("/", -1)
      .map { seg =>
        val d = UrlCoding.decode(seg, plusAsSpace = false)
        if d.indexOf('%') < 0 && d.indexOf('/') < 0 then d else d.replace("%", "%25").replace("/", "%2F")
      }
      .mkString("/")

  /** Dot segments removed (RFC 3986 5.2.4); a path that leaves its root, or a dot segment written encoded, refused. */
  private def normalise(rawPath: String): String =
    if rawPath.indexOf('.') < 0 && !rawPath.contains("%2") then rawPath
    else
      val segments = rawPath.split("/", -1).toSeq.drop(1)
      val out      = mutable.ArrayBuffer.empty[String]
      var dotLast  = false
      var changed  = false
      for seg <- segments do
        val dec = if seg.indexOf('%') >= 0 then UrlCoding.decode(seg, plusAsSpace = false) else seg
        if dec == "." || dec == ".." then
          if seg != dec then bad("encoded dot segment")
          changed = true
          if dec == ".." then
            if out.isEmpty then bad("the path leaves its root")
            out.remove(out.size - 1)
          dotLast = true
        else
          out += seg
          dotLast = false
      if !changed then rawPath
      else "/" + out.mkString("/") + (if dotLast && out.nonEmpty then "/" else "")
