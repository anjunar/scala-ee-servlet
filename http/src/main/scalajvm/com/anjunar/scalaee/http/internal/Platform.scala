package com.anjunar.scalaee.http.internal

import java.nio.file.Path

import com.anjunar.scalaee.http.ResourceManager
import com.anjunar.scalaee.http.spi.Engine

/** The JVM's side of the few platform services the core needs (docs/ARCHITECTURE.md 6.1). */
object Platform:
  val name: String = "jvm"
  private val random = new java.security.SecureRandom()

  /** From the platform's cryptographic generator (9.2). */
  def randomBytes(n: Int): Array[Byte] =
    val bytes = new Array[Byte](n)
    random.nextBytes(bytes)
    bytes

  def defaultEngine(): Engine = new jvm.JvmEngine

  /** A directory on the file system (5.4), served by `jvm.PathResourceManager`. */
  def directoryResources(root: String): ResourceManager = new jvm.PathResourceManager(Path.of(root).toAbsolutePath.normalize)
