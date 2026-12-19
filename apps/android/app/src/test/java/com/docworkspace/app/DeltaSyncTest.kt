package com.docworkspace.app

import com.docworkspace.app.core.DeltaSync
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeltaSyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun bytes(seed: Int, len: Int): ByteArray =
        ByteArray(len) { i -> (seed + i / 4096).toByte() }

    @Test
    fun crc32MatchesHostReferenceValues() {
        // The same vectors the Rust side asserts — the two implementations
        // must agree bit-for-bit or no block ever matches.
        assertEquals("cbf43926", DeltaSync.crc32Hex("123456789".toByteArray(), 0, 9))
        assertEquals("e8b7be43", DeltaSync.crc32Hex("a".toByteArray(), 0, 1))
    }

    @Test
    fun checksumsCoverEveryBlockIncludingTheTail() {
        val file = folder.newFile("copy.bin")
        file.writeBytes(bytes(3, DeltaSync.BLOCK_SIZE * 2 + 100))
        val sums = DeltaSync.checksums(file, file.length())
        assertEquals(3, sums.size)
    }

    @Test
    fun reconstructReproducesTheNewRevision() {
        val client = folder.newFile("client.bin")
        val original = bytes(7, DeltaSync.BLOCK_SIZE * 3)
        client.writeBytes(original)
        // In-place edit inside block 1 plus an append: the realistic mix.
        val updated = original.copyOf()
        updated[DeltaSync.BLOCK_SIZE + 17] = (updated[DeltaSync.BLOCK_SIZE + 17] + 1).toByte()
        val appended = updated + bytes(99, 500)
        val ops = mutableListOf<DeltaSync.Op>()
        repeat(3) { index ->
            if (index == 1) {
                ops.add(DeltaSync.Op.Data(appended.copyOfRange(index * DeltaSync.BLOCK_SIZE, (index + 1) * DeltaSync.BLOCK_SIZE)))
            } else {
                ops.add(DeltaSync.Op.Copy(index))
            }
        }
        ops.add(DeltaSync.Op.Data(appended.copyOfRange(3 * DeltaSync.BLOCK_SIZE, appended.size)))
        val out = folder.newFile("out.bin")
        val written = DeltaSync.reconstruct(client, original.size.toLong(), ops, out)
        assertEquals(appended.size.toLong(), written)
        assertArrayEquals(appended, out.readBytes())
    }

    @Test
    fun copyOpsAtTheWrongPositionAreRefused() {
        val client = folder.newFile("client.bin")
        client.writeBytes(bytes(5, DeltaSync.BLOCK_SIZE * 2))
        val out = folder.newFile("out.bin")
        // Copy of block 1 in position 0 must not silently produce wrong bytes.
        val result = DeltaSync.reconstruct(
            client, client.length(),
            listOf(DeltaSync.Op.Copy(1), DeltaSync.Op.Copy(1)),
            out,
        )
        assertNull(result)
    }

    @Test
    fun copyBeyondTheEndOfTheCopyIsRefused() {
        val client = folder.newFile("client.bin")
        client.writeBytes(bytes(5, DeltaSync.BLOCK_SIZE))
        val out = folder.newFile("out.bin")
        val result = DeltaSync.reconstruct(
            client, client.length(),
            listOf(DeltaSync.Op.Copy(0), DeltaSync.Op.Copy(1)),
            out,
        )
        assertNull(result)
    }

    @Test
    fun oversizedLiteralBlocksAreRefused() {
        val client = folder.newFile("client.bin")
        client.writeBytes(bytes(5, 100))
        val out = folder.newFile("out.bin")
        val result = DeltaSync.reconstruct(
            client, client.length(),
            listOf(DeltaSync.Op.Data(ByteArray(DeltaSync.BLOCK_SIZE + 1))),
            out,
        )
        assertNull(result)
    }

    @Test
    fun emptyCopyYieldsNoChecksums() {
        val file = folder.newFile("empty.bin")
        assertTrue(DeltaSync.checksums(file, 0).isEmpty())
    }
}
