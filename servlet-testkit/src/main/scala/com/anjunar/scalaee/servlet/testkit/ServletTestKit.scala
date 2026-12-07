package com.anjunar.scalaee.servlet.testkit

import scala.collection.mutable

import com.anjunar.scalaee.http.handlers.PathHandler
import com.anjunar.scalaee.http.testing.{InMemoryEngine, ManualScheduler, TestRequest, TestResponse}
import com.anjunar.scalaee.http.{HttpServer, Methods}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, DeploymentManager, Servlets}

/** The test kit (docs/ARCHITECTURE.md 4.1, 6.4): a deployment run on the in-memory engine, requests and responses as
  * values, no socket and no test framework. Shared code, so a test gives the same result on the JVM and on Node.js.
  *
  * {{{
  * val server = ServletTestKit.deploy(Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello")))
  * val r      = server.get("/hello")
  * assert(r.status == 200 && r.text == "Hello")
  * server.stop()
  * }}}
  */
object ServletTestKit:
  /** Deploys and starts `info` on an in-memory engine.
    *
    * `blocking`: whether the exchange can block, so that synchronous servlets run under contract A (7.3); without, they
    * run under contract B, as on Node.js linked to JavaScript. `autoRun`: whether the turns a request queues (an
    * asynchronous completion, a listener) run before `send` returns; without, the test runs them with `scheduler`.
    * `startMillis`: the scheduler's clock at the start, which the session times and the timeouts read.
    */
  def deploy(info: DeploymentInfo, blocking: Boolean = false, autoRun: Boolean = true, startMillis: Long = 0L): TestServer =
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val handler = manager.start()
    val root    = if info.contextPath.isEmpty then handler else new PathHandler().addPrefixPath(info.contextPath, handler)
    val engine  = new InMemoryEngine(new ManualScheduler(startMillis), blocking, autoRun)
    val server  = new TestServer(engine, manager)
    HttpServer.builder.engine(engine).setHandler(root)
      .onError((_, t) => server.failed(t))
      .build().start()
    server

/** A deployment on the in-memory engine. One execution: a test drives it from one thread. */
final class TestServer private[testkit] (val engine: InMemoryEngine, val manager: DeploymentManager):
  private val failures = mutable.ArrayBuffer.empty[Throwable]

  private[testkit] def failed(t: Throwable): Unit = failures += t

  /** What reached the server's error listener so far: failures no servlet and no error page answered. */
  def errors: Seq[Throwable] = failures.toSeq

  /** The scheduler the engine runs on: queued turns, timers and the clock. */
  def scheduler: ManualScheduler = engine.scheduler

  /** Moves the clock forward and runs every turn and timer due on the way. */
  def advance(millis: Long): Unit = engine.scheduler.advance(millis)

  /** Runs every queued turn; returns how many ran. */
  def runAll(): Int = engine.scheduler.runAll()

  /** The client of `response` goes away while its request is open (XR-RS1 point 10): the request's listeners hear
    * `onError` with a `ClientAbortException`, then it completes. False if the response had ended.
    */
  def disconnect(response: TestResponse): Boolean = engine.disconnect(response)

  /** Serves one request. The response may still be open if the request went asynchronous and `autoRun` is off. */
  def send(request: TestRequest): TestResponse = engine.send(request)

  def get(target: String, headers: (String, String)*): TestResponse = send(TestRequest.get(target, headers*))

  def post(target: String, body: String, contentType: String, headers: (String, String)*): TestResponse =
    send(TestRequest.post(target, body, (("Content-Type" -> contentType) +: headers)*))

  def request(method: String, target: String, body: Array[Byte] = Array.emptyByteArray, headers: Seq[(String, String)] = Nil): TestResponse =
    val length = if body.isEmpty && method != Methods.Post && method != Methods.Put then Nil else Seq("Content-Length" -> body.length.toString)
    send(TestRequest(method, target, (("Host" -> "localhost") +: length) ++ headers, body))

  /** A client that keeps the cookies the server sets, as a browser does: for tests of sessions and logins. */
  def client(): TestClient = new TestClient(this)

  /** Stops the deployment: `destroy` of every servlet and filter, the context's listeners, the sessions. */
  def stop(): Unit = manager.stop()

/** A client with a cookie jar: every `Set-Cookie` of a response is kept (a `Max-Age` of 0 or less removes it), and
  * every request carries what is kept in a `Cookie` header. Paths, domains and expiry by date are not looked at: one
  * client talks to one deployment.
  */
final class TestClient private[testkit] (server: TestServer):
  private val jar = mutable.LinkedHashMap.empty[String, String]

  /** The cookies kept, by name. */
  def cookies: Map[String, String] = jar.toMap

  def send(request: TestRequest): TestResponse =
    val withCookies =
      if jar.isEmpty then request
      else request.copy(headers = request.headers.filterNot(_._1.equalsIgnoreCase("Cookie")) :+ ("Cookie" -> jar.map((n, v) => s"$n=$v").mkString("; ")))
    val response = server.send(withCookies)
    response.headerValues("Set-Cookie").foreach(keep)
    response

  def get(target: String, headers: (String, String)*): TestResponse = send(TestRequest.get(target, headers*))

  def post(target: String, body: String, contentType: String, headers: (String, String)*): TestResponse =
    send(TestRequest.post(target, body, (("Content-Type" -> contentType) +: headers)*))

  private def keep(header: String): Unit =
    val parts = header.split(';').map(_.trim)
    val eq    = parts(0).indexOf('=')
    if eq > 0 then
      val name    = parts(0).substring(0, eq)
      val value   = parts(0).substring(eq + 1)
      val removed = parts.drop(1).exists { a =>
        val i = a.indexOf('=')
        i > 0 && a.substring(0, i).trim.equalsIgnoreCase("Max-Age") && a.substring(i + 1).trim.toLongOption.exists(_ <= 0)
      }
      if removed then jar.remove(name) else jar(name) = value

