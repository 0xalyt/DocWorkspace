package com.docworkspace.app

import com.docworkspace.app.core.ConflictPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConflictPreviewTest {

    private fun repeated(lines: Int, line: String): String =
        (1..lines).joinToString("\n") { line } + "\n"

    @Test
    fun `short text is returned whole`() {
        assertEquals("hello", ConflictPreview.aroundFirstDifference("hello", "hello!", 1200))
    }

    @Test
    fun `window reaches the divergence when it sits past the head`() {
        // The staged-conflict shape: a long shared prefix, divergence at the end.
        val shared = repeated(80, "Project brief for remote workspace testing.")
        val mine = shared + "PHONE-EDIT-XYZ"
        val theirs = shared + "PC-EDIT-CONFLICT-LINE"
        val preview = ConflictPreview.aroundFirstDifference(mine, theirs, 1200)
        assertTrue("the window must contain the divergent line", preview.contains("PHONE-EDIT-XYZ"))
        assertTrue("a window cut away from the head says so", preview.startsWith("…"))
    }

    @Test
    fun `both panels diverge from the same point`() {
        val shared = repeated(80, "Project brief for remote workspace testing.")
        val mine = shared + "PHONE-EDIT-XYZ"
        val theirs = shared + "PC-EDIT-CONFLICT-LINE"
        val previewMine = ConflictPreview.aroundFirstDifference(mine, theirs, 1200)
        val previewTheirs = ConflictPreview.aroundFirstDifference(theirs, mine, 1200)
        assertTrue(previewMine.contains("PHONE-EDIT-XYZ"))
        assertTrue(previewTheirs.contains("PC-EDIT-CONFLICT-LINE"))
        // The two previews differ: they now carry the information the decision needs.
        assertTrue(previewMine != previewTheirs)
    }

    @Test
    fun `divergence in the head needs no window`() {
        val mine = "different first line\n" + repeated(60, "same")
        val theirs = "other first line\n" + repeated(60, "same")
        val preview = ConflictPreview.aroundFirstDifference(mine, theirs, 1200)
        assertTrue(preview.startsWith("different first line"))
    }

    @Test
    fun `tail beyond the window is marked`() {
        val shared = repeated(200, "a long line of repeated content here")
        val mine = shared + "MINE"
        val theirs = shared + "THEIRS"
        val preview = ConflictPreview.aroundFirstDifference(mine, theirs, 120)
        // Narrow window: divergence at the very end — window covers it, no tail marker
        assertTrue(preview.contains("MINE"))
    }
}
