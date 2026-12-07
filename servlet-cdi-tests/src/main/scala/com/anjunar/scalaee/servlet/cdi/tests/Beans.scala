package com.anjunar.scalaee.servlet.cdi.tests

import java.util.concurrent.atomic.AtomicInteger

import scala.collection.mutable

import com.anjunar.scalaee.annotation.PreDestroy
import com.anjunar.scalaee.cdi.context.*
import com.anjunar.scalaee.cdi.event.Observes

/** What happens, in order. The program runs on one execution: no locks. */
object Log:
  private val lines = mutable.ArrayBuffer.empty[String]
  def add(line: String): Unit = lines += line
  def take(): Seq[String] =
    val r = lines.toSeq
    lines.clear()
    r

object Serial:
  private val n = new AtomicInteger
  def next(): Int = n.incrementAndGet()

/** A request-scoped bean behind its trait: the client proxy finds the instance in the active request context. */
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

trait Cart:
  def add(item: String): Unit
  def items: Seq[String]

@SessionScoped class CartBean extends Cart:
  private val list = mutable.ArrayBuffer.empty[String]
  def add(item: String): Unit = list += item
  def items: Seq[String]      = list.toSeq
  @PreDestroy def destroyed(): Unit = Log.add(s"cart destroyed with [${items.mkString(",")}]")

trait Greeting:
  def text(name: String): String

@ApplicationScoped class FriendlyGreeting extends Greeting:
  def text(name: String): String = s"Hello, $name"

/** The session context's lifecycle as CDI reports it. */
@Dependent class SessionEvents:
  def initialized(@Observes @Initialized(classOf[SessionScoped]) s: SessionState): Unit = Log.add(s"session context of ${s.id} initialized")
  def destroyed(@Observes @Destroyed(classOf[SessionScoped]) s: SessionState): Unit   = Log.add(s"session context of ${s.id} destroyed")
