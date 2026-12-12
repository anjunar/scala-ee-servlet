// Scala EE Servlet (docs/ARCHITECTURE.md 4.4): projectMatrix rows for the JVM and Scala.js, the Scala.js version the
// siblings build with on sbt 2.1. `scala-ee-http` depends on the Scala library only (4.1) and needs no plugin of the
// family.
// Scala EE Reflection's plugin, for the container's modules (S2 on): the annotation classes and their carriers are
// described (docs/ARCHITECTURE.md 11.2, 12.1).
addSbtPlugin("com.anjunar"  % "sbt-scala-ee-reflection" % "1.1.0")
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.23.0")
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
// Scala EE CDI's plugin, for servlet-cdi-wasm only (S4): request-scoped beans across direct style's
// suspensions (docs/ARCHITECTURE.md 7.4). No product module enables it.
addSbtPlugin("com.anjunar"  % "sbt-scala-ee-cdi" % "1.1.0")
// S7 (18.2): MiMa's plug-in resolves the published release the API is compared with (project/ApiCheck.scala).
addSbtPlugin("com.typesafe" % "sbt-mima-plugin" % "1.2.1")
