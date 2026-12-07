package com.anjunar.scalaee.servlet.cditests

import scala.collection.mutable

import com.anjunar.scalaee.annotation.PreDestroy
import com.anjunar.scalaee.cdi.context.RequestScoped

/** What happens, in order. Node.js has one thread: no locks. */
object Log:
  private val lines = mutable.ArrayBuffer.empty[String]
  def add(line: String): Unit = lines += line
  def take(): Seq[String] =
    val r = lines.toSeq
    lines.clear()
    r

object Serial:
  private var n = 0
  def next(): Int =
    n += 1
    n

/** A request-scoped bean behind its trait: the client proxy looks the instance up in the active request context. */
trait RequestInfo:
  def id: Int
  def tag: String
  def tag_=(value: String): Unit

@RequestScoped class RequestInfoBean extends RequestInfo:
  private val serial  = Serial.next()
  private var current = ""
  def id: Int                    = serial
  def tag: String                = current
  def tag_=(value: String): Unit = current = value
  @PreDestroy def destroyed(): Unit = Log.add(s"request bean $serial destroyed (tag '$current')")
