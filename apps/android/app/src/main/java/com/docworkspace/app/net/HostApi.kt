package com.docworkspace.app.net

import com.google.gson.Gson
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

/**
 * Minimal HTTPS client: TLS 1.3/1.2, pinned to one certificate, Bearer token
 * auth. Every call is blocking; callers run it on Dispatchers.IO.
 */
class HostApi(
    baseUrl: String,
    fingerprint: String,
    private val token: String? = null,
    connectTimeoutMs: Long = 8_000,
) {
    val baseUrl: String = baseUrl.trimEnd('/')

    private val gson = Gson()

    /** The route this client reaches the PC on. */
    val base: String = baseUrl.trimEnd('/')
    private val client: OkHttpClient

    init {
        val trust = PinnedTrustManager(fingerprint)
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trust), SecureRandom())
        client = OkHttpClient.Builder()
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
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    class DownloadResult(val size: Long, val rev: Long, val contentHash: String)

    companion object {
        /** Keep one document from exhausting the phone; the host enforces this too. */
        const val MAX_TRANSFER_BYTES: Long = 64L * 1024 * 1024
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

    fun tree(rootId: String, dir: String): TreeResponse =
        ApiJson.decode(
            "/v1/tree",
            get("/v1/tree?root_id=${encode(rootId)}&dir=${encode(dir)}"),
            gson,
            TreeResponse::class.java,
        )

    /**
     * Flat inventory of a whole share. One request replaces one round trip per
     * folder, which is what makes "keep everything" feel like a download and
     * not a crawl.
     */
    fun allFiles(rootId: String, dir: String): AllFilesResponse = ApiJson.decode(
        "/v1/files",
        get("/v1/files?root_id=${encode(rootId)}&dir=${encode(dir)}"),
        gson,
        AllFilesResponse::class.java,
    )

    fun meta(fileId: String): FileMetaDto =
        ApiJson.decode("/v1/file/$fileId", get("/v1/file/$fileId"), gson, FileMetaDto::class.java)

    fun versions(fileId: String): List<VersionDto> = ApiJson.decode(
        "/v1/file/$fileId/versions",
        get("/v1/file/$fileId/versions"),
        gson,
        VersionsResponse::class.java,
    ).versions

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

    /**
     * Streams a document into [target] (a temporary file owned by the caller),
     * hashing as it writes. Nothing is promoted into place here: the caller
     * verifies and moves the file, so a failed download never destroys the
     * previous verified copy.
     */
    fun downloadTo(
        fileId: String,
        target: java.io.File,
        onProgress: (written: Long, total: Long) -> Unit = { _, _ -> },
    ): DownloadResult {
        val request = authorized("/v1/file/$fileId/content")
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "download failed", response.body?.string().orEmpty())
            }
            val body = response.body ?: throw IOException("The PC sent no content")
            val total = response.header("x-content-size")?.toLongOrNull()
                ?: body.contentLength()
            if (total > MAX_TRANSFER_BYTES) {
                target.delete()
                throw IOException("This document is larger than the 64 MiB transfer limit")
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
                        if (written > MAX_TRANSFER_BYTES) {
                            throw IOException("The PC sent more than the 64 MiB transfer limit")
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
            if (!declared.isNullOrBlank()) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (actual != declared.lowercase()) {
                    target.delete()
                    throw IOException("downloaded content failed integrity check")
                }
            } else {
                digest.digest()
            }
            return DownloadResult(
                size = written,
                rev = response.header("x-file-rev")?.toLongOrNull() ?: 0,
                contentHash = response.header("x-content-hash").orEmpty(),
            )
        }
    }

    fun pushOp(op: OpPushRequest): OpResult =
        ApiJson.decode("/v1/ops", post("/v1/ops", gson.toJson(op)), gson, OpResult::class.java)

    /**
     * Binary-safe create without holding the file or its base64 form in memory.
     * The JSON metadata is tiny; `content_b64` is streamed in small chunks as
     * the final field. The host contract is unchanged.
     */
    fun pushBinaryCreateOp(op: OpPushRequest, payload: File): OpResult {
        require(op.kind == "create_file") { "streaming upload is only for file creation" }
        require(payload.isFile) { "payload file does not exist" }
        val fields = mutableListOf<Pair<String, Any?>>(
            "op_id" to op.opId,
            "file_id" to op.fileId,
            "base_rev" to op.baseRev,
            "kind" to op.kind,
            "content_hash" to op.contentHash,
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

    /** Starts or resumes one immutable binary create upload. */
    fun initiateUpload(request: UploadInitiateRequest): UploadStateDto = ApiJson.decode(
        "/v1/uploads",
        post("/v1/uploads", gson.toJson(request)),
        gson,
        UploadStateDto::class.java,
    )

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
