package com.anjunar.scalaee.servlet.s0.exp56

import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.mutable
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

import com.anjunar.scalaee.cdi.context.Contexts
import com.anjunar.scalaee.servlet.s0.exp3.NodeClient.*
import com.anjunar.scalaee.servlet.s0.exp4.Jspi
import com.anjunar.scalaee.servlet.s0.node.{DirectStyle, NodeOptions, NodeServer}

/** Node's `AsyncLocalStorage`: a store per asynchronous execution, carried through promise reactions. */
@js.native
@JSImport("node:async_hooks", "AsyncLocalStorage")
class AsyncLocalStorage extends js.Object:
  def getStore(): js.UndefOr[String]                      = js.native
  def run(store: String, callback: js.Function0[Unit]): Unit = js.native
  def enterWith(store: String): Unit                      = js.native

/** Way 2 of ARCHITECTURE.md 7.4: every suspension runs inside the empty snapshot, so that while a turn waits no
  * request's contexts stay bound, and its own are bound again when it resumes. Built on CDI's API as it is.
  */
final class SavingDirectStyle(underlying: DirectStyle, none: Contexts.Snapshot) extends DirectStyle:
  def turn(body: => Unit): Unit           = underlying.turn(body)
  def await[T](promise: js.Promise[T]): T = none.run(underlying.await(promise))
  def suspensions: Long                   = underlying.suspensions

/** Experiments 5 and 6 on WebAssembly with JSPI: the program of [[Main]] with the scenarios of request-bound state under
  * direct style (A-S4): two requests whose turns suspend in the middle and resume in the order they did not start in.
  */
object WasmMain:
  def main(args: Array[String]): Unit =
    Main.jspi = Seq(
      "exp5-jspi-way2"        -> (cdi => interleaved(cdi, new SavingDirectStyle(Jspi, cdi.none), "w-")),
      "exp5-jspi-way1-als"    -> (_ => asyncLocalStorage()),
      "exp5-jspi-unprotected" -> (cdi => interleaved(cdi, Jspi, "u-"))
    )
    Main.run()

  /** Requests A and B on the CDI deployment of package `jspi`: A suspends in its read, B starts and suspends, A resumes
    * and ends, then B. The servlet sets its request bean's tag before the read and reads it after.
    */
  private def interleaved(cdi: CdiIntegration, direct: DirectStyle, sessionPrefix: String): Future[Unit] =
    println("[per-platform]")
    val (m, h) = Scenarios.deploy(cdi, "jspi", sessionPrefix)
    val server = new NodeServer(h, NodeOptions(), Some(direct))
    val errors = mutable.ArrayBuffer.empty[String]
    server.errorListener = (_, t) => errors += s"${t.getClass.getSimpleName}: ${t.getMessage}"
    Jspi.onFailure = e => errors += s"a turn failed: $e"
    def head(id: String) = crlf("POST /jspi HTTP/1.1", "Host: localhost", s"X-Id: $id", "Content-Length: 10")
    server.start().flatMap { port =>
      val a = new Conversation(port)
      val b = new Conversation(port)
      val steps =
        for
          _  <- a.ready
          _  <- b.ready
          _   = a.send(head("A") ++ "aaaaa".getBytes(UTF_8))
          _  <- sleep(100)
          _   = b.send(head("B") ++ "bbbbb".getBytes(UTF_8))
          _  <- sleep(100)
          _   = a.send("AAAAA".getBytes(UTF_8))
          ra <- a.next()
          _   = b.send("BBBBB".getBytes(UTF_8))
          rb <- b.next()
          _  <- sleep(50)
        yield
          println("A sends half its body and suspends in its read; B the same; then the rest of A's body, then of B's")
          println(s"A -> ${show(ra)}")
          println(s"B -> ${show(rb)}")
          Scenarios.log()
          println(s"  afterwards, outside any turn, a request-scoped bean: ${Attempt(cdi.container.select[RequestInfo].get.tag)}")
          println(s"  turns still suspended: ${Jspi.suspendedNow}")
          a.close()
          b.close()
      steps.transformWith { r =>
        server.stop().map { _ =>
          m.stop()
          Scenarios.log()
          if errors.nonEmpty then println(s"  reported: ${errors.mkString(" | ")}")
          r.get
        }
      }
    }

  private def gate(): (js.Promise[Unit], () => Unit) =
    var open: () => Unit = () => ()
    val p = new js.Promise[Unit]((resolve, _) => open = () => resolve(()))
    (p, open)

  /** Way 1 of 7.4, the platform's half: whether Node's AsyncLocalStorage gives every JSPI turn its own store across its
    * suspensions, entered with `run` around the turn or with `enterWith` inside it.
    */
  private def asyncLocalStorage(): Future[Unit] =
    println("[per-platform]")
    val storage = new AsyncLocalStorage
    val seen    = mutable.ArrayBuffer.empty[String]
    def store   = storage.getStore().getOrElse("none")
    def body(id: String, wait: js.Promise[Unit]): Unit =
      seen += s"$id: before its suspension, store $store"
      Jspi.await(wait)
      seen += s"$id: after its suspension, store $store"
    def report(label: String): Unit =
      println(label)
      seen.foreach(l => println(s"  $l"))
      seen.clear()

    val (waitA, openA) = gate()
    val (waitB, openB) = gate()
    storage.run("turn-A", () => Jspi.turn(body("A", waitA)))
    seen += s"the caller, after A suspended: store $store"
    storage.run("turn-B", () => Jspi.turn(body("B", waitB)))
    seen += s"the caller, after B suspended: store $store"
    openA()
    val withRun =
      for
        _ <- sleep(20)
        _  = seen += s"the caller, after A resumed and ended: store $store"
        _  = openB()
        _ <- sleep(20)
      yield report("storage.run(store, turn): A suspends, B suspends, A resumes, B resumes")

    withRun.flatMap { _ =>
      val (waitC, openC) = gate()
      val (waitD, openD) = gate()
      Jspi.turn { storage.enterWith("turn-C"); body("C", waitC) }
      seen += s"the caller, after C suspended: store $store"
      Jspi.turn { storage.enterWith("turn-D"); body("D", waitD) }
      seen += s"the caller, after D suspended: store $store"
      openC()
      for
        _ <- sleep(20)
        _  = openD()
        _ <- sleep(20)
      yield
        report("storage.enterWith(store) inside the turn: C suspends, D suspends, C resumes, D resumes")
        println(s"  turns still suspended: ${Jspi.suspendedNow}")
    }
