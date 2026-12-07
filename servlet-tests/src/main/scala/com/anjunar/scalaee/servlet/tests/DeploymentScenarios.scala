package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Deployment (8.2): every problem `deploy()` and `start()` report, one deployment for each, and what discovery finds.
  * A problem is a negative test: the deployment must fail with exactly that code.
  */
object DeploymentScenarios:
  private def problemsOf(info: DeploymentInfo): Seq[DeploymentProblem] =
    try
      Servlets.newContainer().addDeployment(info).deploy()
      Nil
    catch case e: DeploymentException => e.problems

  /** Deploys `info`, prints its problems and checks that every one has the expected code. */
  private def expect(code: String, label: String, info: DeploymentInfo): Unit =
    val ps = problemsOf(info)
    check(s"$code $label", ps.nonEmpty && ps.forall(_.code == code))
    ps.foreach(p => say(s"  $p"))

  private def ok = fn((_, rs) => rs.writer.write("ok"))
  private def servlet(name: String, patterns: String*) = Servlets.servlet(name, ok).addMappings(patterns*)
  private def filter(name: String) = Servlets.filter(name, filterOf((rq, rs, c) => c.doFilter(rq, rs)))

  def register(): Unit =
    scenario("deploy-W101-duplicate-pattern") {
      expect("W101", "two servlets on one pattern", Servlets.deployment.addServlet(servlet("a", "/x")).addServlet(servlet("b", "/x")))
      expect("W101", "two servlets on one extension", Servlets.deployment.addServlet(servlet("a", "*.do")).addServlet(servlet("b", "/y", "*.do")))
      expect("W101", "two default servlets", Servlets.deployment.addServlet(servlet("a", "/")).addServlet(servlet("b", "/")))
      val same = problemsOf(Servlets.deployment.addServlet(servlet("a", "/x", "/x")))
      check("one servlet that names a pattern twice is no problem", same.isEmpty)
    }

    scenario("deploy-W102-unknown-names") {
      expect("W102", "a URL mapping of an unknown filter", Servlets.deployment.addServlet(servlet("s", "/s")).addFilterUrlMapping("missing", "/*"))
      expect("W102", "a filter mapped to an unknown servlet",
        Servlets.deployment.addServlet(servlet("s", "/s")).addFilter(filter("f")).addFilterServletNameMapping("f", "nobody"))
      check("a filter mapped to the servlet name *",
        problemsOf(Servlets.deployment.addServlet(servlet("s", "/s")).addFilter(filter("f")).addFilterServletNameMapping("f", "*")).isEmpty)
    }

    scenario("deploy-W103-illegal-patterns") {
      Seq("x", "/a*", "*.", "/a/*/b", "*.a/b", "/a/*.do", "**.do").foreach { p =>
        expect("W103", s"servlet pattern '$p'", Servlets.deployment.addServlet(servlet("s", p)))
      }
      expect("W103", "a filter pattern", Servlets.deployment.addFilter(filter("f")).addFilterUrlMapping("f", "no-slash"))
      Seq("", "/", "/*", "/a", "/a/*", "*.do", "/a.b/*").foreach { p =>
        check(s"pattern '$p' is legal", problemsOf(Servlets.deployment.addServlet(servlet("s", p))).isEmpty)
      }
    }

    scenario("deploy-W104-no-constructor") {
      expect("W104", "a servlet class without a public no-argument constructor",
        Servlets.deployment.addServlet(Servlets.servlet("nc", Reflection.of[broken.NoConstructor]).addMapping("/nc")))
      check("a described servlet with one deploys",
        problemsOf(Servlets.deployment.addServlet(Servlets.servlet("hello", Reflection.of[discovered.Hello]).addMapping("/h"))).isEmpty)
    }

    scenario("deploy-W105-duplicate-names") {
      expect("W105", "two servlets named s", Servlets.deployment.addServlet(servlet("s", "/a")).addServlet(servlet("s", "/b")))
      expect("W105", "two filters named f", Servlets.deployment.addFilter(filter("f")).addFilter(filter("f")))
      check("a filter and a servlet may share a name",
        problemsOf(Servlets.deployment.addServlet(servlet("x", "/x")).addFilter(filter("x"))).isEmpty)
    }

    scenario("deploy-W106-streaming") {
      def w106(info: DeploymentInfo): Boolean = problemsOf(info).exists(_.code == "W106")
      val streaming = Servlets.deployment.addServlet(servlet("s", "/s").setStreaming(true))
      val refusing  = Servlets.deployment.addServlet(servlet("s", "/s").setBufferRequestBody(false))
      val deployed  = Servlets.deployment.addServlet(servlet("s", "/s")).setBufferRequestBodies(false)
      check("a @Streaming servlet is W106 exactly where the platform cannot stream", w106(streaming) == !PlatformTests.canStream)
      check("a servlet that refuses a buffered body likewise", w106(refusing) == !PlatformTests.canStream)
      check("a deployment that refuses buffered bodies likewise", w106(deployed) == !PlatformTests.canStream)
      check("an asynchronous servlet that refuses a buffered body deploys everywhere: it reads through a ReadListener",
        !w106(Servlets.deployment.addServlet(servlet("s", "/s").setBufferRequestBody(false).setAsyncSupported(true))))
      check("a servlet that asks for a buffered body deploys everywhere",
        !w106(Servlets.deployment.addServlet(servlet("s", "/s").setBufferRequestBody(true))))
      check("the discovered @Streaming servlet is marked", Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.streaming")
        .servlets.map(s => s"${s.name} streaming ${s.streaming}") == Seq("com.anjunar.scalaee.servlet.tests.streaming.Upload streaming true"))
    }

    scenario("deploy-W107-error-pages") {
      val base = () => Servlets.deployment.addServlet(servlet("s", "/s"))
      expect("W107", "a location without a slash", base().addErrorPage(Servlets.errorPage("error.html", 404)))
      expect("W107", "a status and an exception type",
        base().addErrorPage(ErrorPage("/e", Some(500), Some(classOf[IllegalStateException]))))
      expect("W107", "two pages for one status", base().addErrorPage(Servlets.errorPage("/a", 404)).addErrorPage(Servlets.errorPage("/b", 404)))
      expect("W107", "two pages for one exception type",
        base().addErrorPage(Servlets.errorPage("/a", classOf[IllegalStateException])).addErrorPage(Servlets.errorPage("/b", classOf[IllegalStateException])))
      expect("W107", "a status that is no error", base().addErrorPage(Servlets.errorPage("/a", 200)))
      expect("W107", "two default pages", base().addErrorPage(Servlets.errorPage("/a")).addErrorPage(Servlets.errorPage("/b")))
      check("one default page, a status page and an exception page", problemsOf(base().addErrorPage(Servlets.errorPage("/a"))
        .addErrorPage(Servlets.errorPage("/b", 404)).addErrorPage(Servlets.errorPage("/c", classOf[RuntimeException]))).isEmpty)
    }

    scenario("deploy-W108-not-a-listener") {
      expect("W108", "a described class that is no listener of 8.6",
        Servlets.deployment.addListener(Servlets.listener(Reflection.of[broken.NotAListener])))
      say("-- an instance is checked when the deployment starts")
      val manager = Servlets.newContainer().addDeployment(Servlets.deployment.addListener(Servlets.listener(new NoListener)))
      manager.deploy()
      throws("start with an instance that is no listener")(manager.start())
      say(s"state ${manager.state}")
    }

    scenario("deploy-W109-W111-discovery") {
      val info = Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.broken")
      val ps   = problemsOf(info)
      ps.foreach(p => say(p.toString))
      check("every annotation misuse of the package is reported",
        ps.map(_.code).distinct.sorted == Seq("W101", "W103", "W104", "W108", "W109", "W111"))
    }

    scenario("deploy-W110-context-path") {
      Seq("app", "/app/", "/a*b", "/a b").foreach(p => expect("W110", s"context path '$p'", Servlets.deployment.setContextPath(p)))
      Seq("", "/", "/app", "/a/b").foreach { p =>
        check(s"context path '$p' is legal", problemsOf(Servlets.deployment.setContextPath(p)).isEmpty)
      }
    }

    scenario("deploy-W113-limits") {
      expect("W113", "a negative number of parameters", Servlets.deployment.setMaxParameters(-1))
      expect("W113", "a negative number of parts", Servlets.deployment.setMaxParts(-1))
      expect("W113", "a negative size of a part's head", Servlets.deployment.setMaxPartHeaderSize(-1))
      check("zero is legal: it allows none", problemsOf(Servlets.deployment.setMaxParameters(0).setMaxParts(0).setMaxPartHeaderSize(0)).isEmpty)
    }

    scenario("deploy-all-problems-together") {
      val info = Servlets.deployment.setContextPath("bad/")
        .addServlet(servlet("a", "/x", "nope"))
        .addServlet(servlet("a", "/x"))
        .addFilterUrlMapping("ghost", "/*")
        .addErrorPage(Servlets.errorPage("page", 404))
      throws("deploy")(Servlets.newContainer().addDeployment(info).deploy())
    }

    scenario("deploy-discovery") {
      val info = Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.discovered")
      info.servlets.foreach(s => say(s"servlet ${s.name}: ${s.mappings.mkString(", ")}; load ${s.loadOnStartup}; params ${s.initParams.toSeq.sorted}"))
      info.filters.foreach(f => say(s"filter ${f.name}: params ${f.initParams.toSeq.sorted}"))
      info.filterMappings.foreach(m => say(s"filter mapping $m"))
      info.listeners.foreach(l => say(s"listener $l"))
      info.initializers.foreach(i => say(s"initializer $i handles ${i.handlesTypes.map(_.getSimpleName)}"))
      val d = deploy(info)
      d.show("/discovered/hi")
      d.show("/discovered/second")
      d.manager.stop()
      check("discover() without packages finds these classes too",
        Servlets.deployment.discover().servlets.exists(_.name == "hello"))
    }

    scenario("deploy-lifecycle") {
      val container = Servlets.newContainer()
      val manager   = container.addDeployment(Servlets.deployment.setDeploymentName("life").addServlet(servlet("s", "/s")))
      say(s"state ${manager.state}; names ${container.deploymentNames}")
      throws("start before deploy")(manager.start())
      manager.deploy()
      throws("deploy twice")(manager.deploy())
      manager.start()
      say(s"state ${manager.state}")
      throws("start twice")(manager.start())
      manager.stop()
      say(s"state after stop ${manager.state}")
      manager.start()
      say(s"state after a second start ${manager.state}")
      manager.undeploy()
      say(s"state after undeploy ${manager.state}")
      container.removeDeployment("life")
      say(s"names ${container.deploymentNames}")
      container.addDeployment(Servlets.deployment.setDeploymentName("x"))
      val second = container.addDeployment(Servlets.deployment.setDeploymentName("x"))
      check("a second deployment of one name replaces the first", container.getDeployment("x").exists(_ eq second))
    }

    scenario("deploy-registration-by-initializers-and-listeners") {
      val initializer = new ServletContainerInitializer:
        def onStartup(classes: Seq[com.anjunar.scalaee.reflection.ClassDescriptor[?]], context: ServletContext): Unit =
          say(s"initializer: handles ${classes.map(_.name)}")
          context.addServlet("added", fn((rq, rs) => rs.writer.write(s"added at ${rq.servletPath}")))
            .foreach(r => say(s"initializer: conflicts ${r.addMapping("/added", "/dup")}"))
      val listener = new ServletContextListener:
        override def contextInitialized(e: ServletContextEvent): Unit =
          e.servletContext.addServlet("late", fn((rq, rs) => rs.writer.write(s"late at ${rq.servletPath}")))
            .foreach(r => say(s"listener: conflicts ${r.addMapping("/dup", "/late")}"))
          say(s"listener: registrations ${e.servletContext.servletRegistrations.keys.toSeq.sorted}")
        override def contextDestroyed(e: ServletContextEvent): Unit = say("listener: contextDestroyed")
      val info = Servlets.deployment
        .addServletContainerInitializer(Servlets.initializer(initializer, classOf[discovered.Marker]))
        .addListener(Servlets.listener(listener))
      val d = deploy(info)
      Seq("/added", "/dup", "/late").foreach(d.show(_))
      d.manager.stop()

      say("-- what a listener registers is validated before the deployment starts")
      val failing = new ServletContextListener:
        override def contextInitialized(e: ServletContextEvent): Unit =
          e.servletContext.addFilter("f", filterOf((rq, rs, c) => c.doFilter(rq, rs)))
            .foreach(_.addMappingForServletNames(Set(DispatcherType.Request), true, "nobody"))
        override def contextDestroyed(e: ServletContextEvent): Unit = say("failing listener: contextDestroyed")
      val manager = Servlets.newContainer().addDeployment(Servlets.deployment.addListener(Servlets.listener(failing)))
      manager.deploy()
      throws("start")(manager.start())
      say(s"state ${manager.state}")
    }
