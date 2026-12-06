package com.anjunar.scalaee.servlet.s0.exp56

import scala.concurrent.Future
import scala.scalajs.js

/** Node's side of experiments 5 and 6: no threads; the program ends the process when its scenarios are done. */
object Platform56:
  def exit(): Unit = js.Dynamic.global.process.exit(0)

  def scenarios: Seq[(String, Main.Scenario)] = Seq("exp5-jvm-threads" -> (_ =>
    println("[per-platform]")
    println("  not on this platform: Scala.js has one thread; contract C's later turns are exp5-contract-c")
    Future.unit
  ))
