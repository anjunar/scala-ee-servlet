package com.anjunar.scalaee.servlet.tests

import scala.concurrent.{Future, Promise}

import com.anjunar.scalaee.http.testing.TestRequest
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec 2.3.3.3, 9.7 and the asynchronous parts of ch. 3 and 5 (docs/ARCHITECTURE.md 10.1, 10.2, 7.5): `startAsync`,
  * `complete`, `dispatch`, the timeout, the listeners, `start`, `completeWith`, and two requests interleaved in every
  * order on the in-memory engine's scheduler.
  */
object Asynchronous:
  /** Prints every turn the container starts, as an integration (CDI) sees them (8.1). */
  final class Turns extends RequestSetupAction:
    def turn[T](request: HttpServletRequestHandle, first: Boolean)(body: => T): T =
      say(s"  turn ${if first then "first" else "later"} ${request.request.requestURI}")
      try body
      finally say(s"  end of turn ${request.request.requestURI}")

  final class Logging(label: String) extends AsyncListener:
    override def onComplete(event: AsyncEvent): Unit   = say(s"$label: onComplete")
    override def onTimeout(event: AsyncEvent): Unit    = say(s"$label: onTimeout")
    override def onError(event: AsyncEvent): Unit      = say(s"$label: onError ${event.throwable.map(_.getMessage).getOrElse("")}")
    override def onStartAsync(event: AsyncEvent): Unit = say(s"$label: onStartAsync")

  final class RequestEnds extends ServletRequestListener:
    override def requestInitialized(event: ServletRequestEvent): Unit = say(s"requestInitialized ${event.servletRequest.asInstanceOf[HttpServletRequest].requestURI}")
    override def requestDestroyed(event: ServletRequestEvent): Unit   = say(s"requestDestroyed ${event.servletRequest.asInstanceOf[HttpServletRequest].requestURI}")

  private def async(name: String, pattern: String)(body: (HttpServletRequest, HttpServletResponse) => Unit): ServletInfo =
    Servlets.servlet(name, fn(body)).addMapping(pattern).setAsyncSupported(true)

  def register(): Unit =
    scenario("ch2-async-start-and-complete") {
      var held: AsyncContext = null
      val d = deploy(Servlets.deployment
        .addListener(Servlets.listener(new RequestEnds))
        .addServlet(async("now", "/now") { (rq, rs) =>
          throws("asyncContext before startAsync")(rq.asyncContext)
          val ctx = rq.startAsync()
          say(s"started ${rq.isAsyncStarted}; original ${ctx.hasOriginalRequestAndResponse}; the same context ${rq.asyncContext eq ctx}")
          throws("startAsync twice in one dispatch")(rq.startAsync())
          ctx.addListener(new Logging("now"))
          rs.writer.write("completed in the dispatch")
          ctx.complete()
          say(s"after complete: started ${rq.isAsyncStarted}")
          throws("complete twice")(ctx.complete())
        })
        .addServlet(async("later", "/later") { (rq, rs) =>
          held = rq.startAsync()
          held.addListener(new Logging("later"))
          rs.writer.write("written in the dispatch; ")
        })
        .addServlet(Servlets.servlet("sync", fn((rq, _) => throws("startAsync where it is not supported")(rq.startAsync()))).addMapping("/sync")))
      say("-- complete inside the dispatch: it takes effect when the dispatch returns")
      d.show("/now")
      say("-- complete from outside every turn: handed to the exchange's execution")
      val r = d.get("/later")
      show(r)
      say(s"started outside a turn ${held.request.isAsyncStarted}")
      held.response.asInstanceOf[HttpServletResponse].writer.write("and after it")
      held.complete()
      say(s"queued, not yet run: ${d.engine.scheduler.pending} task")
      d.engine.scheduler.runAll()
      show(r)
      throws("complete after the end")(held.complete())
      say("-- startAsync without support")
      d.show("/sync")
    }

    scenario("ch2-async-dispatch") {
      val d = deploy(Servlets.deployment
        .addRequestSetupAction(new Turns)
        .addFilter(Servlets.filter("async-only", filterOf { (rq, rs, chain) =>
          say(s"filter on ${rq.dispatcherType} ${rq.requestURI}")
          chain.doFilter(rq, rs)
        }).setAsyncSupported(true))
        .addFilterUrlMapping("async-only", "/*", DispatcherType.Async)
        .addServlet(async("again", "/again") { (rq, rs) =>
          rq.dispatcherType match
            case DispatcherType.Request =>
              val ctx = rq.startAsync()
              ctx.addListener(new Logging("again"))
              rs.writer.write("request; ")
              ctx.dispatch()
            case other =>
              say(s"dispatched: type $other; uri ${rq.requestURI}; async request_uri ${rq.getAttribute(AsyncContext.AsyncRequestUri)}")
              rs.writer.write(s"$other")
        })
        .addServlet(async("there", "/there/*") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Logging("there"))
          ctx.dispatch("/target/x?b=2")
        })
        .addServlet(async("target", "/target/*") { (rq, rs) =>
          say(s"target: type ${rq.dispatcherType}; servlet path ${rq.servletPath}; path info ${rq.pathInfo}; " +
            s"a=${rq.getParameter("a")} b=${rq.getParameter("b")}; query ${rq.queryString}")
          say(s"target: async servlet_path ${rq.getAttribute(AsyncContext.AsyncServletPath)}; query ${rq.getAttribute(AsyncContext.AsyncQueryString)}")
          rs.writer.write("target")
        })
        .addServlet(async("twice", "/twice") { (rq, rs) =>
          rq.dispatcherType match
            case DispatcherType.Request =>
              val ctx = rq.startAsync()
              ctx.addListener(new Logging("first cycle"))
              ctx.dispatch()
            case _ =>
              val ctx = rq.startAsync()
              say(s"second cycle: the same context ${ctx eq rq.asyncContext}")
              ctx.addListener(new Logging("second cycle"))
              rs.writer.write("second cycle")
              ctx.complete()
        }))
      say("-- dispatch() to the request's own path")
      d.show("/again")
      say("-- dispatch(path) with a query")
      d.show("/there/y?a=1")
      say("-- a second cycle: the listeners of the first hear onStartAsync and are forgotten")
      d.show("/twice")
    }

    scenario("ch2-async-timeout") {
      var unlimited: AsyncContext = null
      val d = deploy(Servlets.deployment
        .addServlet(async("waits", "/waits") { (rq, _) =>
          val ctx = rq.startAsync()
          ctx.timeout = 1000
          ctx.addListener(new Logging("waits"))
        })
        .addServlet(async("rescued", "/rescued") { (rq, _) =>
          val ctx = rq.startAsync()
          ctx.timeout = 500
          ctx.addListener(new AsyncListener:
            override def onTimeout(event: AsyncEvent): Unit =
              say("rescued: onTimeout completes")
              event.asyncContext.response.asInstanceOf[HttpServletResponse].writer.write("rescued")
              event.asyncContext.complete()
          )
        })
        .addServlet(async("redirected", "/redirected") { (rq, rs) =>
          if rq.dispatcherType == DispatcherType.Request then
            val ctx = rq.startAsync()
            ctx.timeout = 500
            ctx.addListener(new AsyncListener:
              override def onTimeout(event: AsyncEvent): Unit = event.asyncContext.dispatch("/page")
            )
        })
        .addServlet(Servlets.servlet("page", fn((rq, rs) => rs.writer.write(s"page for ${rq.dispatcherType}"))).addMapping("/page").setAsyncSupported(true))
        .addServlet(async("no-timeout", "/no-timeout") { (rq, _) =>
          unlimited = rq.startAsync()
          unlimited.timeout = 0
        })
        .addServlet(async("late-timeout", "/late-timeout") { (rq, _) =>
          val ctx = rq.startAsync()
          ctx.start {
            throws("setting the timeout after the dispatch")(ctx.timeout = 5)
            ctx.complete()
          }
        }))
      val s = d.engine.scheduler
      val r = d.get("/waits")
      show(r)
      s.advance(999)
      say("after 999 ms")
      show(r)
      s.advance(1)
      say("after 1000 ms: no listener completed it, an error dispatch with 500")
      show(r)
      say("-- a listener completes in onTimeout")
      val q = d.get("/rescued")
      s.advance(500)
      show(q)
      say("-- a listener dispatches in onTimeout")
      val p = d.get("/redirected")
      s.advance(500)
      show(p)
      say("-- no timeout: open after a minute, until it is completed")
      val n = d.get("/no-timeout")
      s.advance(60000)
      show(n)
      unlimited.complete()
      s.runAll()
      show(n)
      d.show("/late-timeout")
    }

    scenario("ch2-async-start-and-future") {
      val promise = Promise[Unit]()
      val d = deploy(Servlets.deployment
        .addRequestSetupAction(new Turns)
        .addErrorPage(Servlets.errorPage("/error", 500))
        .addServlet(Servlets.servlet("error", fn((rq, rs) =>
          rs.writer.write(s"error page: ${rq.getAttribute(RequestDispatcher.ErrorMessage).getOrElse("")}"))).addMapping("/error"))
        .addServlet(async("start", "/start") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.start {
            say("start: the body runs in a later turn")
            rs.writer.write("from start")
            ctx.complete()
          }
          say("start: queued")
        })
        .addServlet(async("throws", "/throws") { (rq, _) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Logging("throws"))
          ctx.start(throw new IllegalStateException("the body failed"))
        })
        .addServlet(async("future", "/future") { (rq, rs) =>
          val ctx = rq.startAsync()
          ctx.completeWith(promise.future.map(_ => rs.writer.write("from the future"))(scala.concurrent.ExecutionContext.parasitic))
        })
        .addServlet(async("failed", "/failed") { (rq, _) =>
          val ctx = rq.startAsync()
          ctx.addListener(new Logging("failed"))
          ctx.completeWith(Future.failed(new java.io.IOException("the future failed")))
        })
        .addServlet(async("after-start", "/after-start") { (rq, rs) =>
          rq.startAsync()
          rs.writer.write("written, then the servlet throws")
          throw new ServletException("thrown after startAsync")
        }))
      d.show("/start")
      say("-- start's body throws: onError, then the error page")
      d.show("/throws")
      say("-- completeWith a future completed later")
      val r = d.get("/future")
      show(r)
      promise.success(())
      d.engine.scheduler.runAll()
      show(r)
      say("-- completeWith a failed future")
      d.show("/failed")
      say("-- the servlet throws after startAsync")
      d.show("/after-start")
    }

    scenario("ch2-async-interleaving") {
      // Two asynchronous requests on one scheduler, nothing run until the scenario says so: every order gives each
      // request its own turns, and a request ends where it began (7.1, 7.5).
      def deployment(): Deployed =
        deploy(Servlets.deployment
          .addRequestSetupAction(new Turns)
          .addListener(Servlets.listener(new RequestEnds))
          .addServlet(async("step", "/step/*") { (rq, rs) =>
            val ctx  = rq.startAsync()
            val name = rq.pathInfo.getOrElse("")
            ctx.start {
              rs.writer.write(s"one $name; ")
              ctx.start {
                rs.writer.write(s"two $name")
                ctx.complete()
              }
            }
          }), autoRun = false)
      // Each request has two later turns (the first start, the second, which completes it), the second queued by the
      // first; an order says whose next turn runs.
      for order <- Seq("aabb", "abab", "abba", "baab", "baba", "bbaa") do
        say(s"-- order $order")
        val d = deployment()
        val a = d.get("/step/a")
        val b = d.get("/step/b")
        val s = d.engine.scheduler
        order.foreach(c => if !s.runOne(if c == 'a' then a else b) then say(s"FAIL: no turn of $c to run"))
        say(s"left ${s.pending}")
        show(a)
        show(b)
    }
