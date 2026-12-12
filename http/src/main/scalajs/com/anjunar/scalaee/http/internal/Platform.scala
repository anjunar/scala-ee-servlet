package com.anjunar.scalaee.http.internal

import scala.scalajs.LinkingInfo
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.Uint8Array
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{Resource, ResourceManager}
import com.anjunar.scalaee.http.internal.node.{Bytes, NodeEngine, NodeFs, NodePath}
import com.anjunar.scalaee.http.spi.Engine

@js.native
@JSImport("node:crypto", JSImport.Namespace)
private object NodeCrypto extends js.Object:
  def randomBytes(size: Int): Uint8Array = js.native

/** Node's side of the few platform services the core needs (docs/ARCHITECTURE.md 6.1). */
object Platform:
  val name: String = if LinkingInfo.isWebAssembly then "wasm" else "js"

  /** From the platform's cryptographic generator, `crypto.randomBytes` (9.2). */
  def randomBytes(n: Int): Array[Byte] = Bytes.toScala(NodeCrypto.randomBytes(n))

  def defaultEngine(): Engine = new NodeEngine

  /** gzip for `EncodingHandler` (5.4). */
  private[http] def gzip(): Compressor = new NodeGzip

  def directoryResources(root: String): ResourceManager = new NodeResourceManager(NodePath.resolve(root))

/** A directory through `node:fs` (5.4). Looking a resource up is a `statSync`, as Undertow's is synchronous; its bytes
  * are read asynchronously, and the engine sends a file through a read stream (6.5). The path may not leave the root. A
  * file is found only under its name as stored, as on the JVM (the parser review's F-3): `realpathSync.native` gives
  * the stored names, `realpathSync` keeps the names asked for, and both resolve links alike, so they differ exactly when
  * another spelling was asked for (case, an 8.3 name on Windows).
  */
private final class NodeResourceManager(root: String) extends ResourceManager:
  private val realRoot   = NodeFs.realpathSync(root)
  private val storedRoot = native(root)

  private def native(p: String): String = NodeFs.asInstanceOf[js.Dynamic].realpathSync.native(p).asInstanceOf[String]

  def getResource(path: String): Option[Resource] =
    try
      val p = NodePath.resolve(root, "." + (if path.startsWith("/") then path else "/" + path))
      if !(p == root || p.startsWith(root + NodePath.sep)) || !NodeFs.existsSync(p) then None
      else
        val real = NodeFs.realpathSync(p)
        if !(real == realRoot || real.startsWith(realRoot + NodePath.sep)) then None
        else if path.dropWhile(_ == '/').contains("//") then None
        else if NodePath.relative(storedRoot, native(p)) != NodePath.relative(realRoot, real) then None
        else Some(new NodeFileResource(path, p, NodeFs.statSync(p)))
    catch case NonFatal(_) => None

private final class NodeFileResource(val path: String, file: String, stat: js.Dynamic) extends Resource:
  val isDirectory: Boolean       = stat.isDirectory().asInstanceOf[Boolean]
  val contentLength: Long        = if isDirectory then 0L else stat.size.asInstanceOf[Double].toLong
  val lastModified: Option[Long] = Some(stat.mtimeMs.asInstanceOf[Double].toLong)
  override def filePath: Option[String] = if isDirectory then None else Some(file)
  def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
    def failed(err: js.Any): Boolean = err != null && !js.isUndefined(err)
    NodeFs.open(file, "r", (err: js.Any, fd: Int) =>
      if failed(err) then onError(js.JavaScriptException(err))
      else
        val buffer = new Uint8Array(length.toInt)
        // A read may give less than it was asked for; nothing at all is the end of a file that became shorter.
        def more(at: Int): Unit =
          if at == buffer.length then close(at)
          else
            NodeFs.read(fd, buffer, at, buffer.length - at, offset.toDouble + at, (err: js.Any, n: Int, _: js.Any) =>
              if failed(err) then
                NodeFs.close(fd, (_: js.Any) => ())
                onError(js.JavaScriptException(err))
              else if n == 0 then close(at)
              else more(at + n)
            )
        def close(n: Int): Unit =
          NodeFs.close(fd, (_: js.Any) => ())
          onData(Bytes.toScala(if n == buffer.length then buffer else buffer.subarray(0, n)))
        more(0)
    )

@js.native
@JSImport("node:zlib", JSImport.Namespace)
private object NodeZlib extends js.Object:
  def deflateRawSync(buffer: Uint8Array, options: js.Object): Uint8Array = js.native
  def crc32(data: Uint8Array, value: Double): Double                     = js.native
  val constants: js.Dynamic                                              = js.native

/** gzip through `node:zlib`, one member for the whole body. Node's synchronous deflater has no stream that outlives a
  * call, so each part is deflated on its own and flushed to a byte boundary, as `pigz` does it: the blocks of the parts
  * follow each other, then an empty last block, the checksum and the length. A member per part, which RFC 1952 2.2
  * allows and 1.0 wrote, is not read by every client: Chromium stops after the first.
  */
private[http] final class NodeGzip extends Compressor:
  private val flushed = js.Dynamic.literal(finishFlush = NodeZlib.constants.Z_SYNC_FLUSH)
  private var header  = true
  private var crc     = 0.0
  private var size    = 0.0

  private def start(body: Array[Byte]): Array[Byte] =
    if header then
      header = false
      Array[Byte](0x1f, 0x8b.toByte, 8, 0, 0, 0, 0, 0, 0, 0xff.toByte) ++ body
    else body

  def part(bytes: Array[Byte]): Array[Byte] =
    val data = Bytes.toJS(bytes)
    crc = NodeZlib.crc32(data, crc)
    size += bytes.length
    start(Bytes.toScala(NodeZlib.deflateRawSync(data, flushed)))

  def end(): Array[Byte] =
    def little(v: Double): Array[Byte] =
      val n = (v % 4294967296.0).toLong
      Array.tabulate(4)(i => ((n >>> (8 * i)) & 0xff).toByte)
    start(Array[Byte](3, 0) ++ little(crc) ++ little(size))
