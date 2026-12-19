package com.docworkspace.app.core

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * Fixed-block binary delta reconstruction, the mirror image of the host's
 * planner. Positional block comparison means an insertion near the start
 * shifts everything into a mismatch and the host honestly answers "full"
 * instead — this is a transport optimization, never correctness. Correctness
 * is the SHA-256 verified by the caller before anything is promoted, and any
 * inconsistency here is a soft failure that falls back to a whole download.
 */
object DeltaSync {
    const val BLOCK_SIZE = 64 * 1024
    const val MAX_BYTES = 512L * 1024 * 1024
    /** Below this, one ordinary round trip is cheaper than the checksum exchange. */
    const val MIN_BYTES = 256L * 1024

    fun crc32Hex(bytes: ByteArray, offset: Int, length: Int): String {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value.toString(16).padStart(8, '0')
    }

    /** One lower-case hex CRC-32 per 64 KiB block of [file], read streaming. */
    fun checksums(file: File, size: Long): List<String> {
        val out = ArrayList<String>()
        val buffer = ByteArray(BLOCK_SIZE)
        file.inputStream().buffered().use { input ->
            var remaining = size
            while (remaining > 0) {
                val want = minOf(BLOCK_SIZE.toLong(), remaining).toInt()
                var read = 0
                while (read < want) {
                    val n = input.read(buffer, read, want - read)
                    if (n < 0) break
                    read += n
                }
                if (read == 0) break
                out.add(crc32Hex(buffer, 0, read))
                remaining -= read
            }
        }
        return out
    }

    sealed class Op {
        data class Copy(val block: Int) : Op()
        data class Data(val bytes: ByteArray) : Op()
    }

    /**
     * Rebuilds the new revision into [out] from the copy the phone already
     * holds. Returns the bytes written, or null when the ops cannot be
     * satisfied from the local copy — the caller then downloads whole.
     * Everything here is untrusted input and treated that way.
     */
    fun reconstruct(clientFile: File, clientSize: Long, ops: List<Op>, out: File): Long? {
        if (!clientFile.exists()) return null
        var written = 0L
        try {
            RandomAccessFile(clientFile, "r").use { source ->
                out.parentFile?.mkdirs()
                java.io.FileOutputStream(out).use { sink ->
                    val buffer = ByteArray(BLOCK_SIZE)
                    ops.forEachIndexed { index, op ->
                        when (op) {
                            is Op.Copy -> {
                                if (op.block != index) return null
                                val offset = op.block.toLong() * BLOCK_SIZE
                                // A copy op for a position the copy does not
                                // reach is never legitimate input.
                                if (offset < 0 || offset >= clientSize) return null
                                source.seek(offset)
                                val available = clientSize - offset
                                if (available < 0) return null
                                val want = minOf(BLOCK_SIZE.toLong(), available).toInt()
                                var read = 0
                                while (read < want) {
                                    val n = source.read(buffer, read, want - read)
                                    if (n < 0) break
                                    read += n
                                }
                                if (read == 0 && want > 0) return null
                                sink.write(buffer, 0, read)
                                written += read
                            }
                            is Op.Data -> {
                                if (op.bytes.size > BLOCK_SIZE) return null
                                sink.write(op.bytes)
                                written += op.bytes.size
                            }
                        }
                    }
                    sink.flush()
                    sink.fd.sync()
                }
            }
            return written
        } catch (_: Exception) {
            return null
        }
    }
}
