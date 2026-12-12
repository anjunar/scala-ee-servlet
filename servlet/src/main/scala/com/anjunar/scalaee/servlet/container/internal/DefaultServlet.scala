package com.anjunar.scalaee.servlet.container.internal

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.http.{Resource, ResourceManager}
import com.anjunar.scalaee.http.handlers.{MimeMappings, ResourceHandler}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

/** The built-in default servlet (docs/ARCHITECTURE.md 8.4; Spec 12.2, 10.10), named `default`: it answers every path no
  * servlet is mapped to, from the deployment's resource manager, and 404 without one.
  *
  *   - A file is answered by the core's `ResourceHandler`: validators, conditional requests, one range, the engine's
  *     fastest way to send a file. `GET` and `HEAD` only on a request; a forward serves a file for any method.
  *   - A directory without its slash is redirected to the path with it. A directory is answered by the first welcome
  *     page that is a resource in it, else by the first that a servlet is mapped to, with a forward; else 403: there is
  *     no listing.
  *   - `/WEB-INF` and `/META-INF` are not served to a request (Spec 10.5); a forward may name them.
  *   - As an error page the file is sent with the error's status. Into an include, or through a response a filter
  *     wrapped, the file is written through the response; that needs a resource that reads at once, which a directory
  *     on Node.js does not.
  */
private[container] final class DefaultServlet(manager: DeploymentManager) extends Servlet:
  private val info = manager.info
  private val core = info.resourceManager.map(rm => new ResourceHandler(rm, mimeMappings = info.mimeMappings))

  def init(config: ServletConfig): Unit = ()
  def servletConfig: ServletConfig      = throw new IllegalStateException("the built-in default servlet has no configuration")
  def destroy(): Unit                   = ()

  def service(request: ServletRequest, response: ServletResponse): Unit = (request, response) match
    case (rq: HttpServletRequest, rs: HttpServletResponse) =>
      info.resourceManager match
        case None     => rs.sendError(404)
        case Some(rm) => serve(rm, rq, rs)
    case _ => ()

  private def text(value: Option[Any]): Option[String] = value.collect { case s: String => s }

  private def serve(rm: ResourceManager, rq: HttpServletRequest, rs: HttpServletResponse): Unit =
    val kind = rq.dispatcherType
    val included = if kind == DispatcherType.Include then text(rq.getAttribute(RequestDispatcher.IncludeServletPath)) else None
    val raw = included match
      case Some(servletPath) => servletPath + text(rq.getAttribute(RequestDispatcher.IncludePathInfo)).getOrElse("")
      case None              => rq.servletPath + rq.pathInfo.getOrElse("")
    val path = if raw.isEmpty then "/" else raw
    if kind == DispatcherType.Request && hidden(path) then missing(rs, kind, path)
    else
      rm.getResource(path) match
        case None                     => missing(rs, kind, path)
        case Some(r) if r.isDirectory =>
          if path.endsWith("/") then directory(rm, rq, rs, kind, path)
          else if kind == DispatcherType.Request then
            rs.sendRedirect(Paths.withSlash(rq.requestURI) + rq.queryString.fold("")("?" + _))
          else directory(rm, rq, rs, kind, path + "/")
        case Some(r) => file(rq, rs, kind, r)

  /** The first non-empty segment is `WEB-INF` or `META-INF`, compared ASCII-only without case (the parser review's F-2):
    * not with `toUpperCase`, which follows the default locale (Turkish makes `web-inf` `WEB-İNF`), and not on a prefix of
    * the path, which an empty segment in front would pass.
    */
  private def hidden(path: String): Boolean =
    val first = path.split('/').find(_.nonEmpty).getOrElse("")
    asciiUpper(first) == "WEB-INF" || asciiUpper(first) == "META-INF"

  private def asciiUpper(s: String): String = s.map(c => if c >= 'a' && c <= 'z' then (c - 32).toChar else c)

  /** An include cannot answer with a status (Spec 9.3): a resource that is not there fails it. */
  private def missing(rs: HttpServletResponse, kind: DispatcherType, path: String): Unit =
    if kind == DispatcherType.Include then throw new java.io.IOException(s"no resource at $path to include")
    else rs.sendError(404)

  /** Welcome files (Spec 10.10): a resource of the directory first, then a servlet mapped to the name. */
  private def directory(rm: ResourceManager, rq: HttpServletRequest, rs: HttpServletResponse, kind: DispatcherType, path: String): Unit =
    val names = info.welcomePages
    names.iterator.map(n => rm.getResource(path + n)).collectFirst { case Some(r) if !r.isDirectory => r } match
      case Some(r) => file(rq, rs, kind, r)
      case None =>
        names.iterator.map(path + _).find(p => manager.runtime.mapping(p).mapping.mappingMatch != MappingMatch.Default) match
          case Some(target) =>
            val dispatcher = Dispatcher.forPath(manager, target).get
            if kind == DispatcherType.Include then dispatcher.include(rq, rs) else dispatcher.forward(rq, rs)
          case None =>
            if kind == DispatcherType.Include then throw new java.io.IOException(s"the directory $path has no welcome page to include")
            else rs.sendError(403)

  private def file(rq: HttpServletRequest, rs: HttpServletResponse, kind: DispatcherType, r: Resource): Unit =
    val method = rq.method
    if kind == DispatcherType.Request && method != "GET" && method != "HEAD" then
      rs.setHeader("Allow", "GET, HEAD")
      rs.sendError(405)
    else
      rs match
        case c: ContainerResponse if kind != DispatcherType.Include && c.canHandOver =>
          c.handOver()
          if kind == DispatcherType.Error then
            // An error page: the status is the error's, and the client's validators are not asked.
            c.exchange.responseHeaders.put("Content-Type", MimeMappings.forName(r.name, info.mimeMappings))
            c.exchange.responseSender.send(r)
          else core.get.serve(c.exchange, r)
        case _ => copy(rq, rs, kind, r)

  /** Writes the file through the response: into an include, or through the wrapper of a filter. */
  private def copy(rq: HttpServletRequest, rs: HttpServletResponse, kind: DispatcherType, r: Resource): Unit =
    val length = r.contentLength
    if kind != DispatcherType.Include && !rs.isCommitted then
      rs.contentType = MimeMappings.forName(r.name, info.mimeMappings)
      rs.contentLength = length
      r.lastModified.foreach(m => rs.setDateHeader("Last-Modified", m - m % 1000))
      r.eTag.foreach(rs.setHeader("ETag", _))
    if kind == DispatcherType.Include || rq.method != "HEAD" then
      // An including servlet may have taken the writer: the file is then written as text.
      val stream =
        try Some(rs.outputStream)
        catch case _: IllegalStateException => None
      val step   = if stream.isDefined then 65536L else math.max(length, 1L)
      var offset = 0L
      while offset < length do
        val n                  = math.min(step, length - offset)
        var data: Array[Byte]  = null
        var failure: Throwable = null
        r.read(offset, n, d => data = d, t => failure = t)
        if failure != null then throw new java.io.IOException(s"${r.path} could not be read: ${failure.getMessage}")
        if data == null then
          throw new IllegalStateException(
            s"${r.path} is read asynchronously on this platform: the default servlet cannot write it into an include or " +
              "through a wrapped response (docs/ARCHITECTURE.md 8.4)")
        stream match
          case Some(out) => out.write(data)
          case None      => rs.writer.write(new String(data, UTF_8))
        offset += n
