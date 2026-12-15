package com.docworkspace.app

import com.docworkspace.app.core.ImportPlan
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportPlanTest {
    @Test
    fun rejectsInvalidWindowsNamesBeforeTheyAreQueued() {
        assertNotNull(ImportPlan.problemFor("bad/name.png", 12))
        assertNotNull(ImportPlan.problemFor("CON.txt", 12))
        assertNull(ImportPlan.problemFor("photo 2026-12-15.png", 12))
    }

    @Test
    fun rejectsFilesAboveTheSingleRequestImportCap() {
        assertNotNull(ImportPlan.problemFor("video.mov", ImportPlan.MAX_IMPORT_BYTES + 1))
        assertNull(ImportPlan.problemFor("video.mov", ImportPlan.MAX_IMPORT_BYTES))
    }

    @Test
    fun detectsBatchDuplicatesTheWayWindowsWould() {
        assertEquals(
            setOf("photo.png"),
            ImportPlan.duplicateNames(listOf("Photo.png", "notes.txt", "photo.PNG")),
        )
    }
}
