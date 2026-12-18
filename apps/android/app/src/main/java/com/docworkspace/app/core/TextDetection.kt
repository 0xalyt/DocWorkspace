package com.docworkspace.app.core

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Conservative UTF-8 text evidence for files whose extension says nothing.
 * Detection is only used after the verified bytes are already local; it never
 * reinterprets a binary format and never changes the bytes itself.
 */
object TextDetection {
    fun isUtf8Text(bytes: ByteArray): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return false
        }
        return decoded.all { ch ->
            ch == '\n' || ch == '\r' || ch == '\t' ||
                (ch >= ' ' && ch != '\u007f' && !Character.isISOControl(ch))
        }
    }
}
