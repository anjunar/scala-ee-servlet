package com.anjunar.scalaee.servlet.s0.http

/** The JVM's side of the few platform services the core needs (6.1). */
object Platform:
  val name: String = "jvm"
  private val random = new java.security.SecureRandom()

  /** 9.2: 128 bits from the platform's cryptographic generator. */
  def sessionId(): String =
    val bytes = new Array[Byte](16)
    random.nextBytes(bytes)
    bytes.map(b => f"${b & 0xff}%02x").mkString
