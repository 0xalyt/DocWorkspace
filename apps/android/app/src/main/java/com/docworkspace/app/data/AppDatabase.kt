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
        CacheEntry::class,
        DraftEntity::class,
        OutboxEntity::class,
        ConflictEntity::class,
        MirrorEntity::class,
    ],
    version = 6,
    // Exported so a migration can be tested against a real previous version.
    // Without it, no migration test is even possible, and an update that fails
    // to migrate is a crash loop on first launch.
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun hostDao(): HostDao
    abstract fun cacheDao(): CacheDao
    abstract fun draftDao(): DraftDao
    abstract fun outboxDao(): OutboxDao
    abstract fun conflictDao(): ConflictDao
    abstract fun mirrorDao(): MirrorDao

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

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "docworkspace.db",
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build()
                .also { instance = it }
        }
    }
}
