package com.anjunar.scalaee.servlet.tests

import com.anjunar.scalaee.http.*
import com.anjunar.scalaee.http.testing.*
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.container.*

/** B-S2 (docs/ARCHITECTURE.md 15.2): from the program's start to the first response of a deployment of 50 discovered
  * servlets, CDI excluded. Prints one line; the native image is the measure, HotSpot and Node.js are for comparison.
  */
object StartProbe:
  private def ms(nanos: Long): String = f"${nanos / 1e6}%.1f"

  def run(): Unit =
    val t0      = PlatformTests.nanoTime()
    val info    = Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.fifty")
    val t1      = PlatformTests.nanoTime()
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val handler = manager.start()
    val t2      = PlatformTests.nanoTime()
    val answer  = PlatformTests.firstResponse(handler, "/s/25")
    val t3      = PlatformTests.nanoTime()
    PlatformTests.announce(
      s"start-probe ${PlatformTests.name}: ${info.servlets.size} servlets; discovery ${ms(t1 - t0)} ms; deploy and start ${ms(t2 - t1)} ms; " +
        s"server and first response ${ms(t3 - t2)} ms; main to first response ${ms(t3 - t0)} ms; " +
        s"process start to first response ${PlatformTests.uptimeMillis().fold("unknown")(_.toString + " ms")}; answer $answer")
    manager.undeploy()

/** B-S4 (docs/ARCHITECTURE.md 15.2): the bytes the container allocates per request beyond the core's exchange, for a
  * servlet without a session, in deployments of 1 and of 50 servlets. On the in-memory engine, on one thread, so that
  * HotSpot's per-thread allocation counter sees every byte; the core alone (a handler that answers as the servlet does)
  * is the baseline that is subtracted.
  */
object AllocationProbe:
  private val Warmup   = 200000
  private val Measured = 200000

  private def perRequest(handler: HttpHandler, target: String): Option[Double] =
    val engine = new InMemoryEngine(new ManualScheduler(Program.Start), blocking = false)
    HttpServer.builder.engine(engine).setHandler(handler).onError((_, _) => ()).build().start()
    val request = TestRequest.get(target)
    var i       = 0
    while i < Warmup do
      engine.send(request)
      i += 1
    PlatformTests.allocatedBytes().flatMap { before =>
      var j = 0
      while j < Measured do
        engine.send(request)
        j += 1
      PlatformTests.allocatedBytes().map(after => (after - before).toDouble / Measured)
    }

  private val core: HttpHandler = exchange =>
    exchange.responseHeaders.put("Content-Type", "text/plain;charset=UTF-8")
    exchange.responseSender.send("servlet 25")

  private def deployment(info: DeploymentInfo): HttpHandler =
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    manager.start()

  def run(): Unit =
    val one  = Servlets.servlet("s25", Program.fn((_, rs) => { rs.contentType = "text/plain"; rs.writer.write("servlet 25") })).addMapping("/s/25")
    val rows = Seq(
      "core alone"                        -> perRequest(core, "/s/25"),
      "1 servlet"                         -> perRequest(deployment(Servlets.deployment.addServlet(one)), "/s/25"),
      "50 servlets"                       -> perRequest(deployment(Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.fifty")), "/s/25"),
      "50 servlets, a path not mapped"    -> perRequest(deployment(Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.fifty")), "/none"),
      "50 servlets, 3 filters on /*"      -> perRequest(deployment {
        val info = Servlets.deployment.discover("com.anjunar.scalaee.servlet.tests.fifty")
        (1 to 3).foreach { i =>
          info.addFilter(Servlets.filter(s"f$i", Program.filterOf((rq, rs, c) => c.doFilter(rq, rs)))).addFilterUrlMapping(s"f$i", "/*")
        }
        info
      }, "/s/25")
    )
    val base = rows.head._2
    rows.foreach { (label, bytes) =>
      val beyond = for b <- bytes; c <- base yield b - c
      PlatformTests.announce(f"alloc-probe ${PlatformTests.name}: $label%-32s ${bytes.fold("unknown")(b => f"$b%.0f")} bytes per request; " +
        s"beyond the core ${beyond.fold("unknown")(b => f"$b%.0f")}")
    }
