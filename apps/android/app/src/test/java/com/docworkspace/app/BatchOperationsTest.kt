package com.docworkspace.app

import com.docworkspace.app.core.BatchOperations
import org.junit.Assert.assertEquals
import org.junit.Test

class BatchOperationsTest {
    @Test
    fun copyInTheSameFolderGetsADistinctDuplicateName() {
        assertEquals("report copy.pdf", BatchOperations.copyName("report.pdf", "Projects", "Projects"))
        assertEquals("notes copy", BatchOperations.copyName("notes", "", ""))
        assertEquals(".env copy", BatchOperations.copyName(".env", "", ""))
    }

    @Test
    fun copyInAnotherFolderKeepsTheOriginalName() {
        assertEquals("report.pdf", BatchOperations.copyName("report.pdf", "Projects", "Archive"))
        assertEquals("report.pdf", BatchOperations.copyName("report.pdf", "Projects", ""))
    }
    @Test
    fun parentDirIsShareRelativeAndEmptyAtTheRoot() {
        assertEquals("Projects/2026", BatchOperations.parentDir("Projects/2026/report.pdf", "report.pdf"))
        assertEquals("", BatchOperations.parentDir("report.pdf", "report.pdf"))
        assertEquals("", BatchOperations.parentDir("", "report.pdf"))
    }

}
