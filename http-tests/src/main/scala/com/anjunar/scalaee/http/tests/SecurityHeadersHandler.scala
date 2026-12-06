package com.anjunar.scalaee.http.tests

import com.anjunar.scalaee.http.*

// Ported from the application (anjunar-stack/application/backend, com.anjunar.stack.backend.http) as the acceptance
// of S1 asks (docs/ARCHITECTURE.md 18.2): the handler and the policy as written there, on scala-ee-http's API instead
// of Undertow's. What the port changed, line for line:
//   - io.undertow.server.{HttpHandler, HttpServerExchange} -> com.anjunar.scalaee.http.*; HttpString(name) -> name;
//     ResponseCommitListener -> a function; getResponseHeaders -> responseHeaders; getFirst -> get(...).orNull.
//   - the response cookies are immutable values: the session cookie is replaced by a changed copy
//     (setResponseCookie) instead of being changed in place.
//   - three dependencies on the rest of the application become constructor parameters: ServerConfig.cspEnforce,
//     TenantHandler.tenant(...).externallySecure and McpBrowserHandoff.issuerOrigin.

final class SecurityHeadersHandler(
    next: HttpHandler,
    cspEnforce: Boolean,
    externallySecure: HttpServerExchange => Boolean,
    issuerOrigin: => Option[String]
) extends HttpHandler {

  override def handleRequest(exchange: HttpServerExchange): Unit = {
    exchange.addResponseCommitListener { committed =>
      val headers = committed.responseHeaders
      headers.put("X-Content-Type-Options", "nosniff")
      headers.put(
        "X-Frame-Options",
        ContentSecurityPolicy.frameOptions(committed.requestMethod, committed.requestPath)
      )
      headers.put("Referrer-Policy", "strict-origin-when-cross-origin")
      headers.put("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
      if (ContentSecurityPolicy.appliesTo(headers.get(Headers.ContentType).orNull)) {
        val policy =
          if (committed.requestPath.endsWith("/mcp/connect"))
            issuerOrigin
              .map(origin =>
                ContentSecurityPolicy.Policy.replace("form-action 'self'", s"form-action 'self' $origin")
              )
              .getOrElse(ContentSecurityPolicy.Policy)
          else
            ContentSecurityPolicy.Policy
        headers.put(ContentSecurityPolicy.headerName(cspEnforce), policy)
      }
      val secure = externallySecure(committed)
      if (secure) {
        headers.put("Strict-Transport-Security", "max-age=31536000")
      }
      committed.responseCookie("JSESSIONID").foreach { cookie =>
        committed.setResponseCookie(cookie.withHttpOnly(true).withSameSite(SameSite.Lax).withSecure(secure))
      }
    }
    next.handleRequest(exchange)
  }

}

/**
 * What a page may load: its own scripts, styles, fonts and API, images including the data URLs of inline media,
 * Twitch's player in a frame once a visitor has agreed to external content, the selected track's official provider
 * frame, the site's own e-book reader in a frame, and Mixcloud's widget script for a site's radio. Everything else,
 * including inline scripts, is refused. (Copied from the application unchanged.)
 */
object ContentSecurityPolicy {

  val ReportPath = "/service/security/csp-report"

  val Policy: String = Seq(
    "default-src 'self'",
    "script-src 'self' https://widget.mixcloud.com https://connect.facebook.net",
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data: blob: https://www.facebook.com",
    "font-src 'self'",
    "connect-src 'self' https://www.facebook.com https://connect.facebook.net",
    "media-src 'self' blob:",
    "frame-src 'self' https://player.twitch.tv https://player-widget.mixcloud.com https://w.soundcloud.com " +
      "https://embed.beatport.com https://open.spotify.com https://www.youtube.com " +
      "https://www.youtube-nocookie.com https://pro.music-worx.com",
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "object-src 'none'",
    s"report-uri $ReportPath"
  ).mkString("; ")

  def headerName(enforce: Boolean): String =
    if (enforce)
      "Content-Security-Policy"
    else
      "Content-Security-Policy-Report-Only"

  private val EbookStream = "^/service/ebook/files/[^/]+$".r

  /**
   * `X-Frame-Options` of an answer: nothing may be shown in a frame, except a PDF the browser shows in the site's own
   * e-book reader.
   */
  def frameOptions(method: String, path: String): String =
    if ((method == "GET" || method == "HEAD") && EbookStream.matches(path))
      "SAMEORIGIN"
    else
      "DENY"

  /** Documents carry the policy; scripts, styles, images and JSON answers have nothing it would govern. */
  def appliesTo(contentType: String): Boolean = Option(contentType).exists(_.trim.toLowerCase.startsWith("text/html"))
}
