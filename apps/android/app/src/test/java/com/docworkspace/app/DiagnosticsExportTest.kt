package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.Diagnostics
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.OutboxEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiagnosticsExportTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun exportWritesRedactedSupportReport() = runBlocking {
        db.hostDao().insert(
            HostEntity(
                id = "host-1",
                name = "Windows PC",
                baseUrl = "https://192.168.1.20:47821",
                routes = "https://192.168.1.20:47821|https://100.64.1.2:47821|https://10.8.0.2:47821",
                routeMeta = "https://10.8.0.2:47821\twg0",
                fingerprint = "abc123",
                pairedAt = 1,
            ),
        )
        val local = File(context.filesDir, "diagnostics-test-cache.md")
        local.writeText("cached")
        db.cacheDao().upsert(
            CacheEntry(
                fileId = "file-1",
                hostId = "host-1",
                rootId = "root-1",
                relPath = "secret-name.md",
                name = "secret-name.md",
                size = local.length(),
                rev = 1,
                contentHash = "hash",
                localPath = local.absolutePath,
                cachedAt = 1,
                lastAccess = 1,
                pinned = true,
                pinReason = "offline",
            ),
        )
        db.outboxDao().upsert(
            OutboxEntity("op-1", "file-1", 1, "draft text", null, "QUEUED", 0, null, 1),
        )

        val diagnostics = Diagnostics(context, database = { db })
        diagnostics.record(
            "test",
            "copy C:\\Users\\Garv\\Documents\\secret file.txt failed; token=abc123456789",
        )
        val exported = diagnostics.export("Connected · local network", "https://192.168.1.20:47821").getOrThrow()
        val report = exported.readText()

        assertTrue(report.contains("DocWorkspace Android diagnostics"))
        assertTrue(report.contains("Paired PC: yes"))
        assertTrue(report.contains("https://192.168.1.20:47821"))
        assertTrue(report.contains("https://10.8.0.2:47821 (private network, PC-reported)"))
        assertTrue(report.contains("Cached documents: 1 total, 1 backing files present, 1 protected offline"))
        assertTrue(report.contains("Pending operations: QUEUED=1"))
        assertTrue(report.contains("[redacted-path]"))
        assertFalse(report.contains("Garv"))
        assertFalse(report.contains("secret file.txt"))
        assertFalse(report.contains("secret-name.md"))
        assertFalse(report.contains("draft text"))
        assertFalse(report.contains("abc123456789"))
        exported.delete()
        local.delete()
        Unit
    }
}
