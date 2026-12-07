package com.anjunar.scalaee.servlet.cdi.broken

import com.anjunar.scalaee.servlet.annotation.WebServlet
import com.anjunar.scalaee.servlet.http.HttpServlet

// A deployment that is wrong on purpose (docs/ARCHITECTURE.md 12.2, 18.2 S5): `cdiValidate` fails the build with
// W101, two servlets mapped to one pattern, and W104, a servlet whose dependency no bean satisfies.

@WebServlet("/same") class First extends HttpServlet

@WebServlet("/same") class Second extends HttpServlet

trait Missing

@WebServlet("/needs") class Needs(missing: Missing) extends HttpServlet
