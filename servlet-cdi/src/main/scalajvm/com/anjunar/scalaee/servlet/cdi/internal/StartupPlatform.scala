package com.anjunar.scalaee.servlet.cdi.internal

import scala.concurrent.{Await, Future}
import scala.concurrent.duration.Duration
import scala.util.control.NonFatal

/** The JVM's side of the automatic start (docs/ARCHITECTURE.md 12.2). */
private[cdi] object StartupPlatform:
  /** The bootstrap at image build time (CDI ADR-C18) runs in the native-image builder, which sets
    * `org.graalvm.nativeimage.imagecode` to `buildtime`: no socket is opened there.
    */
  def imageBuildTime: Boolean = System.getProperty("org.graalvm.nativeimage.imagecode") == "buildtime"

  /** CDI's `Shutdown` is synchronous: the server's stop (bounded by its `ShutdownTimeout`) ends before the contexts do. */
  def awaitStop(stopped: Future[Unit]): Unit =
    try { val _ = Await.ready(stopped, Duration.Inf) }
    catch case NonFatal(_) => ()
