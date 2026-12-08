package com.docworkspace.app.core

/**
 * Parsing for the address the phone uses to reach its PC.
 *
 * The address is only a route: identity is the host id plus the pinned
 * certificate, so this must never invent a route that cannot be pinned. Every
 * request is TLS with a certificate check, which is why plain http is refused
 * rather than silently upgraded.
 */
object HostAddress {
    const val DEFAULT_PORT = 47821

    /**
     * `pc`, `pc:47821`, `https://pc:47821` and a trailing slash all become
     * `https://pc:port`. Returns null for anything that is not a plain
     * host[:port] — paths, credentials, whitespace, ports outside 1..65535.
     */
    fun parse(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        if (text.startsWith("http://", ignoreCase = true)) return null
        if (text.startsWith("https://", ignoreCase = true)) text = text.substring(8)
        text = text.trimEnd('/')
        if (text.isEmpty() || text.contains('/') || text.contains('@')) return null
        val colon = text.lastIndexOf(':')
        val host = if (colon > 0) text.substring(0, colon) else text
        val portText = if (colon > 0) text.substring(colon + 1) else DEFAULT_PORT.toString()
        if (host.isEmpty()) return null
        if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return "https://$host:$port"
    }
}
