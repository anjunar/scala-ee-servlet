package com.anjunar.scalaee.servlet.container.internal

import scala.scalajs.LinkingInfo

/** Node.js: a request cannot block on the JavaScript backend, so contract A of docs/ARCHITECTURE.md 7.3 is not
  * available there. A program linked to WebAssembly can give it, with JSPI, where its server runs with
  * `ServerOptions.DirectStyle` (7.1): its exchanges can block, and a servlet gets contract A there as on the JVM unless
  * it or the deployment asks for a buffered body.
  */
private[container] object ContainerPlatform:
  val canStream: Boolean        = LinkingInfo.isWebAssembly
  val name: String              = if LinkingInfo.isWebAssembly then "Node.js linked to WebAssembly" else "Node.js linked to JavaScript"
