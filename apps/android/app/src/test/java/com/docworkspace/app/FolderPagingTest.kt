package com.docworkspace.app

import com.docworkspace.app.core.FolderPaging
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPagingTest {
    @Test
    fun default_name_listing_can_stay_lazy() {
        assertFalse(FolderPaging.requiresCompleteListing("", "all", "name", shareSearchActive = false))
        assertFalse(FolderPaging.requiresCompleteListing("   ", "all", "name", shareSearchActive = false))
    }

    @Test
    fun active_share_search_does_not_need_folder_pages() {
        assertFalse(FolderPaging.requiresCompleteListing("invoice", "pdf", "recent", shareSearchActive = true))
    }

    @Test
    fun filters_and_client_orderings_require_complete_listing() {
        assertTrue(FolderPaging.requiresCompleteListing("invoice", "all", "name", shareSearchActive = false))
        assertTrue(FolderPaging.requiresCompleteListing("", "pdf", "name", shareSearchActive = false))
        assertTrue(FolderPaging.requiresCompleteListing("", "all", "recent", shareSearchActive = false))
        assertTrue(FolderPaging.requiresCompleteListing("", "all", "size", shareSearchActive = false))
    }
}
