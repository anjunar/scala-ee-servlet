package com.anjunar.scalaee.servlet.annotation

import scala.annotation.StaticAnnotation

import com.anjunar.scalaee.reflection.annotation.{notInherited, reflect}
import com.anjunar.scalaee.servlet.DispatcherType

// The annotations of docs/ARCHITECTURE.md 11.2, read by the container's discovery through Scala EE Reflection (8.2).
// Each is marked `@reflect`, so that the classes carrying it are roots under `reflectionScope := Annotated`.
//
// A Scala annotation cannot take a repeated parameter and named ones before it, so the patterns are Jakarta's two
// forms: `value` for one pattern, written first (`@WebServlet("/hello")`), and `urlPatterns` for several
// (`@WebServlet(urlPatterns = Array("/a", "/b"))`). Both together are a deployment problem (W109).

/** Declares a servlet (Spec 8.1.1). The name defaults to the class's fully qualified name. */
@reflect final class WebServlet(
    val value: String = "",
    val urlPatterns: Array[String] = Array(),
    val name: String = "",
    val loadOnStartup: Int = -1,
    val asyncSupported: Boolean = false,
    val initParams: Array[WebInitParam] = Array()
) extends StaticAnnotation

/** Declares a filter (Spec 8.1.2), mapped by URL patterns, by servlet names, or both. */
@reflect final class WebFilter(
    val value: String = "",
    val urlPatterns: Array[String] = Array(),
    val servletNames: Array[String] = Array(),
    val filterName: String = "",
    val dispatcherTypes: Array[DispatcherType] = Array(DispatcherType.Request),
    val asyncSupported: Boolean = false,
    val initParams: Array[WebInitParam] = Array()
) extends StaticAnnotation

/** Declares a listener of one or more of the types of 8.6 (Spec 8.1.4). */
@reflect final class WebListener(val value: String = "") extends StaticAnnotation

@reflect final class WebInitParam(val name: String, val value: String, val description: String = "") extends StaticAnnotation

/** Sizes in bytes; -1 is unlimited within the deployment's entity limit (Spec 8.1.5; docs/ARCHITECTURE.md 8.8). */
@reflect final class MultipartConfig(
    val location: String = "",
    val maxFileSize: Long = -1L,
    val maxRequestSize: Long = -1L,
    val fileSizeThreshold: Int = 0
) extends StaticAnnotation

/** The classes a `ServletContainerInitializer` is given: their described subtypes and the described classes they
  * annotate (Spec 8.2.4). It is also how an initializer is found: discovery runs those that carry it (8.2).
  */
@reflect final class HandlesTypes(val value: Class[?]*) extends StaticAnnotation

/** The servlet needs contract A of 7.3, blocking and streaming: a platform that cannot give it refuses the deployment
  * (W106) instead of buffering the body silently.
  */
@reflect final class Streaming() extends StaticAnnotation

/** Marks the API traits that an integration injects through generated client proxies (the built-in beans of
  * `scala-ee-servlet-cdi`, 12.2): `HttpServletRequest`, `HttpSession` and `ServletContext`. A proxy dispatches through
  * the trait's descriptor, and under `reflectionScope := Annotated` this marker makes the trait a root. It is not
  * inherited, so the container's implementations are not described for it.
  */
@reflect @notInherited final class Described() extends StaticAnnotation
