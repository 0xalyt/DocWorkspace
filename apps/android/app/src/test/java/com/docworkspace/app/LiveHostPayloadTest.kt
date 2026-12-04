package com.docworkspace.app

import com.docworkspace.app.net.ApiJson
import com.docworkspace.app.net.RootsResponse
import com.docworkspace.app.net.TreeResponse
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixtures here are captured verbatim from a running Windows host by
 * `_e2e_host.py` (real TLS 1.3, real pairing token, real indexed folder).
 * They are not hand-written: decoding them proves this client accepts the
 * bytes the host actually sends, which is what used to fail with
 * `Expected BEGIN_OBJECT but was BEGIN_ARRAY`.
 */
class LiveHostPayloadTest {
    private val gson = Gson()

    private fun fixture(name: String): String =
        checkNotNull(LiveHostPayloadTest::class.java.getResourceAsStream("/fixtures/$name")) {
            "missing fixture $name (run _e2e_host.py against a built host)"
        }.bufferedReader().use { it.readText() }

    @Test
    fun liveRootsPayloadParsesAsAnEnvelope() {
        val body = fixture("live_roots.json")
        assertTrue("the host must answer with an object", body.trimStart().startsWith("{"))
        val response = ApiJson.decode("/v1/roots", body, gson, RootsResponse::class.java)
        assertTrue(response.roots.isNotEmpty())
        assertTrue(response.roots.all { it.rootId.isNotBlank() && it.name.isNotBlank() })
        assertTrue(response.roots.all { it.kind == "folder" || it.kind == "file" })
    }

    @Test
    fun liveTreePayloadKeepsRealNamesAndMetadata() {
        val tree = ApiJson.decode("/v1/tree", fixture("live_tree.json"), gson, TreeResponse::class.java)
        assertTrue(tree.rootId.isNotBlank())
        assertTrue(tree.entries.isNotEmpty())
        assertTrue("folders must be distinguishable", tree.entries.any { it.isDir })
        assertTrue("files must carry ids", tree.entries.filterNot { it.isDir }.all { !it.fileId.isNullOrBlank() })
        assertTrue("unicode names survive the trip", tree.entries.any { it.name.contains("Ünïcode") })
        assertTrue("sizes are real", tree.entries.filterNot { it.isDir }.all { it.size > 0 })
        assertFalse("nothing in a healthy tree is missing", tree.entries.any { it.missing })
        assertTrue("only editable formats are marked editable",
            tree.entries.filter { it.name.endsWith(".pdf") }.none { it.editable })
    }
}
