package com.docworkspace.app

import com.docworkspace.app.core.PendingCreate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingCreateTest {
    @Test
    fun pendingCreateDestinationUsesOwningShareNotVisibleShare() {
        val destination = PendingCreate.destination(
            rootNamesById = mapOf(
                "watch" to "Watch share",
                "office" to "Office search",
            ),
            rootId = "watch",
            dirPath = "docs",
            fileName = "same-share.bin",
        )
        assertEquals("Watch share / docs / same-share.bin", destination)
    }

    @Test
    fun pendingCreateBelongsOnlyInItsExactDestinationFolder() {
        assertTrue(PendingCreate.belongsIn("watch", "docs", "watch", "docs"))
        assertFalse(PendingCreate.belongsIn("watch", "docs", "office", "docs"))
        assertFalse(PendingCreate.belongsIn("watch", "docs", "watch", ""))
    }

    @Test
    fun pendingCreateDestinationIsHonestWhenRootMetadataIsMissing() {
        assertEquals(
            "Unknown share / new.txt",
            PendingCreate.destination(emptyMap(), "gone", "", "new.txt"),
        )
    }
}
