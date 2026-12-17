package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.net.OpResult
import com.docworkspace.app.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A conflict must protect the phone version without corrupting the verified PC cache copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConflictCachePreservationTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        files = FileStore(context)
    }

    @After
    fun tearDown() {
        files.deleteConflict("conflict-doc")
        db.close()
    }

    @Test
    fun conflictBackupDoesNotOverwriteVerifiedCacheBytes() = runBlocking {
        val fileId = "conflict-doc"
        val cacheFile = files.cacheFile(fileId, "conflict-doc.txt")
        files.delete(cacheFile)
        files.writeSynced(cacheFile, "pc bytes")
        db.cacheDao().upsert(
            CacheEntry(
                fileId = fileId,
                hostId = "host",
                rootId = "root",
                relPath = "conflict-doc.txt",
                name = "conflict-doc.txt",
                size = cacheFile.length(),
                rev = 2,
                contentHash = "pc-hash",
                localPath = cacheFile.absolutePath,
                cachedAt = 1,
                lastAccess = 1,
                pinned = false,
                pinReason = null,
                acknowledged = true,
            ),
        )
        val op = OutboxEntity(
            opId = "conflict-op",
            fileId = fileId,
            baseRev = 1,
            content = "phone bytes",
            hostHash = null,
            state = "SYNCING",
            attempts = 1,
            lastError = null,
            createdAt = 1,
        )
        val engine = SyncEngine(db, files) { null }

        engine.recordConflict(
            op,
            OpResult(
                status = "CONFLICT",
                error = "STALE_BASE",
                currentRev = 2,
                currentHash = "pc-hash",
            ),
        )

        assertEquals("pc bytes", cacheFile.readText())
        assertEquals(cacheFile.length(), db.cacheDao().find(fileId)!!.size)
        assertEquals("phone bytes", files.conflictFile(fileId).readText())
        assertTrue(db.conflictDao().openFor(fileId) != null)
    }
}
