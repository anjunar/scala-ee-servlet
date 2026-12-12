package com.anjunar.scalaee.servlet.container.internal

import java.io.{IOException, InputStream, OutputStream}
import java.nio.file.{Files, Path, StandardCopyOption}

/** The JVM's side of multipart (docs/ARCHITECTURE.md 8.8, 13): temporary files for parts beyond the threshold, and
  * `Part.write`. Platform code: the class-file scan of the shared code skips it.
  */
private[container] object MultipartPlatform:
  /** The multipart location: absolute as given, relative under the platform's temporary directory, which it is when
    * empty (Spec 3.2).
    */
  private def directory(location: String): Path =
    val temp = Path.of(System.getProperty("java.io.tmpdir"))
    if location.isEmpty then temp else temp.resolve(location)

  /** An absolute name as it is, a relative one below the location, which it may not leave (8.8): `..` or, on Windows, a
    * name that starts with a backslash would.
    */
  private def target(location: String, fileName: String): Path =
    val p = Path.of(fileName)
    if p.isAbsolute then p
    else
      val dir = directory(location).toAbsolutePath.normalize
      val to  = dir.resolve(p).normalize
      if !to.startsWith(dir) || to == dir then throw new IOException(s"'$fileName' is not below the multipart location")
      // The location is the container's to keep: it is created when the first part is stored in it.
      Files.createDirectories(dir)
      to

  def spill(location: String): Option[Multipart.SpillFile] =
    val dir = directory(location)
    Files.createDirectories(dir)
    Some(new JvmSpillFile(Files.createTempFile(dir, "scala-ee-part-", ".tmp")))

  def writeBytes(location: String, fileName: String, bytes: Array[Byte], off: Int, len: Int): Unit =
    val out = Files.newOutputStream(target(location, fileName))
    try out.write(bytes, off, len)
    finally out.close()

  private final class JvmSpillFile(file: Path) extends Multipart.SpillFile:
    private var out: OutputStream = new java.io.BufferedOutputStream(Files.newOutputStream(file))
    private var written           = 0L
    private var moved: Path       = null

    def write(b: Array[Byte], off: Int, len: Int): Unit =
      out.write(b, off, len)
      written += len

    def close(): Unit =
      if out != null then
        out.close()
        out = null

    def size: Long = written

    def open(): InputStream =
      if moved != null then throw new IOException(s"the part was written to $moved")
      Files.newInputStream(file)

    /** Moves the temporary file: the part's content is where the application wants it and nowhere else. */
    def writeTo(location: String, fileName: String): Unit =
      if moved != null then throw new IOException(s"the part was written to $moved")
      close()
      val to = target(location, fileName)
      Files.move(file, to, StandardCopyOption.REPLACE_EXISTING)
      moved = to

    def delete(): Unit =
      close()
      if moved == null then Files.deleteIfExists(file)
