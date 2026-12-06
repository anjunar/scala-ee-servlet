package com.anjunar.scalaee.servlet.s0.node

import scala.scalajs.js

/** S0 experiment 4: the one suspension primitive of ARCHITECTURE.md 7.1 (third row) and 7.4 (way 2). The core only
  * declares it; a program linked to WebAssembly with JSPI implements it with `js.async` and an orphan `js.await`, which
  * the JavaScript backend cannot link. With one, Node's engine starts each request in its own turn and can block.
  */
trait DirectStyle:
  /** Runs `body` in a block of its own that may suspend; returns at the first suspension or at the end of `body`. */
  def turn(body: => Unit): Unit

  /** Suspends the calling turn until `promise` settles; other turns run meanwhile. Throws what the promise rejects with. */
  def await[T](promise: js.Promise[T]): T

  /** How often `await` suspended: B-S5 reports it per request. */
  def suspensions: Long
