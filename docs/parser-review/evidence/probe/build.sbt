// Probes of the parser review (docs/parser-review/report.md): the published scala-ee-http and scala-ee-servlet
// 1.0.0-SNAPSHOT from the local Ivy repository, whose sources equal the repository's HEAD 637cd32.
scalaVersion := "3.9.0"
libraryDependencies += "com.anjunar" %% "scala-ee-servlet" % "1.0.0-SNAPSHOT"
run / fork := true
run / javaOptions ++= Seq("-Xmx2g", "-Dstdout.encoding=UTF-8")
