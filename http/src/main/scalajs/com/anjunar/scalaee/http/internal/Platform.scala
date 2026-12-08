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
    NodeFs.readFile(file, (err: js.Any, data: Uint8Array) =>
      if err != null && !js.isUndefined(err) then onError(js.JavaScriptException(err))
      else onData(Bytes.toScala(data.subarray(offset.toInt, (offset + length).toInt)))
    )

@js.native
@JSImport("node:zlib", JSImport.Namespace)
private object NodeZlib extends js.Object:
  def gzipSync(buffer: Uint8Array): Uint8Array = js.native

/** gzip through `node:zlib`: Node's synchronous deflater has no stream that outlives a call, so each part is a gzip
  * member of its own, as RFC 1952 2.2 allows; a decoder reads the members as one body.
  */
private[http] final class NodeGzip extends Compressor:
  private var any = false
  def part(bytes: Array[Byte]): Array[Byte] =
    any = true
    Bytes.toScala(NodeZlib.gzipSync(Bytes.toJS(bytes)))
  def end(): Array[Byte] = if any then Array.emptyByteArray else Bytes.toScala(NodeZlib.gzipSync(Bytes.toJS(Array.emptyByteArray)))
