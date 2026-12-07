package com.anjunar.scalaee.servlet.cdi.internal

import scala.concurrent.Future

/** Node.js's side of the automatic start (docs/ARCHITECTURE.md 12.2). */
private[cdi] object StartupPlatform:
  /** There is no image builder. */
  def imageBuildTime: Boolean = false

  /** A turn cannot wait: the server stops on its own after `Shutdown` returns. */
  def awaitStop(stopped: Future[Unit]): Unit = ()
