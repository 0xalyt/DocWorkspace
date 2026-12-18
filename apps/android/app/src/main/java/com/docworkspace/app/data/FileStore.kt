package com.docworkspace.app.data

import android.content.Context
import com.docworkspace.app.core.DownloadProgressCodec
import com.docworkspace.app.core.PartialDownloadName
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files as NioFiles
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * All local bytes live under one directory with a fixed layout, so storage
 * accounting and eviction are simple and cannot touch anything unexpected.
 */
class FileStore(context: Context) {

    val root: File = File(context.applicationContext.filesDir, "docworkspace")
    val cacheDir: File = File(root, "cache")
    val offlineDir: File = File(root, "offline")
    val journalDir: File = File(root, "journal")
    val copiesDir: File = File(root, "local-copies")
    val payloadDir: File = File(root, "payloads")
    val externalEditDir: File = File(root, "external-edits")
    val conflictDir: File = File(root, "conflicts")

    init {
        listOf(root, cacheDir, offlineDir, journalDir, copiesDir, payloadDir, externalEditDir, conflictDir).forEach { it.mkdirs() }
    }

    fun fileName(fileId: String, displayName: String): String =
        "${fileId.take(36)}-${sanitize(displayName)}"

    fun fileFor(entry: CacheEntry): File = File(entry.localPath)

    fun displayNameFor(fileId: String, name: String): String = fileName(fileId, name)

    fun cacheFile(fileId: String, name: String): File = File(cacheDir, fileName(fileId, name))

    fun offlineFile(fileId: String, name: String): File = File(offlineDir, fileName(fileId, name))

    fun journalFile(fileId: String): File = File(journalDir, "$fileId.md")

    /** Base revision beside the journal bytes, so an orphaned draft can be restored truthfully. */
    fun journalMetaFile(fileId: String): File = File(journalDir, "$fileId.meta")

    fun deleteJournal(fileId: String) {
        delete(journalFile(fileId))
        delete(journalMetaFile(fileId))
    }

    /** Extra durable copy of the phone side of a text conflict, never the canonical cache path. */
    fun conflictFile(fileId: String): File = File(conflictDir, "$fileId.local")

    fun deleteConflict(fileId: String) {
        delete(conflictFile(fileId))
    }

    /** Durable bytes for a queued binary import, named by op id rather than file name. */
    fun payloadFile(opId: String): File = File(payloadDir, "$opId.bin")

    /** Verified bytes handed to another app for editing. Name is stable per document so reopening never resets user work. */
    fun externalEditFile(fileId: String, name: String): File = File(externalEditDir, fileName(fileId, name))

    fun copyFile(name: String): File = File(copiesDir, sanitize(name))

    /** Temporary sibling of a target file, so promotion is a same-disk rename. */
    fun tempFor(target: File): File = File(target.parentFile, ".${target.name}.part")

    data class PartialDownload(
        val file: File,
        val progressFile: File,
        val displayName: String,
        /** Actual bytes the partial file occupies now, including any unconfirmed tail. */
        val bytes: Long,
        /** Bytes fsynced and recorded as safe to resume. */
        val confirmedBytes: Long,
        val totalBytes: Long,
        val resumable: Boolean,
        val lastModified: Long,
    )

    /**
     * Interrupted large downloads are app-owned cache bytes, but they are not
     * user documents. They are listed separately so storage pressure is never
     * caused by invisible partial files.
     */
    data class ContentInventory(
        val fileBytes: Map<String, Long>,
        val partials: List<PartialDownload>,
    )

    /**
     * One pass over document bytes and interrupted staging files. Cache/offline
     * entries are flat by layout. NIO hands us type, size and modification time
     * in one stat per file instead of File.isFile plus File.length, which
     * matters once a phone protects tens of thousands of documents.
     */
    fun contentInventory(): ContentInventory {
        val fileBytes = mutableMapOf<String, Long>()
        val partials = mutableListOf<PartialDownload>()
        listOf(cacheDir, offlineDir).forEach { dir ->
            if (!dir.isDirectory) return@forEach
            NioFiles.newDirectoryStream(dir.toPath()).use { stream ->
                stream.forEach eachPath@{ path ->
                    val attrs = runCatching {
                        NioFiles.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    }.getOrNull() ?: return@eachPath
                    if (!attrs.isRegularFile) return@eachPath
                    val absolute = path.toAbsolutePath().toString()
                    fileBytes[absolute] = attrs.size()
                    val name = path.fileName?.toString() ?: return@eachPath
                    if (!name.startsWith(".") || !name.endsWith(".part")) return@eachPath
                    val file = path.toFile()
                    val progressFile = File(file.parentFile, file.name + ".progress")
                    val progress = runCatching { DownloadProgressCodec.decode(progressFile.readText()) }.getOrNull()
                    partials += PartialDownload(
                        file = file,
                        progressFile = progressFile,
                        displayName = PartialDownloadName.displayName(file.name),
                        bytes = attrs.size(),
                        confirmedBytes = progress?.confirmedBytes ?: 0,
                        totalBytes = progress?.size ?: 0,
                        resumable = progress != null,
                        lastModified = maxOf(attrs.lastModifiedTime().toMillis(), progressFile.lastModified()),
                    )
                }
            }
        }
        return ContentInventory(
            fileBytes = fileBytes,
            partials = partials.sortedByDescending { it.lastModified },
        )
    }

    fun deletePartialDownload(partial: PartialDownload) {
        partial.file.delete()
        partial.progressFile.delete()
    }

    /**
     * Promotes a fully verified temporary download into place. Temporary files
     * are always siblings of their target, so replacement can stay a same-disk
     * rename. If the filesystem refuses both atomic and ordinary replacement,
     * the verified temp and existing target are left intact for the caller to
     * clean up or retry; this method never partially overwrites a good document.
     */
    fun promote(temp: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            java.nio.file.Files.move(
                temp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: Exception) {
            // Some filesystems can replace without promising atomicity.
        }
        try {
            java.nio.file.Files.move(
                temp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: Exception) {
            throw java.io.IOException("the verified file could not replace its target", error)
        }
    }

    /** Durable streaming copy for binary payloads; avoids loading large imports. */
    fun copySynced(source: File, target: File) {
        target.parentFile?.mkdirs()
        source.inputStream().use { input ->
            FileOutputStream(target).use { out ->
                input.copyTo(out, bufferSize = 128 * 1024)
                out.flush()
                out.fd.sync()
            }
        }
    }

    /**
     * Streaming copy that is complete or absent, never half-written. Used for
     * external-edit staging because those bytes may become the user's only
     * copy of work done in another app.
     */
    fun copyAtomicSynced(source: File, target: File) {
        target.parentFile?.mkdirs()
        val temp = tempFor(target)
        try {
            copySynced(source, temp)
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
        promote(temp, target)
        syncDirectory(target.parentFile)
    }

    /**
     * Copy bytes into place only after the complete temporary copy matches the
     * expected SHA-256. A corrupt or mutated source never replaces the previous
     * verified target. Returns the copied hash for cache metadata.
     */
    fun copyAtomicVerifiedSynced(source: File, target: File, expectedSha256: String): String {
        target.parentFile?.mkdirs()
        val temp = tempFor(target)
        try {
            copySynced(source, temp)
            val actual = sha256Hex(temp)
            if (expectedSha256.length == 64 && !actual.equals(expectedSha256, ignoreCase = true)) {
                throw java.io.IOException("the copied bytes did not match their integrity hash")
            }
            promote(temp, target)
            syncDirectory(target.parentFile)
            return actual
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Durable write: fsync before returning, so a crash cannot lose the draft. */
    fun writeSynced(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    fun writeSynced(target: File, text: String) = writeSynced(target, text.toByteArray(Charsets.UTF_8))

    private fun syncDirectory(directory: File?) {
        if (directory == null) return
        val fd = runCatching {
            android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        }.getOrNull() ?: return
        try {
            runCatching { android.system.Os.fsync(fd) }
        } finally {
            runCatching { android.system.Os.close(fd) }
        }
    }

    /**
     * Durable whole-file replacement: write and fsync a sibling first, then
     * rename over the old journal. A process kill during the write leaves the
     * previous complete snapshot instead of a truncated journal.
     */
    fun writeAtomicSynced(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, ".${target.name}.write")
        try {
            writeSynced(temp, bytes)
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
        promote(temp, target)
        syncDirectory(target.parentFile)
    }

    fun writeAtomicSynced(target: File, text: String) =
        writeAtomicSynced(target, text.toByteArray(Charsets.UTF_8))

    fun readText(target: File): String? =
        if (target.isFile) String(target.readBytes(), Charsets.UTF_8) else null

    fun sizeOf(dir: File): Long {
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun freeBytes(): Long = root.usableSpace

    fun usedBytes(): Long =
        sizeOf(cacheDir) + sizeOf(offlineDir) + sizeOf(copiesDir) + sizeOf(journalDir) + sizeOf(payloadDir) + sizeOf(externalEditDir) + sizeOf(conflictDir)

    fun delete(target: File) {
        target.delete()
    }

    /** Confirmed resumable bytes keyed by the file id prefix embedded in staging names. */
    fun confirmedPartialBytesByFileId(): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        listOf(cacheDir, offlineDir).forEach { dir ->
            dir.listFiles()?.forEach eachFile@{ file ->
                if (!file.isFile || !file.name.startsWith(".") || !file.name.endsWith(".part.progress")) return@eachFile
                val raw = file.name.removePrefix(".").removeSuffix(".part.progress")
                if (raw.length < 36) return@eachFile
                val confirmed = runCatching { DownloadProgressCodec.decode(file.readText()) }
                    .getOrNull()
                    ?.confirmedBytes
                    ?: return@eachFile
                if (confirmed > 0) {
                    val id = raw.substring(0, 36)
                    out[id] = maxOf(out[id] ?: 0L, confirmed)
                }
            }
        }
        return out
    }

    /** Remove a download staging file and the resume metadata belonging to it. */
    fun deleteTempAndProgress(temp: File) {
        temp.delete()
        File(temp.parentFile, temp.name + ".progress").delete()
    }

    /** Unpair removes every document copy, including "keep both" copies. */
    fun clearAll() {
        root.deleteRecursively()
        listOf(root, cacheDir, offlineDir, journalDir, copiesDir, payloadDir, externalEditDir, conflictDir).forEach { it.mkdirs() }
    }

    fun localCopies(): List<File> =
        copiesDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun existingNames(): Set<String> =
        copiesDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()

    private fun sanitize(name: String): String {
        val cleaned = name.map { ch ->
            when {
                ch.isLetterOrDigit() || ch in "._- ()[]" -> ch
                else -> '_'
            }
        }.joinToString("")
        return cleaned.ifBlank { "document" }.take(120)
    }
}
