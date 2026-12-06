package com.anjunar.scalaee.servlet.container.internal

/** Node.js: a request cannot block on the JavaScript backend, so contract A of docs/ARCHITECTURE.md 7.3 is not
  * available; direct style on WebAssembly with JSPI makes it so in S4.
  */
private[container] object ContainerPlatform:
  val canStream: Boolean = false
  val name: String       = "Node.js"
