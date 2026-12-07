package com.anjunar.scalaee.servlet.container.internal

/** The JVM and native images: a request may block, so every contract of docs/ARCHITECTURE.md 7.3 is available. */
private[container] object ContainerPlatform:
  val canStream: Boolean        = true
  val name: String              = "the JVM"
