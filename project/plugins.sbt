// Scala EE Servlet (docs/ARCHITECTURE.md 4.4): projectMatrix rows for the JVM and Scala.js, the Scala.js version the
// siblings build with on sbt 2.1. `scala-ee-http` depends on the Scala library only (4.1) and needs no plugin of the
// family; the container's modules (S2 on) will add Scala EE Reflection's.
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.23.0")
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
