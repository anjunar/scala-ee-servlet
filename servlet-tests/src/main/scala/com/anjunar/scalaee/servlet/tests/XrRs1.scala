package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.{HandlerWrapper, HttpHandler, HttpServerExchange, ServerOptions}
import com.anjunar.scalaee.http.spi.Cancellable
import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*
import com.anjunar.scalaee.servlet.testkit.ServletTestKit

import Program.*

/** What Scala EE JAX-RS asked for in XR-RS1 (docs/ARCHITECTURE.md 17.4, docs/xr-rs1/report.md), points 8 to 10: a
  * failure in a later turn after the commit, the scheduler and the clock of a request, the principal and its roles, and
  * the sign that the client went away; point 5, an encoded slash. Point 7 (the automatic start) is in the CDI
  * integration's program; point 6 (a half-close) is a wire case (`ServletWireClient`).
  */
object XrRs1:
  final class Listening(label: String) extends AsyncListener:
    override def onComplete(event: AsyncEvent): Unit = say(s"$label: onComplete")
    override def onTimeout(event: AsyncEvent): Unit  = say(s"$label: onTimeout")
    override def onError(event: AsyncEvent): Unit =
      say(s"$label: onError ${event.throwable.map(t => s"${t.getClass.getSimpleName}: ${t.getMessage}").getOrElse("")}")

  private def async(name: String, pattern: String)(body: (HttpServletRequest, HttpServletResponse) => Unit): ServletInfo =
    Servlets.servlet(name, fn(body)).addMapping(pattern).setAsyncSupported(true)

  private def who(label: String, rq: HttpServletRequest): Unit =
    say(s"$label: principal ${rq.userPrincipal.map(_.name)}; remote user ${rq.remoteUser}; auth type ${rq.authType}; " +
      s"admin ${rq.isUserInRole("admin")}; user ${rq.isUserInRole("user")}; ** ${rq.isUserInRole("**")}; * ${rq.isUserInRole("*")}")

  def register(): Unit =
    scenario("xr-rs1-late-failure-aborts") {
      val d = deploy(Servlets.deployment
        .addListener(Servlets.listener(new Asynchronous.RequestEnds))
        .addServlet(async("late-committed", "/late-committed") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Listening("late-committed"))
          ctx.start {
            rs.writer.write("the first part")
            rs.flushBuffer()
            throw new IllegalStateException("a failure after the commit, in a later turn")
          }
        })
        .addServlet(async("late-uncommitted", "/late-uncommitted") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Listening("late-uncommitted"))
          ctx.start(throw new IllegalStateException("a failure before the commit, in a later turn"))
        })
        .addServlet(async("first-committed", "/first-committed") { (rq, rs) =>
          rs.writer.write("the first part")
          rs.flushBuffer()
          throw new IllegalStateException("a failure after the commit, in the first turn")
        })
        .addServlet(async("listener-completes", "/listener-completes") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.addListener(new AsyncListener:
            override def onError(event: AsyncEvent): Unit =
              say("listener-completes: onError, calls complete()")
              event.asyncContext.complete()
            override def onComplete(event: AsyncEvent): Unit = say("listener-completes: onComplete")
          )
          ctx.start {
            rs.writer.write("the first part")
            rs.flushBuffer()
            throw new IllegalStateException("a failure after the commit; the listener completes")
          }
        }))
      say("-- a later turn fails after the commit: the response ends unfinished (connection closed), never normally")
      d.show("/late-committed")
      say("-- a later turn fails before the commit: the error page, as before")
      d.show("/late-uncommitted")
      say("-- the first turn fails after the commit: the same as a later turn")
      d.show("/first-committed")
      say("-- a listener completes in onError: the response is still cut")
      d.show("/listener-completes")
    }

    scenario("xr-rs1-scheduler-and-clock") {
      var cancelled: Cancellable = null
      val d = deploy(Servlets.deployment
        .addServlet(async("later", "/later") { (rq, rs) =>
          say(s"in the first turn: now ${rq.scheduler.now() - Start} ms after the start")
          val ctx = rq.startAsync()
          ctx.addListener(new Listening("later"))
          ctx.schedule(5000) {
            say(s"scheduled turn: now ${rq.scheduler.now() - Start} ms; async started ${rq.isAsyncStarted}")
            rs.writer.write("after five seconds")
            ctx.complete()
          }
        })
        .addServlet(async("cancel", "/cancel") { (rq, rs) =>
          val ctx = rq.startAsync()
          cancelled = ctx.schedule(1000)(say("FAIL: a cancelled task ran"))
          ctx.schedule(2000) {
            rs.writer.write("the cancelled one did not run")
            ctx.complete()
          }
        })
        .addServlet(async("after-end", "/after-end") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.schedule(1000)(say("FAIL: a task ran after the request completed"))
          rs.writer.write("completed at once")
          ctx.complete()
        })
        .addServlet(Servlets.servlet("timer", fn { (rq, rs) =>
          // The scheduler's own timers run on the engine's timer execution, not as a turn: the clock is what matters.
          rs.writer.write(s"now ${rq.scheduler.now() - Start}")
        }).addMapping("/timer")))
      say("-- AsyncContext.schedule: a later turn after 5 s on the manual clock")
      val r = d.get("/later")
      show(r)
      d.engine.scheduler.advance(4999)
      say("after 4999 ms:")
      show(r)
      d.engine.scheduler.advance(1)
      say("after 5000 ms:")
      show(r)
      say("-- a cancelled task does not run")
      val c = d.get("/cancel")
      cancelled.cancel()
      d.engine.scheduler.advance(2000)
      show(c)
      say("-- a task of a request that completed does not run")
      d.show("/after-end")
      d.engine.scheduler.advance(1000)
      say("-- the request's clock in a synchronous request, after 8 s")
      d.show("/timer")
    }

    scenario("xr-rs1-principal-and-roles") {
      // An authentication mechanism the application installs: a filter that reads a header and sets the authentication.
      val mechanism = filterOf { (rq, rs, chain) =>
        rq.getHeader("X-User").foreach(u => rq.setAuthentication(Authentication(u, "X-USER", if u == "alice" then Set("admin", "user") else Set("user"))))
        chain.doFilter(rq, rs)
      }
      val d = deploy(Servlets.deployment
        .addFilter(Servlets.filter("mechanism", mechanism).setAsyncSupported(true))
        .addFilterUrlMapping("mechanism", "/*", DispatcherType.Request)
        .addServlet(Servlets.servlet("who", fn((rq, rs) => who("who", rq))).addMapping("/who"))
        .addServlet(Servlets.servlet("forward", fn((rq, rs) => rq.getRequestDispatcher("/who").get.forward(rq, rs))).addMapping("/forward"))
        .addServlet(async("async", "/async") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.start {
            who("async, a later turn", rq)
            rq.logout()
            who("after logout", rq)
            ctx.complete()
          }
        }))
      say("-- no authentication")
      d.show("/who")
      say("-- a filter authenticates alice")
      d.show("/who", "X-User" -> "alice")
      say("-- bob, through a forward (a wrapped request)")
      d.show("/forward", "X-User" -> "bob")
      say("-- in a later turn of an asynchronous request, then logout")
      d.show("/async", "X-User" -> "alice")
      deploy(Servlets.deployment.addServlet(Servlets.servlet("null", fn((rq, _) => throws("setAuthentication(null)")(rq.setAuthentication(null)))).addMapping("/"))).get("/")
      say("-- a handler of the core in front of the deployment sets Authentication.Key")
      val core = new HandlerWrapper:
        def wrap(next: HttpHandler): HttpHandler = (exchange: HttpServerExchange) =>
          exchange.requestHeaders.get("X-User").foreach(u => exchange.putAttachment(Authentication.Key, Authentication(u, Authentication.BasicAuth, Set("user"))))
          next.handleRequest(exchange)
      val e = deploy(Servlets.deployment
        .addInitialHandlerChainWrapper(core)
        .addServlet(Servlets.servlet("who", fn((rq, rs) => who("who", rq))).addMapping("/who")))
      e.show("/who", "X-User" -> "carol")
    }

    scenario("xr-rs1-client-gone") {
      var scheduledRan = false
      val d = deploy(Servlets.deployment
        .addListener(Servlets.listener(new Asynchronous.RequestEnds))
        .addServlet(async("waits", "/waits") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Listening("waits"))
          ctx.schedule(1000) { scheduledRan = true }
          rs.writer.write("some of it")
          rs.flushBuffer()
        })
        .addServlet(async("quick", "/quick") { (rq, rs) =>
          rs.writer.write("done")
        }))
      say("-- the client goes away while the request waits between turns")
      val r = d.get("/waits")
      show(r)
      say(s"disconnect: ${d.engine.disconnect(r)}")
      show(r)
      d.engine.scheduler.advance(1000)
      check("a turn scheduled before does not run", !scheduledRan)
      say("-- a response that ended")
      val q = d.get("/quick")
      say(s"disconnect: ${d.engine.disconnect(q)}")
      say("-- the test kit's disconnect")
      val server = ServletTestKit.deploy(Servlets.deployment
        .addServlet(async("waits", "/waits") { (rq, rs) =>
          rq.startAsync().addListener(new Listening("kit"))
        }))
      val k = server.get("/waits")
      say(s"disconnect: ${server.disconnect(k)}")
      show(k)
      say(s"errors reported: ${server.errors.size}")
    }

    // Point 5: an encoded slash, refused by default (Servlet 6.1 3.5.2, step 10), let through by
    // `ServerOptions.AllowEncodedSlash` and kept encoded in the decoded path, with `%` as `%25` (step 8).
    scenario("xr-rs1-encoded-slash") {
      def paths = Servlets.deployment.setContextPath("/app")
        .addServlet(Servlets.servlet("paths", fn { (rq, rs) =>
          rs.writer.write(s"uri ${rq.requestURI}; servlet path ${rq.servletPath}; path info ${rq.pathInfo.getOrElse("-")}; " +
            s"match ${rq.httpServletMapping.matchValue}")
        }).addMapping("/api/*"))
        .addServlet(Servlets.servlet("exact", fn((rq, rs) => rs.writer.write(s"exact ${rq.servletPath}"))).addMapping("/x%2Fy"))
      val targets = Seq(
        "/app/api/a%2Fb",
        "/app/api/a%2fb",
        "/app/api/x%2Fb%25r",
        "/app/api/b%25r",
        "/app/api/..%2F..%2Fsecret",
        "/app/api/%2E%2E%2Fb",
        "/app/api/a%2F/c;p=1",
        "/app/x%2Fy",
        "/app%2Fapi/a",
        "/app/api/a%5Cb",
        "/app/api/%2E%2E/b"
      )
      say("-- by default (off): every encoded slash is 400")
      val off = deploy(paths)
      targets.foreach { t => say(t); off.show(t) }
      say("-- ServerOptions.AllowEncodedSlash on")
      val on = deploy(paths, configure = _.setOption(ServerOptions.AllowEncodedSlash, true))
      targets.foreach { t => say(t); on.show(t) }
    }
