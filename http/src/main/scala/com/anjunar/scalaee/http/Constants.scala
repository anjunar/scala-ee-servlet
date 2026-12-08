package com.anjunar.scalaee.http

/** Header names under Undertow's names, in the family's capitalisation of constants (docs/ARCHITECTURE.md 5.2). */
object Headers:
  val Accept             = "Accept"
  val AcceptEncoding     = "Accept-Encoding"
  val AcceptLanguage     = "Accept-Language"
  val AcceptRanges       = "Accept-Ranges"
  val Allow              = "Allow"
  val Authorization      = "Authorization"
  val CacheControl       = "Cache-Control"
  val Connection         = "Connection"
  val ContentDisposition = "Content-Disposition"
  val ContentEncoding    = "Content-Encoding"
  val ContentLength      = "Content-Length"
  val ContentRange       = "Content-Range"
  val ContentType        = "Content-Type"
  val Cookie             = "Cookie"
  val Date               = "Date"
  val ETag               = "ETag"
  val Expect             = "Expect"
  val Expires            = "Expires"
  val Forwarded          = "Forwarded"
  val Host               = "Host"
  val IfMatch            = "If-Match"
  val IfModifiedSince    = "If-Modified-Since"
  val IfNoneMatch        = "If-None-Match"
  val IfRange            = "If-Range"
  val IfUnmodifiedSince  = "If-Unmodified-Since"
  val LastModified       = "Last-Modified"
  val Location           = "Location"
  val Origin             = "Origin"
  val Range              = "Range"
  val Referer            = "Referer"
  val RetryAfter         = "Retry-After"
  val Server             = "Server"
  val SetCookie          = "Set-Cookie"
  val TransferEncoding   = "Transfer-Encoding"
  val Upgrade            = "Upgrade"
  val UserAgent          = "User-Agent"
  val Vary               = "Vary"
  val WwwAuthenticate    = "WWW-Authenticate"
  val XForwardedFor      = "X-Forwarded-For"
  val XForwardedHost     = "X-Forwarded-Host"
  val XForwardedProto    = "X-Forwarded-Proto"

object Methods:
  val Get     = "GET"
  val Head    = "HEAD"
  val Post    = "POST"
  val Put     = "PUT"
  val Delete  = "DELETE"
  val Patch   = "PATCH"
  val Options = "OPTIONS"
  val Trace   = "TRACE"
  val Connect = "CONNECT"

object StatusCodes:
  val Continue                    = 100
  val SwitchingProtocols          = 101
  val Ok                          = 200
  val Created                     = 201
  val Accepted                    = 202
  val NoContent                   = 204
  val PartialContent              = 206
  val MovedPermanently            = 301
  val Found                       = 302
  val SeeOther                    = 303
  val NotModified                 = 304
  val TemporaryRedirect           = 307
  val PermanentRedirect           = 308
  val BadRequest                  = 400
  val Unauthorized                = 401
  val Forbidden                   = 403
  val NotFound                    = 404
  val MethodNotAllowed            = 405
  val RequestTimeout              = 408
  val LengthRequired              = 411
  val PreconditionFailed          = 412
  val ContentTooLarge             = 413
  val UriTooLong                  = 414
  val UnsupportedMediaType        = 415
  val RangeNotSatisfiable         = 416
  val ExpectationFailed           = 417
  val RequestHeaderFieldsTooLarge = 431
  val InternalServerError         = 500
  val NotImplemented              = 501
  val ServiceUnavailable          = 503
  val HttpVersionNotSupported     = 505

  /** The reason phrase of RFC 9110 15, "Unknown" for a code it does not name. */
  def reason(code: Int): String = code match
    case 100 => "Continue"
    case 101 => "Switching Protocols"
    case 103 => "Early Hints"
    case 200 => "OK"
    case 201 => "Created"
    case 202 => "Accepted"
    case 203 => "Non-Authoritative Information"
    case 204 => "No Content"
    case 205 => "Reset Content"
    case 206 => "Partial Content"
    case 300 => "Multiple Choices"
    case 301 => "Moved Permanently"
    case 302 => "Found"
    case 303 => "See Other"
    case 304 => "Not Modified"
    case 307 => "Temporary Redirect"
    case 308 => "Permanent Redirect"
    case 400 => "Bad Request"
    case 401 => "Unauthorized"
    case 403 => "Forbidden"
    case 404 => "Not Found"
    case 405 => "Method Not Allowed"
    case 406 => "Not Acceptable"
    case 408 => "Request Timeout"
    case 409 => "Conflict"
    case 410 => "Gone"
    case 411 => "Length Required"
    case 412 => "Precondition Failed"
    case 413 => "Content Too Large"
    case 414 => "URI Too Long"
    case 415 => "Unsupported Media Type"
    case 416 => "Range Not Satisfiable"
    case 417 => "Expectation Failed"
    case 421 => "Misdirected Request"
    case 422 => "Unprocessable Content"
    case 426 => "Upgrade Required"
    case 428 => "Precondition Required"
    case 429 => "Too Many Requests"
    case 431 => "Request Header Fields Too Large"
    case 500 => "Internal Server Error"
    case 501 => "Not Implemented"
    case 502 => "Bad Gateway"
    case 503 => "Service Unavailable"
    case 504 => "Gateway Timeout"
    case 505 => "HTTP Version Not Supported"
    case _   => "Unknown"

/** A key for state attached to an exchange (5.1). Keys compare by identity. */
final class AttachmentKey[T] private (val name: String):
  override def toString: String = s"AttachmentKey($name)"

object AttachmentKey:
  def apply[T](name: String): AttachmentKey[T] = new AttachmentKey[T](name)

/** An address of a connection's end, platform-neutral: `java.net.InetSocketAddress` does not exist on Scala.js. */
final case class SocketAddress(host: String, port: Int):
  override def toString: String = if host.indexOf(':') >= 0 then s"[$host]:$port" else s"$host:$port"

/** A request the server refuses with `status` (5.1, rule 5): from a parser, a head check or a limit. */
class HttpStatusException(val status: Int, message: String) extends java.io.IOException(message)

/** The request body exceeds `maxEntitySize`: answered with 413 (5.1, rule 5; Undertow's `RequestTooBigException`). */
final class RequestTooBigException(val limit: Long) extends HttpStatusException(413, s"the request body exceeds $limit bytes")

/** The client went away before the response ended (XR-RS1 point 10; Tomcat's `ClientAbortException`): what an exchange
  * whose `isClientGone` is set ended with, and what the servlet container gives an `AsyncListener.onError`.
  */
final class ClientAbortException(message: String) extends java.io.IOException(message)

/** An upgraded connection was idle for `millis` (`UpgradedConnection.setIdleTimeout`, F-AS10): no byte was read or
  * written. Its listener hears it in `onData`'s `error`, then the connection closes (1.1).
  */
final class UpgradeIdleTimeoutException(val millis: Long)
    extends java.io.IOException(s"the upgraded connection was idle for $millis ms")

/** The client did not take a write of the response for `millis` (`ServerOptions.WriteTimeout`, A-S2): the write fails
  * with it and the connection is closed (1.1).
  */
final class WriteTimeoutException(val millis: Long)
    extends java.io.IOException(s"the client did not take the response for $millis ms")
