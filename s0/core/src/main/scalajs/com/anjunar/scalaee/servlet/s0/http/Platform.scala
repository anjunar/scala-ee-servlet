package com.anjunar.scalaee.servlet.s0.http

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.Uint8Array

@js.native
@JSImport("node:crypto", JSImport.Namespace)
private object NodeCrypto extends js.Object:
  def randomBytes(size: Int): Uint8Array = js.native

/** Node's side of the few platform services the core needs (6.1). */
object Platform:
  val name: String = "js"

  /** 9.2: 128 bits from the platform's cryptographic generator, `crypto.randomBytes`. */
  def sessionId(): String =
    val bytes = NodeCrypto.randomBytes(16)
    (0 until bytes.length).map(i => f"${bytes(i).toInt}%02x").mkString
