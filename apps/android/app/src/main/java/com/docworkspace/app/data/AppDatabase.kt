package com.docworkspace.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        HostEntity::class,
        ShareEntity::class,
        CacheEntry::class,
        DraftEntity::class,
        OutboxEntity::class,
        ConflictEntity::class,
        MirrorEntity::class,
        IncomingShareEntity::class,
        ExternalEditEntity::class,
        OfflineTextFtsEntity::class,
        OfflineTextIndexStateEntity::class,
    ],
    version = 19,
    // Exported so a migration can be tested against a real previous version.
    // Without it, no migration test is even possible, and an update that fails
    // to migrate is a crash loop on first launch.
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun hostDao(): HostDao
    abstract fun shareDao(): ShareDao
    abstract fun cacheDao(): CacheDao
    abstract fun draftDao(): DraftDao
    abstract fun outboxDao(): OutboxDao
    abstract fun conflictDao(): ConflictDao
    abstract fun mirrorDao(): MirrorDao
    abstract fun incomingShareDao(): IncomingShareDao
    abstract fun externalEditDao(): ExternalEditDao
    abstract fun offlineTextDao(): OfflineTextDao

    companion object {
        /**
         * Adds the "removed on the PC" flag. Written as an explicit migration so
         * an upgrade can never drop cached documents or unsynced drafts.
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE cache_entries ADD COLUMN hostDeleted INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /**
         * Adds the time of the last push attempt, so retries can back off and
         * eventually stop instead of hammering an unreachable PC forever.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE outbox ADD COLUMN lastAttemptAt INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /**
         * Adds the creation fields. A queued create must survive a process death
         * with its destination and name, or the phone would forget a file the
         * user believes they made.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE outbox ADD COLUMN kind TEXT NOT NULL DEFAULT 'replace_content'")
                db.execSQL("ALTER TABLE outbox ADD COLUMN rootId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE outbox ADD COLUMN dirPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE outbox ADD COLUMN fileName TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Adds the "keep this share on the phone" job. A migration, not a wipe:
         * an upgrade must never drop cached documents, drafts or queued edits.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mirrors (" +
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
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // The PC's address list. The primary address keeps leading
                // the list, so an upgrade changes no route the user relies on.
                db.execSQL("ALTER TABLE hosts ADD COLUMN routes TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Binary imports keep their bytes in a durable file and only a
                // reference here. Existing text edits keep the empty defaults.
                db.execSQL("ALTER TABLE outbox ADD COLUMN payloadPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE outbox ADD COLUMN payloadBytes INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Last-known share metadata. It is a convenience cache, never
                // authorization: the PC still checks every operation.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS shares (" +
                        "rootId TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "accessMode TEXT NOT NULL, " +
                        "paused INTEGER NOT NULL, " +
                        "missing INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)",
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Resumable binary import needs an end-to-end payload hash and
                // durable byte progress. Existing queued text/small-binary rows
                // keep empty/zero values and continue on the old single-request path.
                db.execSQL("ALTER TABLE outbox ADD COLUMN payloadSha256 TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE outbox ADD COLUMN payloadSentBytes INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Interface evidence is metadata about transport, never trust:
                // the pinned certificate remains the host identity.
                db.execSQL("ALTER TABLE hosts ADD COLUMN routeMeta TEXT NOT NULL DEFAULT ''")
            }
        }


        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Routes the person explicitly removed. Empty for existing
                // pairings, so an upgrade changes no current connectivity.
                db.execSQL("ALTER TABLE hosts ADD COLUMN hiddenRoutes TEXT NOT NULL DEFAULT ''")
            }
        }


        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Manual provenance lets the interface say "added on this
                // phone" instead of guessing why an address exists.
                db.execSQL("ALTER TABLE hosts ADD COLUMN manualRoutes TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Existing copies are not assumed corrupt, but neither are they
                // given a proof they never recorded. New downloads fill this.
                db.execSQL("ALTER TABLE cache_entries ADD COLUMN localSha256 TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Received-share bytes are private local staging, not queued PC
                // operations. This table preserves them until the user chooses
                // a destination or explicitly discards them.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS incoming_shares (" +
                        "opId TEXT NOT NULL PRIMARY KEY, " +
                        "batchId TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "sizeBytes INTEGER NOT NULL, " +
                        "sha256 TEXT NOT NULL, " +
                        "payloadPath TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "position INTEGER NOT NULL)",
                )
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // External-edit staging is durable user work, not a temporary
                // handoff. Binary conflicts need their own byte reference
                // because a SQLite text column cannot represent them.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS external_edits (" +
                        "fileId TEXT NOT NULL PRIMARY KEY, " +
                        "rootId TEXT NOT NULL, " +
                        "relPath TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "baseRev INTEGER NOT NULL, " +
                        "originalSha256 TEXT NOT NULL, " +
                        "originalSize INTEGER NOT NULL, " +
                        "stagingPath TEXT NOT NULL, " +
                        "state TEXT NOT NULL, " +
                        "lastSha256 TEXT NOT NULL, " +
                        "lastSize INTEGER NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)",
                )
                db.execSQL("ALTER TABLE conflicts ADD COLUMN localPayloadPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE conflicts ADD COLUMN localPayloadBytes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE conflicts ADD COLUMN localPayloadSha256 TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Host refusals need stable machine meaning so recovery offers
                // Rename only when renaming can actually solve the failure.
                db.execSQL("ALTER TABLE outbox ADD COLUMN lastErrorCode TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Adds the offline content-search index as a virtual FTS table. It is
         * derived presentation data only: nothing user-owned lives here, so a
         * fresh empty index on upgrade is correct, and copies index as they
         * are downloaded, read or backfilled.
         */
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS offline_text_fts USING fts4(file_id, content)",
                )
            }
        }

        /**
         * Records which content hash each offline index row was built from,
         * so a copy whose bytes moved on is re-indexed instead of answering
         * search with the text it used to have. Rows written before this
         * table existed simply have no state and are rebuilt once.
         */
        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS offline_text_index_state (" +
                        "fileId TEXT NOT NULL PRIMARY KEY, contentHash TEXT NOT NULL)",
                )
            }
        }

        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // A mirror request belongs to a folder scope inside a share, not
                // merely to the share. Recreate the table because SQLite cannot
                // change a primary key in place. Existing rows keep their exact
                // scope, bytes and state; no download intent is discarded.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mirrors_new (" +
                        "rootId TEXT NOT NULL, " +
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
                        "updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(rootId, dirPath))",
                )
                db.execSQL(
                    "INSERT INTO mirrors_new (" +
                        "rootId, rootName, dirPath, mode, state, total, done, skipped, failed, " +
                        "bytesTotal, bytesDone, message, updatedAt" +
                        ") SELECT rootId, rootName, dirPath, mode, state, total, done, skipped, failed, " +
                        "bytesTotal, bytesDone, message, updatedAt FROM mirrors",
                )
                db.execSQL("DROP TABLE mirrors")
                db.execSQL("ALTER TABLE mirrors_new RENAME TO mirrors")
            }
        }

        internal val MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
        )

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "docworkspace.db",
            )
                .addMigrations(*MIGRATIONS)
                .build()
                .also { instance = it }
        }
    }
}
