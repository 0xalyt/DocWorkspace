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
        assertEquals("Photos.2024 copy", BatchOperations.copyName("Photos.2024", "", "", isDir = true))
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

    @Test
    fun folderSelfAndDescendantsAreRecognizedWithoutStringPrefixMistakes() {
        assertEquals(true, BatchOperations.sameOrInside("Photos", "Photos"))
        assertEquals(true, BatchOperations.sameOrInside("Photos/2026", "Photos"))
        assertEquals(false, BatchOperations.sameOrInside("Photos-archive", "Photos"))
        assertEquals(false, BatchOperations.sameOrInside("Photos", "Photos/2026"))
        assertEquals(false, BatchOperations.sameOrInside("Photos", ""))
    }

    @Test
    fun selectionNounStaysPlainForDocumentsFoldersAndMixedItems() {
        assertEquals("document", BatchOperations.selectionNoun(1, 0))
        assertEquals("documents", BatchOperations.selectionNoun(2, 0))
        assertEquals("folder", BatchOperations.selectionNoun(0, 1))
        assertEquals("folders", BatchOperations.selectionNoun(0, 2))
        assertEquals("items", BatchOperations.selectionNoun(1, 1))
    }

}
