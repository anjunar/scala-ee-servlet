package com.anjunar.scalaee.http.internal.jvm

import java.nio.file.{Files, LinkOption, Path}

import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{Resource, ResourceManager}

/** A directory through `java.nio.file` (5.4). The path is resolved under the root and may not leave it; symbolic links
  * are not followed out of it. A file is found only under its name as stored, element by element, as Undertow's
  * case-sensitive default does (the parser review's F-3): on a file system that matches names without case, or knows
  * other names for a file (8.3 names, a trailing dot on Windows), another spelling would reach a file that no filter
  * mapping, which compares with case, recognises. A path with an empty segment inside is not served either.
  */
private[internal] final class PathResourceManager(root: Path) extends ResourceManager:
  private lazy val storedRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS)

  def getResource(path: String): Option[Resource] =
    try
      val rel = path.dropWhile(_ == '/')
      if rel.contains("//") then None
      else
        val p = root.resolve(rel).normalize
        if !p.startsWith(root) || !Files.exists(p) then None
        else if !p.toRealPath().startsWith(root.toRealPath()) then None
        else
          // The names as stored, links not followed: a link inside the root stays allowed, the check above covers it.
          val stored = p.toRealPath(LinkOption.NOFOLLOW_LINKS)
          if !stored.startsWith(storedRoot) || storedRoot.relativize(stored).toString != root.relativize(p).toString then None
          else Some(new PathResource(path, p))
    catch case NonFatal(_) => None

private final class PathResource(val path: String, file: Path) extends Resource:
  val isDirectory: Boolean       = Files.isDirectory(file)
  val contentLength: Long        = if isDirectory then 0L else Files.size(file)
  val lastModified: Option[Long] = Some(Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis)
  override def filePath: Option[String] = if isDirectory then None else Some(file.toString)
  def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
    val bytes =
      try
        val ch = java.nio.channels.FileChannel.open(file)
        try
          val buf = java.nio.ByteBuffer.allocate(length.toInt)
          var pos = offset
          while buf.hasRemaining && ch.read(buf, pos) > 0 do pos = offset + buf.position()
          if buf.hasRemaining then java.util.Arrays.copyOf(buf.array, buf.position()) else buf.array
        finally ch.close()
      catch
        case NonFatal(t) =>
          onError(t)
          null
    if bytes != null then onData(bytes)
