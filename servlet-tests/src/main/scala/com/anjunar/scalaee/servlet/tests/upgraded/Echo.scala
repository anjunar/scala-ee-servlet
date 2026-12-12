package com.anjunar.scalaee.servlet.tests.upgraded

import java.nio.charset.StandardCharsets.UTF_8

import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.http.*

import com.anjunar.scalaee.servlet.tests.Program.say

/** The handler of an upgraded connection (Spec 2.3.3.5, docs/ARCHITECTURE.md 10.5): echoes what the client sends in
  * upper case and closes when the client ends. Described by Reflection, so that `upgrade` can create it.
  */
@reflect
final class Echo extends HttpUpgradeHandler:
  def init(connection: WebConnection): Unit =
    say("echo: init")
    val in  = connection.inputStream
    val out = connection.outputStream
    in.setReadListener(new ReadListener:
      def onDataAvailable(): Unit =
        val buf = new Array[Byte](64)
        while in.isReady && !in.isFinished do
          val n = in.read(buf, 0, buf.length)
          if n > 0 then
            val text = new String(buf, 0, n, UTF_8)
            say(s"echo: read '$text'")
            out.write(text.toUpperCase.getBytes(UTF_8))
      def onAllDataRead(): Unit = say("echo: onAllDataRead")
      override def onError(t: Throwable): Unit = say(s"echo: onError ${t.getMessage}")
    )
  def destroy(): Unit = say("echo: destroy")

/** Reads nothing until it is told to, then everything. */
@reflect
final class Slow extends HttpUpgradeHandler:
  def init(connection: WebConnection): Unit =
    val in = connection.inputStream
    in.setReadListener(new ReadListener:
      def onDataAvailable(): Unit = Slow.read = () =>
        var n = 0
        val b = new Array[Byte](1000)
        while in.isReady && !in.isFinished do n += in.read(b, 0, b.length)
        say(s"slow: read $n bytes")
      def onAllDataRead(): Unit = ()
      override def onError(t: Throwable): Unit = ()
    )
  def destroy(): Unit = ()

object Slow:
  var read: () => Unit = () => ()

/** No public no-argument constructor: `upgrade` throws `ServletException`. */
@reflect
final class Unmakeable(val x: Int) extends HttpUpgradeHandler:
  def init(connection: WebConnection): Unit = ()
  def destroy(): Unit                       = ()
