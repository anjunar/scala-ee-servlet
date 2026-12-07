package com.anjunar.scalaee.servlet.container.internal

import scala.collection.mutable

import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.{HttpServletMapping, MappingMatch}

/** A servlet as the started deployment holds it. */
private[container] final class ServletEntry(val info: ServletInfo, val builtIn: Boolean):
  var handle: InstanceHandle[Servlet] = null
  var servlet: Servlet                = null
  /** Set when `init` failed: the status requests get (Spec 2.3.3.2: 404 for a permanent `UnavailableException`, 503 for
    * a temporary one, 500 for any other failure).
    */
  var unavailable: Option[(Int, String)] = None
  def name: String = info.name

private[container] final class FilterEntry(val info: FilterInfo):
  var handle: InstanceHandle[Filter] = null
  var filter: Filter                 = null
  def name: String = info.name

/** The result of mapping a path (Spec 12.1, 12.2): the servlet, its paths, the mapping, and the filter chain of each
  * dispatcher type, by ordinal. Computed once per path and cached (8.4).
  */
private[container] final class Matched(
    val servlet: ServletEntry,
    val servletPath: String,
    val pathInfo: Option[String],
    val mapping: HttpServletMapping,
    val chains: Array[Array[FilterEntry]]
):
  def chain(t: DispatcherType): Array[FilterEntry] = chains(t.ordinal)

private[container] object Patterns:
  enum Kind:
    case ContextRoot, Default, Exact, Path, Extension

  /** The kind of a legal pattern of Spec 12.2, `None` for an illegal one (W103). */
  def kind(p: String): Option[Kind] =
    if p.isEmpty then Some(Kind.ContextRoot)
    else if p == "/" then Some(Kind.Default)
    else if p.startsWith("*.") then
      if p.length > 2 && p.indexOf('/') < 0 && p.lastIndexOf('*') == 0 && p.indexOf('.', 2) < 0 then Some(Kind.Extension) else None
    else if p.startsWith("/") then
      val star = p.indexOf('*')
      if star < 0 then Some(Kind.Exact)
      else if p.endsWith("/*") && star == p.length - 1 then Some(Kind.Path)
      else None
    else None

  def lastSegment(path: String): String = path.substring(path.lastIndexOf('/') + 1)

  def extension(path: String): Option[String] =
    val last = lastSegment(path)
    val dot  = last.lastIndexOf('.')
    if dot < 0 || dot == last.length - 1 then None else Some(last.substring(dot + 1))

/** The mapping of a started deployment: servlets by the rules of Spec 12.2, filters by Spec 6.2.4, a bounded cache. */
private[container] final class Mapping(
    servlets: Seq[ServletEntry],
    filters: Map[String, FilterEntry],
    filterMappings: Seq[FilterMappingInfo],
    notFound: ServletEntry,
    cacheSize: Int
):
  import Patterns.{kind, Kind}

  private val exact       = mutable.HashMap.empty[String, ServletEntry]
  private val prefixes    = mutable.HashMap.empty[String, ServletEntry]
  private val extensions  = mutable.HashMap.empty[String, ServletEntry]
  private var contextRoot: Option[ServletEntry] = None
  private var default: Option[ServletEntry]     = None
  for s <- servlets; p <- s.info.mappings do
    kind(p) match
      case Some(Kind.ContextRoot) => contextRoot = Some(s)
      case Some(Kind.Default)     => default = Some(s)
      case Some(Kind.Exact)       => exact.update(p, s)
      case Some(Kind.Path)        => prefixes.update(p.dropRight(2), s)
      case Some(Kind.Extension)   => extensions.update(p.drop(2), s)
      case None                   => ()

  /** The servlet `/` is mapped to, or the built-in default servlet (8.4). */
  val defaultServlet: ServletEntry = default.getOrElse(notFound)

  private val byName: Map[String, ServletEntry] = servlets.map(s => s.name -> s).toMap

  /** A servlet by name; `default` is the built-in default servlet unless the deployment names one of its own so. */
  def servletNamed(name: String): Option[ServletEntry] =
    byName.get(name).orElse(if name == notFound.name then Some(notFound) else None)

  private val cache = new java.util.concurrent.ConcurrentHashMap[String, Matched]()

  /** Maps a decoded, normalised path relative to the context (`/` for the context root). */
  def apply(path: String): Matched =
    val cached = cache.get(path)
    if cached != null then cached
    else
      val m = resolve(path)
      if cache.size >= cacheSize then cache.clear()
      cache.put(path, m)
      m

  private def resolve(path: String): Matched =
    val found: (ServletEntry, String, Option[String], HttpServletMapping) =
      if path == "/" && contextRoot.isDefined then
        val s = contextRoot.get
        (s, "", Some("/"), HttpServletMapping("", "", s.name, MappingMatch.ContextRoot))
      else
        exact.get(path) match
          case Some(s) => (s, path, None, HttpServletMapping(path.substring(1), path, s.name, MappingMatch.Exact))
          case None =>
            longestPrefix(path) match
              case Some((prefix, s)) =>
                val info = if path.length > prefix.length then Some(path.substring(prefix.length)) else None
                (s, prefix, info, HttpServletMapping(info.fold("")(_.substring(1)), prefix + "/*", s.name, MappingMatch.Path))
              case None =>
                Patterns.extension(path).flatMap(e => extensions.get(e).map(e -> _)) match
                  case Some((e, s)) =>
                    (s, path, None, HttpServletMapping(path.substring(1, path.length - e.length - 1), "*." + e, s.name, MappingMatch.Extension))
                  case None =>
                    val s = defaultServlet
                    (s, path, None, HttpServletMapping("", "/", s.name, MappingMatch.Default))
    val (servlet, servletPath, pathInfo, mapping) = found
    new Matched(servlet, servletPath, pathInfo, mapping, chainsFor(path, servlet, mapping.mappingMatch))

  private def longestPrefix(path: String): Option[(String, ServletEntry)] =
    var candidate = path
    var result: Option[(String, ServletEntry)] = None
    var go = true
    while go do
      prefixes.get(candidate) match
        case Some(s) =>
          result = Some(candidate -> s)
          go = false
        case None =>
          if candidate.isEmpty then go = false
          else candidate = candidate.substring(0, candidate.lastIndexOf('/'))
    result

  /** Whether a filter's URL pattern applies to `path` (Spec 6.2.4 with the rules of 12.2). `/` applies to requests the
    * default servlet serves, `""` to the context root.
    */
  def urlPatternApplies(pattern: String, path: String, how: MappingMatch): Boolean =
    kind(pattern) match
      case Some(Kind.ContextRoot) => path == "/"
      case Some(Kind.Default)     => how == MappingMatch.Default
      case Some(Kind.Exact)       => pattern == path
      case Some(Kind.Path)        =>
        val p = pattern.dropRight(2)
        p.isEmpty || path == p || path.startsWith(p + "/")
      case Some(Kind.Extension)   => Patterns.extension(path).contains(pattern.drop(2))
      case None                   => false

  private def chainsFor(path: String, servlet: ServletEntry, how: MappingMatch): Array[Array[FilterEntry]] =
    DispatcherType.values.map { t =>
      val byUrl = filterMappings.filter(m => m.dispatcherTypes.contains(t) && (m.target match
        case FilterMappingInfo.Target.UrlPattern(p) => urlPatternApplies(p, path, how)
        case _                                      => false))
      (byUrl ++ nameMappings(servlet, t)).map(m => filters(m.filterName)).distinct.toArray
    }

  private def nameMappings(servlet: ServletEntry, t: DispatcherType): Seq[FilterMappingInfo] =
    filterMappings.filter(m => m.dispatcherTypes.contains(t) && (m.target match
      case FilterMappingInfo.Target.ServletName(n) => n == servlet.name || n == "*"
      case _                                       => false))

  /** The chain of a named dispatch: the servlet-name mappings only (Spec 6.2.5). */
  def namedChain(servlet: ServletEntry, t: DispatcherType): Array[FilterEntry] =
    nameMappings(servlet, t).map(m => filters(m.filterName)).distinct.toArray
