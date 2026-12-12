package com.anjunar.scalaee.servlet.container.internal

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.{Int8Array, Uint8Array}

@js.native
@JSImport("node:fs", JSImport.Namespace)
private object PartFs extends js.Object:
  def writeFileSync(path: String, data: Uint8Array): Unit = js.native
  def mkdirSync(path: String, options: js.Object): Unit   = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
private object PartPath extends js.Object:
  def resolve(paths: String*): String = js.native
  def isAbsolute(path: String): Boolean = js.native
  val sep: String                       = js.native

@js.native
@JSImport("node:os", JSImport.Namespace)
private object PartOs extends js.Object:
  def tmpdir(): String = js.native

/** Node's side of multipart (docs/ARCHITECTURE.md 8.8, 13): parts stay in memory, within the entity limit; `Part.write`
  * goes through `node:fs`, synchronously, as the method's contract is.
  */
private[container] object MultipartPlatform:
  def spill(location: String): Option[Multipart.SpillFile] = None

  /** The multipart location: absolute as given, relative under the platform's temporary directory, which it is when
    * empty (Spec 3.2); `fileName` is resolved against it.
    */
  def writeBytes(location: String, fileName: String, bytes: Array[Byte], off: Int, len: Int): Unit =
    val data = new Int8Array(len)
    var i    = 0
    while i < len do
      data(i) = bytes(off + i)
      i += 1
    // An absolute name as it is, a relative one below the location, which it may not leave (8.8). Node calls a name that
    // starts with a separator absolute; on Windows it still has no drive, and the JVM calls it relative.
    val dir = PartPath.resolve(PartOs.tmpdir(), location)
    val to  = PartPath.resolve(dir, fileName)
    val own = PartPath.isAbsolute(fileName) && !(PartPath.sep == "\\" && (fileName.startsWith("\\") || fileName.startsWith("/")) && !fileName.startsWith("\\\\"))
    if !own then
      if !to.startsWith(dir + PartPath.sep) then throw new java.io.IOException(s"'$fileName' is not below the multipart location")
      // The location is the container's to keep: it is created when the first part is stored in it.
      PartFs.mkdirSync(dir, js.Dynamic.literal(recursive = true))
    PartFs.writeFileSync(to, new Uint8Array(data.buffer, data.byteOffset, data.length))
