import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.mutable

import sbt.*
import sbt.util.Logger

// Copied from Scala EE JSON's project/SourceScan.scala for S1 of docs/ARCHITECTURE.md 18.2; changed: the subject
// (`scala-ee-http`) and the rules of the core's shared code (13).

/** The source and dependency scan of docs/ARCHITECTURE.md 4.1, 4.2 and 13 for `scala-ee-http`:
  *
  *   1. its shared sources mention no `java.lang.reflect`, no `jakarta.`, no `javax.`, no package of another module of
  *      the family, no threads, locks or monitors, no `java.net`, no `java.nio.file`, no `java.time`, no regular
  *      expressions and no `lazy val` (the platform code in `scalajvm` and `scalajs` is not scanned);
  *   2. its resolved compile dependencies, on the JVM and on Scala.js, are the Scala library and, on Scala.js, Scala.js's
  *      own libraries: nothing else.
  */
object SourceScan {
  private val forbidden: Seq[(scala.util.matching.Regex, String)] = Seq(
    """java\.lang\.reflect""".r                     -> "java.lang.reflect",
    """\bjakarta\.""".r                             -> "a Jakarta API",
    """\bjavax\.""".r                               -> "a javax API",
    """com\.anjunar\.(?!scalaee\.http\b)[a-z]""".r  -> "another module of the family",
    """\bThread\b|\bThreadLocal\b""".r              -> "threads",
    """\bsynchronized\b|@volatile|java\.util\.concurrent\.locks""".r -> "locks and monitors (5.1, rule 4)",
    """\bjava\.net\b|\bjava\.nio\.file\b""".r       -> "network or file access (platform code)",
    """\bjava\.time\b""".r                          -> "java.time (5.2)",
    """\.r\b|java\.util\.regex|\.matches\(|\.replaceAll\(""".r -> "regular expressions (13)",
    """\blazy val\b""".r                            -> "lazy val"
  )

  /** Artifacts every Scala 3 program has: the Scala library, and Scala.js's own libraries on Scala.js. */
  private val allowed: Seq[String] = Seq("scala-library", "scala3-library", "scalajs-library", "scalajs-scalalib",
    "scalajs-javalib", "scala3-library_sjs1")

  def run(sourceRoots: Seq[File], jvmDeps: Seq[File], jsDeps: Seq[File], report: File, log: Logger): Unit = {
    val text     = new StringBuilder
    var failures = 0
    text ++= "Source and dependency scan (docs/ARCHITECTURE.md 4.1, 4.2, 13) of scala-ee-http's shared code\n"
    val sources = sourceRoots.flatMap(r => (r ** "*.scala").get()).sortBy(_.getPath)
    if (sources.isEmpty) sys.error(s"sourceScan: no sources under ${sourceRoots.mkString(", ")}")
    text ++= s"sources: ${sources.size} files under ${sourceRoots.map(_.getName).mkString(", ")}\n"
    // Comments are not code: whole comment lines and what follows " // " are skipped.
    for (f <- sources; (raw, i) <- IO.readLines(f, UTF_8).zipWithIndex; line = raw.split(" // ", 2)(0); (re, what) <- forbidden
         if !Seq("//", "/*", "*").exists(line.trim.startsWith) && re.findFirstIn(line).nonEmpty) {
      failures += 1
      text ++= s"VIOLATION: ${f.getName}:${i + 1}: $what: ${line.trim}\n"
    }
    def deps(label: String, files: Seq[File]): Unit = {
      text ++= s"$label compile dependencies: ${files.size}\n"
      for (f <- files.sortBy(_.getName)) {
        val ok = allowed.exists(a => f.getName.startsWith(a))
        text ++= s"  ${if (ok) "ok" else "VIOLATION"} ${f.getName}\n"
        if (!ok) failures += 1
      }
    }
    deps("JVM", jvmDeps)
    deps("Scala.js", jsDeps)
    text ++= s"result: ${if (failures == 0) "PASS" else "FAIL"} ($failures violations)\n"
    IO.write(report, text.toString, UTF_8)
    text.toString.linesIterator.foreach(l => if (l.contains("VIOLATION")) log.error(l) else log.info(l))
    if (failures > 0) sys.error(s"sourceScan: $failures violations; see $report")
  }
}
