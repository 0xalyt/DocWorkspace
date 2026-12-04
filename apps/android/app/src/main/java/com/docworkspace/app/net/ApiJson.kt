package com.docworkspace.app.net

import com.google.gson.Gson

/**
 * Thrown when the PC answered successfully but the body is not the shape this
 * app expects. Kept distinct from transport errors: the network worked, the
 * contract did not.
 */
class ApiContractException(
    val path: String,
    val found: String,
    cause: Throwable? = null,
) : Exception("$path answered with $found", cause)

/**
 * One place where a response body becomes an object. Every call site goes
 * through here so a bare array, an HTML error page or an empty body can never
 * be mistaken for a successful reply.
 */
object ApiJson {
    fun <T> decode(path: String, body: String, gson: Gson, type: Class<T>): T {
        val trimmed = body.trimStart()
        if (trimmed.isEmpty()) throw ApiContractException(path, "an empty reply")
        // Check the root token before parsing: this is the exact failure the
        // old client hid behind "Cannot reach the PC", and naming it properly
        // is what makes the error truthful.
        if (trimmed.startsWith("[")) {
            throw ApiContractException(path, "a list where a single JSON object was expected")
        }
        if (trimmed.startsWith("<")) throw ApiContractException(path, "a web page instead of JSON")
        val value: T? = try {
            gson.fromJson(body, type)
        } catch (error: Exception) {
            throw ApiContractException(path, "malformed JSON", error)
        }
        if (value == null) throw ApiContractException(path, "null")
        return value
    }
}
