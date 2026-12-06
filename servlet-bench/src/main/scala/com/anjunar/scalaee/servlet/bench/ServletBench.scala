package com.anjunar.scalaee.servlet.bench

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.{HttpServer, ServerOptions}
import com.anjunar.scalaee.http.bench.{BenchMain, Load}
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

/** Our servlet for B-S1's servlet path: what the application's servlets do, in the smallest form (S0's `JakartaHello`). */
final class Hello extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.contentType = "text/plain"
    response.writer.write("Hello, World!")

/** The same servlet against the Jakarta API, for Undertow's servlet module. */
final class JakartaHello extends jakarta.servlet.http.HttpServlet:
  override def doGet(req: jakarta.servlet.http.HttpServletRequest, resp: jakarta.servlet.http.HttpServletResponse): Unit =
    resp.setContentType("text/plain")
    resp.getWriter.write("Hello, World!")

/** S2's half of B-S1 (docs/ARCHITECTURE.md 15.2): a 13-byte servlet response over kept-alive connections, the container
  * on the JVM's engine against Undertow's servlet module (`io.undertow.ee:undertow-servlet`, as in S0). Servers in JVMs of
  * their own, the load from this JVM, as S1's `BenchMain` does; the budget is judged on the first round.
  *
  * `all <dir>` writes `b-s1-servlet.md` and `budgets.txt` and exits with 1 when the budget is missed.
  */
object ServletBench:
  def main(args: Array[String]): Unit =
    args.toList match
      case "serve" :: "scala-ee-servlet" :: Nil => serveOurs()
      case "serve" :: "undertow-servlet" :: Nil => serveUndertow()
      case "all" :: dir :: Nil =>
        val out = Path.of(dir)
        Files.createDirectories(out)
        val ok = bench(out)
        System.exit(if ok then 0 else 1)
      case _ =>
        System.err.println("usage: serve scala-ee-servlet | serve undertow-servlet | all <dir>")
        System.exit(2)

  private def serveOurs(): Unit =
    val manager = Servlets.newContainer().addDeployment(Servlets.deployment.addServlet(Servlets.servlet("hello", new Hello).addMapping("/hello")))
    manager.deploy()
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.RequestTimeout, 300000)
      .setOption(ServerOptions.IdleTimeout, 5000)
      .onError((_, _) => ())
      .setHandler(manager.start())
      .build()
    val port = Await.result(server.start(), 30.seconds).head.address.port
    println(s"READY $port")
    System.out.flush()
    while System.in.read() >= 0 do ()
    Await.result(server.stop(), 30.seconds)
    System.exit(0)

  private def serveUndertow(): Unit =
    import io.undertow.servlet.Servlets as U
    val info = U.deployment()
      .setClassLoader(getClass.getClassLoader)
      .setContextPath("/")
      .setDeploymentName("bench.war")
      .addServlets(U.servlet("hello", classOf[JakartaHello]).addMapping("/hello"))
    val manager = U.defaultContainer().addDeployment(info)
    manager.deploy()
    val u = io.undertow.Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(manager.start()).build()
    u.start()
    println(s"READY ${u.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}")
    System.out.flush()
    while System.in.read() >= 0 do ()
    u.stop()
    System.exit(0)

  private def bench(dir: Path): Boolean =
    val javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val jvm     = Seq(javaExe, "-Xms1g", "-Xmx1g", "-cp", System.getProperty("java.class.path"))
    val warmup  = sys.env.get("S1_BENCH_WARMUP").map(_.toInt).getOrElse(8)
    val seconds = sys.env.get("S1_BENCH_SECONDS").map(_.toInt).getOrElse(12)
    val kinds   = Seq("scala-ee-servlet", "undertow-servlet").map(k => k -> (jvm ++ Seq("com.anjunar.scalaee.servlet.bench.ServletBench", "serve", k)))
    val rounds  = Seq(64, 64, 4)
    val lines   = mutable.ArrayBuffer.empty[String]
    val results = mutable.Map.empty[(Int, String), Load.Result]
    def log(s: String): Unit = { println(s); lines += s }
    log("# S2: B-S1's servlet path, a 13-byte text/plain servlet response over kept-alive connections, the container on the JVM's engine against Undertow's servlet module")
    log("")
    log(s"Java ${System.getProperty("java.version")}, Undertow ${io.undertow.Version.getVersionString} with undertow-servlet " +
      s"(io.undertow.ee) ${Option(classOf[io.undertow.servlet.Servlets].getPackage.getImplementationVersion).getOrElse("2.0.2.Final")}, " +
      s"${Runtime.getRuntime.availableProcessors} processors, ${System.getProperty("os.name")}; servers and load generator are separate " +
      s"JVMs on the same machine (-Xms1g -Xmx1g each); warm-up $warmup s, measured $seconds s; rounds with ${rounds.mkString(", ")} " +
      "connections. The budget is judged on the first round, as in S0 and S1 (15.2).")
    log("")
    log("```")
    for (connections, round) <- rounds.zipWithIndex; (kind, command) <- kinds do
      val child = new BenchMain.Child(command)
      try
        val r = Load.run(child.port, "/hello", connections, warmup, seconds)
        results((round, kind)) = r
        log(f"round ${round + 1} $kind%-17s ${r.show}")
      finally child.stop()
    log("```")
    val ours   = results((0, "scala-ee-servlet"))
    val theirs = results((0, "undertow-servlet"))
    val ratio  = ours.rps / theirs.rps
    val tput   = ratio >= 0.9
    val tail   = ours.p99 <= theirs.p99
    val errors = results.values.forall(_.errors == 0)
    log("")
    log(f"Round 1: $ratio%.2f of Undertow's servlet path; p99 ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs.")
    Files.writeString(dir.resolve("b-s1-servlet.md"), lines.mkString("", "\n", "\n"), UTF_8)
    val budgets = Seq(
      f"B-S1 servlet path throughput: $ratio%.2f of Undertow's servlet path (budget 0.90): ${if tput then "within" else "MISSED"}",
      f"B-S1 servlet path p99: ${ours.p99}%.0f µs against ${theirs.p99}%.0f µs (budget: no worse): ${if tail then "within" else "MISSED"}",
      s"B-S1 servlet path errors: ${if errors then "none" else "SOME"}",
      if tput && tail && errors then "result: PASS" else "result: FAIL"
    )
    Files.writeString(dir.resolve("budgets.txt"), budgets.mkString("", "\n", "\n"), UTF_8)
    budgets.foreach(println)
    tput && tail && errors
