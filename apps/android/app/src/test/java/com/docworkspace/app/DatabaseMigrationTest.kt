package com.docworkspace.app

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigrationTest {
    @Test
    fun migration6To17KeepsQueuedWorkAndAddsExternalEditAndBinaryConflictState() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(TEST_DB)
        val callback = object : SupportSQLiteOpenHelper.Callback(6) {
            override fun onConfigure(db: SupportSQLiteDatabase) = Unit

            override fun onCreate(db: SupportSQLiteDatabase) {
                // The v6 outbox shape, copied from exported schema 6.json. The
                // migration itself is then executed against real SQLite rather
                // than asserted from source text.
                db.execSQL(
                    "CREATE TABLE hosts (" +
                        "id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, baseUrl TEXT NOT NULL, " +
                        "routes TEXT NOT NULL DEFAULT '', fingerprint TEXT NOT NULL, pairedAt INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE outbox (" +
                        "opId TEXT NOT NULL PRIMARY KEY, fileId TEXT NOT NULL, baseRev INTEGER NOT NULL, " +
                        "content TEXT NOT NULL, hostHash TEXT, state TEXT NOT NULL, attempts INTEGER NOT NULL, " +
                        "lastError TEXT, createdAt INTEGER NOT NULL, lastAttemptAt INTEGER NOT NULL, " +
                        "kind TEXT NOT NULL, rootId TEXT NOT NULL, dirPath TEXT NOT NULL, fileName TEXT NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE conflicts (" +
                        "id TEXT NOT NULL PRIMARY KEY, fileId TEXT NOT NULL, name TEXT NOT NULL, " +
                        "localContent TEXT NOT NULL, localBaseRev INTEGER NOT NULL, hostRev INTEGER NOT NULL, " +
                        "hostHash TEXT, reason TEXT NOT NULL, createdAt INTEGER NOT NULL, resolvedAt INTEGER)",
                )
                db.execSQL(
                    "CREATE TABLE mirrors (" +
                        "rootId TEXT NOT NULL PRIMARY KEY, rootName TEXT NOT NULL, dirPath TEXT NOT NULL, " +
                        "mode TEXT NOT NULL, state TEXT NOT NULL, total INTEGER NOT NULL, done INTEGER NOT NULL, " +
                        "skipped INTEGER NOT NULL, failed INTEGER NOT NULL, bytesTotal INTEGER NOT NULL, " +
                        "bytesDone INTEGER NOT NULL, message TEXT, updatedAt INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE cache_entries (" +
                        "fileId TEXT NOT NULL PRIMARY KEY, hostId TEXT NOT NULL, rootId TEXT NOT NULL, " +
                        "relPath TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, rev INTEGER NOT NULL, " +
                        "contentHash TEXT NOT NULL, localPath TEXT NOT NULL, cachedAt INTEGER NOT NULL, " +
                        "lastAccess INTEGER NOT NULL, pinned INTEGER NOT NULL, pinReason TEXT, " +
                        "acknowledged INTEGER NOT NULL, hostDeleted INTEGER NOT NULL)",
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DB)
                .callback(callback)
                .build(),
        )
        val raw = helper.writableDatabase
        raw.execSQL(
            "INSERT INTO outbox (" +
                "opId, fileId, baseRev, content, hostHash, state, attempts, lastError, createdAt, " +
                "lastAttemptAt, kind, rootId, dirPath, fileName" +
                ") VALUES (" +
                "'op-1', 'file-1', 3, 'important draft', NULL, 'QUEUED', 0, NULL, 100, " +
                "0, 'replace_content', '', '', ''" +
                ")",
        )

        raw.execSQL(
            "INSERT INTO cache_entries (" +
                "fileId, hostId, rootId, relPath, name, size, rev, contentHash, localPath, cachedAt, " +
                "lastAccess, pinned, pinReason, acknowledged, hostDeleted" +
                ") VALUES (" +
                "'file-1', 'host', 'root', 'doc.md', 'doc.md', 10, 3, 'host-identity', '/private/doc.md', 100, " +
                "100, 0, NULL, 0, 0" +
                ")",
        )

        raw.execSQL(
            "INSERT INTO conflicts (" +
                "id, fileId, name, localContent, localBaseRev, hostRev, hostHash, reason, createdAt, resolvedAt" +
                ") VALUES ('conflict-1', 'file-1', 'doc.md', 'local text', 3, 4, NULL, 'BASE_REV_MISMATCH', 100, NULL)",
        )

        com.docworkspace.app.data.AppDatabase.MIGRATIONS
            .filter { it.startVersion >= 6 && it.endVersion <= 17 }
            .sortedBy { it.startVersion }
            .forEach { it.migrate(raw) }

        raw.query("SELECT content, state, payloadPath, payloadBytes, payloadSha256, payloadSentBytes, lastErrorCode FROM outbox WHERE opId = 'op-1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("important draft", cursor.getString(0))
            assertEquals("QUEUED", cursor.getString(1))
            assertEquals("", cursor.getString(2))
            assertEquals(0L, cursor.getLong(3))
            assertEquals("", cursor.getString(4))
            assertEquals(0L, cursor.getLong(5))
            assertEquals("", cursor.getString(6))
        }
        raw.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'shares'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
        }
        raw.query("PRAGMA table_info(hosts)").use { cursor ->
            var sawRouteMeta = false
            var sawHiddenRoutes = false
            var sawManualRoutes = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == "routeMeta") sawRouteMeta = true
                if (cursor.getString(1) == "hiddenRoutes") sawHiddenRoutes = true
                if (cursor.getString(1) == "manualRoutes") sawManualRoutes = true
            }
            assertEquals(true, sawRouteMeta)
            assertEquals(true, sawHiddenRoutes)
            assertEquals(true, sawManualRoutes)
        }
        raw.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'incoming_shares'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
        }
        raw.query("SELECT contentHash, localSha256 FROM cache_entries WHERE fileId = 'file-1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("host-identity", cursor.getString(0))
            assertEquals("", cursor.getString(1))
        }
        raw.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'external_edits'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
        }
        raw.query("SELECT localContent, localPayloadPath, localPayloadBytes, localPayloadSha256 FROM conflicts WHERE id = 'conflict-1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("local text", cursor.getString(0))
            assertEquals("", cursor.getString(1))
            assertEquals(0L, cursor.getLong(2))
            assertEquals("", cursor.getString(3))
        }
        raw.close()
        helper.close()
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun migration16To17PreservesMirrorIntentAndAllowsIndependentFolderScopes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(TEST_DB)
        val callback = object : SupportSQLiteOpenHelper.Callback(16) {
            override fun onConfigure(db: SupportSQLiteDatabase) = Unit

            override fun onCreate(db: SupportSQLiteDatabase) {
                // v16 mirror shape: one share could carry only one folder scope.
                db.execSQL(
                    "CREATE TABLE mirrors (" +
                        "rootId TEXT NOT NULL PRIMARY KEY, " +
                        "rootName TEXT NOT NULL, " +
                        "dirPath TEXT NOT NULL, " +
                        "mode TEXT NOT NULL, " +
                        "state TEXT NOT NULL, " +
                        "total INTEGER NOT NULL, " +
                        "done INTEGER NOT NULL, " +
                        "skipped INTEGER NOT NULL, " +
                        "failed INTEGER NOT NULL, " +
                        "bytesTotal INTEGER NOT NULL, " +
                        "bytesDone INTEGER NOT NULL, " +
                        "message TEXT, " +
                        "updatedAt INTEGER NOT NULL)",
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DB)
                .callback(callback)
                .build(),
        )
        val raw = helper.writableDatabase
        raw.execSQL(
            "INSERT INTO mirrors (" +
                "rootId, rootName, dirPath, mode, state, total, done, skipped, failed, " +
                "bytesTotal, bytesDone, message, updatedAt" +
                ") VALUES ('root', 'Documents', '', 'KEEP', 'PAUSED', 10, 4, 1, 0, 1000, 400, 'keep me', 100)",
        )

        com.docworkspace.app.data.AppDatabase.MIGRATIONS
            .first { it.startVersion == 16 && it.endVersion == 17 }
            .migrate(raw)

        raw.execSQL(
            "INSERT INTO mirrors (" +
                "rootId, rootName, dirPath, mode, state, total, done, skipped, failed, " +
                "bytesTotal, bytesDone, message, updatedAt" +
                ") VALUES ('root', 'Documents', 'Projects', 'ONCE', 'DONE', 2, 2, 0, 0, 20, 20, NULL, 200)",
        )
        raw.query("SELECT dirPath, mode, state, done, message FROM mirrors ORDER BY dirPath").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("", cursor.getString(0))
            assertEquals("KEEP", cursor.getString(1))
            assertEquals("PAUSED", cursor.getString(2))
            assertEquals(4, cursor.getInt(3))
            assertEquals("keep me", cursor.getString(4))
            assertEquals(true, cursor.moveToNext())
            assertEquals("Projects", cursor.getString(0))
            assertEquals("ONCE", cursor.getString(1))
            assertEquals("DONE", cursor.getString(2))
            assertEquals(2, cursor.getInt(3))
        }
        raw.close()
        helper.close()
        context.deleteDatabase(TEST_DB)
    }

    private companion object {
        const val TEST_DB = "docworkspace-migration-test.db"
    }

    @Test
    fun migration17To19AddsTheOfflineIndexAndItsHashState() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase(TEST_DB)
        val callback = object : SupportSQLiteOpenHelper.Callback(17) {
            override fun onConfigure(db: SupportSQLiteDatabase) = Unit

            override fun onCreate(db: SupportSQLiteDatabase) {
                // Only the version matters here: the migration chain under
                // test creates its own tables on top of any v17 shape.
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DB)
                .callback(callback)
                .build(),
        )
        val raw = helper.writableDatabase
        com.docworkspace.app.data.AppDatabase.MIGRATIONS
            .filter { it.startVersion >= 17 && it.endVersion <= 19 }
            .sortedBy { it.startVersion }
            .forEach { it.migrate(raw) }
        raw.query("SELECT name FROM sqlite_master WHERE name = 'offline_text_fts'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
        }
        raw.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'offline_text_index_state'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
        }
        // The FTS table must actually accept and answer content, not merely exist.
        raw.execSQL("INSERT INTO offline_text_fts(file_id, content) VALUES ('f1', 'zebra crossings')")
        raw.query("SELECT file_id FROM offline_text_fts WHERE offline_text_fts MATCH 'zebra*'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("f1", cursor.getString(0))
        }
        raw.close()
    }
}