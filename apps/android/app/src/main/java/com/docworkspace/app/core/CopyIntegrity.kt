package com.docworkspace.app.core

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Streaming byte-copy helpers for user-visible file export. */
object CopyIntegrity {
    data class Result(val bytes: Long, val sha256: String)

    fun copyAndHash(input: InputStream, output: OutputStream): Result {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            total += read
        }
        output.flush()
        return Result(total, digest.digest().joinToString("") { "%02x".format(it) })
    }

    fun hash(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
