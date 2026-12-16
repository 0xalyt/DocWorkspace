package com.docworkspace.app.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Small local diagnostic event log. It is not telemetry: bytes stay inside the
 * app's private storage until the person explicitly exports and shares a report.
 */
object DiagnosticsLog {
    const val CURRENT_LOG = "docworkspace-diagnostics.jsonl"
    const val MAX_LOG_BYTES = 192 * 1024L
    const val ROTATED_LOGS = 3
    const val EXPORT_EVENT_LIMIT = 300

    data class Event(
        val ts: Long,
        val level: String,
        val category: String,
        val message: String,
    )

    private val tokenRegex = Regex("(?i)(bearer\\s+|token[=:]\\s*)[A-Za-z0-9._~+/=-]{8,}")
    private val windowsPathRegex = Regex("(?i)\\b(?:[a-z]:[\\\\/]|\\\\\\\\)[^\\n\\r\\t\"'<>|]*")
    private val unixPathRegex = Regex("(^|[\\s(\\[])/[^\\n\\r\\t\"'<>|]*")

    /** Conservative redaction: losing nearby prose is better than exposing a path. */
    fun redact(text: String): String {
        val withoutTokens = tokenRegex.replace(text, "$1[redacted-token]")
        val withoutWindows = windowsPathRegex.replace(withoutTokens, "[redacted-path]")
        return unixPathRegex.replace(withoutWindows, "$1[redacted-path]")
    }

    private fun rotated(dir: File, generation: Int) = File(dir, "$CURRENT_LOG.$generation")

    @Synchronized
    fun append(
        dir: File,
        category: String,
        message: String,
        now: Long = System.currentTimeMillis(),
        level: String = "info",
    ) {
        dir.mkdirs()
        val boundedMessage = if (message.length > 16_000) message.take(16_000) + "…[truncated]" else message
        val safeMessage = redact(boundedMessage)
        val event = JsonObject().apply {
            addProperty("ts", now)
            addProperty("level", level)
            addProperty("category", category)
            addProperty("message", safeMessage)
        }
        val line = event.toString() + "\n"
        val bytes = line.toByteArray(Charsets.UTF_8)
        val current = File(dir, CURRENT_LOG)
        val currentLength = if (current.isFile) current.length() else 0L
        if (currentLength > 0 && currentLength + bytes.size > MAX_LOG_BYTES) {
            rotated(dir, ROTATED_LOGS).delete()
            for (generation in ROTATED_LOGS - 1 downTo 1) {
                val from = rotated(dir, generation)
                if (from.isFile) from.renameTo(rotated(dir, generation + 1))
            }
            if (!current.renameTo(rotated(dir, 1))) {
                // Never let a failed rotation turn a bounded log into an unbounded one.
                current.delete()
            }
        }
        current.appendBytes(bytes)
    }

    fun readRecent(dir: File, limit: Int = EXPORT_EVENT_LIMIT): List<Event> {
        val files = (ROTATED_LOGS downTo 1).map { rotated(dir, it) } + File(dir, CURRENT_LOG)
        val events = mutableListOf<Event>()
        for (file in files) {
            if (!file.isFile) continue
            file.readLines().forEach { line ->
                runCatching {
                    val obj = JsonParser.parseString(line).asJsonObject
                    events += Event(
                        ts = obj.get("ts")?.asLong ?: 0,
                        level = obj.get("level")?.asString ?: "info",
                        category = obj.get("category")?.asString ?: "event",
                        message = obj.get("message")?.asString ?: "",
                    )
                }
            }
        }
        return if (events.size > limit) events.takeLast(limit) else events
    }
}
