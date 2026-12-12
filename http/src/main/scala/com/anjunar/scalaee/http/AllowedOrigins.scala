package com.anjunar.scalaee.http

import com.anjunar.scalaee.http.internal.Ascii

/** The origins whose pages may make a browser send requests the server acts on (docs/ARCHITECTURE.md 5.4, 14): the
  * request's own by default, and those an application names. A browser sends cookies with a WebSocket handshake or a form
  * of another page too, and only `Origin` and `Sec-Fetch-Site` tell whose page it was. Scala EE WebSocket checks its
  * handshakes with this and Scala EE Security the requests that change something.
  *
  * A request without these fields comes from no browser, or from one that sends them only with other requests, and is
  * allowed: a program can write any field it likes, and it has no user's cookies.
  *
  * The own origin is the one whose host and port are those of `Host`. The scheme is not compared, since a server behind
  * a proxy that ends TLS does not know it. Where a proxy puts another name into `Host`, name the public origin with
  * [[and]], or let `ProxyPeerAddressHandler` restore the name.
  */
final class AllowedOrigins private (named: Set[String], any: Boolean):
  /** Also these origins, as a browser writes them: `https://app.example.org`, `http://localhost:5173`. An
    * `IllegalArgumentException` for anything else, a path or a wildcard among it.
    */
  def and(origins: String*): AllowedOrigins =
    new AllowedOrigins(
      named ++ origins.map(o => AllowedOrigins.parse(o).getOrElse(throw new IllegalArgumentException(s"'$o' is no origin: scheme://host[:port]")).toString),
      any
    )

  /** Whether a page of `origin`, the request's `Origin` field, may send a request to `host`, its `Host` field. */
  def allows(origin: Option[String], host: Option[String]): Boolean =
    any || origin.isEmpty || origin.flatMap(AllowedOrigins.parse).exists { o =>
      named.contains(o.toString) || host.exists(h => AllowedOrigins.authority(h, o.scheme).contains((o.host, o.port)))
    }

  /** Whether the request may do what its method says: `GET`, `HEAD` and `OPTIONS` always; any other where the browser
    * says that the page is of the same origin or that the user asked for it (`Sec-Fetch-Site`), and where it says
    * nothing, by `Origin` as [[allows]] does. `header` gives the request's first value of a field.
    */
  def allowsRequest(method: String, header: String => Option[String]): Boolean =
    any || method == Methods.Get || method == Methods.Head || method == Methods.Options || {
      val origin = header("Origin")
      header("Sec-Fetch-Site") match
        case Some("same-origin" | "none") => true
        case Some(_)                      => origin.flatMap(AllowedOrigins.parse).exists(o => named.contains(o.toString))
        case None                         => allows(origin, header(Headers.Host))
    }

  override def toString: String =
    if any then "AllowedOrigins.any" else if named.isEmpty then "AllowedOrigins.own" else named.toSeq.sorted.mkString("AllowedOrigins.own.and(", ", ", ")")

object AllowedOrigins:
  /** The request's own origin only. */
  val own: AllowedOrigins = new AllowedOrigins(Set.empty, false)

  /** Every origin: for what takes no account of the browser's user, no cookie, session or client certificate. */
  val any: AllowedOrigins = new AllowedOrigins(Set.empty, true)

  private final case class Origin(scheme: String, host: String, port: Int):
    override def toString: String = s"$scheme://$host:$port"

  private def defaultPort(scheme: String): Int = scheme match
    case "http" | "ws"   => 80
    case "https" | "wss" => 443
    case _               => -1

  /** `null`, which a sandboxed page or one of a file sends, is no origin. */
  private def parse(origin: String): Option[Origin] =
    val at = origin.indexOf("://")
    if at <= 0 then None
    else
      val scheme = Ascii.lower(origin.substring(0, at))
      if !scheme.forall(c => (c >= 'a' && c <= 'z') || Ascii.isDigit(c) || c == '+' || c == '-' || c == '.') then None
      else authority(origin.substring(at + 3), scheme).map((h, p) => Origin(scheme, h, p))

  /** Host and port of `host[:port]` or `[v6][:port]`, the port of `scheme` where it names none. */
  private def authority(value: String, scheme: String): Option[(String, Int)] =
    val v     = Ascii.lower(value.trim)
    val colon = if v.startsWith("[") then v.indexOf(":", v.indexOf(']') + 1) else v.indexOf(':')
    val host  = if colon < 0 then v else v.substring(0, colon)
    val ok    = host.nonEmpty && host.forall(c => (c >= 'a' && c <= 'z') || Ascii.isDigit(c) || c == '-' || c == '.' || c == '_' || (host.startsWith("[") && (c == '[' || c == ':' || c == ']')))
    if !ok || (host.startsWith("[") != host.endsWith("]")) then None
    else if colon < 0 || colon == v.length - 1 then Some((host, defaultPort(scheme)))
    else v.substring(colon + 1).toIntOption.filter(p => p > 0 && p < 65536 && Ascii.isDigit(v.charAt(colon + 1))).map(host -> _)
