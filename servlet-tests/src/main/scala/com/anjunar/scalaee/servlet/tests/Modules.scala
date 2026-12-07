package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*
import com.anjunar.scalaee.servlet.json.{JsonHttp, JsonProblems, Problem}
import com.anjunar.scalaee.servlet.json.JsonHttp.*
import com.anjunar.scalaee.servlet.testkit.ServletTestKit

import Program.*

/** S5's modules without CDI (docs/ARCHITECTURE.md 4.1, 12.3, 18.2): the test kit, and the JSON helpers on the
  * servlet's request and response and on the core's exchange, under both contracts.
  */
object Modules:
  def register(): Unit =
    scenario("kit-requests-as-values") {
      val server = ServletTestKit.deploy(Servlets.deployment
        .addServlet(Servlets.servlet("count", fn { (rq, rs) =>
          val session = rq.getSession()
          val n       = session.getAttribute("n").map(_.asInstanceOf[Int]).getOrElse(0) + 1
          session.setAttribute("n", n)
          rs.contentType = "text/plain"
          rs.writer.write(s"visit $n")
        }).addMapping("/count"))
        .addServlet(Servlets.servlet("fail", fn((_, _) => throw new IllegalStateException("broken"))).addMapping("/fail"))
        .addServlet(Servlets.servlet("later", fn { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.timeout = 0L
          ctx.start { rs.writer.write("later"); ctx.complete() }
        }).addMapping("/later").setAsyncSupported(true)), autoRun = false)
      say("-- without a client, every request is a new visitor")
      val a = server.get("/count")
      val b = server.get("/count")
      say(s"${a.status} '${a.text}', ${b.status} '${b.text}'")
      say("-- a client keeps the session cookie")
      val c = server.client()
      val visits = (1 to 3).map(_ => c.get("/count").text)
      say(s"${visits.mkString(", ")}; cookies kept: ${c.cookies.keySet.mkString(", ")}")
      say("-- a failure the error page answers, and the server's error listener")
      val f = server.get("/fail")
      say(s"status ${f.status}; errors ${server.errors.map(_.getClass.getSimpleName).mkString(", ")}")
      say("-- an asynchronous request without autoRun: open until the test runs the queued turns")
      val l = server.get("/later")
      say(s"complete ${l.complete}; pending ${server.scheduler.pending}")
      val ran = server.runAll()
      say(s"ran $ran; complete ${l.complete}; body '${l.text}'")
      server.stop()
      say(s"stopped: ${server.manager.state}")
    }

    scenario("json-helpers") {
      val echo = fn { (rq, rs) =>
        val doc = rq.json
        rs.writeJson(Json.Obj("got" -> doc, "contract" -> Json.Str(if rq.isBodyBuffered then "B" else "A")))
      }
      def deployment() = Servlets.deployment
        .addFilter(Servlets.filter("problems", new JsonProblems))
        .addFilterUrlMapping("problems", "/*")
        .addServlet(Servlets.servlet("echo", echo).addMapping("/echo"))
        .addServlet(Servlets.servlet("problem", fn { (_, rs) =>
          rs.writer.write("dropped")
          Problem.respond(rs, Problem(409, "Conflict", Some("the order was changed"), "https://example.com/conflict",
            Seq("version" -> Json.Num("7"))))
        }).addMapping("/problem"))
      for (label, blocking) <- Seq("contract B" -> false, "contract A" -> true) do
        say(s"-- $label")
        val server = ServletTestKit.deploy(deployment(), blocking = blocking)
        def show(r: com.anjunar.scalaee.http.testing.TestResponse): Unit =
          say(s"${r.status} ${r.header("Content-Type").getOrElse("-")} ${r.text}")
        show(server.post("/echo", """{"a":[1,2.50,"x"],"b":null}""", JsonHttp.MediaType))
        show(server.post("/echo", """{"a":1,}""", JsonHttp.MediaType))
        show(server.post("/echo", """{"a":1,"a":2}""", JsonHttp.MediaType))
        show(server.get("/problem"))
        server.stop()
      say("-- on the core's exchange")
      val engine = new com.anjunar.scalaee.http.testing.InMemoryEngine()
      HttpServer.builder.engine(engine).onError((_, _) => ()).setHandler(new HttpHandler:
        def handleRequest(exchange: HttpServerExchange): Unit =
          exchange.receiveJson().onComplete {
            case scala.util.Success(json) => exchange.sendJson(Json.Arr.of(json, json))
            case scala.util.Failure(e: com.anjunar.scalaee.json.JsonSyntaxException) => Problem.respond(exchange, Problem.of(e))
            case scala.util.Failure(e) => Problem.respond(exchange, 500, "Internal Server Error", e.getMessage)
          }(using scala.concurrent.ExecutionContext.parasitic)
      ).build().start()
      for body <- Seq("[true]", "tru") do
        val r = engine.send(TestRequest.post("/", body, "Content-Type" -> JsonHttp.MediaType))
        say(s"${r.status} ${r.header("Content-Type").getOrElse("-")} ${r.text}")
    }
