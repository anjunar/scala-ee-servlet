package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.handlers.PathHandler
import com.anjunar.scalaee.http.session.{InMemorySessionManager, SessionHandler, Sessions}
import com.anjunar.scalaee.http.testing.*
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 7, sessions (docs/ARCHITECTURE.md 9): the lifecycle, tracking by cookie, the listeners of Spec ch. 11 that
  * belong to sessions, timeouts on the manual clock, the store. Session ids are random: the log shows them as `<id1>`,
  * `<id2>`, … in the order they appear.
  */
object Chapter7:
  def sessionId(r: TestResponse): Option[String] =
    r.headerValues("Set-Cookie").find(_.startsWith("JSESSIONID=")).map(_.substring(11).takeWhile(_ != ';')).filter(_.nonEmpty)

  def withSession(target: String, id: String): TestRequest = TestRequest.get(target, "Cookie" -> s"JSESSIONID=$id")

  private def describe(rq: HttpServletRequest): Unit =
    say(s"requested ${rq.requestedSessionId}; valid ${rq.isRequestedSessionIdValid}; from cookie ${rq.isRequestedSessionIdFromCookie}")

  private val sessionListener = new HttpSessionListener:
    override def sessionCreated(e: HttpSessionEvent): Unit   = say(s"listener: created ${e.session.id}")
    override def sessionDestroyed(e: HttpSessionEvent): Unit =
      say(s"listener: destroyed ${e.session.id}, attributes ${e.session.attributeNames}")

  def register(): Unit =
    scenario("ch7-create-and-join") {
      val probe = fn { (rq, rs) =>
        describe(rq)
        say(s"without creating: ${rq.getSession(false)}")
        val s = rq.getSession()
        say(s"session ${s.id}; new ${s.isNew}; count ${s.getAttribute("count")}; same view ${rq.getSession(false).contains(s)}")
        s.setAttribute("count", s.getAttribute("count").fold(1)(_.asInstanceOf[Int] + 1))
        say(s"context ${s.servletContext.contextPath}; interval ${s.maxInactiveInterval}; created ${s.creationTime - Start}")
      }
      val d = deploy(Servlets.deployment.setContextPath("/app").addServlet(Servlets.servlet("probe", probe).addMapping("/s")))
      val first = d.get("/app/s")
      show(first)
      val id = sessionId(first).get
      say("-- the client joins the session")
      show(d.send(withSession("/app/s", id)))
      say("-- an id the store does not know is never taken over")
      show(d.send(withSession("/app/s", "0123456789abcdef0123456789abcdef")))
      say("-- a secure request gets a secure cookie")
      show(d.send(TestRequest("GET", "/app/s", Seq("Host" -> "h"), secure = true)))
      say(s"the store holds ${d.manager.sessionManager.sessionCount} sessions")
    }

    scenario("ch7-attributes-and-invalidate") {
      val attributes = new HttpSessionAttributeListener:
        override def attributeAdded(e: HttpSessionBindingEvent): Unit    = say(s"listener: added ${e.name}=${e.value}")
        override def attributeReplaced(e: HttpSessionBindingEvent): Unit = say(s"listener: replaced ${e.name}, old ${e.value}")
        override def attributeRemoved(e: HttpSessionBindingEvent): Unit  = say(s"listener: removed ${e.name}, was ${e.value}")
      val probe = fn { (rq, rs) =>
        val s = rq.getSession()
        s.setAttribute("b", "x")
        s.setAttribute("a", 1)
        s.setAttribute("a", 2)
        say(s"names ${s.attributeNames}; a ${s.getAttribute("a")}; missing ${s.getAttribute("zz")}")
        s.setAttribute("b", null)
        s.removeAttribute("never")
        throws("an attribute without a name")(s.setAttribute(null, 1))
        s.setAttribute("c", "kept until the end")
        say("-- invalidate")
        s.invalidate()
        say(s"id of the invalid session ${s.id}; interval ${s.maxInactiveInterval}")
        throws("getAttribute")(s.getAttribute("a"))
        throws("setAttribute")(s.setAttribute("a", 1))
        throws("attributeNames")(s.attributeNames)
        throws("creationTime")(s.creationTime)
        throws("lastAccessedTime")(s.lastAccessedTime)
        throws("isNew")(s.isNew)
        throws("invalidate")(s.invalidate())
        say(s"after invalidate: ${rq.getSession(false)}")
        val fresh = rq.getSession()
        say(s"a new session ${fresh.id}; new ${fresh.isNew}; another ${fresh != s}")
      }
      val d = deploy(Servlets.deployment.addListener(Servlets.listener(sessionListener)).addListener(Servlets.listener(attributes))
        .addServlet(Servlets.servlet("probe", probe).addMapping("/s")))
      d.show("/s")
      say(s"the store holds ${d.manager.sessionManager.sessionCount} session")
    }

    scenario("ch7-listener-order-and-id-change") {
      def named(n: String) = new HttpSessionListener with HttpSessionIdListener:
        override def sessionCreated(e: HttpSessionEvent): Unit   = say(s"$n: created")
        override def sessionDestroyed(e: HttpSessionEvent): Unit = say(s"$n: destroyed")
        def sessionIdChanged(e: HttpSessionEvent, old: String): Unit = say(s"$n: id changed from $old to ${e.session.id}")
      val login = fn { (rq, rs) =>
        rq.getSession(false) match
          case None =>
            throws("changeSessionId without a session")(rq.changeSessionId())
            rq.getSession().setAttribute("user", "anonymous")
          case Some(s) =>
            val before = s.id
            val after  = rq.changeSessionId()
            say(s"changed $before to $after; the view follows ${s.id == after}; user ${s.getAttribute("user")}; new ${s.isNew}")
            describe(rq)
      }
      val logout = fn((rq, _) => rq.getSession(false).foreach(_.invalidate()))
      val d = deploy(Servlets.deployment.addListener(Servlets.listener(named("first"))).addListener(Servlets.listener(named("second")))
        .addServlet(Servlets.servlet("login", login).addMapping("/login")).addServlet(Servlets.servlet("logout", logout).addMapping("/logout")))
      val anonymous = d.get("/login")
      show(anonymous)
      val old = sessionId(anonymous).get
      val changed = d.send(withSession("/login", old))
      show(changed)
      val id = sessionId(changed).get
      say("-- the old id names nothing; the new one names the session")
      say(s"old ${d.manager.sessionManager.find(old).isDefined}; new ${d.manager.sessionManager.find(id).isDefined}")
      say("-- invalidate: listeners in reverse order, and the cookie is cleared")
      show(d.send(withSession("/logout", id)))
    }

    scenario("ch7-timeout") {
      val probe = fn { (rq, rs) =>
        if rq.getParameter("new").isDefined then rq.getSession()
        rq.getParameter("interval").foreach(i => rq.getSession().maxInactiveInterval = i.toInt)
        rq.getSession(false) match
          case Some(s) => say(s"session ${s.id}; interval ${s.maxInactiveInterval}; last access ${s.lastAccessedTime - Start}; new ${s.isNew}")
          case None    => say("no session")
      }
      val configure = new ServletContextListener:
        override def contextInitialized(e: ServletContextEvent): Unit =
          say(s"the default is ${e.servletContext.sessionTimeout} minutes; a listener sets 2")
          e.servletContext.sessionTimeout = 2
      val d = deploy(Servlets.deployment.addListener(Servlets.listener(configure)).addListener(Servlets.listener(sessionListener))
        .addServlet(Servlets.servlet("probe", probe).addMapping("/s")))
      val clock = d.engine.scheduler
      throws("the timeout after the context started")(d.manager.servletContext.sessionTimeout = 5)
      say("-- a new session gets the deployment's timeout")
      val a = sessionId(d.get("/s?new")).get
      say("-- 119 seconds later the session lives; the request counts as an access")
      clock.advance(119000)
      show(d.send(withSession("/s", a)))
      say("-- 121 seconds without a request: the sweep ends it, no request needed")
      clock.advance(121000)
      say(s"the store holds ${d.manager.sessionManager.sessionCount} sessions")
      show(d.send(withSession("/s", a)))
      say("-- between two sweeps a request that names an expired session ends it: the check is exact")
      clock.advance(500)
      val b = sessionId(d.get("/s?interval=3")).get
      clock.advance(3000)
      say(s"the store holds ${d.manager.sessionManager.sessionCount} session")
      show(d.send(withSession("/s", b)))
      say("-- an interval of 0 never expires")
      val c = sessionId(d.get("/s?interval=0")).get
      clock.advance(7L * 24 * 3600 * 1000)
      show(d.send(withSession("/s", c)))
    }

    scenario("ch7-commit-and-requests-without-a-session") {
      val late = fn { (rq, rs) =>
        rs.writer.print("committed")
        rs.flushBuffer()
        rq.getSession(false) match
          case None    => throws("a new session after the commit")(rq.getSession())
          case Some(s) => say(s"the session the request has, after the commit: k ${rq.getSession().getAttribute("k")}")
      }
      val early = fn((rq, rs) => rq.getSession().setAttribute("k", "v"))
      val none  = fn((rq, rs) => say(s"a servlet that asks for no session: ${rq.getSession(false).isDefined}"))
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("late", late).addMapping("/late"))
        .addServlet(Servlets.servlet("early", early).addMapping("/early")).addServlet(Servlets.servlet("none", none).addMapping("/none")))
      d.show("/late")
      val id = sessionId(d.get("/early")).get
      show(d.send(withSession("/late", id)))
      say("-- a request that names a session counts as an access even if no servlet asks for it")
      d.engine.scheduler.advance(60000)
      d.send(withSession("/none", "unused"))
      show(d.send(TestRequest.get("/none", "Cookie" -> s"other=1; JSESSIONID=$id")))
      val core = d.manager.sessionManager.find(id).get
      say(s"last access ${core.lastAccessedTime - Start}; running requests ${core.activeRequests}")
    }

    scenario("ch7-listener-exceptions") {
      val failing = new HttpSessionListener with HttpSessionAttributeListener:
        override def sessionCreated(e: HttpSessionEvent): Unit =
          if e.session.servletContext.getAttribute("fail-created").isDefined then throw new IllegalArgumentException("created refused")
        override def sessionDestroyed(e: HttpSessionEvent): Unit = throw new IllegalArgumentException("destroyed refused")
        override def attributeAdded(e: HttpSessionBindingEvent): Unit =
          if e.name == "bad" then throw new IllegalArgumentException("attribute refused")
      val after = new HttpSessionListener with HttpSessionAttributeListener:
        override def sessionCreated(e: HttpSessionEvent): Unit        = say("the next listener: created")
        override def attributeAdded(e: HttpSessionBindingEvent): Unit = say(s"the next listener: added ${e.name}")
      val probe = fn { (rq, rs) =>
        val s = rq.getSession()
        s.setAttribute("good", 1)
        throws("an attribute listener that throws, under setAttribute")(s.setAttribute("bad", 1))
        say(s"the attribute is set all the same: ${s.getAttribute("bad")}")
        if rq.getParameter("invalidate").isDefined then throws("a listener that throws, under invalidate")(s.invalidate())
      }
      val d = deploy(Servlets.deployment.addListener(Servlets.listener(failing)).addListener(Servlets.listener(after))
        .addServlet(Servlets.servlet("probe", probe).addMapping("/s")))
      d.show("/s?invalidate")
      say("-- sessionCreated throws under getSession: the request fails with 500 (Spec 11.6)")
      d.manager.servletContext.setAttribute("fail-created", true)
      d.show("/s")
      d.manager.servletContext.removeAttribute("fail-created")
      say("-- sessionDestroyed throws at a timeout: nobody to throw to, the deployment reports it")
      d.show("/s")
      d.engine.scheduler.advance(31L * 60 * 1000)
      say(s"report ${d.manager.sessionReport}")
    }

    scenario("ch7-store-of-the-application-and-undeploy") {
      val contextListener = new ServletContextListener:
        override def contextDestroyed(e: ServletContextEvent): Unit = say("listener: context destroyed")
      val probe = fn { (rq, rs) =>
        val s = rq.getSession()
        say(s"servlet: session ${s.id}; from the handler ${s.getAttribute("handler")}; interval ${s.maxInactiveInterval}")
        s.setAttribute("servlet", "seen")
      }
      def info = Servlets.deployment.setContextPath("/app").addListener(Servlets.listener(sessionListener))
        .addListener(Servlets.listener(contextListener)).addServlet(Servlets.servlet("probe", probe).addMapping("/s"))

      say("-- the application's store, shared with a handler of the core")
      val scheduler = new ManualScheduler(Start)
      val store     = new InMemorySessionManager("shared", scheduler, defaultTimeoutSeconds = 600)
      val config    = com.anjunar.scalaee.http.session.CookieSessionConfig()
      val manager   = Servlets.newContainer().addDeployment(info.setSessionManager(store).setSessionConfig(config))
      manager.deploy()
      val handler: HttpHandler = exchange =>
        val s = Sessions.getOrCreate(exchange)
        say(s"handler: session ${s.id}; from the servlet ${s.getAttribute("servlet")}")
        s.setAttribute("handler", "seen")
        exchange.endExchange()
      val root   = new PathHandler().addPrefixPath("/app", manager.start()).addPrefixPath("/core", new SessionHandler(store, config, handler))
      val engine = new InMemoryEngine(scheduler)
      HttpServer.builder.engine(engine).setHandler(root).onError((_, t) => say(s"error listener: ${t.getMessage}")).build().start()
      val id = sessionId(engine.send(TestRequest.get("/core"))).get
      show(engine.send(withSession("/app/s", id)))
      show(engine.send(withSession("/core", id)))
      say("-- the deployment stops: the application's sessions stay")
      manager.stop()
      say(s"the store holds ${store.sessionCount} session")

      say("-- the deployment's own store: stopping ends the sessions, before the context is destroyed")
      val d = deploy(info)
      val own = sessionId(d.get("/app/s")).get
      show(d.send(withSession("/app/s", own)))
      d.manager.stop()
    }

    scenario("ch7-cap-of-the-store") {
      val probe = fn((rq, rs) => say(s"session ${rq.getSession().id}; new ${rq.getSession().isNew}"))
      val d = deploy(Servlets.deployment.setMaxSessions(2).addListener(Servlets.listener(sessionListener))
        .addServlet(Servlets.servlet("probe", probe).addMapping("/s")))
      val a = sessionId(d.get("/s")).get
      d.engine.scheduler.advance(1000)
      val b = sessionId(d.get("/s")).get
      d.engine.scheduler.advance(1000)
      say("-- the first session is used again, so the second is the one inactive longest")
      d.send(withSession("/s", a))
      d.engine.scheduler.advance(1000)
      say("-- a third session evicts it")
      d.get("/s")
      say(s"first ${d.manager.sessionManager.find(a).isDefined}; second ${d.manager.sessionManager.find(b).isDefined}; count ${d.manager.sessionManager.sessionCount}")
    }
