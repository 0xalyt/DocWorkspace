package com.docworkspace.app.net

import com.google.gson.annotations.SerializedName

const val PROTO_VERSION = "1.0.0"

data class RouteInfoDto(
    @SerializedName("url") val url: String = "",
    @SerializedName("interface") val interfaceName: String = "",
)

data class HealthDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("app") val app: String = "",
    @SerializedName("host_id") val hostId: String = "",
    @SerializedName("host_name") val hostName: String = "",
    @SerializedName("fingerprint") val fingerprint: String = "",
    @SerializedName("port") val port: Int = 0,
    /** Every address the PC answers on, LAN first. Stored as routes on the phone. */
    @SerializedName("urls") private val urlsRaw: List<String>? = null,
    @SerializedName("route_info") private val routeInfoRaw: List<RouteInfoDto>? = null,
    @SerializedName("proto_version") val protoVersion: String = "",
) {
    val urls: List<String> get() = urlsRaw ?: emptyList()
    val routeInfo: List<RouteInfoDto> get() = routeInfoRaw ?: emptyList()
}

data class PairRequest(
    @SerializedName("code") val code: String,
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("device_name") val deviceName: String,
    @SerializedName("proto_version") val protoVersion: String = PROTO_VERSION,
)

data class PairResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("token") val token: String? = null,
    @SerializedName("host_id") val hostId: String? = null,
    @SerializedName("host_name") val hostName: String? = null,
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
)

data class RootDto(
    @SerializedName("root_id") val rootId: String,
    @SerializedName("name") val name: String,
    @SerializedName("path") val path: String = "",
    /** "folder" or "file". A file share holds exactly one document. */
    @SerializedName("kind") val kind: String = "folder",
    /** "EDIT" or "VIEW". Enforced by the PC, mirrored here for honest labels. */
    @SerializedName("access_mode") val accessMode: String = "EDIT",
    @SerializedName("recursive") val recursive: Boolean = true,
    @SerializedName("paused") val paused: Boolean = false,
    @SerializedName("missing") val missing: Boolean = false,
    @SerializedName("file_count") val fileCount: Long = 0,
    @SerializedName("granted_at") val grantedAt: Long = 0,
    @SerializedName("verified_at") val verifiedAt: Long? = null,
) {
    val isFile: Boolean get() = kind == "file"

    val canEdit: Boolean get() = accessMode == "EDIT" && !paused && !missing
}

data class BackupStateDto(
    @SerializedName("enabled") val enabled: Boolean = false,
    @SerializedName("configured") val configured: Boolean = false,
    @SerializedName("directory_name") val directoryName: String? = null,
    @SerializedName("interval_hours") val intervalHours: Long = 24,
    @SerializedName("retention_count") val retentionCount: Long = 3,
    @SerializedName("running") val running: Boolean = false,
    @SerializedName("next_due_at") val nextDueAt: Long? = null,
    @SerializedName("last_attempt_at") val lastAttemptAt: Long = 0,
    @SerializedName("last_success_at") val lastSuccessAt: Long = 0,
    @SerializedName("last_error_at") val lastErrorAt: Long = 0,
    @SerializedName("last_error") val lastError: String? = null,
    @SerializedName("last_warning") val lastWarning: String? = null,
    @SerializedName("last_backup_name") val lastBackupName: String? = null,
    @SerializedName("last_bytes") val lastBytes: Long = 0,
    @SerializedName("documents") val documents: Long = 0,
    @SerializedName("versions") val versions: Long = 0,
    @SerializedName("settings_error") val settingsError: String? = null,
)

data class RootsResponse(
    // Raw field so a literal `"roots": null` degrades to an empty list instead
    // of a NullPointerException deep in the UI.
    @SerializedName("roots") private val rootsRaw: List<RootDto>? = null,
) {
    val roots: List<RootDto> get() = rootsRaw ?: emptyList()
}

data class EntryDto(
    @SerializedName("file_id") val fileId: String? = null,
    @SerializedName("name") val name: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("kind") val kind: String = "file",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("content_hash") val contentHash: String? = null,
    @SerializedName("mtime") val mtime: Long = 0,
    @SerializedName("editable") val editable: Boolean = false,
    /** text, markdown, json, xml, pdf, word, spreadsheet, presentation, rtf, image, audio, video, binary */
    @SerializedName("capability") val capability: String = "",
    @SerializedName("mime") val mime: String = "",
    /** Still known to the PC, but gone from disk there. */
    @SerializedName("missing") val missing: Boolean = false,
    /** Populated only for rows returned by share-wide content search. */
    @SerializedName("snippet") val snippet: String? = null,
    @SerializedName("match_kind") val matchKind: String = "",
) {
    val isDir: Boolean get() = kind == "folder"

    val isText: Boolean get() = capability in TEXT_CAPABILITIES

    companion object {
        val TEXT_CAPABILITIES = setOf("text", "markdown", "json", "xml")
    }
}


data class SearchHitDto(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("content_hash") val contentHash: String = "",
    @SerializedName("mtime") val mtime: Long = 0,
    @SerializedName("editable") val editable: Boolean = false,
    @SerializedName("capability") val capability: String = "",
    @SerializedName("mime") val mime: String = "",
    @SerializedName("match_kind") val matchKind: String = "",
    @SerializedName("snippet") val snippet: String? = null,
) {
    fun toEntry(): EntryDto = EntryDto(
        fileId = fileId,
        name = name,
        relPath = relPath,
        kind = "file",
        size = size,
        rev = rev,
        contentHash = contentHash,
        mtime = mtime,
        editable = editable,
        capability = capability,
        mime = mime,
        missing = false,
        snippet = snippet,
        matchKind = matchKind,
    )
}

data class SearchResponse(
    @SerializedName("root_id") val rootId: String = "",
    @SerializedName("query") val query: String = "",
    @SerializedName("total") val total: Int = 0,
    @SerializedName("truncated") val truncated: Boolean = false,
    @SerializedName("eligible_files") val eligibleFiles: Int = 0,
    @SerializedName("indexed_files") val indexedFiles: Int = 0,
    @SerializedName("unreadable_files") val unreadableFiles: Int = 0,
    @SerializedName("index_complete") val indexComplete: Boolean = true,
    @SerializedName("results") private val resultsRaw: List<SearchHitDto>? = null,
) {
    val results: List<SearchHitDto> get() = resultsRaw ?: emptyList()
}

/** Small aggregate freshness hint for one share; never a substitute for hash verification. */
data class IndexStateDto(
    @SerializedName("root_id") val rootId: String = "",
    @SerializedName("files") val files: Long = 0,
    @SerializedName("updated_at") val updatedAt: Long = 0,
    @SerializedName("bytes") val bytes: Long = 0,
    @SerializedName("revision_sum") val revisionSum: Long = 0,
    @SerializedName("mtime_sum") val mtimeSum: Long = 0,
    /** Monotonic host mutation counter; zero on older hosts that do not send it. */
    @SerializedName("epoch") val epoch: Long = 0,
) {
    val fingerprint: String get() = "$files:$updatedAt:$bytes:$revisionSum:$mtimeSum:$epoch"
}

data class TreeResponse(
    @SerializedName("root_id") val rootId: String = "",
    @SerializedName("dir") val dir: String = "",
    @SerializedName("entries") private val entriesRaw: List<EntryDto>? = null,
    @SerializedName("error") val error: String? = null,
    /** Present only on hosts new enough to page large folders. */
    @SerializedName("has_more") val hasMore: Boolean = false,
    @SerializedName("next_after") val nextAfter: String? = null,
    @SerializedName("total_count") val totalCount: Int? = null,
) {
    val entries: List<EntryDto> get() = entriesRaw ?: emptyList()
}

/** Recursive point-in-time metadata count for one folder on the PC. */
data class FolderStatsDto(
    @SerializedName("file_count") val fileCount: Long = 0,
    @SerializedName("folder_count") val folderCount: Long = 0,
    @SerializedName("total_bytes") val totalBytes: Long = 0,
    @SerializedName("link_count") val linkCount: Long = 0,
    @SerializedName("not_counted_count") val notCountedCount: Long = 0,
    @SerializedName("complete") val complete: Boolean = true,
    @SerializedName("truncated_reason") val truncatedReason: String? = null,
)

/**
 * Answer to `/v1/files`: every indexed file in a share, flattened. `truncated`
 * means the PC capped the list, so the phone must not claim it has everything.
 */
data class AllFilesResponse(
    @SerializedName("files") private val filesRaw: List<EntryDto>? = null,
    @SerializedName("total") val total: Int = 0,
    @SerializedName("total_bytes") val totalBytes: Long = 0,
    @SerializedName("truncated") val truncated: Boolean = false,
    @SerializedName("has_more") val hasMore: Boolean = false,
    @SerializedName("next_after") val nextAfter: String? = null,
) {
    val files: List<EntryDto> get() = filesRaw ?: emptyList()
}

data class RecentFilesResponse(
    @SerializedName("files") private val filesRaw: List<RecentFileDto>? = null,
) {
    val files: List<RecentFileDto> get() = filesRaw ?: emptyList()
}

/** A recently changed document as the host index knows it, for the home surface. */
data class RecentFileDto(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("root_id") val rootId: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("updated_at") val updatedAt: Long = 0,
)

/** One member of a bounded small-file content batch. Only `OK` rows carry bytes. */
data class BatchFileDto(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("status") val status: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("content_hash") val contentHash: String = "",
    @SerializedName("sha256") val sha256: String = "",
    @SerializedName("content_b64") val contentB64: String? = null,
    @SerializedName("error") val error: String? = null,
)

data class BatchContentResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("files") private val filesRaw: List<BatchFileDto>? = null,
) {
    val files: List<BatchFileDto> get() = filesRaw ?: emptyList()
}

data class FileMetaDto(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("content_hash") val contentHash: String = "",
    @SerializedName("editable") val editable: Boolean = false,
    @SerializedName("capability") val capability: String = "",
    @SerializedName("mime") val mime: String = "",
    @SerializedName("access_mode") val accessMode: String = "EDIT",
)

data class FileMetaBatchItem(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("status") val status: String = "MISSING",
    @SerializedName("name") val name: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("content_hash") val contentHash: String = "",
    @SerializedName("editable") val editable: Boolean = false,
    @SerializedName("capability") val capability: String = "",
    @SerializedName("mime") val mime: String = "",
    @SerializedName("access_mode") val accessMode: String = "EDIT",
) {
    fun metaOrNull(): FileMetaDto? {
        if (status != "OK") return null
        return FileMetaDto(
            fileId = fileId,
            name = name,
            relPath = relPath,
            size = size,
            rev = rev,
            contentHash = contentHash,
            editable = editable,
            capability = capability,
            mime = mime,
            accessMode = accessMode,
        )
    }
}

data class FileMetaBatchResponse(
    @SerializedName("files") val files: List<FileMetaBatchItem> = emptyList(),
)

data class DownloadInfoDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("size") val size: Long = 0,
    @SerializedName("content_hash") val contentHash: String = "",
    @SerializedName("sha256") val sha256: String = "",
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
)

/** Text the PC already extracted during indexing. Presentation data only —
 * the authoritative bytes stay the verified original download. */
data class TextPreviewDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("status") val status: String = "",
    @SerializedName("truncated") val truncated: Boolean = false,
    @SerializedName("text") val text: String = "",
    @SerializedName("structure") val structure: String = "",
)

data class ArchiveEntryDto(
    @SerializedName("path") val path: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("is_dir") val isDir: Boolean = false,
)

data class ArchiveListingDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("status") val status: String = "",
    @SerializedName("entries") val entries: List<ArchiveEntryDto> = emptyList(),
    @SerializedName("entry_count") val entryCount: Int = 0,
    @SerializedName("shortened") val shortened: Boolean = false,
    @SerializedName("total_size") val totalSize: Long = 0,
)

data class ArchiveEntryTextDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("status") val status: String = "",
    @SerializedName("path") val path: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("text") val text: String = "",
    @SerializedName("truncated") val truncated: Boolean = false,
)

data class VersionDto(
    @SerializedName("version_id") val versionId: String = "",
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("size") val size: Long = 0,
    @SerializedName("created_at") val createdAt: Long = 0,
    @SerializedName("device_name") val deviceName: String = "",
)

data class VersionsResponse(
    @SerializedName("versions") private val versionsRaw: List<VersionDto>? = null,
    @SerializedName("snapshot_max_bytes") val snapshotMaxBytes: Long = 0,
) {
    val versions: List<VersionDto> get() = versionsRaw ?: emptyList()
}

data class RecoverableDeleteDto(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("size") val size: Long = 0,
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("deleted_kind") val deletedKind: String = "",
    @SerializedName("version_id") val versionId: String = "",
    @SerializedName("version_rev") val versionRev: Long = 0,
    @SerializedName("version_size") val versionSize: Long = 0,
    @SerializedName("created_at") val createdAt: Long = 0,
    @SerializedName("device_name") val deviceName: String = "",
    @SerializedName("backup_available") val backupAvailable: Boolean = false,
    @SerializedName("deleted_at") val deletedAt: Long = 0,
)

data class DeletedRecoveryResponse(
    @SerializedName("deleted") private val deletedRaw: List<RecoverableDeleteDto>? = null,
) {
    val deleted: List<RecoverableDeleteDto> get() = deletedRaw ?: emptyList()
}

data class FolderDeletionDto(
    @SerializedName("deletion_id") val deletionId: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("file_count") val fileCount: Long = 0,
    @SerializedName("folder_count") val folderCount: Long = 0,
    @SerializedName("total_bytes") val totalBytes: Long = 0,
    @SerializedName("link_count") val linkCount: Long = 0,
    @SerializedName("backup_available") val backupAvailable: Boolean = false,
    @SerializedName("state") val state: String = "",
    @SerializedName("deleted_at") val deletedAt: Long = 0,
    @SerializedName("device_name") val deviceName: String = "",
)

data class FolderRecoveryResponse(
    @SerializedName("folders") private val foldersRaw: List<FolderDeletionDto>? = null,
) {
    val folders: List<FolderDeletionDto> get() = foldersRaw ?: emptyList()
}

data class PurgeRecoveryResponse(
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rel_path") val relPath: String = "",
    @SerializedName("removed_versions") val removedVersions: Int = 0,
    @SerializedName("freed_bytes") val freedBytes: Long = 0,
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
)

data class VersionContentDto(
    @SerializedName("version_id") val versionId: String = "",
    @SerializedName("file_id") val fileId: String = "",
    @SerializedName("rev") val rev: Long = 0,
    @SerializedName("text") val text: String = "",
    @SerializedName("extracted") val extracted: Boolean = false,
    @SerializedName("matches_recorded") val matchesRecorded: Boolean = false,
)

data class RestoreVersionResponse(
    @SerializedName("version_id") val versionId: String = "",
    @SerializedName("outcome") val outcome: OpResult? = null,
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
)

data class UploadInitiateRequest(
    @SerializedName("op_id") val opId: String,
    @SerializedName("root_id") val rootId: String,
    @SerializedName("dir_path") val dirPath: String,
    @SerializedName("name") val name: String,
    @SerializedName("size") val size: Long,
    @SerializedName("sha256") val sha256: String,
    @SerializedName("kind") val kind: String = "create_file",
    @SerializedName("file_id") val fileId: String? = null,
    @SerializedName("base_rev") val baseRev: Long = 0,
)

/** Resume state or rejection for a host-side chunked upload. */
data class UploadStateDto(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("op_id") val opId: String? = null,
    @SerializedName("state") val state: String = "",
    @SerializedName("received") val received: Long = 0,
    @SerializedName("size") val size: Long = 0,
    @SerializedName("status") val status: String? = null,
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
)

data class OpPushRequest(
    @SerializedName("op_id") val opId: String,
    @SerializedName("file_id") val fileId: String,
    @SerializedName("base_rev") val baseRev: Long,
    @SerializedName("kind") val kind: String = "replace_content",
    @SerializedName("content_b64") val contentB64: String,
    @SerializedName("content_hash") val contentHash: String? = null,
    /** Frozen end-to-end SHA-256 for binary payloads; lets the PC prove the staged phone copy did not change. */
    @SerializedName("payload_sha256") val payloadSha256: String? = null,
    /** Creation only: the share, the folder inside it, and the exact name. */
    @SerializedName("root_id") val rootId: String? = null,
    @SerializedName("dir_path") val dirPath: String? = null,
    @SerializedName("name") val name: String? = null,
    /** Rename, move and delete name the item by its path inside the share. */
    @SerializedName("rel_path") val relPath: String? = null,
    @SerializedName("dest_dir") val destDir: String? = null,
)

data class OpResult(
    @SerializedName("status") val status: String = "",
    @SerializedName("op_id") val opId: String? = null,
    /** Set by a create; the host's id for the newly created file. */
    @SerializedName("file_id") val fileId: String? = null,
    @SerializedName("new_rev") val newRev: Long = 0,
    @SerializedName("content_hash") val contentHash: String? = null,
    @SerializedName("error") val error: String? = null,
    @SerializedName("detail") val detail: String? = null,
    @SerializedName("conflict_file_id") val conflictFileId: String? = null,
    @SerializedName("conflict_name") val conflictName: String? = null,
    @SerializedName("current_rev") val currentRev: Long = 0,
    @SerializedName("current_hash") val currentHash: String? = null,
    @SerializedName("note") val note: String? = null,
    /** Creation replies carry the name and kind, so a retry can be re-keyed. */
    @SerializedName("name") val name: String? = null,
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("size") val size: Long = 0,
    /** Rename and move report the path the PC now uses. */
    @SerializedName("rel_path") val relPath: String? = null,
    @SerializedName("restorable") val restorable: Boolean = false,
)

class ApiException(val code: Int, message: String, val body: String = "") : Exception(message)
