package com.docworkspace.app.net

import com.google.gson.Gson
import com.docworkspace.app.core.DownloadProgressCodec
import com.docworkspace.app.core.LargeDownloadProgress
import com.docworkspace.app.core.ThumbnailCache
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.TlsVersion
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager

internal fun base64EncodedLength(bytes: Long): Long =
    (bytes / 3) * 4 + if (bytes % 3 == 0L) 0 else 4

/**
 * Writes a file as one continuous JSON-safe base64 string. Chunks encode only
 * whole three-byte groups until the final bytes, so no padding appears in the
 * middle and memory use stays small even for a multi-megabyte import.
 */
internal fun writeFileAsBase64(payload: File, sink: okio.BufferedSink) {
    val buffer = ByteArray(48 * 1024)
    var leftover = ByteArray(0)
    payload.inputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            val combined = ByteArray(leftover.size + read)
            System.arraycopy(leftover, 0, combined, 0, leftover.size)
            System.arraycopy(buffer, 0, combined, leftover.size, read)
            val whole = combined.size / 3 * 3
            if (whole > 0) {
                sink.writeUtf8(
                    android.util.Base64.encodeToString(
                        combined,
                        0,
                        whole,
                        android.util.Base64.NO_WRAP,
                    ),
                )
            }
            leftover = combined.copyOfRange(whole, combined.size)
        }
    }
    if (leftover.isNotEmpty()) {
        sink.writeUtf8(android.util.Base64.encodeToString(leftover, android.util.Base64.NO_WRAP))
    }
}

/** The narrow surface sync refresh needs, so batching and fallback can be
    tested without a TLS server. */
interface MetadataRefreshClient {
    fun meta(fileId: String): FileMetaDto
    fun metaBatch(fileIds: List<String>): FileMetaBatchResponse
    fun downloadTo(
        fileId: String,
        target: File,
        expectedSize: Long,
        onProgress: (written: Long, total: Long) -> Unit,
    ): HostApi.DownloadResult

    /**
     * Null means "no delta capability" — test fakes and narrow clients simply
     * never save bytes. Only the real host client overrides this.
     */
    fun deltaDownload(fileId: String, clientFile: File, clientSize: Long, target: File): HostApi.DownloadResult? = null
}

/** Shared pinned clients so repeated API calls reuse TLS connections instead of paying a fresh handshake for every file row or sync step. */
internal object HostApiClientFactory {
    private data class Key(val fingerprint: String, val connectTimeoutMs: Long, val readTimeoutMs: Long)

    private val clients = mutableMapOf<Key, OkHttpClient>()

    fun client(fingerprint: String, connectTimeoutMs: Long, readTimeoutMs: Long): OkHttpClient {
        val key = Key(fingerprint.replace(":", "").lowercase(), connectTimeoutMs, readTimeoutMs)
        return synchronized(clients) {
            clients.getOrPut(key) {
                val trust = PinnedTrustManager(fingerprint)
                val context = SSLContext.getInstance("TLS")
                context.init(null, arrayOf<TrustManager>(trust), SecureRandom())
                OkHttpClient.Builder()
                    // Wraps the platform factory so every connection offers
                    // X25519MLKEM768; the platform default does not (see PqSocketFactory).
                    .sslSocketFactory(PqSocketFactory(context.socketFactory), trust)
                    .connectionSpecs(
                        listOf(
                            // TLS 1.2 stays available: Android only gained a TLS 1.3
                            // client in version 10, and this app runs on Android 8+.
                            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                                .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                                .build(),
                        ),
                    )
                    // Identity here is the pinned certificate, not the name in the URL.
                    // The PC's certificate is issued once, so its SAN list goes stale as
                    // soon as the router hands the PC a new address. The trust manager
                    // above already refuses every certificate except the paired one, so
                    // a hostname check can only produce false rejections.
                    .hostnameVerifier { _, _ -> true }
                    .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .build()
            }
        }
    }

    /** Drops idle sockets at privacy boundaries. Configuration objects may stay cached; they contain no bearer token. */
    fun evictConnections() {
        val existing = synchronized(clients) { clients.values.toList() }
        existing.forEach { it.connectionPool.evictAll() }
    }
}

/**
 * Minimal HTTPS client: TLS 1.3/1.2, pinned to one certificate, Bearer token
 * auth. Every call is blocking; callers run it on Dispatchers.IO.
 */
class HostApi(
    baseUrl: String,
    fingerprint: String,
    private val token: String? = null,
    connectTimeoutMs: Long = 8_000,
    readTimeoutMs: Long = 30_000,
) : MetadataRefreshClient {
    val baseUrl: String = baseUrl.trimEnd('/')

    private val gson = Gson()

    /** The route this client reaches the PC on. */
    val base: String = baseUrl.trimEnd('/')
    private val client: OkHttpClient

    init {
        client = HostApiClientFactory.client(fingerprint, connectTimeoutMs, readTimeoutMs)
    }

    class DownloadResult(val size: Long, val rev: Long, val contentHash: String, val sha256: String)
    class ThumbnailResult(val size: Long, val rev: Long, val width: Int, val height: Int, val edge: Int)

    companion object {
        /** Above this size a document must use ranged, resumable download rather than one response. */
        const val WHOLE_RESPONSE_MAX_BYTES: Long = 64L * 1024 * 1024
    }

    fun health(): HealthDto =
        ApiJson.decode("/v1/health", get("/v1/health"), gson, HealthDto::class.java)

    fun pair(code: String, deviceId: String, deviceName: String): PairResponse {
        val body = gson.toJson(PairRequest(code = code, deviceId = deviceId, deviceName = deviceName))
        return ApiJson.decode("/v1/pair", post("/v1/pair", body), gson, PairResponse::class.java)
    }

    /** `/v1/roots` answers with `{ "roots": [...] }` — never a bare array. */
    fun roots(): List<RootDto> =
        ApiJson.decode("/v1/roots", get("/v1/roots"), gson, RootsResponse::class.java).roots

    /** Host-wide automatic-backup assurance; paths are reduced to names by the PC. */
    fun backupState(): BackupStateDto = ApiJson.decode(
        "/v1/backup/state",
        get("/v1/backup/state"),
        gson,
        BackupStateDto::class.java,
    )

    /** Starts a configured host backup; the returned state is progress, not completion. */
    fun runBackupNow(): BackupStateDto = ApiJson.decode(
        "/v1/backup/run",
        post("/v1/backup/run", "{}"),
        gson,
        BackupStateDto::class.java,
    )

    /** Pauses or resumes future automatic backups; a running copy is not killed. */
    fun setBackupEnabled(enabled: Boolean): BackupStateDto = ApiJson.decode(
        "/v1/backup/enabled",
        post("/v1/backup/enabled", "{\"enabled\":" + enabled + "}"),
        gson,
        BackupStateDto::class.java,
    )

    fun tree(rootId: String, dir: String, after: String? = null, limit: Int? = null): TreeResponse {
        var uri = "/v1/tree?root_id=${encode(rootId)}&dir=${encode(dir)}"
        if (after != null) uri += "&after=${encode(after)}"
        if (limit != null) uri += "&limit=$limit"
        return ApiJson.decode(
            "/v1/tree",
            get(uri),
            gson,
            TreeResponse::class.java,
        )
    }

    fun folderStats(rootId: String, dir: String): FolderStatsDto = ApiJson.decode(
        "/v1/folder-stats",
        get("/v1/folder-stats?root_id=${encode(rootId)}&dir=${encode(dir)}"),
        gson,
        FolderStatsDto::class.java,
    )

    /** Cheap indexed-state aggregate used to notice PC-side changes without refetching a folder blindly. */
    fun indexState(rootId: String, since: String? = null, waitMs: Long = 0): IndexStateDto {
        var uri = "/v1/index-state?root_id=${encode(rootId)}"
        if (since != null) uri += "&since=${encode(since)}"
        if (waitMs > 0) uri += "&wait_ms=$waitMs"
        return ApiJson.decode(
            "/v1/index-state",
            get(uri),
            gson,
            IndexStateDto::class.java,
        )
    }

    /**
     * Flat inventory of a whole share. One request replaces one round trip per
     * folder, which is what makes "keep everything" feel like a download and
     * not a crawl.
     */
    fun allFiles(rootId: String, dir: String, after: String? = null): AllFilesResponse {
        var uri = "/v1/files?root_id=${encode(rootId)}&dir=${encode(dir)}"
        if (!after.isNullOrBlank()) uri += "&after=${encode(after)}"
        return ApiJson.decode(
            "/v1/files",
            get(uri),
            gson,
            AllFilesResponse::class.java,
        )
    }

    /** Complete cursor-followed inventory; `truncated` means completeness was not proven. */
    fun allFilesComplete(rootId: String, dir: String): AllFilesResponse =
        ShareInventoryPager.collect { after -> allFiles(rootId, dir, after) }

    /** Recently changed documents across the shares this phone may access, newest first. */
    fun recentFiles(limit: Int = 8): RecentFilesResponse = ApiJson.decode(
        "/v1/recent",
        get("/v1/recent?limit=$limit"),
        gson,
        RecentFilesResponse::class.java,
    )

    /** Bounded small-file bundle used by whole-share mirroring; large files stay on streaming paths. */
    fun downloadBatch(fileIds: List<String>): BatchContentResponse = ApiJson.decode(
        "/v1/files/content-batch",
        post("/v1/files/content-batch", gson.toJson(mapOf("file_ids" to fileIds))),
        gson,
        BatchContentResponse::class.java,
    )

    /** Combined name/path and UTF-8 content search inside one approved share. */
    fun searchShare(rootId: String, query: String): SearchResponse = ApiJson.decode(
        "/v1/search",
        post("/v1/search", gson.toJson(mapOf("root_id" to rootId, "query" to query))),
        gson,
        SearchResponse::class.java,
    )

    fun deletedRecovery(rootId: String): DeletedRecoveryResponse = ApiJson.decode(
        "/v1/recovery/deleted",
        get("/v1/recovery/deleted?root_id=${encode(rootId)}"),
        gson,
        DeletedRecoveryResponse::class.java,
    )

    fun folderRecovery(rootId: String): FolderRecoveryResponse = ApiJson.decode(
        "/v1/recovery/folders",
        get("/v1/recovery/folders?root_id=${encode(rootId)}"),
        gson,
        FolderRecoveryResponse::class.java,
    )

    fun restoreFolderRecovery(deletionId: String, opId: String): OpResult = ApiJson.decode(
        "/v1/recovery/folders/$deletionId/restore",
        post(
            "/v1/recovery/folders/${encode(deletionId)}/restore",
            gson.toJson(mapOf("op_id" to opId)),
        ),
        gson,
        OpResult::class.java,
    )

    fun purgeFolderRecovery(deletionId: String): PurgeRecoveryResponse = ApiJson.decode(
        "/v1/recovery/folders/$deletionId",
        deleteJson("/v1/recovery/folders/${encode(deletionId)}"),
        gson,
        PurgeRecoveryResponse::class.java,
    )

    override fun meta(fileId: String): FileMetaDto =
        ApiJson.decode("/v1/file/$fileId", get("/v1/file/$fileId"), gson, FileMetaDto::class.java)

    /** Batch metadata for files Android already caches. Missing, unavailable
        and present files stay distinct in the host response. */
    override fun metaBatch(fileIds: List<String>): FileMetaBatchResponse = ApiJson.decode(
        "/v1/files/meta",
        post("/v1/files/meta", gson.toJson(mapOf("file_ids" to fileIds))),
        gson,
        FileMetaBatchResponse::class.java,
    )

    fun versions(fileId: String): VersionsResponse = ApiJson.decode(
        "/v1/file/$fileId/versions",
        get("/v1/file/$fileId/versions"),
        gson,
        VersionsResponse::class.java,
    )

    fun versionContent(versionId: String): VersionContentDto = ApiJson.decode(
        "/v1/version/$versionId",
        get("/v1/version/$versionId"),
        gson,
        VersionContentDto::class.java,
    )

    fun restoreVersion(versionId: String, opId: String): RestoreVersionResponse = ApiJson.decode(
        "/v1/version/$versionId/restore",
        post(
            "/v1/version/$versionId/restore",
            gson.toJson(mapOf("op_id" to opId)),
        ),
        gson,
        RestoreVersionResponse::class.java,
    )

    /** Permanently clears every preserved copy of one already-deleted file. */
    fun purgeDeletedRecovery(fileId: String): PurgeRecoveryResponse = ApiJson.decode(
        "/v1/recovery/deleted/$fileId",
        deleteJson("/v1/recovery/deleted/${encode(fileId)}"),
        gson,
        PurgeRecoveryResponse::class.java,
    )

    /**
     * Streams a document into [target] (a temporary file owned by the caller).
     * Small files keep the original one-response path. Large files use ranged
     * chunks and the sibling progress file written by this method, so a process
     * death can resume only bytes that were fsynced and confirmed locally.
     * Nothing is promoted into place here: the caller verifies and moves the
     * file, so a failed download never destroys the previous verified copy.
     */
    override fun downloadTo(
        fileId: String,
        target: java.io.File,
        expectedSize: Long,
        onProgress: (written: Long, total: Long) -> Unit,
    ): DownloadResult {
        if (expectedSize <= WHOLE_RESPONSE_MAX_BYTES) {
            try {
                return downloadWholeTo(fileId, target, onProgress)
            } catch (error: ApiException) {
                if (error.code != 413) throw error
                // A stale listing can hide the real size. The host's 413 is
                // safe because it is produced before the large body is read.
            }
        }
        return downloadLargeTo(fileId, target, onProgress)
    }

    fun downloadInfo(fileId: String): DownloadInfoDto = ApiJson.decode(
        "/v1/file/$fileId/download-info",
        get("/v1/file/$fileId/download-info"),
        gson,
        DownloadInfoDto::class.java,
    )

    /** Read-only zip listing; powers the in-app archive browser. */
    fun archiveListing(fileId: String): ArchiveListingDto = ApiJson.decode(
        "/v1/file/$fileId/archive",
        get("/v1/file/$fileId/archive"),
        gson,
        ArchiveListingDto::class.java,
    )

    /** Read a single text entry inside a zip; presentation data, nothing extracted to disk. */
    fun archiveEntryText(fileId: String, path: String): ArchiveEntryTextDto = ApiJson.decode(
        "/v1/file/$fileId/archive-entry",
        post("/v1/file/$fileId/archive-entry", gson.toJson(mapOf("path" to path))),
        gson,
        ArchiveEntryTextDto::class.java,
    )

    /** Text the PC extracted during indexing; powers the in-app Office preview. */
    fun textPreview(fileId: String): TextPreviewDto = ApiJson.decode(
        "/v1/file/$fileId/text-preview",
        get("/v1/file/$fileId/text-preview"),
        gson,
        TextPreviewDto::class.java,
    )

    /**
     * Downloads one bounded host-rendered JPEG thumbnail. Expected-answer
     * failures (not an image, corrupt image, oversized image, stale revision)
     * return null because the row can honestly fall back to its type icon;
     * transport/authorization failures still throw so connectivity truth is
     * owned by the normal repository path.
     */
    fun thumbnailTo(fileId: String, rev: Long, target: File, edge: Int = ThumbnailCache.ROW_EDGE): ThumbnailResult? {
        val request = authorized("/v1/file/$fileId/thumbnail?edge=$edge")
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code in listOf(404, 409, 410, 413, 415, 422)) return null
                throw ApiException(response.code, "thumbnail failed", response.body?.string().orEmpty())
            }
            val responseRev = response.header("x-file-rev")?.toLongOrNull() ?: return null
            if (responseRev != rev) {
                target.delete()
                return null
            }
            // An older host can ignore the query and answer a row thumbnail.
            // That is acceptable for rows, but a viewer must not mistake it for
            // the large derivative it asked for; it falls back to original bytes.
            val responseEdge = response.header("x-thumbnail-edge")?.toIntOrNull()
            if (edge != ThumbnailCache.ROW_EDGE && responseEdge != edge) {
                target.delete()
                return null
            }
            val contentType = response.header("content-type").orEmpty()
            if (!contentType.startsWith("image/jpeg")) {
                target.delete()
                return null
            }
            val body = response.body ?: throw IOException("The PC sent no thumbnail")
            var written = 0L
            target.parentFile?.mkdirs()
            java.io.FileOutputStream(target).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        if (written > ThumbnailCache.maxTransferBytes(edge)) {
                            target.delete()
                            throw IOException("The PC sent an oversized thumbnail")
                        }
                        out.write(buffer, 0, read)
                    }
                }
                out.flush()
                out.fd.sync()
            }
            if (written <= 0L) {
                target.delete()
                return null
            }
            return ThumbnailResult(
                size = written,
                rev = responseRev,
                width = response.header("x-thumbnail-width")?.toIntOrNull() ?: 0,
                height = response.header("x-thumbnail-height")?.toIntOrNull() ?: 0,
                edge = responseEdge ?: ThumbnailCache.ROW_EDGE,
            )
        }
    }

    /**
     * Binary delta download: the phone describes its existing copy one CRC-32
     * per 64 KiB block, and the PC answers with only the blocks that differ.
     * Returns null whenever the delta cannot be produced or proven — the
     * caller then runs the ordinary whole download, so a delta can only ever
     * save bytes, never risk them. Correctness is the SHA-256 verified here
     * before the result exists at all.
     */
    override fun deltaDownload(fileId: String, clientFile: java.io.File, clientSize: Long, target: java.io.File): DownloadResult? {
        val checksums = try {
            com.docworkspace.app.core.DeltaSync.checksums(clientFile, clientSize)
        } catch (_: Exception) {
            return null
        }
        val payload = gson.toJson(
            mapOf(
                "client_size" to clientSize,
                "blocks" to checksums,
            ),
        )
        val body = try {
            post("/v1/file/$fileId/delta", payload)
        } catch (_: Exception) {
            return null
        }
        val parsed = try {
            gson.fromJson(body, com.google.gson.JsonObject::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (!parsed.has("ok") || !parsed.get("ok").asBoolean) return null
        if (parsed.get("status")?.asString != "delta") return null
        if (parsed.get("block_size")?.asInt != com.docworkspace.app.core.DeltaSync.BLOCK_SIZE) return null
        val size = parsed.get("size")?.asLong ?: return null
        val expectedSha = parsed.get("sha256")?.asString?.lowercase() ?: return null
        val opsArray = parsed.getAsJsonArray("ops") ?: return null
        val ops = mutableListOf<com.docworkspace.app.core.DeltaSync.Op>()
        for (element in opsArray) {
            val obj = element.asJsonObject ?: return null
            when {
                obj.has("copy") -> ops.add(com.docworkspace.app.core.DeltaSync.Op.Copy(obj.get("copy").asInt))
                obj.has("data") -> {
                    val bytes = try {
                        android.util.Base64.decode(obj.get("data").asString, android.util.Base64.DEFAULT)
                    } catch (_: Exception) {
                        return null
                    }
                    ops.add(com.docworkspace.app.core.DeltaSync.Op.Data(bytes))
                }
                else -> return null
            }
        }
        val written = com.docworkspace.app.core.DeltaSync.reconstruct(clientFile, clientSize, ops, target) ?: return null
        if (written != size) {
            target.delete()
            return null
        }
        // The proof. Nothing here is trusted until this matches.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        target.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (actualSha != expectedSha) {
            target.delete()
            return null
        }
        return DownloadResult(
            size = written,
            rev = parsed.get("rev")?.asLong ?: 0,
            contentHash = parsed.get("content_hash")?.asString.orEmpty(),
            sha256 = actualSha,
        )
    }

    /** The original whole-response path, kept for small files where one round trip is cheaper. */
    private fun downloadWholeTo(
        fileId: String,
        target: java.io.File,
        onProgress: (written: Long, total: Long) -> Unit,
    ): DownloadResult {
        val request = authorized("/v1/file/$fileId/content")
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "download failed", response.body?.string().orEmpty())
            }
            val body = response.body ?: throw IOException("The PC sent no content")
            val total = response.header("x-content-size")?.toLongOrNull()
                ?: body.contentLength()
            if (total > WHOLE_RESPONSE_MAX_BYTES) {
                target.delete()
                throw IOException("This document is larger than the 64 MiB single-response limit")
            }
            val declared = response.header("x-content-sha256")
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            target.parentFile?.mkdirs()
            java.io.FileOutputStream(target).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        written += read
                        if (written > WHOLE_RESPONSE_MAX_BYTES) {
                            throw IOException("The PC sent more than the 64 MiB single-response limit")
                        }
                        onProgress(written, total)
                    }
                }
                out.flush()
                out.fd.sync()
            }
            if (total > 0 && written != total) {
                target.delete()
                throw IOException("The transfer stopped early ($written of $total bytes)")
            }
            val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (!declared.isNullOrBlank() && actualSha256 != declared.lowercase()) {
                target.delete()
                throw IOException("downloaded content failed integrity check")
            }
            return DownloadResult(
                size = written,
                rev = response.header("x-file-rev")?.toLongOrNull() ?: 0,
                contentHash = response.header("x-content-hash").orEmpty(),
                sha256 = actualSha256,
            )
        }
    }

    private fun progressFileFor(target: java.io.File): java.io.File =
        java.io.File(target.parentFile, target.name + ".progress")

    private fun readProgress(file: java.io.File): LargeDownloadProgress? =
        runCatching { DownloadProgressCodec.decode(file.readText()) }.getOrNull()

    private fun writeProgress(file: java.io.File, bytes: Long, info: DownloadInfoDto) {
        val temp = java.io.File(file.parentFile, file.name + ".tmp")
        val line = DownloadProgressCodec.encode(
            LargeDownloadProgress(
                confirmedBytes = bytes,
                size = info.size,
                rev = info.rev,
                contentHash = info.contentHash,
                sha256 = info.sha256,
            ),
        )
        java.io.FileOutputStream(temp).use { out ->
            out.write(line.toByteArray(Charsets.US_ASCII))
            out.flush()
            out.fd.sync()
        }
        try {
            java.nio.file.Files.move(
                temp.toPath(),
                file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            java.nio.file.Files.move(
                temp.toPath(),
                file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun sha256File(target: java.io.File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun truncateTo(target: java.io.File, bytes: Long) {
        java.io.RandomAccessFile(target, "rw").use { file ->
            file.setLength(bytes)
            file.fd.sync()
        }
    }

    /** Range-download one exactly bounded chunk and fsync it before progress is recorded. */
    private fun downloadRangeChunk(fileId: String, target: java.io.File, offset: Long, length: Long) {
        val endInclusive = offset + length - 1
        val builder = Request.Builder()
            .url("$base/v1/file/$fileId/content")
            .get()
            .header("Range", "bytes=$offset-$endInclusive")
        if (token != null) builder.header("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "ranged download failed", response.body?.string().orEmpty())
            }
            if (response.code != 206) {
                throw IOException("The PC did not honour the byte range")
            }
            val body = response.body ?: throw IOException("The PC sent no chunk")
            var written = 0L
            java.io.FileOutputStream(target, true).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (written < length) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), length - written).toInt())
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                    }
                }
                out.flush()
                out.fd.sync()
            }
            if (written != length) {
                throw IOException("The transfer stopped inside a chunk ($written of $length bytes)")
            }
        }
    }

    /**
     * Resumable large download. A length without a matching progress file is
     * never trusted: a process can die inside a chunk. Extra bytes beyond the
     * last confirmed progress are truncated away, exactly as on the host's
     * upload path, before another byte is appended.
     */
    private fun downloadLargeTo(
        fileId: String,
        target: java.io.File,
        onProgress: (written: Long, total: Long) -> Unit,
    ): DownloadResult {
        val progress = progressFileFor(target)
        target.parentFile?.mkdirs()
        val saved = readProgress(progress)
        val cheapMeta = if (saved != null) runCatching { meta(fileId) }.getOrNull() else null
        val info = if (
            saved != null &&
            cheapMeta != null &&
            cheapMeta.size == saved.size &&
            cheapMeta.rev == saved.rev &&
            cheapMeta.contentHash == saved.contentHash &&
            saved.sha256.length == 64
        ) {
            // The unchanged BLAKE3/revision identity proves these confirmed
            // bytes still belong to the same content. Reusing the SHA-256
            // avoids rereading a multi-gigabyte file on the PC for every resume.
            DownloadInfoDto(
                ok = true,
                fileId = fileId,
                rev = saved.rev,
                size = saved.size,
                contentHash = saved.contentHash,
                sha256 = saved.sha256,
            )
        } else {
            if (saved != null && cheapMeta != null) {
                // The content identity changed. Old partial bytes cannot be a
                // prefix of the new file merely because they share a file id.
                target.delete()
                progress.delete()
            }
            downloadInfo(fileId)
        }
        val total = info.size
        if (!info.ok || total < 0 || info.sha256.length != 64) {
            throw IOException("The PC could not prove the large file before download")
        }

        if (target.isFile && target.length() == total) {
            if (sha256File(target).equals(info.sha256, ignoreCase = true)) {
                progress.delete()
                onProgress(total, total)
                return DownloadResult(total, info.rev, info.contentHash, info.sha256)
            }
            target.delete()
            progress.delete()
        }

        val currentProgress = readProgress(progress)
        var confirmed = if (currentProgress?.contentHash == info.contentHash && currentProgress.sha256 == info.sha256) {
            currentProgress.confirmedBytes
        } else {
            0L
        }
        if (target.isFile) {
            val length = target.length()
            when {
                length > total || confirmed <= 0L -> {
                    target.delete()
                    progress.delete()
                    confirmed = 0L
                }
                length > confirmed -> {
                    truncateTo(target, confirmed)
                }
                length < confirmed -> {
                    target.delete()
                    progress.delete()
                    confirmed = 0L
                }
            }
        } else {
            confirmed = 0L
            progress.delete()
        }

        if (confirmed > 0) onProgress(confirmed, total)
        val chunkBytes = 4L * 1024 * 1024
        while (confirmed < total) {
            val amount = minOf(chunkBytes, total - confirmed)
            downloadRangeChunk(fileId, target, confirmed, amount)
            confirmed += amount
            writeProgress(progress, confirmed, info)
            onProgress(confirmed, total)
        }
        if (!sha256File(target).equals(info.sha256, ignoreCase = true)) {
            target.delete()
            progress.delete()
            throw IOException("downloaded content failed end-to-end integrity check")
        }
        progress.delete()
        return DownloadResult(total, info.rev, info.contentHash, info.sha256)
    }

    fun pushOp(op: OpPushRequest): OpResult =
        ApiJson.decode("/v1/ops", post("/v1/ops", gson.toJson(op)), gson, OpResult::class.java)

    /**
     * Binary-safe create without holding the file or its base64 form in memory.
     * The JSON metadata is tiny; `content_b64` is streamed in small chunks as
     * the final field. The host contract is unchanged.
     */
    fun pushBinaryOp(op: OpPushRequest, payload: File): OpResult {
        require(op.kind == "create_file" || op.kind == "replace_content") { "streaming upload is only for binary file operations" }
        require(payload.isFile) { "payload file does not exist" }
        val fields = mutableListOf<Pair<String, Any?>>(
            "op_id" to op.opId,
            "file_id" to op.fileId,
            "base_rev" to op.baseRev,
            "kind" to op.kind,
            "content_hash" to op.contentHash,
            "payload_sha256" to op.payloadSha256,
            "root_id" to op.rootId,
            "dir_path" to op.dirPath,
            "name" to op.name,
        )
        val metadata = fields.filter { it.second != null }.joinToString(",") { (name, value) ->
            val encoded = when (value) {
                is String -> gson.toJson(value)
                else -> value.toString()
            }
            "\"" + name + "\":" + encoded
        }
        val prefix = "{" + metadata + ",\"content_b64\":\""
        val suffix = "\"}"
        val body = object : RequestBody() {
            override fun contentType() = "application/json; charset=utf-8".toMediaType()

            override fun contentLength(): Long {
                val bytes = payload.length()
                val encoded = base64EncodedLength(bytes)
                return prefix.toByteArray(Charsets.UTF_8).size + encoded + suffix.toByteArray(Charsets.UTF_8).size
            }

            override fun writeTo(sink: okio.BufferedSink) {
                sink.writeUtf8(prefix)
                writeFileAsBase64(payload, sink)
                sink.writeUtf8(suffix)
            }
        }
        return ApiJson.decode("/v1/ops", post("/v1/ops", body), gson, OpResult::class.java)
    }

    /** Binary-safe create, kept as a named wrapper for the creation call sites. */
    fun pushBinaryCreateOp(op: OpPushRequest, payload: File): OpResult = pushBinaryOp(op, payload)

    /** Starts or resumes one immutable binary create upload. */
    fun initiateUpload(request: UploadInitiateRequest): UploadStateDto {
        val path = if (request.kind == "replace_content") "/v1/replacement-uploads" else "/v1/uploads"
        return ApiJson.decode(
            path,
            post(path, gson.toJson(request)),
            gson,
            UploadStateDto::class.java,
        )
    }

    /**
     * Streams exactly [length] payload bytes starting at [offset]. Unlike the
     * legacy JSON path there is no base64 expansion and no whole-file string in
     * memory; OkHttp pulls from the file as the TLS socket accepts bytes.
     */
    fun uploadChunk(opId: String, payload: File, offset: Long, length: Long): UploadStateDto {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()

            override fun contentLength(): Long = length

            override fun writeTo(sink: okio.BufferedSink) {
                payload.inputStream().use { input ->
                    var remainingSkip = offset
                    while (remainingSkip > 0) {
                        val skipped = input.skip(remainingSkip)
                        if (skipped <= 0) throw IOException("could not seek inside the saved payload")
                        remainingSkip -= skipped
                    }
                    val buffer = ByteArray(128 * 1024)
                    var remaining = length
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read < 0) throw IOException("the saved payload ended before the promised byte count")
                        sink.write(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
        }
        val builder = Request.Builder()
            .url("$base/v1/uploads/$opId/chunk?offset=$offset")
            .put(body)
        if (token != null) builder.header("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ApiException(response.code, "PUT /v1/uploads/$opId/chunk failed", text)
            }
            return ApiJson.decode("/v1/uploads/$opId/chunk", text, gson, UploadStateDto::class.java)
        }
    }

    /** Best-effort cleanup for bytes staged by an upload the user cancelled before completion. */
    fun cancelUpload(opId: String) {
        val builder = Request.Builder()
            .url("$base/v1/uploads/$opId")
            .delete()
        if (token != null) builder.header("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiException(response.code, "DELETE /v1/uploads/$opId failed", text)
        }
    }

    /** Asks the PC to verify the staged bytes and fold them into the durable create op. */
    fun completeUpload(opId: String): OpResult = ApiJson.decode(
        "/v1/uploads/$opId/complete",
        post("/v1/uploads/$opId/complete", "{}"),
        gson,
        OpResult::class.java,
    )

    fun queryOp(opId: String): OpResult = ApiJson.decode(
        "/v1/ops/query",
        post("/v1/ops/query", gson.toJson(mapOf("op_id" to opId))),
        gson,
        OpResult::class.java,
    )

    private fun authorized(path: String): Request {
        val builder = Request.Builder().url(base + path).get()
        if (token != null) builder.header("Authorization", "Bearer $token")
        return builder.build()
    }

    private fun get(path: String): String {
        client.newCall(authorized(path)).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiException(response.code, "GET $path failed", body)
            // A captive portal or a proxy can answer 200 with HTML: treat that as
            // a contract failure instead of letting the parser fail obscurely.
            val type = response.header("Content-Type").orEmpty()
            if (!type.contains("json", ignoreCase = true)) {
                throw ApiContractException(path, "a non-JSON reply ($type)")
            }
            return body
        }
    }

    private fun deleteJson(path: String): String {
        val builder = Request.Builder()
            .url(base + path)
            .delete()
        if (token != null) builder.header("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiException(response.code, "DELETE $path failed", body)
            return body
        }
    }

    private fun post(path: String, json: String): String =
        post(path, json.toRequestBody("application/json; charset=utf-8".toMediaType()))

    private fun post(path: String, requestBody: RequestBody): String {
        val builder = Request.Builder()
            .url(base + path)
            .post(requestBody)
        if (token != null) builder.header("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiException(response.code, "POST $path failed", body)
            return body
        }
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")
}
