package com.docworkspace.app

import com.docworkspace.app.net.ApiContractException
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.BackupStateDto
import com.docworkspace.app.net.BatchContentResponse
import com.docworkspace.app.net.ApiJson
import com.docworkspace.app.net.DeletedRecoveryResponse
import com.docworkspace.app.net.FileMetaBatchResponse
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.FolderRecoveryResponse
import com.docworkspace.app.net.FolderStatsDto
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.IndexStateDto
import com.docworkspace.app.net.OpPushRequest
import com.docworkspace.app.net.PurgeRecoveryResponse
import com.docworkspace.app.net.RootsResponse
import com.docworkspace.app.net.SearchResponse
import com.docworkspace.app.net.TreeResponse
import com.docworkspace.app.net.VersionContentDto
import com.docworkspace.app.net.VersionsResponse
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * Pins the wire contract between the Windows host and this client, and the
 * classification of everything that can go wrong. The fixtures in
 * `src/test/resources/fixtures` are the same files the Rust host test reads,
 * so a change on one side fails a test on the other instead of the phone.
 */
class HostContractTest {
    private val gson = Gson()

    private fun fixture(name: String): String =
        HostContractTest::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: fail("missing fixture $name") as Nothing

    private fun roots(body: String) = ApiJson.decode("/v1/roots", body, gson, RootsResponse::class.java)

    private fun tree(body: String) = ApiJson.decode("/v1/tree", body, gson, TreeResponse::class.java)

    private fun indexState(body: String) =
        ApiJson.decode("/v1/index-state", body, gson, IndexStateDto::class.java)

    private fun contractFailure(body: String): HostFailure {
        val error = try {
            roots(body)
            fail("expected the body to be rejected")
            throw AssertionError("unreachable")
        } catch (error: ApiContractException) {
            error
        }
        return HostFailure.from(error)
    }


    @Test
    fun backupStateContractParsesSanitizedHostEvidence() {
        val state = ApiJson.decode(
            "/v1/backup/state",
            """{"enabled":true,"configured":true,"directory_name":"Backups","interval_hours":24,"retention_count":3,"running":false,"next_due_at":2000,"last_attempt_at":1000,"last_success_at":900,"last_error_at":0,"last_error":null,"last_warning":"old backup could not be removed","last_backup_name":"DocWorkspace-backup-test","last_bytes":128,"documents":2,"versions":3,"settings_error":null}""",
            gson,
            BackupStateDto::class.java,
        )

        assertTrue(state.enabled)
        assertTrue(state.configured)
        assertEquals("Backups", state.directoryName)
        assertEquals(2000L, state.nextDueAt)
        assertEquals(900L, state.lastSuccessAt)
        assertEquals("old backup could not be removed", state.lastWarning)
        assertEquals(2L, state.documents)
        assertEquals(3L, state.versions)
        assertNull(state.settingsError)
    }

    @Test
    fun batchContentResponseParsesMembersIndependently() {
        val response = ApiJson.decode(
            "/v1/files/content-batch",
            """{"ok":true,"files":[
              {"file_id":"a","status":"OK","size":1,"rev":2,"content_hash":"blake","sha256":"sha","content_b64":"eA=="},
              {"file_id":"b","status":"ERROR","error":"EXTERNAL_MODIFIED"}
            ]}""",
            gson,
            BatchContentResponse::class.java,
        )
        assertTrue(response.ok)
        assertEquals(2, response.files.size)
        assertEquals("eA==", response.files[0].contentB64)
        assertEquals("EXTERNAL_MODIFIED", response.files[1].error)
    }

    @Test
    fun folderRecoveryContractParsesInventoryAndRestoreOutcome() {
        val inventory = ApiJson.decode(
            "/v1/recovery/folders",
            """{"root_id":"r","folders":[{"deletion_id":"del-1","rel_path":"Docs/Old","name":"Old","file_count":4,"folder_count":2,"total_bytes":88,"link_count":1,"backup_available":true,"state":"HELD","deleted_at":123,"device_name":"Pixel"}]}""",
            gson,
            FolderRecoveryResponse::class.java,
        )
        val folder = inventory.folders.single()
        assertEquals("del-1", folder.deletionId)
        assertEquals("Docs/Old", folder.relPath)
        assertEquals(4L, folder.fileCount)
        assertEquals(2L, folder.folderCount)
        assertEquals(88L, folder.totalBytes)
        assertEquals(1L, folder.linkCount)
        assertTrue(folder.backupAvailable)

        val outcome = ApiJson.decode(
            "/v1/recovery/folders/del-1/restore",
            """{"status":"APPLIED","result":"APPLIED","kind":"restore_folder","deletion_id":"del-1","op_id":"op-1","rel_path":"Docs/Old","name":"Old"}""",
            gson,
            com.docworkspace.app.net.OpResult::class.java,
        )
        assertEquals("APPLIED", outcome.status)
        assertEquals("op-1", outcome.opId)
        assertEquals("Docs/Old", outcome.relPath)
    }

    @Test
    fun forbiddenOperationCodesAreNotMisreadAsDeviceRevocation() {
        fun classify(code: String): HostFailure = HostFailure.from(
            ApiException(403, "forbidden", """{"error":"$code","detail":"host detail"}"""),
        )

        val path = classify("PATH_NOT_ALLOWED")
        assertEquals(FailureKind.ACCESS, path.kind)
        assertEquals("That item is unavailable", path.title)
        assertFalse(path.needsPairing)

        val paused = classify("RESOURCE_UNAVAILABLE")
        assertEquals(FailureKind.ACCESS, paused.kind)
        assertEquals("That share is unavailable", paused.title)
        assertFalse(paused.needsPairing)

        val readOnly = classify("READ_ONLY")
        assertEquals(FailureKind.ACCESS, readOnly.kind)
        assertEquals("This share is view only", readOnly.title)
        assertFalse(readOnly.needsPairing)
    }

    @Test
    fun folderStatsParsesCompleteCountsAndPartialTruth() {
        val complete = ApiJson.decode(
            "/v1/folder-stats",
            """{"root_id":"r","dir":"Docs","file_count":5,"folder_count":1,"total_bytes":32,"link_count":0,"not_counted_count":0,"complete":true,"truncated_reason":null}""",
            gson,
            FolderStatsDto::class.java,
        )
        assertEquals(5L, complete.fileCount)
        assertEquals(1L, complete.folderCount)
        assertEquals(32L, complete.totalBytes)
        assertTrue(complete.complete)

        val partial = ApiJson.decode(
            "/v1/folder-stats",
            """{"root_id":"r","dir":"Docs","file_count":100,"folder_count":2,"total_bytes":1024,"link_count":1,"not_counted_count":3,"complete":false,"truncated_reason":"too many items to count completely"}""",
            gson,
            FolderStatsDto::class.java,
        )
        assertFalse(partial.complete)
        assertEquals(1L, partial.linkCount)
        assertEquals(3L, partial.notCountedCount)
        assertEquals("too many items to count completely", partial.truncatedReason)
    }

    @Test
    fun indexStateParsesAndFingerprintCoversEveryAggregate() {
        val state = indexState(
            """{"root_id":"root-1","files":3,"updated_at":1234,"bytes":99,"revision_sum":8,"mtime_sum":4321,"epoch":17}""",
        )
        assertEquals("root-1", state.rootId)
        assertEquals("3:1234:99:8:4321:17", state.fingerprint)
        assertEquals(state.fingerprint, state.copy().fingerprint)
        assertTrue(state.copy(files = 4).fingerprint != state.fingerprint)
        assertTrue(state.copy(updatedAt = 1235).fingerprint != state.fingerprint)
        assertTrue(state.copy(bytes = 100).fingerprint != state.fingerprint)
        assertTrue(state.copy(revisionSum = 9).fingerprint != state.fingerprint)
        assertTrue(state.copy(mtimeSum = 4322).fingerprint != state.fingerprint)
        assertTrue(state.copy(epoch = 18).fingerprint != state.fingerprint)
        // The root is the scope of the request, not part of change detection.
        assertEquals(state.fingerprint, state.copy(rootId = "root-2").fingerprint)
    }

    // ---- /v1/roots: the shape that used to crash Browse --------------------

    @Test
    fun rootsFixtureParsesExactlyAsTheHostSendsIt() {
        val response = roots(fixture("roots_response.json"))
        assertEquals(2, response.roots.size)
        assertEquals("root-notes", response.roots[0].rootId)
        assertEquals("Notes", response.roots[0].name)
        assertFalse(response.roots[0].isFile)
        assertEquals("Specs", response.roots[1].name)
        assertTrue("a single shared file must keep its kind", response.roots[1].isFile)
    }

    @Test
    fun rootsWithoutKindAreTreatedAsFolders() {
        val response = roots("""{"roots":[{"root_id":"r","name":"Docs"}]}""")
        assertFalse(response.roots.single().isFile)
    }

    @Test
    fun missingFilesAreReportedNotHidden() {
        val response = tree(
            """{"root_id":"r","dir":"","entries":[
              {"name":"gone.md","rel_path":"gone.md","kind":"file","file_id":"f1","missing":true}
            ]}""",
        )
        val entry = response.entries.single()
        assertTrue(entry.missing)
        assertFalse(entry.isDir)
        assertEquals("f1", entry.fileId)
    }

    @Test
    fun entriesDefaultToNotMissing() {
        val response = tree(fixture("tree_response.json"))
        assertTrue(response.entries.none { it.missing })
    }

    @Test
    fun fileShareListingHoldsOneDocument() {
        val response = tree(
            """{"root_id":"r","dir":"","entries":[
              {"name":"report.pdf","rel_path":"report.pdf","kind":"file","file_id":"f9","size":2048,"rev":4}
            ]}""",
        )
        assertEquals(1, response.entries.size)
        assertEquals("report.pdf", response.entries.single().relPath)
    }

    @Test
    fun emptyRootsIsAnEmptyListNotAnError() {
        assertTrue(roots("""{"roots":[]}""").roots.isEmpty())
    }

    @Test
    fun missingRootsFieldDegradesToAnEmptyList() {
        assertTrue(roots("""{"host_id":"abc"}""").roots.isEmpty())
    }

    @Test
    fun nullRootsFieldDegradesToAnEmptyList() {
        assertTrue(roots("""{"roots":null}""").roots.isEmpty())
    }

    /** The exact regression: the host used to answer `[ ... ]` at the root. */
    @Test
    fun bareArrayRootIsRejectedAsAContractFailure() {
        val failure = contractFailure("""[{"root_id":"a","name":"A"}]""")
        assertEquals(FailureKind.CONTRACT, failure.kind)
        assertTrue(failure.detail.contains("a list"))
        assertFalse("a parse failure is not a network outage", failure.title.contains("reach"))
        assertFalse(failure.needsPairing)
    }

    @Test
    fun malformedJsonIsRejected() {
        assertEquals(FailureKind.CONTRACT, contractFailure("""{"roots": [""").kind)
    }

    @Test
    fun htmlErrorPageIsRejected() {
        val failure = contractFailure("<!doctype html><h1>Blocked</h1>")
        assertEquals(FailureKind.CONTRACT, failure.kind)
        assertTrue(failure.detail.contains("web page"))
    }

    @Test
    fun emptyBodyIsRejected() {
        assertEquals(FailureKind.CONTRACT, contractFailure("   ").kind)
    }

    @Test
    fun jsonNullBodyIsRejected() {
        assertEquals(FailureKind.CONTRACT, contractFailure("null").kind)
    }

    @Test
    fun metadataBatchFixtureKeepsPresentMissingAndUnavailableDistinct() {
        val response = ApiJson.decode(
            "/v1/files/meta",
            fixture("meta_batch_response.json"),
            gson,
            FileMetaBatchResponse::class.java,
        )
        assertEquals(3, response.files.size)
        val live = response.files[0]
        assertEquals("OK", live.status)
        assertEquals("abc123", live.metaOrNull()?.contentHash)
        assertEquals(3L, live.metaOrNull()?.rev)
        assertEquals("MISSING", response.files[1].status)
        assertNull(response.files[1].metaOrNull())
        assertEquals("UNAVAILABLE", response.files[2].status)
        assertNull(response.files[2].metaOrNull())
    }

    // ---- /v1/tree ----------------------------------------------------------
    // ---- /v1/tree ----------------------------------------------------------

    @Test
    fun treeFixtureParsesFoldersAndFiles() {
        val response = tree(fixture("tree_response.json"))
        assertEquals("root-notes", response.rootId)
        assertEquals("projects", response.dir)
        assertEquals(2, response.entries.size)

        val file = response.entries.first { it.name == "readme.md" }
        assertEquals("file-readme", file.fileId)
        assertFalse(file.isDir)
        assertTrue(file.editable)
        assertEquals(128L, file.size)
        assertEquals(3L, file.rev)

        val folder = response.entries.first { it.name == "drafts" }
        assertTrue(folder.isDir)
        assertNull(folder.fileId)
        assertFalse(folder.editable)
    }

    @Test
    fun emptyTreeIsAnEmptyList() {
        val response = tree("""{"root_id":"r","dir":"","entries":[]}""")
        assertTrue(response.entries.isEmpty())
        assertNull(response.error)
    }

    @Test
    fun treePaginationMetadataDefaultsToACompleteOlderHostPage() {
        val legacy = tree("""{"root_id":"r","dir":"","entries":[]}""")
        assertFalse(legacy.hasMore)
        assertNull(legacy.nextAfter)
        assertNull(legacy.totalCount)

        val paged = tree(
            """{"root_id":"r","dir":"","entries":[],"has_more":true,"next_after":"cursor-1","total_count":900}""",
        )
        assertTrue(paged.hasMore)
        assertEquals("cursor-1", paged.nextAfter)
        assertEquals(900, paged.totalCount)
    }

    @Test
    fun nullTreeEntriesDegradeToAnEmptyList() {
        assertTrue(tree("""{"root_id":"r","dir":"","entries":null}""").entries.isEmpty())
    }

    @Test
    fun entriesWithMissingOptionalFieldsStillParse() {
        val response = tree("""{"root_id":"r","dir":"","entries":[{"name":"a.md","rel_path":"a.md","kind":"file"}]}""")
        val entry = response.entries.single()
        assertEquals("a.md", entry.name)
        assertEquals("a.md", entry.relPath)
        assertEquals(0L, entry.size)
        assertNull(entry.fileId)
    }

    @Test
    fun arrayRootOnTreeIsRejected() {
        val error = try {
            tree("""[{"name":"a"}]""")
            fail("expected rejection")
            throw AssertionError("unreachable")
        } catch (error: ApiContractException) {
            error
        }
        assertEquals(FailureKind.CONTRACT, HostFailure.from(error).kind)
    }

    // ---- /v1/file/:id/versions and /v1/version/:id -------------------------

    @Test
    fun versionHistoryParsesWithoutAbsolutePcPaths() {
        val response = ApiJson.decode(
            "/v1/file/f/versions",
            """{"file_id":"f","snapshot_max_bytes":8388608,"versions":[
              {"version_id":"v2","rev":4,"size":128,"created_at":1760000000000,"device_name":"Pixel"}
            ]}""",
            gson,
            VersionsResponse::class.java,
        )
        assertEquals(8388608L, response.snapshotMaxBytes)
        val version = response.versions.single()
        assertEquals("v2", version.versionId)
        assertEquals(4L, version.rev)
        assertEquals(128L, version.size)
        assertEquals("Pixel", version.deviceName)
    }

    @Test
    fun versionPreviewKeepsIntegrityVerdict() {
        val preview = ApiJson.decode(
            "/v1/version/v2",
            """{"version_id":"v2","file_id":"f","rev":4,"text":"before","matches_recorded":false}""",
            gson,
            VersionContentDto::class.java,
        )
        assertEquals("before", preview.text)
        assertFalse(preview.matchesRecorded)
    }

    @Test
    fun deletedRecoveryInventoryParsesNewestSnapshotTruth() {
        val response = ApiJson.decode(
            "/v1/recovery/deleted",
            """{"root_id":"r","deleted":[
              {"file_id":"f","rel_path":"notes/a.md","name":"a.md","size":128,"rev":4,
               "deleted_kind":"api","version_id":"v4","version_rev":4,"version_size":128,
               "created_at":1760000000000,"device_name":"Pixel","backup_available":true,"deleted_at":1760000001000}
            ]}""",
            gson,
            DeletedRecoveryResponse::class.java,
        )
        val row = response.deleted.single()
        assertEquals("f", row.fileId)
        assertEquals("notes/a.md", row.relPath)
        assertEquals("v4", row.versionId)
        assertEquals(4L, row.versionRev)
        assertTrue(row.backupAvailable)
        assertEquals(1760000001000L, row.deletedAt)
    }

    @Test
    fun purgeRecoveryResponseParsesStorageTruth() {
        val response = ApiJson.decode(
            "/v1/recovery/deleted/f",
            """{"file_id":"f","rel_path":"notes/a.md","removed_versions":3,"freed_bytes":1048576}""",
            gson,
            PurgeRecoveryResponse::class.java,
        )
        assertEquals("f", response.fileId)
        assertEquals(3, response.removedVersions)
        assertEquals(1048576L, response.freedBytes)
    }

    @Test
    fun deletedRecoveryMissingListDegradesToEmpty() {
        val response = ApiJson.decode(
            "/v1/recovery/deleted",
            """{"root_id":"r"}""",
            gson,
            DeletedRecoveryResponse::class.java,
        )
        assertTrue(response.deleted.isEmpty())
    }

    // ---- HTTP statuses -----------------------------------------------------

    @Test
    fun unauthorizedMeansPairingIsGone() {
        val failure = HostFailure.from(ApiException(401, "GET /v1/roots failed"))
        assertEquals(FailureKind.NOT_PAIRED, failure.kind)
        assertTrue(failure.needsPairing)
        assertFalse(failure.canRetry)
    }

    @Test
    fun forbiddenMeansTheDeviceWasRevoked() {
        val failure = HostFailure.from(ApiException(403, "GET /v1/roots failed"))
        assertEquals(FailureKind.REVOKED, failure.kind)
        assertTrue(failure.needsPairing)
    }

    @Test
    fun notFoundIsAnAccessFailure() {
        val failure = HostFailure.from(ApiException(404, "GET /v1/file/x failed"))
        assertEquals(FailureKind.ACCESS, failure.kind)
        assertTrue(failure.canRetry)
    }

    @Test
    fun serverErrorsAreReportedAsPcProblems() {
        val failure = HostFailure.from(ApiException(500, "GET /v1/tree failed"))
        assertEquals(FailureKind.SERVER, failure.kind)
        assertTrue(failure.canRetry)
    }

    // ---- Transport --------------------------------------------------------

    @Test
    fun transportFailuresAreClassifiedTruthfully() {
        assertEquals(FailureKind.OFFLINE, HostFailure.from(UnknownHostException("192.168.1.9")).kind)
        assertEquals(FailureKind.REFUSED, HostFailure.from(ConnectException("refused")).kind)
        assertEquals(FailureKind.TIMEOUT, HostFailure.from(SocketTimeoutException("timeout")).kind)
        assertEquals(FailureKind.TLS, HostFailure.from(SSLHandshakeException("bad cert")).kind)
        assertEquals(FailureKind.INTERRUPTED, HostFailure.from(java.io.IOException("reset")).kind)
    }

    @Test
    fun userFacingTextNeverLeaksExceptionNames() {
        val samples = listOf<Throwable>(
            ApiContractException("/v1/roots", "a list"),
            ApiException(500, "boom"),
            UnknownHostException("host"),
            SSLHandshakeException("cert"),
            IllegalStateException("Expected BEGIN_OBJECT but was BEGIN_ARRAY"),
        )
        for (sample in samples) {
            val failure = HostFailure.from(sample)
            val text = "${failure.title} ${failure.detail} ${failure.action}"
            assertFalse("leaked java.* in: $text", text.contains("java."))
            assertFalse("leaked exception suffix in: $text", text.contains("Exception"))
            assertTrue("missing guidance for ${failure.kind}", failure.action.isNotBlank())
            assertNotNull(failure.title)
            assertTrue("drafts must always be reported safe", failure.draftsSafe)
        }
    }

    @Test
    fun cancelledWorkIsNotDisguisedAsAFailure() {
        // HostFailure.from must never be reached for cancellation, but if a
        // cancellation exception ever is, it must not claim a network outage.
        val failure = HostFailure.from(kotlinx.coroutines.CancellationException("stop"))
        assertFalse(failure.kind == FailureKind.OFFLINE)
    }

    @Test
    fun binaryCreateCarriesFrozenPayloadHash() {
        val json = gson.toJson(
            OpPushRequest(
                opId = "op",
                fileId = "file",
                baseRev = 0,
                kind = "create_file",
                contentB64 = "",
                payloadSha256 = "a".repeat(64),
                rootId = "root",
                dirPath = "",
                name = "photo.jpg",
            ),
        )
        assertTrue(json.contains("\"payload_sha256\":\"" + "a".repeat(64) + "\""))
    }

    @Test
    fun searchResponseParsesContentHitsAndKeepsSnippetsWithRows() {
        val response = gson.fromJson(
            """{"root_id":"root-1","query":"dashboard","total":1,"truncated":false,
              "eligible_files":2,"indexed_files":2,"index_complete":true,
              "results":[{"file_id":"file-1","rel_path":"notes/decisions.md","name":"decisions.md",
              "size":42,"rev":3,"content_hash":"hash","mtime":99,"editable":true,"capability":"markdown",
              "match_kind":"content","snippet":"a desk, not a dashboard"}]}""",
            SearchResponse::class.java,
        )

        val hit = response.results.single()
        val entry = hit.toEntry()
        assertTrue(response.indexComplete)
        assertEquals("content", hit.matchKind)
        assertEquals("file-1", entry.fileId)
        assertEquals("notes/decisions.md", entry.relPath)
        assertEquals("markdown", entry.capability)
        assertEquals("a desk, not a dashboard", entry.snippet)
    }
}
