package com.anjunar.scalaee.http.spi

import java.util.concurrent.atomic.{AtomicLong, AtomicReference}

/** Wraps every suspension of a turn in direct style (docs/ARCHITECTURE.md 7.1, 7.4 way 2). Where a blocking call of an
  * exchange suspends (Node.js linked to WebAssembly with JSPI and `ServerOptions.DirectStyle`), other requests run until
  * it resumes; state an integration binds to "the thread" for the running request (CDI's contexts) must be unbound
  * while it waits and bound again after. An interceptor does that: CDI's integration runs `suspend` inside the empty
  * snapshot, whose `run` unbinds what is bound and restores it afterwards.
  */
trait SuspensionInterceptor:
  def around[T](suspend: () => T): T

/** The interceptors of the process, and how often a turn suspended. Shared code: on the JVM nothing suspends, a
  * blocking call blocks the virtual thread, and the interceptors are never called.
  */
object Suspension:
  private val interceptors = new AtomicReference[List[SuspensionInterceptor]](Nil)
  private val count        = new AtomicLong

  def addInterceptor(interceptor: SuspensionInterceptor): Unit =
    interceptors.updateAndGet(l => l :+ interceptor)
    ()

  def removeInterceptor(interceptor: SuspensionInterceptor): Unit =
    interceptors.updateAndGet(l => l.filterNot(_ eq interceptor))
    ()

  /** How many suspensions there were since the process started: B-S5 reports it per request. */
  def suspensions: Long = count.get

  /** Runs one suspension inside the interceptors, the first added outermost. For the engines. */
  def run[T](suspend: () => T): T =
    count.incrementAndGet()
    interceptors.get match
      case Nil => suspend()
      case all => all.foldRight(suspend)((i, inner) => () => i.around(inner))()
