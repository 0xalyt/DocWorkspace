package com.docworkspace.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Aggregate count for diagnostics without loading document payloads. */
data class StateCount(val state: String, val count: Int)

/** Only the facts needed to prove whether pinned bytes are complete. */
data class PinnedCopyLocation(val localPath: String, val size: Long)

@Dao
interface HostDao {
    @Query("SELECT * FROM hosts LIMIT 1")
    suspend fun first(): HostEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(host: HostEntity)

    @Query("DELETE FROM hosts")
    suspend fun clear()
}

@Dao
interface ShareDao {
    @Query("SELECT * FROM shares ORDER BY name COLLATE NOCASE")
    suspend fun all(): List<ShareEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(shares: List<ShareEntity>)

    @Query("DELETE FROM shares")
    suspend fun clear()
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache_entries WHERE fileId = :fileId")
    suspend fun find(fileId: String): CacheEntry?

    @Query("SELECT * FROM cache_entries WHERE fileId IN (:fileIds)")
    suspend fun findByIds(fileIds: Collection<String>): List<CacheEntry>

    @Query("SELECT * FROM cache_entries WHERE rootId = :rootId")
    suspend fun forRoot(rootId: String): List<CacheEntry>

    @Query("SELECT * FROM cache_entries ORDER BY lastAccess DESC, relPath ASC LIMIT :limit")
    suspend fun recent(limit: Int): List<CacheEntry>

    @Query("SELECT COUNT(*) FROM cache_entries")
    suspend fun count(): Int

    @Query("SELECT * FROM cache_entries ORDER BY relPath")
    suspend fun all(): List<CacheEntry>

    @Query("SELECT * FROM cache_entries WHERE pinned = 1 ORDER BY relPath")
    suspend fun pinned(): List<CacheEntry>

    @Query("SELECT localPath, size FROM cache_entries WHERE pinned = 1")
    suspend fun pinnedCopyLocations(): List<PinnedCopyLocation>

    @Query("SELECT COUNT(*) FROM cache_entries WHERE pinned = 1")
    suspend fun pinnedCount(): Int

    @Query("SELECT COUNT(*) FROM cache_entries WHERE pinned = 1")
    fun observePinnedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: CacheEntry)

    @Query("UPDATE cache_entries SET lastAccess = :at WHERE fileId = :fileId")
    suspend fun touch(fileId: String, at: Long)

    @Query("UPDATE cache_entries SET rev = :rev, contentHash = :hash, size = :size, lastAccess = :at WHERE fileId = :fileId")
    suspend fun updateRevision(fileId: String, rev: Long, hash: String, size: Long, at: Long)

    @Query("UPDATE cache_entries SET pinned = :pinned, pinReason = :reason WHERE fileId = :fileId")
    suspend fun setPinned(fileId: String, pinned: Boolean, reason: String?)

    /** The cached copy of one PC path, so a rename/move/delete through the PC can repoint or retire it. */
    @Query("SELECT * FROM cache_entries WHERE rootId = :rootId AND relPath = :relPath")
    suspend fun findByPath(rootId: String, relPath: String): CacheEntry?

    /** A confirmed rename/move on the PC: the cached bytes move with the file id, only the path and name change. */
    @Query("UPDATE cache_entries SET relPath = :relPath, name = :name WHERE rootId = :rootId AND relPath = :oldRelPath")
    suspend fun updatePath(rootId: String, oldRelPath: String, relPath: String, name: String)

    /** A folder rename/move also moves every cached file below it, so their paths never point at a folder that no longer exists. */
    @Query("UPDATE cache_entries SET relPath = :newRelPath || substr(relPath, length(:oldRelPath) + 1) WHERE rootId = :rootId AND relPath LIKE :oldPrefix || '%'")
    suspend fun updatePathsBelow(rootId: String, oldPrefix: String, oldRelPath: String, newRelPath: String)

    /** A confirmed delete on the PC: keep the bytes, mark them hostDeleted so Home/recents stop offering them as live. */
    @Query("UPDATE cache_entries SET hostDeleted = 1 WHERE rootId = :rootId AND relPath = :relPath")
    suspend fun markHostDeleted(rootId: String, relPath: String)

    @Query("UPDATE cache_entries SET hostDeleted = 1 WHERE rootId = :rootId AND relPath LIKE :prefix || '%'")
    suspend fun markHostDeletedBelow(rootId: String, prefix: String)

    @Query("DELETE FROM cache_entries WHERE fileId = :fileId")
    suspend fun delete(fileId: String)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE fileId = :fileId")
    suspend fun find(fileId: String): DraftEntity?

    @Query("SELECT * FROM drafts")
    suspend fun all(): List<DraftEntity>

    @Query("SELECT COUNT(*) FROM drafts")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: DraftEntity)

    @Query("DELETE FROM drafts WHERE fileId = :fileId")
    suspend fun delete(fileId: String)
}

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox WHERE fileId = :fileId AND state IN ('QUEUED','SYNCING','UNKNOWN','ACKNOWLEDGED') ORDER BY createdAt DESC LIMIT 1")
    suspend fun activeFor(fileId: String): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE state IN ('QUEUED','UNKNOWN','ACKNOWLEDGED') ORDER BY createdAt")
    suspend fun pending(): List<OutboxEntity>

    @Query("SELECT * FROM outbox ORDER BY createdAt DESC")
    suspend fun all(): List<OutboxEntity>

    @Query("SELECT state AS state, COUNT(*) AS count FROM outbox GROUP BY state ORDER BY state")
    suspend fun stateCounts(): List<StateCount>

    @Query("SELECT * FROM outbox WHERE state = 'FAILED' ORDER BY createdAt")
    suspend fun failed(): List<OutboxEntity>

    /** New files and folders still owed to the PC, for the Browse list. */
    @Query(
        "SELECT * FROM outbox WHERE kind != 'replace_content' " +
            "AND state IN ('QUEUED','SYNCING','UNKNOWN','ACKNOWLEDGED','FAILED') ORDER BY createdAt",
    )
    suspend fun creates(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE opId = :opId")
    suspend fun find(opId: String): OutboxEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(op: OutboxEntity)

    @Update
    suspend fun update(op: OutboxEntity)

    /** Progress updates must not overwrite state/error fields with a stale in-memory row mid-upload. */
    @Query("UPDATE outbox SET payloadSentBytes = :sent WHERE opId = :opId")
    suspend fun updateUploadProgress(opId: String, sent: Long)

    @Query("DELETE FROM outbox WHERE opId = :opId")
    suspend fun delete(opId: String)

    /**
     * The row that created a conflict is evidence while the choice is open.
     * Once the person resolves it, that row must not keep saying the edit is
     * still waiting: the chosen replacement/adoption is now the source of truth.
     */
    @Query("DELETE FROM outbox WHERE fileId = :fileId AND state = 'FAILED' AND lastError = 'conflict awaiting resolution'")
    suspend fun deleteResolvedConflictMarkers(fileId: String): Int

    @Query("SELECT COUNT(*) FROM outbox WHERE state IN ('QUEUED','SYNCING','UNKNOWN')")
    suspend fun pendingCount(): Int

    /**
     * A row left in SYNCING means the process died mid-push. The original op id
     * and payload are still intact, and the host is idempotent on that id, so
     * the only safe move is to queue it again rather than strand it.
     */
    @Query("UPDATE outbox SET state = 'QUEUED' WHERE state = 'SYNCING'")
    suspend fun requeueStale(): Int
}

@Dao
interface IncomingShareDao {
    @Query("SELECT * FROM incoming_shares ORDER BY createdAt, position")
    suspend fun all(): List<IncomingShareEntity>

    @Query("SELECT * FROM incoming_shares WHERE batchId = :batchId ORDER BY position")
    suspend fun batch(batchId: String): List<IncomingShareEntity>

    @Query("SELECT * FROM incoming_shares WHERE opId = :opId")
    suspend fun find(opId: String): IncomingShareEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<IncomingShareEntity>)

    @Query("DELETE FROM incoming_shares WHERE opId = :opId")
    suspend fun delete(opId: String)

    @Query("DELETE FROM incoming_shares WHERE batchId = :batchId")
    suspend fun deleteBatch(batchId: String)

    @Query("DELETE FROM incoming_shares")
    suspend fun clear()
}

@Dao
interface ExternalEditDao {
    @Query("SELECT * FROM external_edits ORDER BY updatedAt DESC")
    suspend fun all(): List<ExternalEditEntity>

    @Query("SELECT * FROM external_edits WHERE fileId = :fileId")
    suspend fun find(fileId: String): ExternalEditEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(edit: ExternalEditEntity)

    @Query("DELETE FROM external_edits WHERE fileId = :fileId")
    suspend fun delete(fileId: String)

    @Query("SELECT COUNT(*) FROM external_edits")
    suspend fun count(): Int
}

@Dao
interface MirrorDao {
    @Query("SELECT * FROM mirrors ORDER BY updatedAt DESC")
    suspend fun all(): List<MirrorEntity>

    @Query("SELECT state AS state, COUNT(*) AS count FROM mirrors GROUP BY state ORDER BY state")
    suspend fun stateCounts(): List<StateCount>

    @Query("SELECT * FROM mirrors WHERE rootId = :rootId AND dirPath = :dirPath")
    suspend fun find(rootId: String, dirPath: String): MirrorEntity?

    /**
     * Work a sync should continue: queued user intent first, then KEEP scopes
     * checking for new PC files. Finished one-shot copies are deliberately not
     * here — ONCE must not become silent continuous mirroring.
     */
    @Query(
        "SELECT * FROM mirrors WHERE state IN ('QUEUED', 'RUNNING') " +
            "OR (mode = 'KEEP' AND state NOT IN ('CANCELLED', 'PAUSED')) " +
            "ORDER BY CASE WHEN state IN ('QUEUED', 'RUNNING') THEN 0 ELSE 1 END, updatedAt ASC",
    )
    suspend fun due(): List<MirrorEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: MirrorEntity)

    @Query("DELETE FROM mirrors WHERE rootId = :rootId AND dirPath = :dirPath")
    suspend fun delete(rootId: String, dirPath: String)

    /** A pass interrupted by the app closing is queued again, never shown as running. */
    @Query("UPDATE mirrors SET state = 'QUEUED' WHERE state = 'RUNNING'")
    suspend fun parkRunning(): Int
}

@Dao
interface ConflictDao {
    @Query("SELECT * FROM conflicts WHERE resolvedAt IS NULL ORDER BY createdAt DESC")
    suspend fun open(): List<ConflictEntity>

    @Query("SELECT * FROM conflicts WHERE fileId = :fileId AND resolvedAt IS NULL LIMIT 1")
    suspend fun openFor(fileId: String): ConflictEntity?

    @Query("SELECT * FROM conflicts WHERE id = :id")
    suspend fun find(id: String): ConflictEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(conflict: ConflictEntity)

    @Query("UPDATE conflicts SET resolvedAt = :at WHERE id = :id")
    suspend fun resolve(id: String, at: Long)

    @Query("SELECT COUNT(*) FROM conflicts WHERE resolvedAt IS NULL")
    suspend fun openCount(): Int
}

/** One matched copy from the offline content index. */
data class OfflineTextMatch(
    @androidx.room.ColumnInfo(name = "file_id") val fileId: String,
    val snippet: String,
)

@Dao
interface OfflineTextDao {
    /** Replace the indexed text for one copy. FTS tables carry no unique
     * constraint, so replacement is an explicit delete plus insert. */
    @Query("DELETE FROM offline_text_fts WHERE file_id = :fileId")
    suspend fun delete(fileId: String)

    @Query("INSERT INTO offline_text_fts(file_id, content) VALUES (:fileId, :content)")
    suspend fun insert(fileId: String, content: String)

    @androidx.room.Transaction
    suspend fun replace(fileId: String, content: String) {
        delete(fileId)
        insert(fileId, content)
    }

    /**
     * Copies whose indexed text matches. [match] must already be a safe FTS
     * expression — built only from the query's own word characters.
     */
    @Query("SELECT file_id, snippet(offline_text_fts, '', '', '…', 1, 24) AS snippet FROM offline_text_fts WHERE offline_text_fts MATCH :match LIMIT 50")
    suspend fun search(match: String): List<OfflineTextMatch>

    @Query("SELECT file_id FROM offline_text_fts")
    suspend fun indexedFileIds(): List<String>

    @Query("SELECT contentHash FROM offline_text_index_state WHERE fileId = :fileId")
    suspend fun indexedHash(fileId: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIndexState(state: OfflineTextIndexStateEntity)

    @Query("DELETE FROM offline_text_index_state WHERE fileId = :fileId")
    suspend fun deleteIndexState(fileId: String)

    @Query("SELECT fileId FROM offline_text_index_state")
    suspend fun indexStateFileIds(): List<String>

    @Query("SELECT * FROM offline_text_index_state")
    suspend fun indexStates(): List<OfflineTextIndexStateEntity>

    /** Copies present on the phone but not yet indexed, for bounded backfill. */
    @Query("SELECT COUNT(*) FROM offline_text_fts")
    suspend fun count(): Int
}
