package com.anjunar.scalaee.http

/** A static resource: a file, an entry of the class path, bytes in memory (docs/ARCHITECTURE.md 5.4, 6.5). Its bytes
  * are read on demand and asynchronously, so that one interface serves the JVM and Node.js.
  */
trait Resource:
  /** The path under its manager, with a leading slash. */
  def path: String

  /** The last segment of the path. */
  def name: String = path.substring(path.lastIndexOf('/') + 1)

  def isDirectory: Boolean

  /** The length in bytes; 0 for a directory. */
  def contentLength: Long

  /** Milliseconds since the epoch, if the store knows. */
  def lastModified: Option[Long]

  /** A strong entity tag, quoted, if the store can give one; by default from the length and the modification time. */
  def eTag: Option[String] =
    lastModified.map(m => "\"" + java.lang.Long.toHexString(contentLength) + "-" + java.lang.Long.toHexString(m) + "\"")

  /** The absolute path of a plain file in the platform's file system, so that an engine sends it without copying it
    * into Scala arrays (6.5: `FileChannel.transferTo`, a read stream on Node.js).
    */
  def filePath: Option[String] = scala.None

  /** The same content in content codings prepared ahead, such as `"br"` and `"gzip"`, the one to prefer first. Only the
    * handler that answers a request asks for it: a `ResourceHandler` sends the one the client accepts.
    * `ResourceManager.precompressed` finds them beside the file.
    */
  def encodings: Seq[(String, Resource)] = Nil

  /** Reads `length` bytes from `offset` and gives them to `onData` once, or calls `onError`. */
  def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit

/** Where a `ResourceHandler` finds resources (5.4). An SPI: in memory here, a directory on each platform
  * (`ResourceManager.directory`), the class path on the JVM.
  */
trait ResourceManager:
  /** The resource at `path` (decoded, normalised, with a leading slash), if there is one. */
  def getResource(path: String): Option[Resource]

  /** These resources, each file with the compressed ones a build left beside it: `main.js.br` (Brotli) and `main.js.gz`
    * (gzip) are sent for `main.js` to a client that accepts them, so that no request pays for the compression, and none
    * waits for it.
    *
    * Not by default, because it gives the two suffixes a meaning: in a directory that others write to, whoever stores
    * `report.txt.gz` would say what a browser gets for `report.txt`. A compressed file more than two seconds older than
    * its file is of an earlier version and is left alone; that much a copy or an archive may move the times.
    */
  def precompressed: ResourceManager = new ResourceManager.Precompressed(this)

object ResourceManager:
  /** Resources from bytes in memory, for tests and for small embedded content. */
  def inMemory(entries: Map[String, Array[Byte]], lastModified: Long): ResourceManager =
    val files = entries.map((p, b) => (if p.startsWith("/") then p else "/" + p) -> b)
    val dirs  = files.keys.flatMap(p => p.split('/').toSeq.drop(1).dropRight(1).scanLeft("")(_ + "/" + _).drop(1)).toSet
    (path: String) =>
      val p = if path.length > 1 && path.endsWith("/") then path.dropRight(1) else path
      files.get(p) match
        case Some(bytes) => Some(BytesResource(p, bytes, lastModified))
        case scala.None if p == "/" || p.isEmpty || dirs.contains(p) => Some(DirectoryResource(if p.isEmpty then "/" else p, lastModified))
        case scala.None => scala.None

  /** A directory of the platform's file system; `path` is resolved against it and may not leave it. */
  def directory(root: String): ResourceManager = internal.Platform.directoryResources(root)

  private final case class BytesResource(path: String, bytes: Array[Byte], modified: Long) extends Resource:
    def isDirectory: Boolean        = false
    def contentLength: Long         = bytes.length.toLong
    def lastModified: Option[Long]  = Some(modified)
    def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
      onData(java.util.Arrays.copyOfRange(bytes, offset.toInt, (offset + length).toInt))

  private final case class DirectoryResource(path: String, modified: Long) extends Resource:
    def isDirectory: Boolean       = true
    def contentLength: Long        = 0L
    def lastModified: Option[Long] = Some(modified)
    def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
      onError(new java.io.IOException(s"$path is a directory"))

  /** `precompressed`: the lookups happen when a request asks for the codings, not for every resource that is found. */
  private final class Precompressed(resources: ResourceManager) extends ResourceManager:
    def getResource(path: String): Option[Resource] = resources.getResource(path).map(r => if r.isDirectory then r else new WithEncodings(r))
    override def precompressed: ResourceManager     = this

    private final class WithEncodings(file: Resource) extends Resource:
      def path: String                      = file.path
      override def name: String             = file.name
      def isDirectory: Boolean              = false
      def contentLength: Long               = file.contentLength
      def lastModified: Option[Long]        = file.lastModified
      override def eTag: Option[String]     = file.eTag
      override def filePath: Option[String] = file.filePath
      def read(offset: Long, length: Long, onData: Array[Byte] => Unit, onError: Throwable => Unit): Unit =
        file.read(offset, length, onData, onError)

      override def encodings: Seq[(String, Resource)] =
        Precompressed.Suffixes.flatMap((coding, suffix) => resources.getResource(file.path + suffix).filter(current).map(coding -> _))

      private def current(r: Resource): Boolean =
        !r.isDirectory && r.contentLength > 0 && r.lastModified.forall(m => file.lastModified.forall(_ - m <= Precompressed.Tolerance))

  private object Precompressed:
    /** Brotli first: of the same text it is the smaller one. */
    val Suffixes: Seq[(String, String)] = Seq("br" -> ".br", "gzip" -> ".gz")
    val Tolerance: Long                 = 2000L
