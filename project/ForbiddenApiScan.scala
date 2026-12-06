import java.io.File
import java.nio.file.Files

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

import sbt.IO
import sbt.util.Logger

// Copied from Scala EE JSON's project/ForbiddenApiScan.scala (itself Scala EE Property's) for S1 of docs/ARCHITECTURE.md
// 18.2; added: `allowedPrefixes` (classes that are never violations, java.io for the core) and `skip` (class files of
// platform code, compiled into the same directory as the shared code).

/** The forbidden-API scan of docs/ARCHITECTURE.md 4.2 and 13 over the class files of shared code, after Scala EE
  * Reflection's scanner (Refl. 13.5): `scala-ee-http` depends on the Scala library only (4.1). Reads class constants, field and method references, name-and-type and method-type descriptors, the
  * descriptors of the class's own members, monitorenter/monitorexit, synchronized methods and volatile fields.
  */
object ForbiddenApiScan {

  /** Forbidden classes or packages (internal names; a trailing '/' denotes a package prefix). */
  private val forbiddenClasses: Seq[(String, String)] = Seq(
    "java/lang/reflect/"                 -> "java.lang.reflect",
    "java/lang/ref/"                     -> "java.lang.ref: weak references",
    "java/lang/invoke/VarHandle"         -> "VarHandle: atomics or lazy val",
    "java/util/ServiceLoader"            -> "ServiceLoader",
    "java/util/concurrent/locks/"        -> "locks",
    "java/util/concurrent/atomic/"       -> "atomics",
    "sun/misc/Unsafe"                    -> "Unsafe",
    "jdk/internal/"                      -> "JDK internals",
    "java/nio/file/"                     -> "file access",
    "java/nio/channels/"                 -> "I/O",
    "java/net/"                          -> "network or class-path access",
    "java/util/jar/"                     -> "class-path scanning",
    "java/util/zip/"                     -> "class-path scanning",
    "java/lang/module/"                  -> "module scanning",
    "scala/runtime/LazyVals"             -> "lazy val",
    "scala/reflect/Selectable"           -> "structural selection uses java.lang.reflect",
    "scala/Enumeration"                  -> "scala.Enumeration uses java.lang.reflect",
    "scala/Console"                      -> "I/O",
    "scala/io/"                          -> "I/O",
    "scala/sys/process/"                 -> "processes",
    "scala/scalajs/"                     -> "scala.scalajs in shared code",
    "com/anjunar/"                       -> "no other module of the family (4.1, 4.2)",
    "jakarta/"                           -> "no Jakarta API (4.2)",
    "javax/"                             -> "no javax API (4.2)"
  )

  /** java.io: only the marker interface the compiler emits for serializable lambdas and objects. */
  private val allowedJavaIo = Set("java/io/Serializable")

  /** java.lang.invoke: only what the compiler emits for lambdas and string concatenation. `MethodHandles` itself
    * appears as the outer class of `MethodHandles$Lookup` in the `InnerClasses` attribute of every class with an
    * `invokedynamic`; a member reference to it (`MethodHandles.lookup()`) is still a violation.
    */
  private val allowedInvoke = Set(
    "java/lang/invoke/LambdaMetafactory", "java/lang/invoke/LambdaMetafactory.metafactory",
    "java/lang/invoke/LambdaMetafactory.altMetafactory", "java/lang/invoke/StringConcatFactory",
    "java/lang/invoke/StringConcatFactory.makeConcatWithConstants", "java/lang/invoke/MethodHandles$Lookup",
    "java/lang/invoke/MethodHandle", "java/lang/invoke/MethodType", "java/lang/invoke/CallSite",
    "java/lang/invoke/SerializedLambda", "java/lang/invoke/MethodHandles"
  )

  /** Forbidden members of otherwise allowed classes. */
  private val forbiddenMembers: Seq[(String, Set[String], String)] = Seq(
    ("java/lang/Class", Set("forName", "getMethods", "getMethod", "getDeclaredMethods", "getDeclaredMethod", "getFields",
      "getField", "getDeclaredFields", "getDeclaredField", "getConstructors", "getConstructor", "getDeclaredConstructors",
      "getDeclaredConstructor", "newInstance", "getResource", "getResourceAsStream", "getClassLoader"),
      "introspection, class loading by name or resources "),
    ("java/lang/ClassLoader", Set("*"), "class loading "),
    ("java/lang/System", Set("out", "err", "in", "getenv", "getProperty", "getProperties", "load", "loadLibrary", "exit"),
      "I/O or environment access"),
    ("java/lang/Runtime", Set("*"), "process environment"),
    ("scala/Predef$", Set("println", "print", "printf", "readLine"), "console I/O"),
    ("java/lang/Thread", Set("sleep", "start", "join", "interrupt", "onSpinWait"), "threads and blocking")
  )

  private final case class Finding(cls: String, reference: String, reason: String)

  /** Scans `classDirectory`. As a self-test (`selfTest`), the directory is one that must contain violations (the test
    * program, which starts threads): the scan fails if it finds none, so that a scanner that silently checks nothing
    * is noticed. `exempt` lifts entries of the forbidden list; `extra` adds entries, checked even inside an exempted
    * prefix (the resolution engine may use Reflection's API, not its SPI or internals). `restricted` forbids a prefix
    * except below the listed prefixes (the JavaFX bridge: `javafx/` except javafx.beans, javafx.collections and
    * javafx.util). `allowed` names exact references that are never violations (the JavaFX bridge: the members of the
    * core's internal `Context` that the public inline `Property.batch` compiles into its callers).
    */
  def run(classDirectory: File, reportFile: File, log: Logger, selfTest: Boolean = false,
          subject: String = "scala-ee-http's class files (JVM row)", own: String = "com/anjunar/scalaee/http/", exempt: Set[String] = Set.empty,
          extra: Seq[(String, String)] = Nil, restricted: Seq[(String, Seq[String], String)] = Nil,
          allowed: Set[String] = Set.empty, allowedPrefixes: Seq[String] = Nil, skip: String => Boolean = _ => false): Int = {
    val files =
      if (!classDirectory.isDirectory) Nil
      else {
        val stream = Files.walk(classDirectory.toPath)
        try stream.iterator().asScala.filter(_.toString.endsWith(".class")).map(_.toFile).toList.sortBy(_.getPath)
        finally stream.close()
      }
    if (files.isEmpty) sys.error(s"forbiddenApiCheck: no class files in $classDirectory")
    val findings  = mutable.ArrayBuffer.empty[Finding]
    var refCount  = 0
    var indy      = 0
    val packages  = mutable.TreeMap.empty[String, Int]
    val referenced = mutable.TreeSet.empty[String]
    var skipped = 0
    for (f <- files) {
      val read = ClassFileScan.read(Files.readAllBytes(f.toPath))
      val name = read.className()
      if (skip(name)) skipped += 1 else {
      packages(name.take(name.lastIndexOf('/'))) = packages.getOrElse(name.take(name.lastIndexOf('/')), 0) + 1
      val refs = read.references().asScala.toSeq.distinct
      refCount += refs.size
      indy += read.invokeDynamicCount()
      for (r <- refs) {
        val owner = elementClass(r.takeWhile(_ != '.'))
        if (owner.nonEmpty && !owner.startsWith(own)) referenced += owner.take(math.max(owner.lastIndexOf('/'), 0))
        if (!allowed.contains(r) && !allowedPrefixes.exists(p => elementClass(r.takeWhile(_ != '.')).startsWith(p)) && !elementClass(r.takeWhile(_ != '.')).startsWith(own)) for (reason <- check(r, exempt, extra, restricted)) findings += Finding(name, r, reason)
      }
      for (c <- read.constructs().asScala) findings += Finding(name, c, "monitors and volatile fields: shared code takes no locks (docs/ARCHITECTURE.md 5.1, rule 4; 13)")
      }
    }
    val text = new StringBuilder
    text.append(
      if (selfTest) "Forbidden-API scanner self-test: the conformance program's class files, which must contain violations\n"
      else s"Forbidden-API scan (docs/ARCHITECTURE.md 4.2, 13) of $subject\n"
    )
    if (exempt.nonEmpty) text.append(s"exempt for these class files: ${exempt.toSeq.sorted.mkString(", ")}\n")
    if (extra.nonEmpty) text.append(s"forbidden in addition: ${extra.map(_._1).mkString(", ")}\n")
    restricted.foreach { case (p, ok, _) => text.append(s"forbidden: $p except ${ok.mkString(", ")}\n") }
    if (allowed.nonEmpty) text.append(s"allowed references: ${allowed.toSeq.sorted.mkString(", ")}\n")
    if (allowedPrefixes.nonEmpty) text.append(s"allowed packages: ${allowedPrefixes.mkString(", ")}\n")
    text.append(s"directory: ${classDirectory.getName}; ${files.size - skipped} class files scanned, $skipped class files of platform code skipped, $refCount references checked, $indy invokedynamic constants\n")
    packages.foreach { case (p, n) => text.append(s"  package $p: $n class files\n") }
    text.append(s"packages referenced outside the own package: ${referenced.mkString(", ")}\n")
    findings.foreach(f => text.append(s"VIOLATION: ${f.cls} -> ${f.reference}: ${f.reason}\n"))
    val pass = if (selfTest) findings.nonEmpty else findings.isEmpty
    text.append(s"result: ${if (pass) "PASS" else "FAIL"} (${findings.size} violations${if (selfTest) "; at least one expected" else ""})\n")
    IO.write(reportFile, text.toString)
    text.toString.linesIterator.foreach(l => if (l.startsWith("VIOLATION") && !selfTest) log.error(l) else log.info(l))
    if (!pass) sys.error(s"forbiddenApiCheck failed: ${findings.size} violations; see $reportFile")
    findings.size
  }

  /** The element class of an array class constant (`[Ljava/lang/reflect/Method;` is `java/lang/reflect/Method`), so that
    * a forbidden class that appears only as an array type is found too; other names unchanged.
    */
  private def elementClass(name: String): String = {
    val e = name.dropWhile(_ == '[')
    if (e.length < name.length && e.startsWith("L") && e.endsWith(";")) e.substring(1, e.length - 1) else if (e.length < name.length) "" else name
  }

  private def check(reference: String, exempt: Set[String], extra: Seq[(String, String)],
                    restricted: Seq[(String, Seq[String], String)]): Seq[String] = {
    val raw    = reference.takeWhile(_ != '.')
    val owner  = elementClass(raw)
    val member = if (reference.contains('.')) reference.drop(raw.length + 1) else ""
    val byClass = (forbiddenClasses ++ extra).collect {
      case (p, reason) if !exempt.contains(p) && ((p.endsWith("/") && owner.startsWith(p)) || owner == p || owner.startsWith(p + "$")) => reason
    }
    val io =
      if (owner.startsWith("java/io/") && !allowedJavaIo.contains(owner)) Seq("java.io: I/O") else Nil
    val invoke =
      if (owner.startsWith("java/lang/invoke/") && !allowedInvoke.contains(reference) && !allowedInvoke.contains(owner))
        Seq("java.lang.invoke beyond what the compiler emits for lambdas and string concatenation")
      else if ((owner == "java/lang/invoke/MethodHandles$Lookup" || owner == "java/lang/invoke/MethodHandles") && member.nonEmpty)
        Seq("a method-handle lookup through MethodHandles")
      else Nil
    val byMember = forbiddenMembers.collect {
      case (o, names, reason) if o == owner && member.nonEmpty && (names.contains(member) || names.contains("*")) => reason
    }
    val byRestriction = restricted.collect {
      case (p, ok, reason) if owner.startsWith(p) && !ok.exists(owner.startsWith) => reason
    }
    byClass ++ io ++ invoke ++ byMember ++ byRestriction
  }
}
