package com.anjunar.scalaee.servlet.tests.streaming

import com.anjunar.scalaee.servlet.annotation.*
import com.anjunar.scalaee.servlet.http.*

/** Needs contract A (docs/ARCHITECTURE.md 7.3): reads its body as it arrives. */
@WebServlet("/stream") @Streaming
final class Upload extends HttpServlet:
  override protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit =
    val in    = request.inputStream
    val chunk = new Array[Byte](4)
    var parts = 0
    var total = 0
    var n     = in.read(chunk)
    while n >= 0 do
      parts += 1
      total += n
      n = in.read(chunk)
    response.writer.write(s"buffered ${request.isBodyBuffered}; $total bytes in $parts reads")
