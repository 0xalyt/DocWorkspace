package com.docworkspace.app.core

import java.util.Locale

/** Locale-aware grouping for user-facing inventory counts. */
object CountFormat {
    fun grouped(value: Long): String = String.format(Locale.getDefault(), "%,d", value)
}
