package com.anjunar.scalaee.servlet.s0.http

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}

import scala.collection.mutable
import scala.concurrent.ExecutionContext

/** A deterministic scheduler: tasks run in the order they were posted, when the test says so (6.4). */
final class Scheduler extends ExecutionContext:
  private val queue                       = mutable.Queue.empty[() => Unit]
  def post(task: () => Unit): Unit        = queue.enqueue(task)
  def execute(runnable: Runnable): Unit   = queue.enqueue(() => runnable.run())
  def reportFailure(cause: Throwable): Unit = println(s"scheduler: failure ${cause.getClass.getSimpleName}: ${cause.getMessage}")
  def pending: Int                        = queue.size
  def runOne(): Boolean                   = if queue.isEmpty then false else { queue.dequeue()(); true }
  def runAll(): Int =
    var n = 0
    while runOne() do n += 1
    n

final case class TestRequest(
    method: String,
    target: String,
    headers: Seq[(String, String)] = Nil,
    body: Array[Byte] = Array.emptyByteArray,
    chunkSize: Int = Int.MaxValue,
    secure: Boolean = false
)

final class TestResponse:
  var status                        = 0
  var headers: Seq[(String, String)] = Nil
  var contentLength: Option[Long]   = None
  val body                          = new ByteArrayOutputStream()
  var complete                      = false
  var aborted: Option[String]       = None
  val events                        = mutable.ArrayBuffer.empty[String]
  def header(name: String): Option[String] = headers.find(h => Ascii.lower(h._1) == Ascii.lower(name)).map(_._2)
  def text: String                  = new String(body.toByteArray, java.nio.charset.StandardCharsets.UTF_8)

/** 6.4: requests as values, responses as values, no socket. Asynchronous parts run on the given scheduler. With
  * `blocking` the exchange offers streams (the JVM's contract A on this engine); without, it does not (Node's rows).
  */
final class InMemoryEngine(handler: HttpHandler, scheduler: Scheduler, blocking: Boolean):
  var errors: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty

  def send(request: TestRequest): TestResponse =
    val response = new TestResponse
    val headers  = new HeaderMap
    request.headers.foreach((n, v) => headers.add(n, v))
    val connection = new InMemoryConnection(request, response, scheduler, blocking)
    val exchange   = new HttpServerExchange(connection, request.method, request.target, "HTTP/1.1", headers, if request.secure then "https" else "http")
    exchange.errorListener = (_, t) => errors += s"${t.getClass.getSimpleName}: ${t.getMessage}"
    Connectors.executeRootHandler(handler, exchange)
    response

private final class InMemoryConnection(request: TestRequest, response: TestResponse, scheduler: Scheduler, blocking: Boolean)
    extends EngineConnection:
  private var offset  = 0
  private var paused  = false
  private var onData: Array[Byte] => Unit = _ => ()
  private var onEnd: () => Unit           = () => ()
  private var ended   = false

  def startBody(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
    onData = data
    onEnd = end
    if request.headers.exists((n, v) => Ascii.lower(n) == "expect" && Ascii.lower(v) == "100-continue") then
      response.events += "100-continue"
    pump()

  private def pump(): Unit =
    while !paused && offset < request.body.length do
      val n     = math.min(request.chunkSize, request.body.length - offset)
      val chunk = java.util.Arrays.copyOfRange(request.body, offset, offset + n)
      offset += n
      onData(chunk)
    if !paused && !ended && offset >= request.body.length then
      ended = true
      onEnd()

  def pauseBody(): Unit  = paused = true
  def resumeBody(): Unit =
    if paused then
      paused = false
      scheduler.post(() => pump())

  def writeHead(status: Int, headers: Seq[(String, String)], contentLength: Option[Long]): Unit =
    response.status = status
    response.headers = headers
    response.contentLength = contentLength
    response.events += s"head $status${contentLength.fold(" chunked")(l => s" length=$l")}"

  def writeBody(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit =
    // A HEAD response's body is dropped by the engine, as Undertow's HeadStreamSinkConduit does.
    if request.method != "HEAD" then response.body.write(bytes, 0, bytes.length)
    response.events += s"body ${bytes.length}${if request.method == "HEAD" then " dropped" else ""}"
    done()

  def finish(): Unit =
    response.complete = true
    response.events += "end"

  def abort(cause: Throwable): Unit =
    response.aborted = Some(cause.getClass.getSimpleName)
    response.events += "abort"

  def execute(task: () => Unit): Unit = scheduler.post(task)
  def canBlock: Boolean               = blocking
  def blockingInput(): InputStream    =
    if !blocking then throw new IllegalStateException("cannot block")
    if request.headers.exists((n, v) => Ascii.lower(n) == "expect" && Ascii.lower(v) == "100-continue") then
      response.events += "100-continue"
    new ByteArrayInputStream(request.body)
  def sourceAddress: String = "in-memory"
  def secure: Boolean       = request.secure
