package com.anjunar.scalaee.servlet.s0.exp56

import java.net.Socket
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.{Executors, TimeUnit}

import scala.concurrent.{ExecutionContext, Future}

import com.anjunar.scalaee.servlet.s0.jvm.JvmServer
import com.anjunar.scalaee.servlet.s0.servlet.*

/** The JVM's scenario of experiment 5 (A-S5): asynchronous requests on the JVM engine, completed on a pool of platform
  * threads while other requests run, with CDI's contexts carried by snapshots.
  */
object Platform56:
  def exit(): Unit = ()

  def scenarios: Seq[(String, Main.Scenario)] = Seq("exp5-jvm-threads" -> threads)

  private def get(port: Int, target: String): (Int, String) =
    val s = new Socket("127.0.0.1", port)
    try
      s.setSoTimeout(20000)
      s.getOutputStream.write(s"GET $target HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1))
      val all = new String(s.getInputStream.readAllBytes(), ISO_8859_1)
      (all.substring(9, 12).toInt, all.substring(all.indexOf("\r\n\r\n") + 4))
    finally s.close()

  private def threads(cdi: CdiIntegration): Future[Unit] =
    println("[per-platform]")
    val pool = Executors.newFixedThreadPool(4)
    Completer.submitter = (_, task) => pool.execute(() => { Thread.sleep(20); task() })
    Completer.executionContext = ExecutionContext.fromExecutor(pool)
    val (m, h) = Scenarios.deploy(cdi, "async", "t-")
    val endedOn = java.util.concurrent.ConcurrentLinkedQueue[String]()
    m.info.requestListeners += new ServletRequestListener:
      override def requestDestroyed(request: HttpServletRequest): Unit =
        endedOn.add(if Thread.currentThread().isVirtual then "virtual" else Thread.currentThread().getName)
    val server = new JvmServer(h)
    val port   = server.start()
    val ways   = Seq("snapshot", "start", "propagating")
    val n      = 30
    val clients = Executors.newVirtualThreadPerTaskExecutor()
    try
      val futures = (0 until n).map(i => clients.submit(() => get(port, s"/tag?tag=t$i&way=${ways(i % 3)}")))
      val results = futures.map(_.get(30, TimeUnit.SECONDS))
      val lines   = Log.take()
      val own     = results.zipWithIndex.forall((r, i) => r == (200, s"tag=t$i"))
      val outside = lines.filter(_.contains("another execution")).forall(_.contains("outside the snapshot: ContextNotActiveException"))
      val destroyed = (0 until n).forall(i => lines.count(_.endsWith(s"(tag 't$i')")) == 1)
      println(s"$n asynchronous requests at once, completed on pool threads (${ways.mkString(", ")}) -> statuses ${results.map(_._1).distinct.mkString(",")}")
      println(s"  each saw its own request bean: $own")
      println(s"  a pool thread outside the snapshot has no request context: $outside")
      println(s"  each request bean destroyed exactly once: $destroyed")
      println(s"  every request ended on a connection's virtual thread, not a pool thread: ${endedOn.size == n && endedOn.stream().allMatch(_ == "virtual")}")
    finally
      clients.shutdown()
      server.stop()
      pool.shutdown()
      m.stop()
    Log.take()
    Future.unit
