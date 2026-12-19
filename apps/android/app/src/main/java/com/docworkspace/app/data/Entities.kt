package com.docworkspace.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "hosts")
data class HostEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** The address that last answered. Routes below it are fallbacks. */
    val baseUrl: String,
    /**
     * Every address the PC reported at pairing and on each sync, '|'-joined,
     * LAN first. [baseUrl] is the address that last answered. Older hosts
     * report none, in which case this holds just [baseUrl].
     */
    val routes: String = "",
    /** Optional PC-reported interface evidence for routes, newline rows of url<TAB>interface. */
    val routeMeta: String = "",
    /** Routes the person removed; PC advertisements must not silently resurrect them. */
    val hiddenRoutes: String = "",
    /** Routes explicitly entered on this phone, used for honest provenance in the interface. */
    val manualRoutes: String = "",
    /** Lowercase hex SHA-256 of the host certificate, pinned at pairing time. */
    val fingerprint: String,
    val pairedAt: Long,
)


/**
 * Last root metadata the PC confirmed. This is not authorization — the host
 * still enforces access — but it lets offline creation keep its destination
 * and honestly preserve view-only/single-file restrictions after a cold start.
 */
@Entity(tableName = "shares")
data class ShareEntity(
    @PrimaryKey val rootId: String,
    val name: String,
    /** folder or file, exactly as the host reported it. */
    val kind: String,
    /** EDIT or VIEW, exactly as the host reported it. */
    val accessMode: String,
    val paused: Boolean,
    val missing: Boolean,
    val updatedAt: Long,
)

@Entity(tableName = "cache_entries")
data class CacheEntry(
    @PrimaryKey val fileId: String,
    val hostId: String,
    val rootId: String,
    val relPath: String,
    val name: String,
    val size: Long,
    val rev: Long,
    val contentHash: String,
    val localPath: String,
    val cachedAt: Long,
    val lastAccess: Long,
    /** Pinned content is never evicted. */
    val pinned: Boolean,
    val pinReason: String?,
    /** True only once the host has accepted local bytes for [rev]. */
    val acknowledged: Boolean = false,
    /** The PC no longer has this file; local bytes are kept but stale. */
    val hostDeleted: Boolean = false,
    /** SHA-256 of the bytes verified during download. Empty only for pre-upgrade copies. */
    val localSha256: String = "",
)

@Entity(tableName = "drafts")
data class DraftEntity(
    @PrimaryKey val fileId: String,
    /** Host revision this edit was written against. */
    val baseRev: Long,
    val content: String,
    val updatedAt: Long,
)

@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey val opId: String,
    val fileId: String,
    val baseRev: Long,
    /** Frozen payload captured when the op was queued. */
    val content: String,
    /** BLAKE3 hash reported by the host once applied, if known. */
    val hostHash: String?,
    val state: String,
    val attempts: Int,
    val lastError: String?,
    val createdAt: Long,
    /** When the last push was attempted, in wall-clock millis. 0 = never. */
    val lastAttemptAt: Long = 0,
    /** replace_content for edits, create_file / create_folder for new items. */
    val kind: String = "replace_content",
    /** Creation only: the approved share and the folder inside it. */
    val rootId: String = "",
    val dirPath: String = "",
    val fileName: String = "",
    /**
     * Binary import payload backing file. Empty means [content] is the UTF-8
     * payload; a path means the bytes must be read exactly as they were copied
     * from the phone. The database row is intent, not a giant blob.
     */
    val payloadPath: String = "",
    /** Bytes expected at [payloadPath]; protects a truncated copied payload. */
    val payloadBytes: Long = 0,
    /** Lowercase SHA-256 of the copied payload, checked by the PC after the last chunk. */
    val payloadSha256: String = "",
    /** Bytes the PC has confirmed for a resumable upload. Never a claim about completion. */
    val payloadSentBytes: Long = 0,
    /** Machine-readable host refusal for choosing recovery actions; empty for transport/local failures. */
    val lastErrorCode: String = "",
)

/**
 * Bytes received from another Android app before the person has chosen where
 * they belong on the PC. They are not PC operations yet; the durable row makes
 * sure a process death cannot turn Android's temporary share permission into
 * silent data loss.
 */
@Entity(tableName = "incoming_shares")
data class IncomingShareEntity(
    @PrimaryKey val opId: String,
    val batchId: String,
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
    val payloadPath: String,
    val createdAt: Long,
    val position: Int,
)

/**
 * One row per share or folder scope the person asked to keep on this phone.
 * It is the durable record of intent and progress: a process death never loses
 * the request, and the next pass resumes from what is already verified on disk.
 */
@Entity(tableName = "mirrors", primaryKeys = ["rootId", "dirPath"])
data class MirrorEntity(
    val rootId: String,
    val rootName: String,
    /** Folder inside the share; empty means the whole share. */
    val dirPath: String,
    /** ONCE = download what is missing now; KEEP = new PC files arrive too. */
    val mode: String,
    /** RUNNING, PAUSED, DONE or CANCELLED. */
    val state: String,
    val total: Int,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val bytesTotal: Long,
    val bytesDone: Long,
    val message: String?,
    val updatedAt: Long,
)

@Entity(tableName = "conflicts")
data class ConflictEntity(
    @PrimaryKey val id: String,
    val fileId: String,
    val name: String,
    val localContent: String,
    val localBaseRev: Long,
    val hostRev: Long,
    val hostHash: String?,
    val reason: String,
    val createdAt: Long,
    val resolvedAt: Long?,
    /** Binary local bytes preserved for this conflict. Empty means [localContent] is the payload. */
    val localPayloadPath: String = "",
    val localPayloadBytes: Long = 0,
    val localPayloadSha256: String = "",
)

/**
 * A verified copy handed to another app for editing. The row is the durable
 * proof that the staging bytes belong to a user intent; without it a process
 * death could make an edited file look like unexplained scratch data.
 */
@Entity(tableName = "external_edits")
data class ExternalEditEntity(
    @PrimaryKey val fileId: String,
    val rootId: String,
    val relPath: String,
    val name: String,
    /** Host revision whose verified bytes were copied into staging. */
    val baseRev: Long,
    val originalSha256: String,
    val originalSize: Long,
    val stagingPath: String,
    /** OPEN, CHANGED or MISSING after the latest integrity scan. */
    val state: String,
    val lastSha256: String,
    val lastSize: Long,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * Extracted text of copies on this phone, indexed for offline content search.
 * This is search evidence, never document truth: the bytes in the cache entry
 * remain the document, and this text is presentation derived from them exactly
 * as the PC extracted it (DECISIONS A-89/A-90). A missing row means "not
 * indexed", never "no text in the file".
 */
@androidx.room.Fts4
@Entity(tableName = "offline_text_fts")
data class OfflineTextFtsEntity(
    @androidx.room.ColumnInfo(name = "file_id")
    val fileId: String,
    val content: String,
)

@Entity(tableName = "offline_text_index_state", primaryKeys = ["fileId"])
data class OfflineTextIndexStateEntity(
    /** The copy this index row was built from. */
    val fileId: String,
    /**
     * Content hash of the indexed bytes. When the copy's hash moves on, the
     * FTS row is stale evidence and must be rebuilt — a re-downloaded copy
     * must never keep answering search with the text it used to have.
     */
    val contentHash: String,
)
