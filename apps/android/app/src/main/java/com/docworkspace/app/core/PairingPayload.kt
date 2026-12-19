package com.docworkspace.app.core

import com.google.gson.JsonParser

/** The machine-readable half of the QR code on the PC screen. */
data class PairingPayload(
    val url: String,
    val routes: List<String>,
    val routeInterfaces: Map<String, String>,
    val code: String,
    val fingerprint: String,
    val hostName: String,
    val hostId: String,
    val relayAddress: String?,
)

object PairingPayloadParser {
    /**
     * Parses the pairing QR strictly enough that a foreign code cannot half-fill
     * the manual form. `url` is kept for older PC builds; newer builds also send
     * `urls`, every interface the PC answers on. Addresses are only routes:
     * security still comes from the pinned certificate fingerprint.
     */
    fun parse(contents: String): PairingPayload? {
        val json = try {
            JsonParser.parseString(contents).asJsonObject
        } catch (_: Exception) {
            return null
        }
        fun text(key: String): String =
            json.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

        val primary = HostAddress.parse(text("url")) ?: return null
        val routes = mutableListOf(primary)
        val urls = json.get("urls")?.takeIf { it.isJsonArray }?.asJsonArray
        if (urls != null) {
            for (element in urls) {
                if (!element.isJsonPrimitive) continue
                val parsed = HostAddress.parse(element.asString) ?: continue
                if (parsed !in routes) routes += parsed
            }
        }
        val code = text("code").filter { it.isDigit() }.take(6)
        if (code.length != 6) return null
        val fingerprint = text("fp")
            .filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            .lowercase()
        if (fingerprint.length != 64) return null

        val routeInterfaces = mutableMapOf<String, String>()
        json.get("route_info")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { element ->
            if (!element.isJsonObject) return@forEach
            val obj = element.asJsonObject
            val route = HostAddress.parse(obj.get("url")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
            val interfaceName = obj.get("interface")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (route != null && interfaceName.isNotBlank()) routeInterfaces[route] = interfaceName
        }

        // Keep the PC's primary LAN route first, then any private overlay,
        // then the remaining LAN/custom addresses. Away from home the first
        // miss therefore leads directly to the route most likely to work,
        // instead of walking every stale interface on the PC.
        val ordered = mutableListOf(primary)
        ordered += routes.drop(1).filter {
            HostAddress.routeKind(it, routeInterfaces[it]) == HostAddress.RouteKind.PRIVATE_OVERLAY
        }
        ordered += routes.drop(1).filter {
            HostAddress.routeKind(it, routeInterfaces[it]) != HostAddress.RouteKind.PRIVATE_OVERLAY
        }
        // The relay hint is transport, never identity: a foreign QR cannot
        // redirect the phone's trust, only offer a path, and the pinned
        // certificate still decides. Validate host:port shape strictly.
        val relay = text("relay").takeIf { it.isNotBlank() }?.let { candidate ->
            val parts = candidate.trim().split(':')
            val port = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size == 2 && parts[0].isNotBlank() && !parts[0].any { it.isWhitespace() } && port in 1..65535) {
                "${parts[0].trim()}:$port"
            } else {
                null
            }
        }
        return PairingPayload(
            url = primary,
            routes = ordered,
            routeInterfaces = routeInterfaces,
            code = code,
            fingerprint = fingerprint,
            hostName = text("host"),
            hostId = text("host_id"),
            relayAddress = relay,
        )
    }
}
