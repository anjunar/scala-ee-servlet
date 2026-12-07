package com.anjunar.scalaee.servlet.container.internal

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, Charset, CodingErrorAction}
import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.HttpStatusException
import com.anjunar.scalaee.servlet.http.Part

/** A failure that names the status its request is answered with when nothing handles it (8.7). */
private[container] trait HasStatus:
  def status: Int

/** The `IllegalStateException` of Servlet 6.1 for a request body that cannot be read as parameters or parts: 400 for a
  * malformed one, 413 for one beyond a limit (Spec 3.1, 3.2; docs/ARCHITECTURE.md 8.8, 14).
  */
private[container] final class RequestBodyException(val status: Int, message: String, cause: Throwable = null)
    extends IllegalStateException(message, cause) with HasStatus

/** The body of an HTML form, `application/x-www-form-urlencoded` (Spec 3.1.1). Read strictly, as Servlet 6.1 asks: a
  * broken escape, bytes that are not text in the charset, a pair without a name or more pairs than the limit fail the
  * call that asked for parameters.
  */
private[container] object Forms:
  private def bad(message: String, cause: Throwable = null) = new RequestBodyException(400, message, cause)

  private def hex(b: Byte): Int =
    if b >= '0' && b <= '9' then b - '0'
    else if b >= 'a' && b <= 'f' then b - 'a' + 10
    else if b >= 'A' && b <= 'F' then b - 'A' + 10
    else -1

  /** Adds the pairs of `body` to `into`; `count` parameters exist already, `max` is the limit of the request. */
  def parse(body: Array[Byte], charset: Charset, into: mutable.LinkedHashMap[String, mutable.ArrayBuffer[String]], count: Int, max: Int): Unit =
    val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val bytes   = new ByteArrayOutputStream(64)

    def text(from: Int, to: Int): String =
      bytes.reset()
      var i = from
      while i < to do
        val b = body(i)
        if b == '+' then { bytes.write(' '); i += 1 }
        else if b == '%' then
          if i + 2 >= to || hex(body(i + 1)) < 0 || hex(body(i + 2)) < 0 then throw bad("a form parameter has a broken percent escape")
          bytes.write(hex(body(i + 1)) * 16 + hex(body(i + 2)))
          i += 3
        else { bytes.write(b); i += 1 }
      try decoder.decode(ByteBuffer.wrap(bytes.toByteArray)).toString
      catch case e: CharacterCodingException => throw bad(s"a form parameter is not text in ${charset.name}", e)

    var n = count
    var i = 0
    while i < body.length do
      var end = i
      while end < body.length && body(end) != '&' do end += 1
      if end > i then
        var eq = i
        while eq < end && body(eq) != '=' do eq += 1
        if eq == i then throw bad("a form parameter has no name")
        val name  = text(i, eq)
        val value = if eq < end then text(eq + 1, end) else ""
        n += 1
        if n > max then throw bad(s"the request has more than $max parameters")
        into.getOrElseUpdate(name, mutable.ArrayBuffer.empty) += value
      i = end + 1

/** `multipart/form-data` (RFC 7578; Spec 3.2): one parser for both contracts of 7.3. It reads a stream, so a body that
  * is not buffered is never whole in memory; where the body is buffered, the parts are slices of it.
  */
private[container] object Multipart:
  final class Limits(val maxRequestSize: Long, val maxPartSize: Long, val maxParts: Int, val maxHeaderBytes: Int)

  def tooLarge(message: String): RequestBodyException = new RequestBodyException(413, message)
  def malformed(message: String): HttpStatusException = new HttpStatusException(400, message)

  /** The content of a part. */
  trait PartData:
    def size: Long
    def open(): InputStream
    /** Stores the content at `fileName`, resolved against `location` when relative. */
    def writeTo(location: String, fileName: String): Unit
    def delete(): Unit

  /** A part's content on the platform's file system, beyond the threshold (the JVM; Node.js keeps parts in memory). */
  trait SpillFile extends PartData:
    def write(b: Array[Byte], off: Int, len: Int): Unit
    def close(): Unit

  final class BytesData(bytes: Array[Byte], off: Int, len: Int) extends PartData:
    def size: Long          = len.toLong
    def open(): InputStream = new ByteArrayInputStream(bytes, off, len)
    def writeTo(location: String, fileName: String): Unit = MultipartPlatform.writeBytes(location, fileName, bytes, off, len)
    def delete(): Unit      = ()

  /** Where a part's content goes while it is parsed. */
  abstract class Sink:
    def write(b: Array[Byte], off: Int, len: Int): Unit
    /** The part is complete: it began at `start` of the body and is `length` bytes long. */
    def finish(start: Long, length: Long): PartData
    def discard(): Unit

  /** The body is in memory already (contract B): a part is a slice of it. */
  final class SliceSink(body: Array[Byte]) extends Sink:
    def write(b: Array[Byte], off: Int, len: Int): Unit = ()
    def finish(start: Long, length: Long): PartData     = new BytesData(body, start.toInt, length.toInt)
    def discard(): Unit                                 = ()

  /** The body is read as it arrives (contract A): a part stays in memory up to `threshold` bytes; a file part beyond it
    * goes to a temporary file where the platform has one.
    */
  final class StoreSink(threshold: Int, file: Boolean, location: String) extends Sink:
    private var buffer            = new Array[Byte](256)
    private var count             = 0
    private var spill: SpillFile  = null
    private var mayspill          = file

    def write(b: Array[Byte], off: Int, len: Int): Unit =
      if spill == null && mayspill && count.toLong + len > threshold then
        MultipartPlatform.spill(location) match
          case Some(f) =>
            f.write(buffer, 0, count)
            spill = f
            buffer = null
          case None => mayspill = false
      if spill != null then spill.write(b, off, len)
      else
        if count + len > buffer.length then buffer = java.util.Arrays.copyOf(buffer, math.max(buffer.length * 2, count + len))
        System.arraycopy(b, off, buffer, count, len)
        count += len

    def finish(start: Long, length: Long): PartData =
      if spill != null then
        spill.close()
        spill
      else new BytesData(buffer, 0, count)

    def discard(): Unit = if spill != null then spill.delete()

  /** The header section of a part. */
  final class Head(val headers: Seq[(String, String)]):
    def getAll(name: String): Seq[String] = headers.collect { case (n, v) if n.equalsIgnoreCase(name) => v }
    def get(name: String): Option[String] = getAll(name).headOption
    private val disposition               = get("Content-Disposition").getOrElse("")
    private val parameters                = Text.parameters(disposition)
    val isFormData: Boolean               = Text.mediaType(disposition) == "form-data"
    val name: Option[String]              = parameters.collectFirst { case ("name", v) => v }
    val fileName: Option[String]          = parameters.collectFirst { case ("filename", v) => v }

  /** The prefix function of Knuth, Morris and Pratt for `pattern`. */
  private def prefixes(pattern: Array[Byte]): Array[Int] =
    val f = new Array[Int](pattern.length)
    var k = 0
    var i = 1
    while i < pattern.length do
      while k > 0 && pattern(i) != pattern(k) do k = f(k - 1)
      if pattern(i) == pattern(k) then k += 1
      f(i) = k
      i += 1
    f

  private final class Reader(in: InputStream, limits: Limits):
    private val buf   = new Array[Byte](8192)
    private var pos   = 0
    private var limit = 0
    private var total = 0L
    /** The length of what the last `until` passed over. */
    var passed        = 0L

    /** The offset in the body of the next byte. */
    def offset: Long = total - (limit - pos)

    private def fill(): Boolean =
      if pos < limit then true
      else
        val n = in.read(buf, 0, buf.length)
        if n <= 0 then false
        else
          total += n
          if limits.maxRequestSize >= 0 && total > limits.maxRequestSize then
            throw tooLarge(s"the request is larger than the ${limits.maxRequestSize} bytes its multipart configuration allows")
          pos = 0
          limit = n
          true

    def next(): Int =
      if fill() then
        val b = buf(pos) & 0xff
        pos += 1
        b
      else -1

    /** Passes over the body up to and including `delimiter`, giving what comes before it to `sink`; `matched` bytes of
      * the delimiter count as read already. False if the body ends first.
      */
    def until(delimiter: Array[Byte], failure: Array[Int], matched: Int, sink: Sink, max: Long, what: => String): Boolean =
      var k      = matched
      var found  = false
      var ended  = false
      var length = 0L
      def emit(b: Array[Byte], off: Int, len: Int): Unit =
        if len > 0 then
          length += len
          if max >= 0 && length > max then throw tooLarge(s"$what is larger than the $max bytes its multipart configuration allows")
          if sink != null then sink.write(b, off, len)
      while !found && !ended do
        if !fill() then ended = true
        else if k == 0 then
          // Nothing of the delimiter is held: everything up to its first byte is content, copied at once.
          val first = delimiter(0)
          var i     = pos
          while i < limit && buf(i) != first do i += 1
          emit(buf, pos, i - pos)
          pos = i
          if pos < limit then
            pos += 1
            k = 1
        else
          val b = buf(pos)
          pos += 1
          while k > 0 && delimiter(k) != b do
            val f = failure(k - 1)
            emit(delimiter, 0, k - f)
            k = f
          if delimiter(k) == b then k += 1 else emit(buf, pos - 1, 1)
        if k == delimiter.length then found = true
      passed = length
      found

  /** Parses the body in `in`. `open` gives the sink of a part from its head. Parts come in the body's order. On a
    * failure every part read so far is deleted.
    */
  def parse(in: InputStream, boundary: String, limits: Limits, open: Head => Sink): Seq[(Head, PartData)] =
    val delimiter = ("\r\n--" + boundary).getBytes(UTF_8)
    val failure   = prefixes(delimiter)
    val reader    = new Reader(in, limits)
    val parts     = mutable.ArrayBuffer.empty[(Head, PartData)]
    var sink: Sink = null
    try
      // The first delimiter may open the body, without the line break that belongs to every other one.
      if !reader.until(delimiter, failure, 2, null, -1L, "the preamble") then throw malformed("the multipart body has no boundary line")
      var more = true
      while more do
        var c = reader.next()
        if c == '-' then
          if reader.next() != '-' then throw malformed("a boundary line of the multipart body is broken")
          more = false
        else
          while c == ' ' || c == '\t' do c = reader.next()
          if c != '\r' || reader.next() != '\n' then throw malformed("a boundary line of the multipart body is not ended by CRLF")
          if parts.length >= limits.maxParts then throw tooLarge(s"the request has more than ${limits.maxParts} parts")
          val head = new Head(headers(reader, limits))
          if !head.isFormData || head.name.isEmpty then throw malformed("a part has no Content-Disposition: form-data with a name (RFC 7578 4.2)")
          sink = open(head)
          val start = reader.offset
          if !reader.until(delimiter, failure, 0, sink, limits.maxPartSize, s"the part ${head.name.get}") then
            throw malformed("the multipart body ends inside a part")
          parts += head -> sink.finish(start, reader.passed)
          sink = null
      parts.toSeq
    catch
      case NonFatal(t) =>
        if sink != null then quietly(sink.discard())
        parts.foreach((_, d) => quietly(d.delete()))
        throw t

  private def quietly(body: => Unit): Unit =
    try body
    catch case NonFatal(_) => ()

  /** The header lines of a part, up to the empty line. */
  private def headers(reader: Reader, limits: Limits): Seq[(String, String)] =
    val out  = mutable.ArrayBuffer.empty[(String, String)]
    val line = new ByteArrayOutputStream(128)
    var size = 0
    var done = false
    while !done do
      line.reset()
      var c = reader.next()
      while c != '\r' do
        if c < 0 then throw malformed("the multipart body ends inside the headers of a part")
        if c == '\n' then throw malformed("a header line of a part is not ended by CRLF")
        size += 1
        if size > limits.maxHeaderBytes then throw tooLarge(s"the headers of a part are larger than ${limits.maxHeaderBytes} bytes")
        line.write(c)
        c = reader.next()
      if reader.next() != '\n' then throw malformed("a header line of a part is not ended by CRLF")
      if line.size == 0 then done = true
      else
        val text  = new String(line.toByteArray, UTF_8)
        val colon = text.indexOf(':')
        if colon <= 0 || text.charAt(0) == ' ' || text.charAt(0) == '\t' then throw malformed("a header line of a part is broken")
        out += text.substring(0, colon).trim -> text.substring(colon + 1).trim
    out.toSeq

/** A part as a servlet sees it (Spec 3.2). */
private[container] final class ContainerPart(head: Multipart.Head, data: Multipart.PartData, location: String) extends Part:
  def name: String                            = head.name.get
  def submittedFileName: Option[String]       = head.fileName
  def contentType: Option[String]             = head.get("Content-Type")
  def size: Long                              = data.size
  def inputStream: InputStream                = data.open()
  def getHeader(name: String): Option[String] = head.get(name)
  def getHeaders(name: String): Seq[String]   = head.getAll(name)
  def headerNames: Seq[String]                = head.headers.map(_._1).distinct
  def write(fileName: String): Unit           = data.writeTo(location, fileName)
  def delete(): Unit                          = data.delete()

  /** The content as text, for a part that is a form field: in the part's charset, else `default`. */
  def text(default: Charset): String =
    val charset = contentType.flatMap(Text.charsetOf).map(Text.checkCharset).getOrElse(default)
    val in      = data.open()
    try new String(in.readAllBytes(), charset)
    finally in.close()
