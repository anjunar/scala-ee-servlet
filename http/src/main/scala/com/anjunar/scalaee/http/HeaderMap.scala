package com.anjunar.scalaee.http

import scala.collection.mutable

import com.anjunar.scalaee.http.internal.Ascii

/** Header names to one or more values (docs/ARCHITECTURE.md 5.2): names compare without case, insertion order is kept,
  * and a name is written as it was first given. Values are checked when they are set: a carriage return, a line feed or
  * a NUL throws, so that response splitting is refused at this one place (14).
  *
  * A map belongs to its exchange and is not thread-safe (5.1, rule 4). Once the response has started, the response's
  * map is frozen and every change throws (5.1, rule 3).
  */
final class HeaderMap:
  private val entries          = mutable.LinkedHashMap.empty[String, HeaderMap.Entry]
  private var frozenBy: String = null

  private[http] def freeze(reason: String): Unit = frozenBy = reason

  /** Whether the map can no longer change: the response it belongs to has started. */
  def isFrozen: Boolean = frozenBy != null

  private def checkChange(name: String): Unit =
    if frozenBy != null then throw new IllegalStateException(s"header '$name' changed after $frozenBy")

  private def check(name: String, value: String): Unit =
    checkChange(name)
    if !Ascii.isToken(name) then throw new IllegalArgumentException(s"illegal header name '$name'")
    var i = 0
    while i < value.length do
      val c = value.charAt(i)
      if c == '\r' || c == '\n' || c == '\u0000' then
        throw new IllegalArgumentException(s"illegal character in the value of header '$name'")
      i += 1

  /** The first value. */
  def get(name: String): Option[String] =
    entries.get(Ascii.lower(name)) match
      case Some(e) => e.values.headOption
      case None    => None

  /** The first value, or `null`: for hot paths inside the core. */
  private[http] def first(name: String): String =
    entries.get(Ascii.lower(name)) match
      case Some(e) if e.values.nonEmpty => e.values(0)
      case _                            => null

  def getAll(name: String): Seq[String] =
    entries.get(Ascii.lower(name)) match
      case Some(e) => e.values.toSeq
      case None    => Nil

  def contains(name: String): Boolean = entries.contains(Ascii.lower(name))

  /** The names, as first given, in insertion order. */
  def names: Seq[String] = entries.valuesIterator.map(_.name).toSeq

  /** Every value with its name, in insertion order, values of one name together. */
  def toSeq: Seq[(String, String)] = entries.valuesIterator.flatMap(e => e.values.iterator.map(e.name -> _)).toSeq

  /** The number of distinct names. */
  def size: Int        = entries.size
  def isEmpty: Boolean = entries.isEmpty

  /** Replaces every value of `name`. */
  def put(name: String, value: String): this.type =
    check(name, value)
    val key = Ascii.lower(name)
    entries.get(key) match
      case Some(e) =>
        e.values.clear()
        e.values += value
      case None => entries.update(key, HeaderMap.Entry(name, mutable.ArrayBuffer(value)))
    this

  /** Adds a value to `name`. */
  def add(name: String, value: String): this.type =
    check(name, value)
    val key = Ascii.lower(name)
    entries.get(key) match
      case Some(e) => e.values += value
      case None    => entries.update(key, HeaderMap.Entry(name, mutable.ArrayBuffer(value)))
    this

  /** Removes `name` and returns its values. */
  def remove(name: String): Seq[String] =
    checkChange(name)
    entries.remove(Ascii.lower(name)).fold(Nil)(_.values.toSeq)

  def clear(): Unit =
    checkChange("*")
    entries.clear()

  override def toString: String = toSeq.map((n, v) => s"$n: $v").mkString("HeaderMap(", ", ", ")")

object HeaderMap:
  private final case class Entry(name: String, values: mutable.ArrayBuffer[String])

  /** A map with these headers, in this order. */
  def of(headers: (String, String)*): HeaderMap =
    val m = new HeaderMap
    headers.foreach((n, v) => m.add(n, v))
    m
