package com.docworkspace.app.sync

import com.docworkspace.app.core.MirrorScope
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.MirrorEntity
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.net.HostApi
import androidx.room.withTransaction
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps an approved share, or one folder scope inside it, on the phone.
 *
 * The rules are the same as every other download in this app, only repeated:
 * bytes go to a sibling temp file, are verified against the PC's size, and are
 * promoted into place before the cache row claims them. A file with a local
 * draft or a queued edit is never replaced. Progress lives in Room, so a pass
 * survives a process death and resumes from what is already verified.
 *
 * Two modes: [MODE_ONCE] downloads what is missing now, [MODE_KEEP] additionally
 * pulls files created on the PC later — that is what makes \"create on Windows,
 * edit on the phone\" work without hunting for a refresh button.
 */
class MirrorEngine(
    private val db: AppDatabase,
    private val files: FileStore,
    private val api: suspend () -> HostApi?,
    private val quotaBytes: () -> Long,
) {

    data class Plan(
        val files: List<EntryDto>,
        val pending: List<EntryDto>,
        val totalBytes: Long,
        val pendingBytes: Long,
        val truncated: Boolean,
        /** Indexed on the PC but not yet by it: no id, so not transferable. */
        val unindexed: Int,
        /** What this phone may still add: the smaller of quota and free disk. */
        val roomBytes: Long,
    ) {
        val present: Int get() = files.size - pending.size
    }

    data class Report(
        val downloaded: Int,
        val skipped: Int,
        val failed: Int,
        val bytes: Long,
        val state: String,
        val message: String?,
    )

    companion object {
        const val MODE_ONCE = "ONCE"
        const val MODE_KEEP = "KEEP"

        const val STATE_QUEUED = "QUEUED"
        const val STATE_RUNNING = "RUNNING"
        const val STATE_PAUSED = "PAUSED"
        const val STATE_DONE = "DONE"
        const val STATE_CANCELLED = "CANCELLED"

        /** One pass never runs forever: the next sync continues where this one stopped. */
        const val KEEP_UP_BATCH = 25

        /**
         * One pass at a time per process. The UI, a periodic sync and a resume
         * must not download the same file twice or interleave job rows.
         */
        private val gate = Mutex()
        private val activeScopes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        private fun scopeKey(rootId: String, dirPath: String): String = "$rootId\u0000$dirPath"

        private fun count(value: Int): String = NumberFormat.getIntegerInstance().format(value)
    }

    suspend fun plan(rootId: String, dirPath: String): Result<Plan> = runCatching {
        val client = requireClient()
        planWith(client, rootId, dirPath)
    }

    private suspend fun planWith(client: HostApi, rootId: String, dirPath: String): Plan {
        val listing = client.allFilesComplete(rootId, dirPath.trim('/'))
        val entries = db.cacheDao().all().associateBy { it.fileId }
        val drafts = db.draftDao().all().map { it.fileId }.toSet()
        val busy = db.outboxDao().all()
            .filter { it.state in ACTIVE_OUTBOX }
            .map { it.fileId }
            .toSet()
        val transferable = listing.files.filter { !it.fileId.isNullOrBlank() }
        val pending = transferable.filter { file ->
            val id = file.fileId ?: return@filter false
            if (id in drafts || id in busy) return@filter false
            val entry = entries[id]
            entry == null ||
                entry.rev != file.rev ||
                entry.contentHash != (file.contentHash ?: "") ||
                !File(entry.localPath).isFile
        }
        return Plan(
            files = transferable,
            pending = pending,
            totalBytes = transferable.sumOf { it.size.coerceAtLeast(0) },
            pendingBytes = pending.sumOf { it.size.coerceAtLeast(0) },
            truncated = listing.truncated,
            unindexed = listing.files.size - transferable.size,
            // Stated before anything is downloaded, so the person never starts a
            // pass that storage policy will halt on the first file.
            roomBytes = minOf(
                (quotaBytes() - files.usedBytes()).coerceAtLeast(0),
                (files.freeBytes() - StoragePolicy.JOURNAL_RESERVE_BYTES).coerceAtLeast(0),
            ),
        )
    }

    private fun partialBytesByFile(plan: Plan, durablePartials: Map<String, Long>): Map<String, Long> =
        plan.pending.mapNotNull { file ->
            val id = file.fileId ?: return@mapNotNull null
            val confirmed = durablePartials[id] ?: 0L
            if (confirmed > 0) id to confirmed else null
        }.toMap()

    private fun initialPartialBytes(plan: Plan): Long =
        partialBytesByFile(plan, files.confirmedPartialBytesByFileId()).values.sum()

    /** Writes the durable intent before waiting for the transfer gate. */
    suspend fun start(rootId: String, rootName: String, dirPath: String, mode: String): Report {
        val scope = dirPath.trim('/')
        val existing = db.mirrorDao().find(rootId, scope)
        if (existing?.state == STATE_RUNNING && scopeKey(rootId, scope) in activeScopes) {
            return Report(0, 0, 0, 0, STATE_RUNNING, existing.message)
        }
        val now = System.currentTimeMillis()
        val requested = (existing ?: MirrorEntity(
            rootId = rootId,
            rootName = rootName,
            dirPath = scope,
            mode = mode,
            state = STATE_QUEUED,
            total = 0,
            done = 0,
            skipped = 0,
            failed = 0,
            bytesTotal = 0,
            bytesDone = 0,
            message = null,
            updatedAt = now,
        )).copy(
            rootName = rootName,
            mode = mode,
            state = STATE_QUEUED,
            message = "Waiting to start",
            updatedAt = now,
        )
        db.mirrorDao().upsert(requested)

        return gate.withLock {
            val current = db.mirrorDao().find(rootId, scope)
                ?: return@withLock Report(0, 0, 0, 0, STATE_CANCELLED, "Stopped before it started")
            if (current.state != STATE_QUEUED) {
                return@withLock Report(0, 0, 0, 0, current.state, current.message)
            }
            val client = api()
            if (client == null) {
                markQueued(current, "Waiting for your PC. Nothing was lost.")
                return@withLock Report(0, 0, 0, 0, STATE_QUEUED, "Waiting for your PC. Nothing was lost.")
            }
            val plan = try {
                planWith(client, rootId, scope)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isConnectionFailure(error)) {
                    val message = failureText(error) + " It will continue automatically."
                    markQueued(current, message)
                    return@withLock Report(0, 0, 0, 0, STATE_QUEUED, message)
                }
                pause(current, failureText(error))
                return@withLock Report(0, 0, 0, 0, STATE_PAUSED, failureText(error))
            }
            val job = db.withTransaction {
                val stillQueued = db.mirrorDao().find(rootId, scope)
                if (stillQueued?.state != STATE_QUEUED) {
                    null
                } else {
                    stillQueued.copy(
                        state = STATE_RUNNING,
                        total = plan.files.size,
                        done = plan.present,
                        skipped = 0,
                        failed = 0,
                        bytesTotal = plan.totalBytes,
                        bytesDone = plan.totalBytes - plan.pendingBytes + initialPartialBytes(plan),
                        message = if (plan.truncated) "The PC listed the first 5,000 files only" else null,
                        updatedAt = System.currentTimeMillis(),
                    ).also { db.mirrorDao().upsert(it) }
                }
            }
            if (job == null) {
                val currentDecision = db.mirrorDao().find(rootId, scope)
                return@withLock Report(
                    0,
                    0,
                    0,
                    0,
                    currentDecision?.state ?: STATE_CANCELLED,
                    currentDecision?.message,
                )
            }
            val activeKey = scopeKey(job.rootId, job.dirPath)
            activeScopes.add(activeKey)
            try {
                runLocked(job, Int.MAX_VALUE, client)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                queueIfStillRunning(job)
                throw cancelled
            } finally {
                activeScopes.remove(activeKey)
            }
        }
    }

    /** Resume after a pause, the app restarting, or a storage limit bump. */
    suspend fun resume(rootId: String, dirPath: String): Report {
        val scope = dirPath.trim('/')
        val job = db.mirrorDao().find(rootId, scope)
            ?: return Report(0, 0, 0, 0, STATE_PAUSED, "Nothing to resume")
        if (job.state == STATE_RUNNING && scopeKey(rootId, scope) in activeScopes) {
            return Report(0, 0, 0, 0, STATE_RUNNING, job.message)
        }
        val queued = job.copy(state = STATE_QUEUED, message = "Waiting to start", updatedAt = System.currentTimeMillis())
        db.mirrorDao().upsert(queued)
        return gate.withLock {
            val current = db.mirrorDao().find(rootId, scope)
                ?: return@withLock Report(0, 0, 0, 0, STATE_CANCELLED, "Stopped before it started")
            if (current.state != STATE_QUEUED) {
                return@withLock Report(0, 0, 0, 0, current.state, current.message)
            }
            val client = api()
            if (client == null) {
                markQueued(current, "Waiting for your PC. Nothing was lost.")
                return@withLock Report(0, 0, 0, 0, STATE_QUEUED, "Waiting for your PC. Nothing was lost.")
            }
            val resumed = db.withTransaction {
                val stillQueued = db.mirrorDao().find(rootId, scope)
                if (stillQueued?.state != STATE_QUEUED) {
                    null
                } else {
                    stillQueued.copy(state = STATE_RUNNING, message = null, updatedAt = System.currentTimeMillis())
                        .also { db.mirrorDao().upsert(it) }
                }
            }
            if (resumed == null) {
                val currentDecision = db.mirrorDao().find(rootId, scope)
                return@withLock Report(
                    0,
                    0,
                    0,
                    0,
                    currentDecision?.state ?: STATE_CANCELLED,
                    currentDecision?.message,
                )
            }
            val activeKey = scopeKey(resumed.rootId, resumed.dirPath)
            activeScopes.add(activeKey)
            try {
                runLocked(resumed, Int.MAX_VALUE, client)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                queueIfStillRunning(resumed)
                throw cancelled
            } finally {
                activeScopes.remove(activeKey)
            }
        }
    }

    /**
     * The background half of KEEP: each sync pulls a bounded batch of files the
     * PC has but this phone does not. Bounded so a first sync over a 5,000-file
     * share cannot pin the radio for ten minutes.
     */
    suspend fun keepUp(batch: Int = KEEP_UP_BATCH): Int = gate.withLock {
        // This mutex is the only entry point, so a row still claiming RUNNING
        // here belongs to a process that died. Queue it rather than treating a
        // crash as the person's explicit Pause choice. This local correction is
        // needed even when the PC is currently unreachable.
        db.mirrorDao().parkRunning()
        val client = api() ?: return@withLock 0
        var downloaded = 0
        for (job in db.mirrorDao().due()) {
            if (job.state == STATE_PAUSED || job.state == STATE_CANCELLED) continue
            val continuingUserIntent = job.state == STATE_QUEUED || job.state == STATE_RUNNING
            val running = db.withTransaction {
                val current = db.mirrorDao().find(job.rootId, job.dirPath)
                if (current?.state != job.state) {
                    null
                } else {
                    current.copy(state = STATE_RUNNING, message = null, updatedAt = System.currentTimeMillis())
                        .also { db.mirrorDao().upsert(it) }
                }
            } ?: continue
            val activeKey = scopeKey(running.rootId, running.dirPath)
            activeScopes.add(activeKey)
            val report = try {
                runLocked(running, if (continuingUserIntent) Int.MAX_VALUE else batch, client)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                queueIfStillRunning(running)
                throw cancelled
            } catch (error: Exception) {
                pause(running, failureText(error))
                continue
            } finally {
                activeScopes.remove(activeKey)
            }
            downloaded += report.downloaded
        }
        downloaded
    }

    suspend fun pause(rootId: String, dirPath: String) {
        val job = db.mirrorDao().find(rootId, dirPath.trim('/')) ?: return
        db.mirrorDao().upsert(
            job.copy(state = STATE_PAUSED, message = "Paused. Nothing already downloaded was removed.", updatedAt = System.currentTimeMillis()),
        )
    }

    /** Stop future keeping for this scope; verified copies stay usable as offline files. */
    suspend fun cancel(rootId: String, dirPath: String) {
        val job = db.mirrorDao().find(rootId, dirPath.trim('/')) ?: return
        db.mirrorDao().upsert(
            job.copy(state = STATE_CANCELLED, message = "Stopped. Files already here stay on this phone.", updatedAt = System.currentTimeMillis()),
        )
    }

    suspend fun forget(rootId: String, dirPath: String) = db.mirrorDao().delete(rootId, dirPath.trim('/'))

    suspend fun job(rootId: String, dirPath: String): MirrorEntity? =
        db.mirrorDao().find(rootId, dirPath.trim('/'))

    suspend fun jobs(): List<MirrorEntity> = db.mirrorDao().all()

    /** Parks passes that a killed process left claiming to run. */
    suspend fun recover(): Int = db.mirrorDao().parkRunning()

    /** Promote verified staging bytes and only then make the cache row claim them. */
    private suspend fun commitVerifiedDownload(
        job: MirrorEntity,
        file: EntryDto,
        id: String,
        name: String,
        target: File,
        staging: File,
        size: Long,
        rev: Long,
        contentHash: String,
        sha256: String,
    ) {
        files.promote(staging, target)
        val now = System.currentTimeMillis()
        val existing = db.cacheDao().find(id)
        val entry = (existing ?: CacheEntry(
            fileId = id,
            hostId = db.hostDao().first()?.id ?: "",
            rootId = job.rootId,
            relPath = file.relPath.ifBlank { name },
            name = name,
            size = size,
            rev = rev,
            contentHash = contentHash,
            localPath = target.absolutePath,
            cachedAt = now,
            lastAccess = now,
            pinned = true,
            pinReason = job.mode,
        )).copy(
            size = size,
            rev = if (rev > 0) rev else file.rev,
            contentHash = contentHash.ifBlank { file.contentHash ?: "" },
            localSha256 = sha256,
            localPath = target.absolutePath,
            relPath = file.relPath.ifBlank { existing?.relPath ?: name },
            name = name,
            lastAccess = now,
            pinned = true,
            pinReason = existing?.pinReason ?: job.mode,
            acknowledged = true,
            hostDeleted = false,
        )
        db.cacheDao().upsert(entry)
    }

    private suspend fun runLocked(job: MirrorEntity, limit: Int, client: HostApi): Report {
        val plan = try {
            planWith(client, job.rootId, job.dirPath)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (isConnectionFailure(error)) {
                val message = failureText(error) + " It will continue automatically."
                markQueued(job, message)
                return Report(0, 0, 0, 0, STATE_QUEUED, message)
            }
            pause(job, failureText(error))
            return Report(0, 0, 0, 0, STATE_PAUSED, failureText(error))
        }
        primeProgress(job, plan)

        // Small files first makes the batcher effective even when large videos or
        // archives are interleaved through the share; ordering carries no safety
        // meaning because every file is independently verified and committed.
        val pending = plan.pending.sortedBy { it.size > MirrorBatching.MAX_BATCH_FILE_BYTES }.take(limit)
        var downloaded = 0
        var skipped = 0
        var failed = 0
        var bytes = 0L
        // Read durable partial state once when the pass starts. After that the
        // active file reports absolute confirmed bytes through its callback;
        // scanning every pending path after every file would be quadratic on
        // large shares.
        val durablePartials = files.confirmedPartialBytesByFileId()
        val partialByFile = partialBytesByFile(plan, durablePartials).toMutableMap()
        var consecutiveFailures = 0
        // One walk for the budget, then increment as files land: calling
        // usedBytes() per file would walk the whole cache thousands of times.
        var used = files.usedBytes()
        val quota = quotaBytes()

        var skipBatchMembersThrough = -1
        for ((position, file) in pending.withIndex()) {
            if (position <= skipBatchMembersThrough) continue
            // The loop reads the row itself, so Pause and Stop from the UI take
            // effect between files without cancelling a coroutine mid-transfer.
            val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: break
            if (current.state != STATE_RUNNING) break
            val id = file.fileId ?: continue
            val name = file.name.ifBlank { "document" }

            val group = MirrorBatching.batchAt(pending, position)
            if (group.size > 1) {
                val batchBytes = group.sumOf { it.size.coerceAtLeast(0) }
                val batchCheck = StoragePolicy.canPrepare(batchBytes, used, quota, files.freeBytes())
                if (!batchCheck.allowed) {
                    pause(job, batchCheck.reason ?: "There is not enough room to keep these files")
                    break
                }
                val response = try {
                    client.downloadBatch(group.mapNotNull { it.fileId })
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (response?.ok == true) {
                    val byId = response.files.associateBy { it.fileId }
                    for (member in group) {
                        val memberId = member.fileId ?: continue
                        val memberName = member.name.ifBlank { "document" }
                        val item = byId[memberId]
                        val target = files.cacheFile(memberId, memberName)
                        val staging = files.tempFor(target)
                        if (item == null) {
                            failed++
                            consecutiveFailures++
                            continue
                        }
                        if (item.error == "UNKNOWN_FILE" || item.error == "DELETED_ON_HOST") {
                            files.deleteTempAndProgress(staging)
                            partialByFile.remove(memberId)
                            db.cacheDao().find(memberId)?.let {
                                if (!it.hostDeleted) db.cacheDao().upsert(it.copy(hostDeleted = true))
                            }
                            skipped++
                            continue
                        }
                        if (item.status != "OK" || item.contentB64 == null) {
                            failed++
                            consecutiveFailures++
                            continue
                        }
                        try {
                            val payload = java.util.Base64.getDecoder().decode(item.contentB64)
                            if (payload.size.toLong() != item.size) {
                                throw IOException("The PC sent the wrong number of bytes")
                            }
                            val digest = MessageDigest.getInstance("SHA-256").digest(payload)
                            val actualSha256 = digest.joinToString("") { "%02x".format(it) }
                            if (!actualSha256.equals(item.sha256, ignoreCase = true)) {
                                throw IOException("downloaded content failed integrity check")
                            }
                            // Parity with the single-file small-download path: the
                            // payload itself is fsynced in staging, but no second
                            // whole-file copy is needed. A crash before promotion
                            // merely leaves an unclaimed partial that the next pass
                            // replaces; the PC remains authoritative.
                            files.writeSynced(staging, payload)
                            commitVerifiedDownload(
                                job = job,
                                file = member,
                                id = memberId,
                                name = memberName,
                                target = target,
                                staging = staging,
                                size = payload.size.toLong(),
                                rev = item.rev,
                                contentHash = item.contentHash,
                                sha256 = actualSha256,
                            )
                            downloaded++
                            bytes += payload.size
                            partialByFile.remove(memberId)
                            used += payload.size
                            consecutiveFailures = 0
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            files.deleteTempAndProgress(staging)
                            partialByFile.remove(memberId)
                            failed++
                            consecutiveFailures++
                        }
                    }
                    if (consecutiveFailures >= 3) {
                        pause(job, "The PC stopped responding. Retry when it is reachable.")
                    }
                    persist(job, plan, downloaded, skipped, failed, bytes, partialByFile.values.sum(), pending.size)
                    skipBatchMembersThrough = position + group.size - 1
                    continue
                }
                // A missing/old batch endpoint or one broken batch transport does
                // not poison the pass: this member falls through to the ordinary
                // verified single-file path, and the next batch can try again.
            }

            val check = StoragePolicy.canPrepare(file.size, used, quota, files.freeBytes())
            if (!check.allowed) {
                pause(job, check.reason ?: "There is not enough room to keep these files")
                break
            }

            val target = files.cacheFile(id, name)
            val staging = files.tempFor(target)
            val completedBeforeFile = plan.totalBytes - plan.pendingBytes + bytes
            val otherPartialBytes = partialByFile.filterKeys { it != id }.values.sum()
            val writtenInFile = AtomicLong(0)
            try {
                val result = coroutineScope {
                    val reporter = launch {
                        var lastReported = -1L
                        while (isActive) {
                            val written = writtenInFile.get()
                            if (written > 0 && written != lastReported) {
                                lastReported = written
                                db.mirrorDao().find(job.rootId, job.dirPath)?.let { row ->
                                    if (row.state == STATE_RUNNING) {
                                        db.mirrorDao().upsert(
                                            row.copy(
                                                bytesDone = (completedBeforeFile + otherPartialBytes + written).coerceAtMost(plan.totalBytes),
                                                updatedAt = System.currentTimeMillis(),
                                            ),
                                        )
                                    }
                                }
                            }
                            delay(700)
                        }
                    }
                    try {
                        // A copy already held is most of the bytes: ask the PC
                        // for only the blocks that differ, promoted only when
                        // its SHA-256 matches exactly. Anything short of that
                        // proof silently means the ordinary whole download.
                        val prior = db.cacheDao().find(id)
                        val priorFile = prior?.localPath?.let { java.io.File(it) }
                        val deltaResult = if (prior != null && priorFile != null && priorFile.exists() &&
                            file.size >= com.docworkspace.app.core.DeltaSync.MIN_BYTES &&
                            file.size <= com.docworkspace.app.core.DeltaSync.MAX_BYTES &&
                            prior.size > 0 && prior.size == priorFile.length()
                        ) {
                            try {
                                client.deltaDownload(id, priorFile, prior.size, staging)
                            } catch (_: Exception) {
                                null
                            }
                        } else {
                            null
                        }
                        if (deltaResult != null) {
                            writtenInFile.set(deltaResult.size)
                            deltaResult
                        } else {
                            client.downloadTo(id, staging, expectedSize = file.size) { written, _ ->
                                writtenInFile.set(written)
                            }
                        }
                    } finally {
                        reporter.cancel()
                    }
                }
                if (file.size > 0 && result.size != file.size) {
                    files.deleteTempAndProgress(staging)
                    partialByFile.remove(id)
                    skipped++
                    continue
                }
                commitVerifiedDownload(
                    job = job,
                    file = file,
                    id = id,
                    name = name,
                    target = target,
                    staging = staging,
                    size = result.size,
                    rev = result.rev,
                    contentHash = result.contentHash,
                    sha256 = result.sha256,
                )
                downloaded++
                bytes += result.size
                partialByFile.remove(id)
                used += result.size
                consecutiveFailures = 0
            } catch (error: ApiException) {
                if (error.code == 404 || error.code == 410) {
                    files.deleteTempAndProgress(staging)
                    partialByFile.remove(id)
                    // The PC dropped this file after indexing it. Keep whatever
                    // bytes are here, but stop claiming they are current.
                    db.cacheDao().find(id)?.let {
                        if (!it.hostDeleted) db.cacheDao().upsert(it.copy(hostDeleted = true))
                    }
                    skipped++
                } else {
                    if (file.size > HostApi.WHOLE_RESPONSE_MAX_BYTES && writtenInFile.get() > 0) {
                        partialByFile[id] = writtenInFile.get()
                    }
                    failed++
                    consecutiveFailures++
                }
            } catch (error: IOException) {
                if (file.size <= HostApi.WHOLE_RESPONSE_MAX_BYTES) {
                    files.deleteTempAndProgress(staging)
                    partialByFile.remove(id)
                } else if (writtenInFile.get() > 0) {
                    partialByFile[id] = writtenInFile.get()
                }
                failed++
                consecutiveFailures++
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                // A process death may leave a fsynced partial large download;
                // its progress file decides what can safely resume later.
                if (file.size <= HostApi.WHOLE_RESPONSE_MAX_BYTES) {
                    files.deleteTempAndProgress(staging)
                    partialByFile.remove(id)
                } else if (writtenInFile.get() > 0) {
                    partialByFile[id] = writtenInFile.get()
                }
                throw cancelled
            }
            // Three failures in a row is a real connection problem, not one odd
            // file: stop honestly instead of burning the battery on the rest.
            if (consecutiveFailures >= 3) {
                pause(job, "The PC stopped responding. Retry when it is reachable.")
                break
            }
            persist(job, plan, downloaded, skipped, failed, bytes, partialByFile.values.sum(), pending.size)
        }

        // Files the PC no longer lists are marked, not deleted: the person can
        // still read them and open the PC app's version history.
        if (limit == Int.MAX_VALUE && plan.pending.isEmpty()) {
            markRemoved(job, plan)
        }

        val remaining = (plan.pending.size - downloaded - skipped - failed).coerceAtLeast(0)
        val done = (plan.present + downloaded).coerceAtMost(plan.files.size)
        val bytesDone = (plan.totalBytes - plan.pendingBytes + bytes + partialByFile.values.sum()).coerceAtLeast(0)
        val currentRow = db.mirrorDao().find(job.rootId, job.dirPath)
        if (currentRow?.state != STATE_RUNNING) {
            // Pause, Stop and Forget are user decisions. Finishing the final
            // file must never resurrect work the person already cancelled.
            return Report(
                downloaded,
                skipped,
                failed,
                bytes,
                currentRow?.state ?: STATE_CANCELLED,
                currentRow?.message,
            )
        }
        val message = when {
            remaining > 0 && job.mode == MODE_KEEP -> "${count(remaining)} more will arrive on the next sync"
            remaining > 0 -> "${count(remaining)} still to download"
            skipped > 0 -> "${count(done)} of ${count(plan.files.size)} on this phone · $skipped skipped"
            else -> when (plan.files.size) {
                0 -> "This scope has no files to copy"
                1 -> "The file is on this phone"
                else -> "All ${count(plan.files.size)} files are on this phone"
            }
        }
        val finished = db.mirrorDao().find(job.rootId, job.dirPath)?.copy(
            total = plan.files.size,
            done = done,
            skipped = skipped,
            failed = failed,
            bytesTotal = plan.totalBytes,
            bytesDone = bytesDone,
            state = STATE_DONE,
            message = message,
            updatedAt = System.currentTimeMillis(),
        )
        if (finished != null) db.mirrorDao().upsert(finished)
        return Report(downloaded, skipped, failed, bytes, STATE_DONE, message)
    }

    /**
     * A resumed or background pass may carry totals from an older listing. Make
     * the durable row evidence about the plan that is actually starting before
     * the first storage check or transfer can pause it.
     */
    private suspend fun primeProgress(job: MirrorEntity, plan: Plan) {
        val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: return
        if (current.state != STATE_RUNNING) return
        db.mirrorDao().upsert(
            current.copy(
                total = plan.files.size,
                done = plan.present,
                skipped = 0,
                failed = 0,
                bytesTotal = plan.totalBytes,
                bytesDone = plan.totalBytes - plan.pendingBytes + initialPartialBytes(plan),
                message = if (plan.truncated) "The PC listed the first 5,000 files only" else null,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun persist(
        job: MirrorEntity,
        plan: Plan,
        downloaded: Int,
        skipped: Int,
        failed: Int,
        bytes: Long,
        partialBytes: Long,
        requested: Int,
    ) {
        val now = System.currentTimeMillis()
        val remaining = (requested - downloaded - skipped - failed).coerceAtLeast(0)
        // Pause/Stop can be written while a large file is still moving. Progress
        // must never resurrect the old RUNNING row over that user decision.
        val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: return
        db.mirrorDao().upsert(
            current.copy(
                total = plan.files.size,
                done = (plan.present + downloaded).coerceAtMost(plan.files.size),
                skipped = skipped,
                failed = failed,
                bytesTotal = plan.totalBytes,
                bytesDone = (plan.totalBytes - plan.pendingBytes + bytes + partialBytes).coerceAtLeast(0),
                message = if (current.state == STATE_RUNNING) {
                    if (remaining > 0) "$remaining left in this pass" else null
                } else {
                    current.message
                },
                updatedAt = now,
            ),
        )
    }

    private suspend fun markQueued(job: MirrorEntity, message: String) {
        val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: return
        db.mirrorDao().upsert(
            current.copy(state = STATE_QUEUED, message = message, updatedAt = System.currentTimeMillis()),
        )
    }

    /** Cancellation of the caller must not cancel the user's durable download intent. */
    private suspend fun queueIfStillRunning(job: MirrorEntity) {
        val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: return
        if (current.state == STATE_RUNNING) {
            db.mirrorDao().upsert(
                current.copy(
                    state = STATE_QUEUED,
                    message = "Interrupted. It will continue automatically.",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun pause(job: MirrorEntity, message: String) {
        val current = db.mirrorDao().find(job.rootId, job.dirPath) ?: return
        // Stop is a stronger user decision than an internal failure report.
        if (current.state == STATE_CANCELLED) return
        db.mirrorDao().upsert(
            current.copy(state = STATE_PAUSED, message = message, updatedAt = System.currentTimeMillis()),
        )
    }

    private suspend fun markRemoved(job: MirrorEntity, plan: Plan) {
        val listed = plan.files.mapNotNull { it.fileId }.toSet()
        val listedPaths = plan.files.map { it.relPath }.toSet()
        for (entry in db.cacheDao().all()) {
            if (entry.rootId != job.rootId || entry.hostDeleted) continue
            // A scoped folder pass is evidence only inside that folder. Without
            // this boundary, finishing `Projects` would falsely mark every
            // sibling document in the share as removed from the PC.
            if (!MirrorScope.containsPath(job.dirPath, entry.relPath)) continue
            val stillThere = entry.fileId in listed || entry.relPath in listedPaths
            if (!stillThere) db.cacheDao().upsert(entry.copy(hostDeleted = true))
        }
    }

    private suspend fun requireClient(): HostApi =
        api() ?: throw IllegalStateException("Pair with a PC first")

    private fun isConnectionFailure(error: Exception): Boolean = error is IOException

    private fun failureText(error: Exception): String = when (error) {
        is IllegalStateException -> error.message ?: "Your PC is not reachable"
        is ApiException -> "The PC refused the request (${error.code})"
        is IOException -> "The PC could not be reached. Nothing was lost."
        else -> error.message ?: "Could not read this share"
    }

    private val ACTIVE_OUTBOX = setOf("QUEUED", "SYNCING", "UNKNOWN", "ACKNOWLEDGED")
}
