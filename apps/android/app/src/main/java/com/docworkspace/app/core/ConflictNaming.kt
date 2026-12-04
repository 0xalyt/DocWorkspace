package com.docworkspace.app.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Naming for local conflict copies. The user's original is never overwritten;
 * the copy gets a name that is stable, readable and collision-free.
 */
object ConflictNaming {

    fun timestamp(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date(millis))

    fun copyName(originalName: String, millis: Long, attempt: Int = 0): String {
        val dot = originalName.lastIndexOf('.')
        val stem = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        val suffix = if (attempt == 0) "" else " $attempt"
        return "$stem (local copy ${timestamp(millis)}$suffix)$ext"
    }

    /** Picks the first copy name that does not collide with [existing]. */
    fun uniqueCopyName(originalName: String, millis: Long, existing: Set<String>): String {
        var attempt = 0
        while (attempt < 1000) {
            val candidate = copyName(originalName, millis, attempt)
            if (candidate !in existing) return candidate
            attempt++
        }
        return copyName(originalName, millis, 1000)
    }
}
