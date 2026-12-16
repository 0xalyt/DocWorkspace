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
    fun migration6To12KeepsQueuedWorkAndAddsHostRouteEvidence() {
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

        com.docworkspace.app.data.AppDatabase.MIGRATIONS
            .filter { it.startVersion >= 6 && it.endVersion <= 12 }
            .sortedBy { it.startVersion }
            .forEach { it.migrate(raw) }

        raw.query("SELECT content, state, payloadPath, payloadBytes, payloadSha256, payloadSentBytes FROM outbox WHERE opId = 'op-1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("important draft", cursor.getString(0))
            assertEquals("QUEUED", cursor.getString(1))
            assertEquals("", cursor.getString(2))
            assertEquals(0L, cursor.getLong(3))
            assertEquals("", cursor.getString(4))
            assertEquals(0L, cursor.getLong(5))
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
        raw.close()
        helper.close()
        context.deleteDatabase(TEST_DB)
    }

    private companion object {
        const val TEST_DB = "docworkspace-migration-test.db"
    }
}
