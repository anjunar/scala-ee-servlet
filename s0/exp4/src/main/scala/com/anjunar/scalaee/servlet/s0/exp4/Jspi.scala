package com.anjunar.scalaee.servlet.s0.exp4

import scala.scalajs.js
import scala.scalajs.js.wasm.JSPI.allowOrphanJSAwait

import com.anjunar.scalaee.servlet.s0.node.DirectStyle

/** S0 experiment 4: the suspension primitive on Scala.js's WebAssembly backend with JSPI (ARCHITECTURE.md 7.1). A turn
  * is a `js.async` block; `await` is an orphan `js.await`, legal only on this backend and only with no JavaScript frame
  * between it and its block. This file links only to WebAssembly.
  */
object Jspi extends DirectStyle:
  private var count = 0L
  private var open  = 0
  private var peak  = 0

  def suspensions: Long = count
  /** Turns suspended right now: what a missed event would leak. */
  def suspendedNow: Int = open
  /** The most turns suspended at the same time since the last `resetPeak`. */
  def peakSuspended: Int = peak
  def resetPeak(): Unit  = peak = 0

  /** Where a turn's failure goes; a turn that throws would otherwise be an unhandled rejection, which ends Node. */
  var onFailure: Any => Unit = e => System.err.println(s"a turn failed: $e")

  def turn(body: => Unit): Unit =
    // A block literal: Scala.js 1.23's compiler crashes (MatchError: Ident(body)) when js.async gets the by-name
    // parameter itself (found in experiment 4).
    val run: () => Unit = () => body
    val p = js.async {
      run()
      ()
    }
    val rejected: js.Function1[Any, Unit | js.Thenable[Unit]] = e => onFailure(e)
    p.`catch`[Unit](rejected)
    ()

  def await[T](promise: js.Promise[T]): T =
    count += 1
    open += 1
    if open > peak then peak = open
    try js.await(promise)
    finally open -= 1

  /** A blocking sleep: the turn suspends, the event loop goes on. */
  def sleep(ms: Int): Unit =
    await(new js.Promise[Unit]((resolve, _) => js.Dynamic.global.setTimeout((() => resolve(())): js.Function0[Unit], ms)))
