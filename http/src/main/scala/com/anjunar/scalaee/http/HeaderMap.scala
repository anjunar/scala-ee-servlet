package com.anjunar.scalaee.http

import scala.collection.mutable

import com.anjunar.scalaee.http.internal.Ascii

/** Header names to one or more values (docs/ARCHITECTURE.md 5.2): names compare without case, insertion order is kept,
  * and a name is written as it was first given. Values are checked when they are set: a control character other than a
  * tab throws, as the parser refuses it in a request (RFC 9110 5.5), so that response splitting is refused at this one
  * place (14).
  *
  * A map belongs to its exchange and is not thread-safe (5.1, rule 4). Once the response has started, the response's
  * map is frozen and every change throws (5.1, rule 3).
  */
final class HeaderMap:
  /** In insertion order, searched without case. A head has a few dozen names at most (`ServerOptions.MaxHeaders`), and a
    * linear search compares fewer characters than hashing a lowered copy of the name: Scala.js does not cache a
    * string's hash (B-S3, docs/s3/report.md 8.1).
    */
  private val entries          = mutable.ArrayBuffer.empty[HeaderMap.Entry]
  private var values           = 0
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
      if (c < ' ' && c != '\t') || c == '\u007f' then
        throw new IllegalArgumentException(s"illegal character in the value of header '$name'")
      i += 1

  private def find(name: String): HeaderMap.Entry =
    var i = 0
    while i < entries.length do
      val e = entries(i)
      if Ascii.equalsIgnoreCase(e.name, name) then return e
      i += 1
    null

  private def indexOf(name: String): Int =
    var i = 0
    while i < entries.length do
      if Ascii.equalsIgnoreCase(entries(i).name, name) then return i
      i += 1
    -1

  /** The first value. */
  def get(name: String): Option[String] =
    val e = find(name)
    if e == null || e.values.isEmpty then None else Some(e.values(0))

  /** The first value, or `null`: for hot paths inside the core. */
  private[http] def first(name: String): String =
    val e = find(name)
    if e == null || e.values.isEmpty then null else e.values(0)

  /** The values of `name` without a copy, or `null`: for hot paths inside the core, which must not change them. */
  private[http] def valuesOf(name: String): mutable.ArrayBuffer[String] =
    val e = find(name)
    if e == null then null else e.values

  def getAll(name: String): Seq[String] =
    val e = find(name)
    if e == null then Nil else e.values.toSeq

  def contains(name: String): Boolean = find(name) != null

  /** The names, as first given, in insertion order. */
  def names: Seq[String] = entries.iterator.map(_.name).toSeq

  /** Every value with its name, in insertion order, values of one name together. */
  def toSeq: Seq[(String, String)] = entries.iterator.flatMap(e => e.values.iterator.map(e.name -> _)).toSeq

  /** Every value with its name, in the order of `toSeq`, without building it. */
  def foreach(f: (String, String) => Unit): Unit =
    var i = 0
    while i < entries.length do
      val e = entries(i)
      var j = 0
      while j < e.values.length do
        f(e.name, e.values(j))
        j += 1
      i += 1

  /** The number of distinct names. */
  def size: Int        = entries.size
  def isEmpty: Boolean = entries.isEmpty

  /** The number of values of all names together: the header fields of a head. */
  def valueCount: Int = values

  /** Replaces every value of `name`. */
  def put(name: String, value: String): this.type =
    check(name, value)
    val e = find(name)
    if e != null then
      values -= e.values.length - 1
      e.values.clear()
      e.values += value
    else
      entries += HeaderMap.Entry(name, mutable.ArrayBuffer(value))
      values += 1
    this

  /** Adds a value to `name`. */
  def add(name: String, value: String): this.type =
    check(name, value)
    val e = find(name)
    if e != null then e.values += value
    else entries += HeaderMap.Entry(name, mutable.ArrayBuffer(value))
    values += 1
    this

  /** Removes `name` and returns its values. */
  def remove(name: String): Seq[String] =
    checkChange(name)
    val i = indexOf(name)
    if i < 0 then Nil
    else
      val e = entries.remove(i)
      values -= e.values.length
      e.values.toSeq

  def clear(): Unit =
    checkChange("*")
    entries.clear()
    values = 0

  override def toString: String = toSeq.map((n, v) => s"$n: $v").mkString("HeaderMap(", ", ", ")")

object HeaderMap:
  private final case class Entry(name: String, values: mutable.ArrayBuffer[String])

  /** A map with these headers, in this order. */
  def of(headers: (String, String)*): HeaderMap =
    val m = new HeaderMap
    headers.foreach((n, v) => m.add(n, v))
    m
