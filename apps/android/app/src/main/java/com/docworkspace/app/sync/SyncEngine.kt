package com.docworkspace.app.sync

import com.docworkspace.app.core.ConflictNaming
import com.docworkspace.app.core.ImportPlan
import com.docworkspace.app.core.Delivery
import com.docworkspace.app.core.HomeAttentionPolicy
import com.docworkspace.app.core.SyncOutcome
import com.docworkspace.app.core.SyncRetry
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.ConflictEntity
import com.docworkspace.app.data.DraftEntity
import com.docworkspace.app.data.DraftJournalLock
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.LocalCommitTracker
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.OutboxPayload
import com.docworkspace.app.data.ShareEntity
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.FileMetaBatchItem
import com.docworkspace.app.net.FileMetaDto
import com.docworkspace.app.net.MetadataRefreshClient
import com.docworkspace.app.net.HostApi
import com.docworkspace.app.net.OpPushRequest
import com.docworkspace.app.net.OpResult
import com.docworkspace.app.net.UploadInitiateRequest
import com.docworkspace.app.net.UploadStateDto
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.room.withTransaction

/**
 * Pushes queued operations, then reconciles what the host actually committed.
 *
 * Rules:
 *  - an op is never deleted until the host's response (or a follow-up query)
 *    proves it reached a revision;
 *  - an unknown transport outcome is recorded as UNKNOWN, not guessed;
 *  - a conflict preserves local bytes and never overwrites either side.
 */
private const val MAX_INDEXED_TEXT_CHARS = 200_000

class SyncEngine(
    private val db: AppDatabase,
    private val files: FileStore,
    private val api: suspend () -> HostApi?,
) {

    data class Report(
        val applied: Int,
        val conflicts: Int,
        val failed: Int,
        val unknown: Int,
        val message: String?,
        /** Files whose PC bytes were copied down during this run. */
        val pulled: Int = 0,
        /** Ops still queued because the PC could not be reached at all. */
        val waiting: Int = 0,
    )

    /** One queued edit, described for the Sync details surface. */
    data class SyncIssue(
        val opId: String,
        val fileId: String,
        val name: String,
        val baseRev: Long,
        val state: String,
        val stage: String,
        val attempts: Int,
        val detail: String?,
    )

    data class PullResult(val updated: Int, val deleted: Int, val failed: Int)

    /**
     * One full round trip: push local edits, then bring every cached copy up to
     * the PC's current revision. A file that has a draft or a queued op belongs
     * to the local user and is never overwritten by a pull.
     */
    suspend fun syncAll(force: Boolean = false): Report = gate.withLock { syncAllLocked(force) }

    private suspend fun syncAllLocked(force: Boolean): Report {
        // Drafts with no outbox row are work the PC has never seen. They used
        // to sit here forever while Home said "Everything is in step". Adoption
        // is local durability work and must still happen while the PC is away.
        adoptUnqueuedDrafts()
        val client = api()
        if (client != null) {
            // Share access is security-sensitive interface state, not something
            // to refresh only when a screen happens to open. A share switched to
            // View only on the PC must stop offering creation after an ordinary
            // sync; the host remains the enforcing boundary if a race happens.
            try {
                refreshShares(client)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // Share metadata is important but must not make unrelated queued
                // edits impossible when one metadata request fails; host-side
                // authorization still enforces the real boundary on every write.
            }
        }
        val pushed = syncPendingLocked(force, client)
        if (client == null) return pushed
        val pulled = pullChanges(client)
        val message = SyncOutcome.combinedMessage(
            pushMessage = pushed.message,
            applied = pushed.applied,
            pulledUpdated = pulled.updated,
            pulledDeleted = pulled.deleted,
            pullFailed = pulled.failed,
            pushAttention = pushed.conflicts > 0 || pushed.unknown > 0 || pushed.failed > 0 || pushed.waiting > 0,
        )
        // Offline content search is only useful if copies are actually indexed.
        // Interactive downloads index themselves; mirror batches do not, and
        // copies pinned before the index existed never saw either path. A small
        // bounded pass after each sync closes the gap without turning the sync
        // into an indexing storm.
        backfillOfflineTextIndex(client)
        return pushed.copy(
            failed = pushed.failed + pulled.failed,
            message = message,
            pulled = pulled.updated,
        )
    }

    /** Indexes extracted text for a few unindexed copies per pass. Best effort:
     * failures leave copies unindexed, which search reads as "no evidence". */
    private suspend fun backfillOfflineTextIndex(client: HostApi, limit: Int = 25) {
        try {
            val present = db.cacheDao().all().map { it.fileId }.toSet()
            db.offlineTextDao().indexedFileIds()
                .filter { it !in present }
                .forEach { db.offlineTextDao().delete(it) }
            db.offlineTextDao().indexStateFileIds()
                .filter { it !in present }
                .forEach { db.offlineTextDao().deleteIndexState(it) }
            // A row is honest only for the bytes it was built from: never
            // indexed, or re-downloaded since, both count as due.
            val states = db.offlineTextDao().indexStates().associate { it.fileId to it.contentHash }
            val due = db.cacheDao().all()
                .filter { states[it.fileId] != it.contentHash }
                .sortedBy { it.cachedAt }
                .take(limit)
            due.forEach { entry ->
                try {
                    val preview = client.textPreview(entry.fileId)
                    // Empty text still writes a row: a copy with nothing
                    // extractable is "indexed, no evidence", not a debt
                    // every later sync pass should keep paying for.
                    db.offlineTextDao().replace(entry.fileId, preview.text.take(MAX_INDEXED_TEXT_CHARS))
                    db.offlineTextDao().upsertIndexState(
                        com.docworkspace.app.data.OfflineTextIndexStateEntity(entry.fileId, entry.contentHash),
                    )
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
    }

    suspend fun syncPending(force: Boolean = false): Report = gate.withLock { syncPendingLocked(force, api()) }

    /**
     * A draft can exist without an outbox row: the editor wrote the journal and
     * the process died before the send, or the person saved and the send never
     * started. Queue every such draft so the normal push decides its fate. A
     * draft that already equals the copy the PC confirmed is not work and is
     * removed instead.
     */
    suspend fun adoptUnqueuedDrafts(): Int {
        var adopted = 0
        // A new keystroke must not land between the equality check and the
        // delete/queue decision; that interleaving used to be able to discard
        // or freeze the wrong snapshot while the editor was writing.
        DraftJournalLock.mutex.withLock {
            val held = db.outboxDao().all().map { it.fileId }.toSet()
            for (draft in db.draftDao().all()) {
                if (draft.fileId in held) continue
                val confirmed = db.cacheDao().find(draft.fileId)
                if (confirmed != null && confirmed.acknowledged && confirmed.localPath.isNotBlank()) {
                    val stored = runCatching {
                        java.io.File(confirmed.localPath).readBytes()
                    }.getOrNull()
                    if (stored != null && stored.contentEquals(draft.content.toByteArray(Charsets.UTF_8))) {
                        db.draftDao().delete(draft.fileId)
                        files.deleteJournal(draft.fileId)
                        continue
                    }
                }
                db.outboxDao().upsert(
                    OutboxEntity(
                        opId = UUID.randomUUID().toString(),
                        fileId = draft.fileId,
                        baseRev = draft.baseRev,
                        content = draft.content,
                        hostHash = null,
                        state = "QUEUED",
                        attempts = 0,
                        lastError = null,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                adopted++
            }
        }
        return adopted
    }

    private suspend fun syncPendingLocked(force: Boolean, client: HostApi?): Report {
        if (client == null) return Report(0, 0, 0, 0, "Not connected to your PC.")
        // A row still marked SYNCING belongs to a process that died mid-push.
        // Its op id and frozen payload survived, and the host is idempotent on
        // that id, so it goes back on the queue unchanged.
        db.outboxDao().requeueStale()
        var applied = 0
        var conflicts = 0
        var failed = 0
        var unknown = 0
        var waiting = 0
        for (queued in db.outboxDao().pending()) {
            val now = System.currentTimeMillis()
            // Respect the backoff window unless this run was requested by hand.
            // The row stays QUEUED, so nothing is lost by skipping it here.
            if (!force && queued.lastAttemptAt > 0 &&
                now < SyncRetry.dueAt(queued.lastAttemptAt, queued.attempts)
            ) {
                continue
            }
            val op = queued.copy(
                state = "SYNCING",
                attempts = queued.attempts + 1,
                lastAttemptAt = now,
            )
            db.outboxDao().update(op)
            val binaryPayload = op.payloadPath.isNotBlank()
            val payload = try {
                if (binaryPayload) {
                    OutboxPayload.backingFileFor(op)
                    null
                } else {
                    OutboxPayload.bytesFor(op)
                }
            } catch (error: IllegalStateException) {
                // A missing/changed local payload is not a network wait. Retry
                // cannot recreate the user's bytes, so this must become visible
                // and terminal rather than looping quietly forever.
                db.outboxDao().update(
                    latestOutbox(op).copy(state = "FAILED", lastError = error.message ?: "the saved bytes are unavailable"),
                )
                failed++
                continue
            }
            val request = OpPushRequest(
                opId = op.opId,
                fileId = op.fileId,
                baseRev = op.baseRev,
                kind = op.kind,
                contentB64 = if (binaryPayload) {
                    ""
                } else {
                    android.util.Base64.encodeToString(payload ?: ByteArray(0), android.util.Base64.NO_WRAP)
                },
                payloadSha256 = if (binaryPayload) op.payloadSha256.ifBlank { null } else null,
                rootId = op.rootId.ifBlank { null },
                dirPath = op.dirPath,
                name = op.fileName.ifBlank { null },
            )
            val result: OpResult = try {
                if (binaryPayload && (op.kind == KIND_CREATE_FILE || op.kind == KIND_REPLACE_CONTENT)) {
                    pushBinaryPayload(client, request, op)
                } else {
                    client.pushOp(request)
                }
            } catch (error: ApiException) {
                val queried = queryOutcome(client, op.opId)
                if (queried != null) {
                    when (handleResult(latestOutbox(op), queried)) {
                        Handling.APPLIED -> applied++
                        Handling.CONFLICT -> conflicts++
                        Handling.FAILED -> failed++
                        Handling.RETRY -> waiting++
                        Handling.UNKNOWN -> unknown++
                    }
                    continue
                }
                if (error.code in 400..499) {
                    db.outboxDao().update(latestOutbox(op).copy(state = "FAILED", lastError = error.message))
                    failed++
                } else {
                    db.outboxDao().update(latestOutbox(op).copy(state = "UNKNOWN", lastError = error.message))
                    unknown++
                }
                continue
            } catch (error: IOException) {
                when (SyncOutcome.classify(error)) {
                    // The socket was never opened, so the PC cannot have the
                    // edit. This is a wait, not an unknown outcome.
                    Delivery.NOT_SENT -> {
                        if (SyncRetry.exhausted(op.attempts)) {
                            // Bounded: stop burning battery and tell the person
                            // instead of hiding a permanently broken setup.
                            db.outboxDao().update(
                                latestOutbox(op).copy(
                                    state = "FAILED",
                                    lastError = "automatic retries stopped after ${op.attempts} attempts; tap Retry",
                                ),
                            )
                            failed++
                        } else {
                            db.outboxDao().update(
                                latestOutbox(op).copy(
                                    state = "QUEUED",
                                    lastError = "your PC was not reachable (${error.javaClass.simpleName})",
                                ),
                            )
                            waiting++
                        }
                    }
                    // The request may have arrived; only the host can settle it.
                    Delivery.AMBIGUOUS -> {
                        val queried = queryOutcome(client, op.opId)
                        if (queried != null) {
                            when (handleResult(latestOutbox(op), queried)) {
                                Handling.APPLIED -> applied++
                                Handling.CONFLICT -> conflicts++
                                Handling.FAILED -> failed++
                                Handling.RETRY -> waiting++
                                Handling.UNKNOWN -> unknown++
                            }
                        } else {
                            db.outboxDao().update(
                                latestOutbox(op).copy(
                                    state = "UNKNOWN",
                                    lastError = "the edit was sent but the PC's result could not be read",
                                ),
                            )
                            unknown++
                        }
                    }
                }
                continue
            }
            when (handleResult(latestOutbox(op), result)) {
                Handling.APPLIED -> applied++
                Handling.CONFLICT -> conflicts++
                Handling.FAILED -> failed++
                Handling.RETRY -> {
                    db.outboxDao().update(latestOutbox(op).copy(state = "QUEUED", lastError = result.detail))
                    waiting++
                }
                Handling.UNKNOWN -> unknown++
            }
        }
        val message = SyncOutcome.message(applied, conflicts, unknown, waiting, failed)
        return Report(applied, conflicts, failed, unknown, message, waiting = waiting)
    }


    /** Replaces cached share metadata only after the PC successfully reports a complete list. */
    private suspend fun refreshShares(client: HostApi) {
        val shares = client.roots().map { root ->
            ShareEntity(
                rootId = root.rootId,
                name = root.name,
                kind = root.kind,
                accessMode = root.accessMode,
                paused = root.paused,
                missing = root.missing,
                updatedAt = System.currentTimeMillis(),
            )
        }
        db.withTransaction {
            db.shareDao().clear()
            db.shareDao().upsertAll(shares)
        }
    }

    /**
     * Pulls PC-side changes into cached documents. Returns counts for the UI so
     * the user is told when the PC's original files replaced the local copy.
     */
    suspend fun pullChanges(client: MetadataRefreshClient): PullResult {
        var updated = 0
        var deleted = 0
        var failed = 0
        // Read the three "do not overwrite" sets once. This used to run three
        // queries per cached document on every sync; with 1,000 cached files
        // that was 3,000 Room round trips before the first network call.
        val drafts = db.draftDao().all().map { it.fileId }.toSet()
        val active = setOf("QUEUED", "SYNCING", "UNKNOWN", "ACKNOWLEDGED")
        val pending = db.outboxDao().all()
            .filter { it.state in active }
            .map { it.fileId }
            .toSet()
        val conflicted = db.conflictDao().open().map { it.fileId }.toSet()
        val candidates = db.cacheDao().all().filter { entry ->
            // Local work always wins: a draft or a queued op is not overwritten.
            entry.fileId !in drafts && entry.fileId !in pending && entry.fileId !in conflicted
        }
        if (candidates.isEmpty()) return PullResult(updated, deleted, failed)

        val batched = when (val load = loadMetadataBatch(client, candidates.map { it.fileId })) {
            BatchMetadataLoad.Unsupported -> null
            is BatchMetadataLoad.Ready -> load
        }
        for (entry in candidates) {
            if (batched?.transportFailures?.contains(entry.fileId) == true) {
                failed++
                continue
            }
            when (refreshEntry(client, entry, batched?.byFileId?.get(entry.fileId), batched != null)) {
                Refresh.UPDATED -> updated++
                Refresh.DELETED -> deleted++
                Refresh.UNCHANGED -> Unit
                Refresh.FAILED -> failed++
            }
        }
        return PullResult(updated, deleted, failed)
    }

    enum class Refresh { UNCHANGED, UPDATED, DELETED, FAILED }

    private sealed interface BatchMetadataLoad {
        data class Ready(
            val byFileId: Map<String, FileMetaBatchItem>,
            val transportFailures: Set<String>,
        ) : BatchMetadataLoad
        data object Unsupported : BatchMetadataLoad
    }

    /**
     * Ask once per 500 cached documents instead of once per document. A host
     * that predates the batch endpoint answers 404, and only that fact falls
     * back to the older per-file requests; malformed batch data is a failure,
     * not a reason to hide a contract problem.
     */
    private fun loadMetadataBatch(client: MetadataRefreshClient, fileIds: List<String>): BatchMetadataLoad {
        val byFileId = mutableMapOf<String, FileMetaBatchItem>()
        var confirmedCount = 0
        try {
            for (chunk in fileIds.chunked(META_BATCH_SIZE)) {
                val response = client.metaBatch(chunk)
                for (item in response.files) {
                    if (item.fileId.isNotBlank()) byFileId[item.fileId] = item
                }
                confirmedCount += chunk.size
            }
        } catch (error: ApiException) {
            if (confirmedCount == 0 && (error.code == 404 || error.code == 405)) {
                return BatchMetadataLoad.Unsupported
            }
            return BatchMetadataLoad.Ready(byFileId, fileIds.drop(confirmedCount).toSet())
        } catch (_: IOException) {
            return BatchMetadataLoad.Ready(byFileId, fileIds.drop(confirmedCount).toSet())
        } catch (_: Exception) {
            return BatchMetadataLoad.Ready(byFileId, fileIds.drop(confirmedCount).toSet())
        }
        return BatchMetadataLoad.Ready(byFileId, emptySet())
    }

    private suspend fun markHostDeleted(entry: CacheEntry): Refresh {
        // The PC no longer has this file. Keep local bytes, but stop claiming
        // they are current. Only the transition is news; repeating the same
        // alarm on every sync would teach people to ignore a real deletion.
        if (entry.hostDeleted) return Refresh.UNCHANGED
        db.cacheDao().upsert(entry.copy(hostDeleted = true))
        return Refresh.DELETED
    }

    private suspend fun refreshEntry(
        client: MetadataRefreshClient,
        entry: CacheEntry,
        batchItem: FileMetaBatchItem? = null,
        usingBatch: Boolean = false,
    ): Refresh {
        if (usingBatch) {
            val item = batchItem ?: return Refresh.FAILED
            when (item.status) {
                "MISSING" -> return markHostDeleted(entry)
                "UNAVAILABLE" -> return Refresh.FAILED
                "OK" -> Unit
                else -> return Refresh.FAILED
            }
            val meta = item.metaOrNull() ?: return Refresh.FAILED
            return refreshEntryWithMeta(client, entry, meta)
        }
        return try {
            refreshEntryWithMeta(client, entry, client.meta(entry.fileId))
        } catch (error: ApiException) {
            if (error.code == 404 || error.code == 410) markHostDeleted(entry) else Refresh.FAILED
        } catch (_: IOException) {
            Refresh.FAILED
        }
    }

    private suspend fun refreshEntryWithMeta(
        client: MetadataRefreshClient,
        entry: CacheEntry,
        meta: FileMetaDto,
    ): Refresh {
        return try {
            val sameContent = meta.contentHash.isNotBlank() && meta.contentHash == entry.contentHash
            if (sameContent) {
                if (meta.rev != entry.rev || entry.hostDeleted) {
                    db.cacheDao().upsert(entry.copy(rev = meta.rev, hostDeleted = false))
                }
                return Refresh.UNCHANGED
            }
            val target = files.fileFor(entry)
            val staging = files.tempFor(target)
            val download = try {
                // Bytes already verified on this phone are most of the file:
                // ask for only the blocks that differ, promoted solely on an
                // exact SHA-256 match — anything less silently means the whole
                // download below.
                val deltaResult = if (meta.size >= com.docworkspace.app.core.DeltaSync.MIN_BYTES &&
                    meta.size <= com.docworkspace.app.core.DeltaSync.MAX_BYTES &&
                    entry.size > 0 && target.exists() && entry.size == target.length()
                ) {
                    try {
                        client.deltaDownload(entry.fileId, target, entry.size, staging)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                deltaResult ?: client.downloadTo(entry.fileId, staging, expectedSize = meta.size, onProgress = { _, _ -> })
            } catch (error: Exception) {
                val goneOnHost = error is ApiException && (error.code == 404 || error.code == 410)
                if (goneOnHost || meta.size <= HostApi.WHOLE_RESPONSE_MAX_BYTES) files.deleteTempAndProgress(staging)
                throw error
            }
            if (meta.size > 0 && download.size != meta.size) {
                files.deleteTempAndProgress(staging)
                return Refresh.FAILED
            }
            files.promote(staging, target)
            db.cacheDao().upsert(
                entry.copy(
                    size = download.size,
                    rev = if (download.rev > 0) download.rev else meta.rev,
                    contentHash = download.contentHash.ifBlank { meta.contentHash },
                    localSha256 = download.sha256,
                    lastAccess = System.currentTimeMillis(),
                    acknowledged = true,
                    hostDeleted = false,
                ),
            )
            Refresh.UPDATED
        } catch (error: ApiException) {
            if (error.code == 404 || error.code == 410) {
                markHostDeleted(entry)
            } else {
                Refresh.FAILED
            }
        } catch (_: IOException) {
            Refresh.FAILED
        }
    }

    /** Pull one document (used when it is opened) — true if the bytes changed. */
    suspend fun refreshDocument(client: MetadataRefreshClient, fileId: String): Boolean =
        refreshDocumentOutcome(client, fileId) == Refresh.UPDATED

    /** Detailed enough for callers to distinguish “nothing changed” from a dead route. */
    suspend fun refreshDocumentOutcome(client: MetadataRefreshClient, fileId: String): Refresh {
        val entry = db.cacheDao().find(fileId) ?: return Refresh.UNCHANGED
        if (db.draftDao().find(fileId) != null) return Refresh.UNCHANGED
        if (db.outboxDao().activeFor(fileId) != null) return Refresh.UNCHANGED
        return refreshEntry(client, entry)
    }

    /** Progress is written during chunked upload; state transitions must never roll it back. */
    private suspend fun latestOutbox(op: OutboxEntity): OutboxEntity = db.outboxDao().find(op.opId) ?: op

    private fun uploadRejection(opId: String, state: UploadStateDto): OpResult? {
        if (state.status != "REJECTED" && state.error == null) return null
        return OpResult(
            status = "REJECTED",
            opId = opId,
            error = state.error ?: "UPLOAD_REJECTED",
            detail = state.detail ?: "the PC refused this upload",
        )
    }

    /**
     * Large binary creates and replacements use resumable host-side staging.
     * The outbox row, copied payload and SHA-256 are immutable; every retry
     * first asks the PC how many bytes it has confirmed, so a lost response
     * cannot duplicate a chunk. Completion then uses the same durable operation
     * id and optimistic-lock rules as the legacy small-payload path.
     */
    private suspend fun pushBinaryPayload(client: HostApi, request: OpPushRequest, op: OutboxEntity): OpResult {
        try {
            return pushBinaryPayloadWithOptionalResume(client, request, op)
        } catch (error: ApiException) {
            // A pinned 404 means the PC genuinely does not know the resumable
            // routes (normally an older host). That is not a network wait:
            // retrying the same missing endpoint forever would hide the upgrade
            // the user needs. 401/403 is likewise a terminal access fact for
            // this attempt. Offset conflicts are different: they are the resume
            // protocol doing its job and are rethrown for the normal retry.
            if (error.code != 409 && error.code in 400..499) {
                return OpResult(
                    status = "REJECTED",
                    opId = op.opId,
                    error = "UPLOAD_ENDPOINT_UNAVAILABLE",
                    detail = if (error.code == 404 && op.kind == KIND_REPLACE_CONTENT) {
                        "This PC does not understand resumable replacement uploads yet. Update DocWorkspace on the PC, then retry."
                    } else if (error.code == 404) {
                        "This PC does not understand resumable uploads yet. Update DocWorkspace on the PC, then retry."
                    } else {
                        "The PC refused the upload request. Check this phone's pairing and access."
                    },
                )
            }
            throw error
        }
    }

    private suspend fun pushBinaryPayloadWithOptionalResume(client: HostApi, request: OpPushRequest, op: OutboxEntity): OpResult {
        val payload = File(op.payloadPath)
        if (payload.length() <= ImportPlan.SINGLE_REQUEST_MAX_BYTES) {
            return client.pushBinaryOp(request, payload)
        }
        if (op.payloadSha256.length != 64) {
            throw IOException("this binary payload was queued before end-to-end integrity hashing and cannot resume safely")
        }
        val initiated = client.initiateUpload(
            UploadInitiateRequest(
                opId = op.opId,
                rootId = op.rootId,
                dirPath = op.dirPath,
                name = op.fileName,
                size = payload.length(),
                sha256 = op.payloadSha256,
                kind = op.kind,
                fileId = if (op.kind == KIND_REPLACE_CONTENT) op.fileId else null,
                baseRev = if (op.kind == KIND_REPLACE_CONTENT) op.baseRev else 0,
            ),
        )
        uploadRejection(op.opId, initiated)?.let { return it }
        if (initiated.received < 0 || initiated.received > payload.length()) {
            throw IOException("the PC reported impossible upload progress")
        }
        var sent = initiated.received
        db.outboxDao().updateUploadProgress(op.opId, sent)
        val chunkBytes = 4L * 1024 * 1024
        while (sent < payload.length()) {
            val amount = minOf(chunkBytes, payload.length() - sent)
            val before = sent
            val chunk = client.uploadChunk(op.opId, payload, sent, amount)
            uploadRejection(op.opId, chunk)?.let { return it }
            sent = chunk.received
            if (sent < 0 || sent > payload.length() || sent <= before) {
                throw IOException("the PC did not advance the resumable upload")
            }
            db.outboxDao().updateUploadProgress(op.opId, sent)
        }
        return client.completeUpload(op.opId)
    }

    private suspend fun queryOutcome(client: HostApi, opId: String): OpResult? =
        try {
            client.queryOp(opId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private enum class Handling { APPLIED, CONFLICT, FAILED, RETRY, UNKNOWN }

    private suspend fun handleResult(op: OutboxEntity, result: OpResult): Handling =
        when (result.status) {
            "APPLIED" -> {
                // Host committed. Record that durably before touching local
                // state, so a crash here resumes reconciliation instead of
                // re-sending the edit as if it had never landed.
                db.outboxDao().update(op.copy(state = "ACKNOWLEDGED", hostHash = result.contentHash))
                try {
                    if (op.kind == KIND_CREATE_FILE || op.kind == KIND_CREATE_FOLDER) {
                        reconcileCreate(op, result)
                    } else {
                        reconcile(op, result.newRev, result.contentHash ?: "", result.currentHash)
                    }
                    Handling.APPLIED
                } catch (error: Exception) {
                    // The PC has the bytes; only the local copy is unfinished.
                    // The op id is unchanged, so retrying stays idempotent.
                    db.outboxDao().update(
                        op.copy(
                            state = "ACKNOWLEDGED",
                            lastError = "the PC has the edit; finishing the local copy (${error.javaClass.simpleName})",
                        ),
                    )
                    Handling.RETRY
                }
            }
            "CONFLICT" -> {
                recordConflict(op, result)
                Handling.CONFLICT
            }
            "REJECTED" -> {
                db.outboxDao().update(
                    op.copy(
                        state = "FAILED",
                        lastError = result.detail ?: result.error ?: "rejected",
                        lastErrorCode = result.error.orEmpty(),
                    ),
                )
                Handling.FAILED
            }
            "IN_PROGRESS" -> {
                if (SyncRetry.exhausted(op.attempts)) {
                    db.outboxDao().update(
                        op.copy(
                            state = "FAILED",
                            lastError = "the PC has not finished this edit; open Sync details",
                        ),
                    )
                    Handling.FAILED
                } else {
                    db.outboxDao().update(op.copy(state = "QUEUED"))
                    Handling.RETRY
                }
            }
            "NOT_FOUND" -> {
                // No durable intent on the host: it never received this op, so
                // the identical id and payload are safe to send again.
                db.outboxDao().update(op.copy(state = "QUEUED", lastError = "not received by the PC yet"))
                Handling.RETRY
            }
            "UNKNOWN_RECOVERY" -> {
                db.outboxDao().update(
                    op.copy(
                        state = "UNKNOWN",
                        lastError = "the PC has the edit but cannot yet prove it was written; it needs recovery",
                    ),
                )
                Handling.UNKNOWN
            }
            else -> {
                db.outboxDao().update(op.copy(state = "UNKNOWN", lastError = result.error ?: "unrecognised status"))
                Handling.UNKNOWN
            }
        }

    internal suspend fun reconcile(op: OutboxEntity, newRev: Long, hash: String, hostHash: String?) {
        val entry = db.cacheDao().find(op.fileId)
        val target = entry?.let { files.fileFor(it) } ?: files.cacheFile(op.fileId, displayNameFor(op.fileId))
        val binaryPayload = op.payloadPath.isNotBlank()
        val payloadSize: Long
        val payloadSha256: String
        if (binaryPayload) {
            // Large opaque replacements must stay streaming end to end. Reading
            // them into a ByteArray here would reintroduce the memory ceiling the
            // resumable transport just removed.
            val source = OutboxPayload.backingFileFor(op)
            payloadSha256 = files.copyAtomicVerifiedSynced(source, target, op.payloadSha256)
            payloadSize = source.length()
        } else {
            val bytes = OutboxPayload.bytesFor(op)
            files.writeSynced(target, bytes)
            payloadSize = bytes.size.toLong()
            payloadSha256 = sha256Bytes(bytes)
        }
        val base = entry ?: CacheEntry(
            fileId = op.fileId,
            hostId = db.hostDao().first()?.id ?: "",
            rootId = "",
            relPath = displayNameFor(op.fileId),
            name = displayNameFor(op.fileId),
            size = payloadSize,
            rev = newRev,
            contentHash = hash.ifBlank { hostHash.orEmpty() },
            localPath = target.absolutePath,
            cachedAt = System.currentTimeMillis(),
            lastAccess = System.currentTimeMillis(),
            pinned = false,
            pinReason = null,
        )
        // Publish the local-commit proof before the cache revision becomes
        // visible. A journal writer in the narrow gap must either see both
        // facts or neither; seeing the new revision without the proof would
        // recreate the false conflict this tracker prevents.
        LocalCommitTracker.record(op.fileId, newRev)
        db.cacheDao().upsert(
            base.copy(
                rev = newRev,
                contentHash = hash.ifBlank { hostHash.orEmpty() },
                size = payloadSize,
                localSha256 = payloadSha256,
                localPath = target.absolutePath,
                lastAccess = System.currentTimeMillis(),
                acknowledged = true,
            ),
        )
        DraftJournalLock.mutex.withLock {
            // Retiring the operation and rebasing the still-newer draft is one
            // queueing invariant. If the delete happens before taking this
            // lock, a manual send can slip into the gap, see no active op and
            // queue the same newer bytes against the old base revision while
            // this reconciliation queues them against the new one. The stale
            // copy then loses to the intermediate commit and becomes a false
            // conflict. Keep the transition atomic for every journal writer.
            db.outboxDao().delete(op.opId)
            val draft = db.draftDao().find(op.fileId)
            if (draft != null) {
                if (draft.content == op.content) {
                    // Both representations must retire together. Leaving the
                    // atomic journal behind would resurrect an edit the PC has
                    // already committed as though it were still unsent work.
                    files.deleteJournal(op.fileId)
                    db.draftDao().delete(op.fileId)
                } else {
                    // An autosave landed while this operation was in flight. Keeping
                    // it only as a draft left the newest text unsent until the next
                    // keystroke, so the PC stayed behind. Queue it under its own op
                    // id against the revision the PC just confirmed; the fresh id
                    // is required because this one is already committed. Rebase the
                    // journal metadata first so crash recovery cannot revive it
                    // against the old revision.
                    val updated = draft.copy(baseRev = newRev)
                    files.writeAtomicSynced(files.journalMetaFile(op.fileId), newRev.toString())
                    db.draftDao().upsert(updated)
                    db.outboxDao().upsert(
                        OutboxEntity(
                            opId = UUID.randomUUID().toString(),
                            fileId = op.fileId,
                            baseRev = newRev,
                            content = updated.content,
                            hostHash = null,
                            state = "QUEUED",
                            attempts = 0,
                            lastError = null,
                            createdAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        if (op.payloadPath.isNotBlank()) {
            // The cache copy is now the verified local representation. Delete
            // staging only after the outbox row has retired; before that point
            // it is still needed for an idempotent retry.
            OutboxPayload.deleteFor(op)
        }
    }

    /**
     * A created file needs a cache row under the host's own id, never the local
     * placeholder used while it was queued. The local bytes are the bytes that
     * were sent, so the verified copy is written once and acknowledged.
     */
    private suspend fun reconcileCreate(op: OutboxEntity, result: OpResult) {
        if (op.kind == KIND_CREATE_FOLDER) {
            db.outboxDao().delete(op.opId)
            return
        }
        val fileId = result.fileId?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("the PC created the file but returned no id")
        val name = result.name?.takeIf { it.isNotBlank() } ?: op.fileName
        val relPath = if (op.dirPath.isBlank()) name else "${op.dirPath}/$name"
        val target = files.cacheFile(fileId, name)
        val size = if (op.payloadPath.isNotBlank()) {
            val source = OutboxPayload.backingFileFor(op)
            files.copyAtomicVerifiedSynced(source, target, op.payloadSha256)
            source.length()
        } else {
            val bytes = op.content.toByteArray(Charsets.UTF_8)
            files.writeSynced(target, bytes)
            bytes.size.toLong()
        }
        val existing = db.cacheDao().find(fileId)
        val now = System.currentTimeMillis()
        val entry = (existing ?: CacheEntry(
            fileId = fileId,
            hostId = db.hostDao().first()?.id ?: "",
            rootId = op.rootId,
            relPath = relPath,
            name = name,
            size = size,
            rev = result.newRev,
            contentHash = result.contentHash.orEmpty(),
            localPath = target.absolutePath,
            cachedAt = now,
            lastAccess = now,
            pinned = false,
            pinReason = null,
        )).copy(
            size = size,
            rev = if (result.newRev > 0) result.newRev else 1,
            contentHash = result.contentHash.orEmpty(),
            localPath = target.absolutePath,
            rootId = op.rootId,
            relPath = relPath,
            name = name,
            lastAccess = now,
            acknowledged = true,
            hostDeleted = false,
        )
        db.cacheDao().upsert(entry)
        db.outboxDao().delete(op.opId)
        // The verified cache row now owns the bytes; the import staging copy
        // must not count as a second copy in storage forever.
        OutboxPayload.deleteFor(op)
    }

    private suspend fun displayNameFor(fileId: String): String =
        db.cacheDao().find(fileId)?.name ?: "document-$fileId"

    internal suspend fun recordConflict(op: OutboxEntity, result: OpResult) {
        val existing = db.conflictDao().openFor(op.fileId)
        val entry = db.cacheDao().find(op.fileId)
        val name = entry?.name ?: result.conflictName ?: "document"
        val binaryPayload = op.payloadPath.isNotBlank()
        db.conflictDao().insert(
            ConflictEntity(
                id = existing?.id ?: UUID.randomUUID().toString(),
                fileId = op.fileId,
                name = name,
                // Binary bytes cannot be represented as UTF-8 text. Their durable
                // payload path is the evidence; text keeps the historical column.
                localContent = if (binaryPayload) "" else op.content,
                localBaseRev = op.baseRev,
                hostRev = if (result.currentRev > 0) result.currentRev else result.newRev,
                hostHash = result.currentHash ?: result.contentHash,
                reason = result.detail ?: result.error ?: "host revision changed",
                createdAt = System.currentTimeMillis(),
                resolvedAt = null,
                localPayloadPath = if (binaryPayload) op.payloadPath else "",
                localPayloadBytes = if (binaryPayload) op.payloadBytes else 0,
                localPayloadSha256 = if (binaryPayload) op.payloadSha256 else "",
            ),
        )
        if (!binaryPayload) {
            // Preserve the phone-side bytes independently without overwriting the
            // verified cached PC copy. The draft journal and conflict row already
            // carry the text; this separate file is belt-and-braces recovery, not
            // the document representation used for integrity accounting.
            // This is a redundant backup, not the primary record: the conflict row,
            // draft journal and frozen outbox payload must still be enough when the
            // disk is full. Never let the extra copy turn a proven conflict into an
            // ambiguous sync transport failure.
            runCatching { files.writeAtomicSynced(files.conflictFile(op.fileId), op.content) }
        }
        db.outboxDao().update(
            op.copy(state = "FAILED", lastError = "conflict awaiting resolution", hostHash = result.contentHash),
        )
    }

    /** Retires only the conflict-marker rows for one document, never unrelated failures. */
    internal suspend fun retireResolvedConflictOps(fileId: String) {
        db.outboxDao().deleteResolvedConflictMarkers(fileId)
    }

    /** Explicit user choice: overwrite the host with the local version. */
    suspend fun keepMine(conflict: ConflictEntity): Report {
        // Reaching the host is the queue's job: a failed attempt leaves the op
        // in place, which is exactly what the conflict screen has to show. A
        // separate liveness request here used to run after the decision had
        // already been recorded, and could turn a completed choice into an
        // error dialog.
        val binaryPayload = conflict.localPayloadPath.isNotBlank()
        var payloadBytes = 0L
        if (binaryPayload) {
            val payload = File(conflict.localPayloadPath)
            if (!payload.isFile || payload.length() != conflict.localPayloadBytes) {
                return Report(
                    0,
                    0,
                    1,
                    0,
                    "The saved binary version is missing or changed on this phone, so it was not sent. The conflict remains visible.",
                )
            }
            if (conflict.localPayloadSha256.length != 64 || !sha256File(payload).equals(conflict.localPayloadSha256, ignoreCase = true)) {
                return Report(
                    0,
                    0,
                    1,
                    0,
                    "The saved binary version failed its integrity check, so it was not sent. The conflict remains visible.",
                )
            }
            payloadBytes = payload.length()
        }
        api() ?: return Report(0, 0, 0, 0, "Not connected to your PC.")
        val op = OutboxEntity(
            opId = UUID.randomUUID().toString(),
            fileId = conflict.fileId,
            baseRev = conflict.hostRev,
            content = if (binaryPayload) "" else conflict.localContent,
            hostHash = null,
            state = "QUEUED",
            attempts = 0,
            lastError = null,
            createdAt = System.currentTimeMillis(),
            kind = KIND_REPLACE_CONTENT,
            fileName = conflict.name,
            payloadPath = if (binaryPayload) conflict.localPayloadPath else "",
            payloadBytes = if (binaryPayload) payloadBytes else 0,
            payloadSha256 = if (binaryPayload) conflict.localPayloadSha256 else "",
        )
        if (binaryPayload) {
            // Binary payloads are already durable byte files; writing them into
            // the UTF-8 text journal would corrupt them before sync even began.
            db.outboxDao().upsert(op)
        } else {
            DraftJournalLock.mutex.withLock {
                files.writeAtomicSynced(files.journalMetaFile(conflict.fileId), conflict.hostRev.toString())
                files.writeAtomicSynced(files.journalFile(conflict.fileId), conflict.localContent)
                db.draftDao().upsert(
                    DraftEntity(
                        fileId = conflict.fileId,
                        baseRev = conflict.hostRev,
                        content = conflict.localContent,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                db.outboxDao().upsert(op)
            }
        }
        val report = syncPending()
        // Only a deleted outbox row proves the PC took these bytes: reconcile
        // removes it after an APPLIED reply. A row still queued, unknown or
        // failed means the choice has not reached the PC, so the conflict must
        // stay on screen instead of disappearing into a silent retry.
        if (db.outboxDao().find(op.opId) == null) {
            retireResolvedConflictOps(conflict.fileId)
            db.conflictDao().resolve(conflict.id, System.currentTimeMillis())
            files.deleteConflict(conflict.fileId)
        }
        return report
    }

    /** Explicit user choice: take the PC version, discard the local edit. */
    suspend fun keepHost(conflict: ConflictEntity): Boolean {
        val client = api() ?: return false
        val entry = db.cacheDao().find(conflict.fileId)
        val target = entry?.let { files.fileFor(it) } ?: files.cacheFile(conflict.fileId, conflict.name)
        val staging = files.tempFor(target)
        val download = try {
            client.downloadTo(conflict.fileId, staging, expectedSize = 0, onProgress = { _, _ -> })
        } catch (_: IOException) {
            files.deleteTempAndProgress(staging)
            return false
        } catch (_: ApiException) {
            files.deleteTempAndProgress(staging)
            return false
        }
        files.promote(staging, target)
        val current = entry ?: CacheEntry(
            fileId = conflict.fileId,
            hostId = db.hostDao().first()?.id ?: "",
            rootId = "",
            relPath = conflict.name,
            name = conflict.name,
            size = download.size,
            rev = download.rev,
            contentHash = download.contentHash,
            localPath = target.absolutePath,
            cachedAt = System.currentTimeMillis(),
            lastAccess = System.currentTimeMillis(),
            pinned = false,
            pinReason = null,
        )
        db.cacheDao().upsert(
            current.copy(
                size = download.size,
                rev = download.rev,
                contentHash = download.contentHash,
                localPath = target.absolutePath,
                lastAccess = System.currentTimeMillis(),
                acknowledged = true,
            ),
        )
        // The user has chosen the PC copy. If the fsynced journal survives
        // while only the Room row is deleted, startup recovery will faithfully
        // rebuild the rejected edit as a new draft. Both representations of the
        // losing main-document edit must retire together; the separate host
        // conflict file is the retained copy.
        DraftJournalLock.mutex.withLock {
            files.deleteJournal(conflict.fileId)
            db.draftDao().delete(conflict.fileId)
            db.outboxDao().activeFor(conflict.fileId)?.let { db.outboxDao().delete(it.opId) }
        }
        retireResolvedConflictOps(conflict.fileId)
        db.conflictDao().resolve(conflict.id, System.currentTimeMillis())
        files.deleteConflict(conflict.fileId)
        if (conflict.localPayloadPath.isNotBlank()) {
            // The user explicitly ruled this version out; remove the separate
            // binary staging bytes after the resolution is durable.
            files.delete(File(conflict.localPayloadPath))
        }
        return true
    }

    /**
     * Keep both versions: the losing local bytes are written to a visible local
     * copy (the PC copy stays authoritative for the document itself). Binary
     * copies are streamed and verified instead of decoded as text.
     */
    suspend fun keepBoth(conflict: ConflictEntity): Boolean {
        val copyName = ConflictNaming.uniqueCopyName(
            conflict.name,
            System.currentTimeMillis(),
            files.existingNames(),
        )
        val target = files.copyFile(copyName)
        if (conflict.localPayloadPath.isNotBlank()) {
            val source = File(conflict.localPayloadPath)
            if (!source.isFile || source.length() != conflict.localPayloadBytes) return false
            if (conflict.localPayloadSha256.length != 64 || !sha256File(source).equals(conflict.localPayloadSha256, ignoreCase = true)) {
                return false
            }
            files.copyAtomicSynced(source, target)
            if (!sha256File(target).equals(conflict.localPayloadSha256, ignoreCase = true)) {
                files.delete(target)
                return false
            }
        } else {
            files.writeSynced(target, conflict.localContent)
        }
        if (!keepHost(conflict)) return false
        return true
    }

    /**
     * Everything the phone still owes the PC, phrased for the recovery
     * surface. Read-only: it never changes an operation's state.
     */
    suspend fun issues(): List<SyncIssue> =
        db.outboxDao().all()
            // A conflict marker is bookkeeping for a decision already shown in
            // Review. Listing it again as an independent owed edit makes the
            // recovery surface noisier without giving the person another action.
            .filterNot { HomeAttentionPolicy.isConflictMarker(it.state, it.lastError) }
            .map { op ->
                SyncIssue(
                    opId = op.opId,
                    fileId = op.fileId,
                    name = db.cacheDao().find(op.fileId)?.name
                        ?: op.fileName.ifBlank { "New item" },
                    baseRev = op.baseRev,
                    state = op.state,
                    stage = SyncOutcome.stage(op.state),
                    attempts = op.attempts,
                    detail = op.lastError,
                )
            }

    suspend fun retryUnknown(): Report = gate.withLock {
        for (op in db.outboxDao().all()) {
            if (op.state == "UNKNOWN") {
                db.outboxDao().update(op.copy(state = "QUEUED"))
            }
        }
        syncPendingLocked(force = true, client = api())
    }

    /**
     * Manual Retry. Requeues work that gave up, but never a row that belongs to
     * an open conflict: that needs Keep mine / Keep the PC copy / Keep both, not
     * a blind resend.
     */
    suspend fun retryFailed(): Int = gate.withLock {
        var count = 0
        for (op in db.outboxDao().failed()) {
            if (db.conflictDao().openFor(op.fileId) != null) continue
            db.outboxDao().update(
                op.copy(state = "QUEUED", attempts = 0, lastAttemptAt = 0, lastError = null, lastErrorCode = ""),
            )
            count++
        }
        count
    }

    suspend fun host(): HostEntity? = db.hostDao().first()

    private fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** One sync per process: WorkManager and the UI must not race the queue. */
        val gate = Mutex()
        const val KIND_CREATE_FILE = "create_file"
        const val KIND_CREATE_FOLDER = "create_folder"
        const val KIND_REPLACE_CONTENT = "replace_content"
        internal const val META_BATCH_SIZE = 500
    }
}
