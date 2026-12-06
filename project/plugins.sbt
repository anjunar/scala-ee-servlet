// Scala EE Servlet (docs/ARCHITECTURE.md 4.4): projectMatrix rows for the JVM and Scala.js, the Scala.js version the
// siblings build with on sbt 2.1. `scala-ee-http` depends on the Scala library only (4.1) and needs no plugin of the
// family.
// Scala EE Reflection's plugin, release 1.0.0, for the container's modules (S2 on): the annotation classes and their
// carriers are described (docs/ARCHITECTURE.md 11.2, 12.1). From the local Ivy repository until the family is on Maven
// Central.
addSbtPlugin("com.anjunar"  % "sbt-scala-ee-reflection" % "1.0.0")
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.23.0")
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
