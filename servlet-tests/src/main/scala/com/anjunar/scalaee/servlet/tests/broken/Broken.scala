package com.anjunar.scalaee.servlet.tests.broken

import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.annotation.*
import com.anjunar.scalaee.servlet.http.*

/** Classes whose annotations are deployment problems (docs/ARCHITECTURE.md 8.2), one for each code discovery reports. */
@WebServlet("/not-a-servlet")
final class NotAServlet

@WebServlet(value = "/a", urlPatterns = Array("/b"))
final class BothForms extends HttpServlet

@WebServlet()
final class NoPattern extends HttpServlet

@WebServlet("/no-constructor")
final class NoConstructor(val x: Int) extends HttpServlet

@WebServlet("/dup")
final class FirstOnDup extends HttpServlet

@WebServlet("/dup")
final class SecondOnDup extends HttpServlet

@WebServlet("/a/*/b")
final class IllegalPattern extends HttpServlet

@WebFilter("/*")
final class NotAFilter

/** An `EventListener`, but of none of the types of 8.6: W108. */
@WebListener
final class NotAListener extends com.anjunar.scalaee.servlet.EventListener

/** No `EventListener` at all: W109. */
@WebListener
final class NoListenerAtAll

@HandlesTypes(classOf[String])
final class NotAnInitializer
