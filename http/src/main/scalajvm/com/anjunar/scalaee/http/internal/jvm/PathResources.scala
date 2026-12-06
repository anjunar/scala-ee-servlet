package com.anjunar.scalaee.http.internal.jvm

import java.nio.file.{Files, LinkOption, Path}

import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{Resource, ResourceManager}

/** A directory through `java.nio.file` (5.4). The path is resolved under the root and may not leave it; symbolic links
  * are not followed out of it.
  */
private[internal] final class PathResourceManager(root: Path) extends ResourceManager:
  def getResource(path: String): Option[Resource] =
    try
      val rel = path.dropWhile(_ == '/')
      val p   = root.resolve(rel).normalize
      if !p.startsWith(root) || !Files.exists(p) then None
      else if !p.toRealPath().startsWith(root.toRealPath()) then None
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
