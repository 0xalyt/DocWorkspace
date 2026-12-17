package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.LocalCommitTracker
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Durability rules for the editor journal used when the process dies mid-edit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashSafeDraftTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore
    private lateinit var repo: Repository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        files = FileStore(context)
        repo = Repository(context, db, files, SecureStore(context))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun id() = UUID.randomUUID().toString()

    private fun cacheEntry(fileId: String, rev: Long): CacheEntry {
        val local = File(files.cacheDir, "$fileId.md")
        local.writeText("host copy")
        return CacheEntry(
            fileId = fileId,
            hostId = "host",
            rootId = "root",
            relPath = "$fileId.md",
            name = "$fileId.md",
            size = local.length(),
            rev = rev,
            contentHash = "hash",
            localPath = local.absolutePath,
            cachedAt = 1,
            lastAccess = 1,
            pinned = false,
            pinReason = null,
            acknowledged = false,
        )
    }

    @Test
    fun atomicJournalWriteLeavesOnlyTheCompleteDocument() {
        val fileId = id()
        val journal = files.journalFile(fileId)
        val exact = "first line\nunicode — \nlast line"

        files.writeAtomicSynced(journal, exact)

        assertEquals(exact, journal.readText())
        assertFalse(File(files.journalDir, ".${journal.name}.write").exists())
    }

    @Test
    fun aSecondAtomicWriteReplacesTheWholeJournal() {
        val fileId = id()
        val journal = files.journalFile(fileId)
        files.writeAtomicSynced(journal, "old complete text")

        files.writeAtomicSynced(journal, "new")

        assertEquals("new", journal.readText())
    }

    @Test
    fun orphanRecoveryUsesTheBaseRevisionBesideTheJournal() = runBlocking {
        val fileId = id()
        db.cacheDao().upsert(cacheEntry(fileId, rev = 9))
        files.writeAtomicSynced(files.journalMetaFile(fileId), "4")
        files.writeAtomicSynced(files.journalFile(fileId), "recovered words")

        assertEquals(1, repo.recoverOrphanDrafts())

        val draft = db.draftDao().find(fileId)
        assertEquals(4L, draft?.baseRev)
        assertEquals("recovered words", draft?.content)
    }

    @Test
    fun anEmptyDocumentDraftIsRecoveredWhenItsMetadataExists() = runBlocking {
        val fileId = id()
        db.cacheDao().upsert(cacheEntry(fileId, rev = 7))
        files.writeAtomicSynced(files.journalMetaFile(fileId), "7")
        files.writeAtomicSynced(files.journalFile(fileId), "")

        assertEquals(1, repo.recoverOrphanDrafts())

        val draft = db.draftDao().find(fileId)
        assertEquals("", draft?.content)
        assertEquals(7L, draft?.baseRev)
    }

    @Test
    fun aStaleDraftWriteCannotOverwriteTheNewerJournal() = runBlocking {
        val fileId = id()
        repo.saveDraft(fileId, 3, "newest words", version = 20)

        val staleWrote = repo.saveDraft(fileId, 3, "old words", version = 19)

        assertFalse(staleWrote)
        assertEquals("newest words", files.journalFile(fileId).readText())
        assertEquals("newest words", db.draftDao().find(fileId)?.content)
    }

    @Test
    fun discardingADraftRemovesBothJournalRepresentations() = runBlocking {
        val fileId = id()
        repo.saveDraft(fileId, 3, "draft words", version = 1)
        assertTrue(files.journalFile(fileId).isFile)
        assertTrue(files.journalMetaFile(fileId).isFile)

        repo.discardDraft(fileId)

        assertFalse(files.journalFile(fileId).exists())
        assertFalse(files.journalMetaFile(fileId).exists())
    }

    @Test
    fun aNewDraftUsesTheCachedRevisionOnlyWhenThisPhoneCommittedIt() = runBlocking {
        val fileId = id()
        db.cacheDao().upsert(cacheEntry(fileId, rev = 4))
        LocalCommitTracker.record(fileId, 4)

        repo.saveDraft(fileId, 1, "after quiet sync", version = 1)

        assertEquals(4L, db.draftDao().find(fileId)?.baseRev)
        assertEquals("4", files.journalMetaFile(fileId).readText())
    }

    @Test
    fun aNewDraftKeepsTheCallerBaseWhenTheCacheAdvancedExternally() = runBlocking {
        val fileId = id()
        db.cacheDao().upsert(cacheEntry(fileId, rev = 4))
        LocalCommitTracker.record(fileId, 3)

        repo.saveDraft(fileId, 2, "typed before seeing the pc change", version = 1)

        assertEquals(2L, db.draftDao().find(fileId)?.baseRev)
        assertEquals("2", files.journalMetaFile(fileId).readText())
    }

    @Test
    fun anExistingDraftKeepsItsDivergenceBase() = runBlocking {
        val fileId = id()
        db.cacheDao().upsert(cacheEntry(fileId, rev = 4))
        repo.saveDraft(fileId, 4, "first local edit", version = 1)
        db.cacheDao().upsert(cacheEntry(fileId, rev = 5))

        repo.saveDraft(fileId, 5, "continued local edit", version = 2)

        val draft = db.draftDao().find(fileId)
        assertEquals(4L, draft?.baseRev)
        assertEquals("continued local edit", draft?.content)
    }
}
