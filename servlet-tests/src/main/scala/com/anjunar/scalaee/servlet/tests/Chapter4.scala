package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection}
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*
import com.anjunar.scalaee.servlet.http.*

import Program.*

/** Spec ch. 4, the servlet context: parameters, attributes, MIME types, programmatic registration, dispatchers. */
object Chapter4:
  def register(): Unit =
    scenario("ch4-parameters-attributes-mime") {
      val listener = new ServletContextAttributeListener:
        override def attributeAdded(e: ServletContextAttributeEvent): Unit    = say(s"context added ${e.name}=${e.value}")
        override def attributeReplaced(e: ServletContextAttributeEvent): Unit = say(s"context replaced ${e.name}, old ${e.value}")
        override def attributeRemoved(e: ServletContextAttributeEvent): Unit  = say(s"context removed ${e.name}, was ${e.value}")
      val probe = fn { (rq, _) =>
        val c = rq.servletContext
        say(s"context '${c.contextPath}' name ${c.servletContextName}; version ${c.majorVersion}.${c.minorVersion}; server ${c.serverInfo}")
        say(s"init ${c.getInitParameter("mode")}, ${c.getInitParameter("none")}; names ${c.initParameterNames}")
        c.setAttribute("counter", 1)
        c.setAttribute("counter", 2)
        c.setAttribute("other", "x")
        say(s"attributes ${c.attributeNames}; counter ${c.getAttribute("counter")}")
        c.setAttribute("other", null)
        c.removeAttribute("counter")
        say(s"mime ${c.getMimeType("a.HTML")}, ${c.getMimeType("b.woff2")}, ${c.getMimeType("c.unknown")}, ${c.getMimeType("noext")}")
        say(s"encodings ${c.requestCharacterEncoding}/${c.responseCharacterEncoding}; session timeout ${c.sessionTimeout}")
        throws("registration after the start")(c.addServlet("late", fn((_, _) => ())))
        throws("init parameter after the start")(c.setInitParameter("late", "1"))
        say(s"registrations ${c.servletRegistrations.keys.toSeq.sorted}; mappings ${c.getServletRegistration("probe").map(_.mappings)}")
      }
      val d = deploy(Servlets.deployment.setContextPath("/ctx").setDisplayName("Context test").addInitParameter("mode", "test")
        .addListener(Servlets.listener(listener)).addServlet(Servlets.servlet("probe", probe).addMapping("/p")))
      d.show("/ctx/p")
    }

    scenario("ch4-programmatic-registration") {
      val initializer = new ServletContainerInitializer:
        def onStartup(classes: Seq[ClassDescriptor[?]], c: ServletContext): Unit =
          say(s"initializer: ${classes.size} classes handled")
          val reg = c.addServlet("added", fn((_, rs) => rs.writer.write("added by the initializer"))).get
          say(s"addMapping conflicts ${reg.addMapping("/added", "/taken")}; mappings ${reg.mappings}")
          say(s"same name again ${c.addServlet("added", fn((_, _) => ()))}")
          reg.setInitParameter("k", "v")
          say(s"init parameter twice ${reg.setInitParameter("k", "w")}; ${reg.initParameters}")
          val f = c.addFilter("tag", filterOf { (rq, rs, chain) => rs.setHeader("X-Tag", "initializer"); chain.doFilter(rq, rs) }).get
          f.addMappingForServletNames(Set.empty, true, "added")
          say(s"filter mappings ${f.servletNameMappings}; url ${f.urlPatternMappings}")
          c.addListener(new ServletContextListener:
            override def contextInitialized(e: ServletContextEvent): Unit =
              say("listener added by the initializer: contextInitialized")
              val late = e.servletContext.addServlet("by-listener", fn((_, rs) => rs.writer.write("added by a listener"))).get
              late.addMapping("/by-listener")
              e.servletContext.addListener(new ServletRequestListener:
                override def requestInitialized(e: ServletRequestEvent): Unit = say("request listener added by a listener"))
              throws("a context listener added by a listener")(e.servletContext.addListener(new ServletContextListener {}))
              throws("something that is no listener")(e.servletContext.addListener(new Program.NoListener))
          )
      val info = Servlets.deployment
        .addServlet(Servlets.servlet("taker", fn((_, rs) => rs.writer.write("taker"))).addMapping("/taken"))
        .addServletContainerInitializer(Servlets.initializer(initializer, classOf[ServletContainerInitializer]))
      val d = deploy(info)
      d.show("/added")
      d.show("/taken")
      d.show("/by-listener")
    }

    scenario("ch4-dispatchers") {
      val target = fn((rq, rs) => rs.writer.write(s"target via ${rq.dispatcherType}"))
      val probe = fn { (rq, rs) =>
        val c = rq.servletContext
        say(s"relative path from the context ${c.getRequestDispatcher("relative")}")
        say(s"unknown name ${c.getNamedDispatcher("nobody")}")
        say(s"leaving the root ${c.getRequestDispatcher("/../x")}")
        c.getNamedDispatcher("target").get.forward(rq, rs)
      }
      val d = deploy(Servlets.deployment.addServlet(Servlets.servlet("probe", probe).addMapping("/p"))
        .addServlet(Servlets.servlet("target", target).addMapping("/t")))
      d.show("/p")
    }
