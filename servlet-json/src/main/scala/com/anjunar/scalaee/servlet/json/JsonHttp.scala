package com.anjunar.scalaee.servlet.json

import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

import com.anjunar.scalaee.http.{Headers, HttpServerExchange}
import com.anjunar.scalaee.json.{Json, JsonSyntaxException, Limits}
import com.anjunar.scalaee.servlet.{FilterChain, ServletException}
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServletRequest, HttpServletResponse}

/** JSON on the core's exchange and on the servlet's request and response (docs/ARCHITECTURE.md 12.3). A document is a
  * tree in memory, so a body is read whole, within the entity limit of the exchange (14); the text is UTF-8 (RFC 8259
  * 8.1), whatever charset the request declares.
  */
object JsonHttp:
  val MediaType        = "application/json"
  val ProblemMediaType = "application/problem+json"

  extension (exchange: HttpServerExchange)
    /** The body as a JSON value. The future fails with a [[JsonSyntaxException]] when the body is no JSON and with the
      * core's failure when it is over the entity limit or the client goes away.
      */
    def receiveJson(limits: Limits = Limits.default): Future[Json] =
      exchange.requestReceiver.receiveFullBytes().map(bytes => Json.parse(new String(bytes, UTF_8), limits))(using ExecutionContext.parasitic)

    /** Sends `json` as the whole response, compact, with `Content-Type: application/json`. */
    def sendJson(json: Json): Unit =
      exchange.responseHeaders.put(Headers.ContentType, MediaType)
      exchange.responseSender.send(json.render)

  extension (request: HttpServletRequest)
    /** The body as a JSON value, read through the request's stream: under contract B from memory, under A as it arrives
      * (7.3). A [[JsonSyntaxException]] when it is no JSON; [[JsonProblems]] turns that into a 400.
      */
    def json: Json = json(Limits.default)

    def json(limits: Limits): Json = Json.parse(new String(request.inputStream.readAllBytes(), UTF_8), limits)

  extension (response: HttpServletResponse)
    /** Writes `json` compact, with `Content-Type: application/json`. */
    def writeJson(json: Json): Unit =
      response.contentType = MediaType
      val bytes = json.render.getBytes(UTF_8)
      response.outputStream.write(bytes, 0, bytes.length)

/** Problem documents, RFC 9457: `type`, `title`, `status`, `detail` and members of the application's own. */
object Problem:
  /** The document; `type` defaults to `about:blank` (RFC 9457 4.2), which leaves the title to the status. */
  def apply(status: Int, title: String, detail: Option[String] = None, `type`: String = "about:blank", members: Seq[(String, Json)] = Nil): Json =
    Json.Obj((Seq(
      "type"   -> Json.Str(`type`),
      "title"  -> Json.Str(title),
      "status" -> Json.Num(status.toString)
    ) ++ detail.map(d => "detail" -> Json.Str(d)) ++ members)*)

  /** The document for a body that is no JSON: 400 with the reason, line and column. */
  def of(e: JsonSyntaxException): Json =
    apply(400, "Bad Request", Some(s"the body is no JSON: ${e.getMessage}"), members = Seq(
      "line"   -> Json.Num(e.line.toString),
      "column" -> Json.Num(e.column.toString)
    ))

  /** Answers the exchange with `problem` as `application/problem+json`. */
  def respond(exchange: HttpServerExchange, problem: Json): Unit =
    exchange.statusCode = statusOf(problem)
    exchange.responseHeaders.put(Headers.ContentType, JsonHttp.ProblemMediaType)
    exchange.responseSender.send(problem.render)

  def respond(exchange: HttpServerExchange, status: Int, title: String, detail: String): Unit =
    respond(exchange, apply(status, title, Some(detail)))

  /** Answers the servlet's response with `problem` in place of what was there: the response is reset first (Spec 5.1),
    * so what the servlet wrote, its headers and its choice of writer or stream are dropped. An `IllegalStateException`
    * once the response is committed.
    */
  def respond(response: HttpServletResponse, problem: Json): Unit =
    response.reset()
    response.status = statusOf(problem)
    response.contentType = JsonHttp.ProblemMediaType
    val bytes = problem.render.getBytes(UTF_8)
    response.outputStream.write(bytes, 0, bytes.length)

  private def statusOf(problem: Json): Int = problem match
    case o: Json.Obj => o.fields.collectFirst { case ("status", n: Json.Num) => n.toDouble.toInt }.getOrElse(500)
    case _           => 500

/** A filter that answers a [[JsonSyntaxException]] from the chain, directly or as the cause of a `ServletException`,
  * with 400 and its problem document, as long as the response is not committed. Everything else passes through.
  */
final class JsonProblems extends HttpFilter:
  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    try chain.doFilter(request, response)
    catch
      case NonFatal(t) =>
        syntaxError(t) match
          case Some(e) if !response.isCommitted => Problem.respond(response, Problem.of(e))
          case _                                => throw t

  private def syntaxError(t: Throwable): Option[JsonSyntaxException] = t match
    case e: JsonSyntaxException                             => Some(e)
    case s: ServletException if s.getCause != null && (s.getCause ne s) => syntaxError(s.getCause)
    case _                                                  => None
