package com.docworkspace.app.data

import java.io.File

/** Reads the frozen bytes behind one outbox row without guessing their encoding. */
object OutboxPayload {
    /** Validates and returns the frozen binary backing file without loading it. */
    fun backingFileFor(op: OutboxEntity): File {
        val file = File(op.payloadPath)
        if (!file.isFile) {
            throw IllegalStateException("the saved copy of ${op.fileName} is missing from this phone")
        }
        if (file.length() != op.payloadBytes) {
            throw IllegalStateException("the saved copy of ${op.fileName} changed before it reached the PC")
        }
        return file
    }

    fun bytesFor(op: OutboxEntity): ByteArray {
        if (op.payloadPath.isBlank()) return op.content.toByteArray(Charsets.UTF_8)
        return backingFileFor(op).readBytes()
    }

    fun deleteFor(op: OutboxEntity) {
        if (op.payloadPath.isNotBlank()) File(op.payloadPath).delete()
    }
}
