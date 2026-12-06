package com.anjunar.scalaee.servlet.s0.http

import scala.collection.mutable

/** The request target (RFC 9112 3.2) to the origin form the core decodes, refusing what 14 refuses. Shared, so that
  * every engine refuses the same paths: Node's parser leaves them to us (found in experiment 3).
  */
object RequestTarget:
  private def bad(message: String): Nothing = throw new HttpStatusException(400, message)

  def normalise(method: String, target: String): String =
    if target == "*" then
      if method == "OPTIONS" then "*" else bad("asterisk form outside OPTIONS")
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
      val q       = origin.indexOf('?')
      val rawPath = if q < 0 then origin else origin.substring(0, q)
      val query   = if q < 0 then "" else origin.substring(q)
      if rawPath.indexOf('\\') >= 0 then bad("backslash in the path")
      escapes(rawPath, path = true)
      escapes(query, path = false)
      normalise(rawPath) + query

  private def hex(c: Char): Int = Character.digit(c, 16)

  private def escapes(s: String, path: Boolean): Unit =
    var i = s.indexOf('%')
    while i >= 0 do
      if i + 2 >= s.length || hex(s.charAt(i + 1)) < 0 || hex(s.charAt(i + 2)) < 0 then bad("malformed percent escape")
      val b = hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2))
      if b == 0 then bad("encoded NUL")
      if path && (b == '/' || b == '\\') then bad("encoded slash or backslash in the path")
      i = s.indexOf('%', i + 3)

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
