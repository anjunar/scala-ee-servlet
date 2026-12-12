package com.anjunar.scalaee.http.internal

/** The target of a redirect that adds the slash a directory or a context root lacks (docs/ARCHITECTURE.md 5.4, 8.4):
  * the path as the client sent it, with one slash in front. A `Location` that starts with two names another host, so
  * `GET //evil.example/../docs`, whose decoded path is the directory `/docs`, sent a client there.
  */
object Redirects:
  def withSlash(requestURI: String): String =
    var i = 0
    while i < requestURI.length && requestURI.charAt(i) == '/' do i += 1
    if i == requestURI.length then "/" else "/" + requestURI.substring(i) + "/"
