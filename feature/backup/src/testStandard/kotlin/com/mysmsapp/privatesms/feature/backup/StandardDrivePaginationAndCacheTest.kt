@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class StandardDrivePaginationAndCacheTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun listRemoteBlobs_paginatesAcrossNextPageToken_forMoreThan100Blobs() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val allShas = (1..150).map { idx -> "%064x".format(idx) }
            val page1Files =
                allShas
                    .take(100)
                    .mapIndexed { i, sha -> """{"id": "f_$i", "name": "$sha.psmsblob"}""" }
                    .joinToString(",")
            val page2Files =
                allShas
                    .drop(100)
                    .mapIndexed { i, sha -> """{"id": "f_${100 + i}", "name": "$sha.psmsblob"}""" }
                    .joinToString(",")

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_p", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_p", "name": "blobs"}]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"nextPageToken": "tok_page_2", "files": [$page1Files]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [$page2Files]}"""))

            val remote = client.listRemoteBlobs("ya29.paginated", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertEquals(150, remote.size)
            assertEquals(allShas.toSet(), remote)

            server.takeRequest()
            server.takeRequest()
            val firstPageReq = server.takeRequest()
            assertTrue(firstPageReq.path!!.contains("pageSize=1000"))
            assertTrue(firstPageReq.path!!.contains("nextPageToken"))
            val secondPageReq = server.takeRequest()
            assertTrue(secondPageReq.path!!.contains("pageToken=tok_page_2"))
        }

    @Test
    fun uploadEncryptedBlobStream_cachesFolderIdsAcrossRepeatedUploads() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            // Only 1 root folder lookup + 1 blobs subfolder lookup for 3 consecutive blob uploads (2 requests per resumable upload).
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_c", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_c", "name": "blobs"}]}"""))
            for (i in 1..3) {
                val sha = "%064x".format(i)
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Location", server.url("/upload/session/cached-$i").toString()),
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blob_$i", "name": "$sha.psmsblob"}"""))
            }

            for (i in 1..3) {
                val sha = "%064x".format(i)
                val payload = "encrypted-blob-$i".toByteArray()
                val outcome =
                    client.uploadEncryptedBlobStream(
                        accessToken = "ya29.cached-session",
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        sha256Hex = sha,
                        encryptedSizeBytes = payload.size.toLong(),
                        openBlobStream = { ByteArrayInputStream(payload) },
                    )
                assertTrue(outcome is DriveUploadOutcome.Success)
            }

            assertEquals(8, server.requestCount)
        }

    @Test
    fun listRemoteArchives_paginatesAcrossNextPageToken_andSortsDescending() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val nonArchiveNoise =
                (1..105).joinToString(",") { i ->
                    """{"id": "noise_$i", "name": "notes_$i.txt", "createdTime": "2026-01-01T00:00:00Z", "size": "12"}"""
                }
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_arch", "name": "PrivateSMS Backups"}]}"""),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"nextPageToken": "arch_p2", "files": [$nonArchiveNoise, {"id": "a_old", "name": "backup_old.psmsbak", "createdTime": "2026-01-02T00:00:00Z", "size": "100"}]}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files": [{"id": "a_new", "name": "backup_new.psmsbak", "createdTime": "2026-01-05T00:00:00Z", "size": "200"}]}""",
                ),
            )

            val outcome = client.listRemoteArchives("ya29.arch-pages", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertTrue(outcome is DriveArchiveListOutcome.Success)
            val archives = (outcome as DriveArchiveListOutcome.Success).archives
            assertEquals(listOf("a_new", "a_old"), archives.map { it.fileId })

            server.takeRequest()
            val p1Req = server.takeRequest()
            assertTrue(p1Req.path!!.contains("pageSize=1000"))
            assertTrue(p1Req.path!!.contains("nextPageToken"))
            val p2Req = server.takeRequest()
            assertTrue(p2Req.path!!.contains("pageToken=arch_p2"))
        }

    @Test
    fun listRemoteArchives_failsClosedOnMidPaginationHttpError_andEvictsFolderCacheOn404() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_evict", "name": "PrivateSMS Backups"}]}"""),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"nextPageToken": "p2_fail", "files": [{"id": "a1", "name": "b1.psmsbak", "createdTime": "2026-01-02T00:00:00Z", "size": "10"}]}""",
                ),
            )
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error": {"message": "Not Found"}}"""))
            // Second call must re-query root folder because 404 evicted cache.
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_evict_2", "name": "PrivateSMS Backups"}]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

            val failed = client.listRemoteArchives("ya29.mid-fail", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertTrue(failed is DriveArchiveListOutcome.Failure)
            assertEquals("archive_list_http_404", (failed as DriveArchiveListOutcome.Failure).diagnosticCode)

            val retried = client.listRemoteArchives("ya29.mid-fail", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertTrue(retried is DriveArchiveListOutcome.Success)
            assertEquals(5, server.requestCount)
        }

    @Test
    fun listRemoteArchives_failsClosedOnRepeatedNextPageTokenCycle() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_cyc", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"nextPageToken": "loop_tok", "files": [{"id": "a1", "name": "b1.psmsbak", "createdTime": "2026-01-02T00:00:00Z"}]}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"nextPageToken": "loop_tok", "files": [{"id": "a2", "name": "b2.psmsbak", "createdTime": "2026-01-01T00:00:00Z"}]}""",
                ),
            )

            val outcome = client.listRemoteArchives("ya29.cycle", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertTrue(outcome is DriveArchiveListOutcome.Failure)
            assertEquals("archive_list_pagination_cycle", (outcome as DriveArchiveListOutcome.Failure).diagnosticCode)
        }

    @Test
    fun uploadEncryptedArchiveStream_rotatesOlderArchivesAcrossMultiplePages() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val archivePayload = "PSMSBK01encrypted-archive-payload".toByteArray()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_rot", "name": "PrivateSMS Backups"}]}"""))
            // Resumable upload init + upload PUT
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", server.url("/upload/session/rot-1").toString()),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "a3", "name": "b3.psmsbak"}"""))
            // Rotation paginated listing: page 1 has a3, a2; page 2 has a1 (keepLastN=2 -> delete a1)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"nextPageToken": "rot_p2", "files": [
                        {"id": "a3", "name": "b3.psmsbak", "createdTime": "2026-01-03T00:00:00Z"},
                        {"id": "a2", "name": "b2.psmsbak", "createdTime": "2026-01-02T00:00:00Z"}
                    ]}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files": [{"id": "a1", "name": "b1.psmsbak", "createdTime": "2026-01-01T00:00:00Z"}]}""",
                ),
            )
            // Delete a1
            server.enqueue(MockResponse().setResponseCode(204))

            val outcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "ya29.rot",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "b3.psmsbak",
                    archiveSizeBytes = archivePayload.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(archivePayload) },
                    keepLastN = 2,
                )
            assertTrue(outcome is DriveUploadOutcome.Success)
            assertEquals(1, (outcome as DriveUploadOutcome.Success).rotatedOutCount)

            val requests = List(server.requestCount) { server.takeRequest() }
            assertTrue(requests.any { it.method == "DELETE" && it.path!!.endsWith("/drive/v3/files/a1") })
        }

    @Test
    fun incompleteBlobListing_failsClosedAcrossListPruneAndDeleteAll() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )
            val sha1 = "%064x".format(1)

            // 1) listRemoteBlobs throws IOException when page 2 fails (HTTP 500)
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_inc", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_inc", "name": "blobs"}]}"""))
            server.enqueue(
                MockResponse()
                    .setResponseCode(
                        200,
                    ).setBody("""{"nextPageToken": "bp2", "files": [{"id": "b1", "name": "$sha1.psmsblob"}]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))

            try {
                client.listRemoteBlobs("test-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                fail("Expected IOException when blob listing is incomplete")
            } catch (_: IOException) {
                // expected
            }

            // 2) pruneUnreferencedBlobs aborts with 0 deletions on repeated nextPageToken cycle
            server.enqueue(
                MockResponse()
                    .setResponseCode(
                        200,
                    ).setBody("""{"nextPageToken": "cyc", "files": [{"id": "b1", "name": "$sha1.psmsblob"}]}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(
                        200,
                    ).setBody("""{"nextPageToken": "cyc", "files": [{"id": "b1", "name": "$sha1.psmsblob"}]}"""),
            )
            val pruned =
                client.pruneUnreferencedBlobs(
                    accessToken = "test-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    referencedBlobShas = emptySet(),
                )
            assertEquals(0, pruned)

            // 3) deleteAllRemoteBackups returns Failure when blob listing is incomplete
            // Archives listing returns empty
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            // Blob listing page 1 succeeds, page 2 fails
            server.enqueue(
                MockResponse()
                    .setResponseCode(
                        200,
                    ).setBody("""{"nextPageToken": "del_p2", "files": [{"id": "b1", "name": "$sha1.psmsblob"}]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))

            val deleteAllOutcome =
                client.deleteAllRemoteBackups("test-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertTrue(deleteAllOutcome is DriveDeleteAllOutcome.Failure)
            val failure = deleteAllOutcome as DriveDeleteAllOutcome.Failure
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, failure.errorType)
            assertEquals("delete_all_incomplete_blob_list", failure.diagnosticCode)
        }

    @Test
    fun listRemoteBlobs_throwsIOExceptionWithSanitizedCode_onRootFolderLookupHttpErrors() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            for (statusCode in listOf(401, 429, 500, 503)) {
                val token = "test-root-error-token-$statusCode"
                val rawBody = """{"error": {"message": "sensitive-root-body-$statusCode"}}"""
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody(rawBody))

                try {
                    client.listRemoteBlobs(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    fail("Expected IOException when root folder lookup returns HTTP $statusCode")
                } catch (e: IOException) {
                    val message = e.message.orEmpty()
                    assertTrue(
                        "Expected diagnosticCode folder_query_$statusCode in '$message'",
                        message.contains("folder_query_$statusCode"),
                    )
                    assertTrue("Must not leak access token", !message.contains(token))
                    assertTrue("Must not leak raw Drive body", !message.contains("sensitive-root-body-$statusCode"))
                }
            }
        }

    @Test
    fun listRemoteBlobs_throwsIOExceptionWithSanitizedCode_onBlobsSubfolderLookupHttpErrors() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            for (statusCode in listOf(401, 429, 500, 503)) {
                val token = "test-blobs-error-token-$statusCode"
                val rawBody = """{"error": {"message": "sensitive-blobs-body-$statusCode"}}"""
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "root_$statusCode", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody(rawBody))

                try {
                    client.listRemoteBlobs(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    fail("Expected IOException when blobs subfolder lookup returns HTTP $statusCode")
                } catch (e: IOException) {
                    val message = e.message.orEmpty()
                    assertTrue(
                        "Expected diagnosticCode subfolder_query_$statusCode in '$message'",
                        message.contains("subfolder_query_$statusCode"),
                    )
                    assertTrue("Must not leak access token", !message.contains(token))
                    assertTrue("Must not leak raw Drive body", !message.contains("sensitive-blobs-body-$statusCode"))
                }
            }
        }

    @Test
    fun listRemoteBlobs_returnsEmptySet_whenRootOrBlobsFolderNotFound() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            // Root folder does not exist (HTTP 200 with empty files array)
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            val rootMissing = client.listRemoteBlobs("test-missing-root", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertEquals(emptySet<String>(), rootMissing)

            // Root folder exists, blobs subfolder does not exist (HTTP 200 with empty files array)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"files": [{"id": "root_empty_blobs", "name": "PrivateSMS Backups"}]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            val blobsMissing = client.listRemoteBlobs("test-missing-blobs", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertEquals(emptySet<String>(), blobsMissing)
        }

    @Test
    fun uploadEncryptedBlobStream_createsVisibleRootWithoutParents_createsSubfolderWithParents_andCachesBoth() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )
            val sha1 = "%064x".format(11)
            val sha2 = "%064x".format(12)
            val payload1 = "blob-payload-1".toByteArray()
            val payload2 = "blob-payload-2".toByteArray()

            // First upload: root missing -> create root -> blobs missing -> create blobs -> upload
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "created_root_1", "name": "PrivateSMS Backups"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "created_blobs_1", "name": "blobs"}"""))
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", server.url("/upload/session/create-1").toString()))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blob_created_1", "name": "$sha1.psmsblob"}"""))
            // Second upload: both root and subfolder are cached -> only resumable init + PUT
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", server.url("/upload/session/create-2").toString()))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blob_created_2", "name": "$sha2.psmsblob"}"""))

            val first =
                client.uploadEncryptedBlobStream(
                    "ya29.create-folders",
                    DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha1,
                    payload1.size.toLong(),
                ) { ByteArrayInputStream(payload1) }
            assertTrue(first is DriveUploadOutcome.Success)
            assertEquals("created_blobs_1", (first as DriveUploadOutcome.Success).folderId)

            val second =
                client.uploadEncryptedBlobStream(
                    "ya29.create-folders",
                    DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha2,
                    payload2.size.toLong(),
                ) { ByteArrayInputStream(payload2) }
            assertTrue(second is DriveUploadOutcome.Success)
            assertEquals(8, server.requestCount)

            val rootQueryReq = server.takeRequest()
            assertEquals("drive", rootQueryReq.requestUrl?.queryParameter("spaces"))
            assertTrue(
                !rootQueryReq.requestUrl
                    ?.queryParameter("q")
                    .orEmpty()
                    .contains("in parents"),
            )

            val rootCreateBody = server.takeRequest().body.readUtf8()
            assertTrue("Visible root creation must omit parents key", !rootCreateBody.contains("\"parents\""))
            assertTrue(rootCreateBody.contains("application/vnd.google-apps.folder"))

            val subQueryReq = server.takeRequest()
            assertEquals("drive", subQueryReq.requestUrl?.queryParameter("spaces"))
            assertTrue(
                subQueryReq.requestUrl
                    ?.queryParameter("q")
                    .orEmpty()
                    .contains("'created_root_1' in parents"),
            )

            val subCreateBody = server.takeRequest().body.readUtf8()
            assertTrue("Subfolder creation must include parent ID", subCreateBody.contains("\"parents\":[\"created_root_1\"]"))
        }

    @Test
    fun uploadEncryptedBlobStream_preservesFolderAndSubfolderCreateDiagnosticCodes() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )
            val sha = "%064x".format(21)
            val payload = "blob-payload".toByteArray()

            // Root creation failure -> folder_create_500
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error": {"message": "root create failed"}}"""))
            val rootFail =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.root-create-fail",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha,
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                )
            assertTrue(rootFail is DriveUploadOutcome.Failure)
            assertEquals("folder_create_500", (rootFail as DriveUploadOutcome.Failure).diagnosticCode)

            // Subfolder creation failure -> subfolder_create_503
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_ok", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error": {"message": "subfolder create failed"}}"""))
            val subFail =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.sub-create-fail",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha,
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                )
            assertTrue(subFail is DriveUploadOutcome.Failure)
            assertEquals("subfolder_create_503", (subFail as DriveUploadOutcome.Failure).diagnosticCode)
        }

    @Test
    fun listRemoteArchives_evictsFolderCacheOn401And403_andIncludesOrderBy() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            for (statusCode in listOf(401, 403)) {
                val token = "ya29.archive-evict-$statusCode"
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "root_a_$statusCode", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody("""{"error": {"message": "auth error"}}"""))
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "root_a_retry_$statusCode", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

                val failed = client.listRemoteArchives(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                assertTrue(failed is DriveArchiveListOutcome.Failure)
                assertEquals("archive_list_http_$statusCode", (failed as DriveArchiveListOutcome.Failure).diagnosticCode)

                val retried = client.listRemoteArchives(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                assertTrue(retried is DriveArchiveListOutcome.Success)

                server.takeRequest()
                val archiveListReq = server.takeRequest()
                assertEquals("createdTime desc", archiveListReq.requestUrl?.queryParameter("orderBy"))
                val retryRootReq = server.takeRequest()
                assertTrue(
                    "Expected root folder re-query after HTTP $statusCode eviction",
                    retryRootReq.requestUrl
                        ?.queryParameter("q")
                        .orEmpty()
                        .contains("application/vnd.google-apps.folder"),
                )
                server.takeRequest()
            }
        }

    @Test
    fun listRemoteBlobs_evictsFolderCacheOn401_403_404_andOmitsOrderBy() =
        runTest {
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            for (statusCode in listOf(401, 403, 404)) {
                val token = "ya29.blob-evict-$statusCode"
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "root_b_$statusCode", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_b_$statusCode", "name": "blobs"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody("""{"error": {"message": "blob list error"}}"""))
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "root_b_retry_$statusCode", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"files": [{"id": "blobs_b_retry_$statusCode", "name": "blobs"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

                try {
                    client.listRemoteBlobs(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    fail("Expected IOException on HTTP $statusCode blob list error")
                } catch (_: IOException) {
                    // expected
                }

                assertEquals(emptySet<String>(), client.listRemoteBlobs(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE))

                server.takeRequest()
                server.takeRequest()
                val blobListReq = server.takeRequest()
                assertEquals(null, blobListReq.requestUrl?.queryParameter("orderBy"))
                val retryRootReq = server.takeRequest()
                assertTrue(
                    retryRootReq.requestUrl
                        ?.queryParameter("q")
                        .orEmpty()
                        .contains("application/vnd.google-apps.folder"),
                )
                val retrySubfolderReq = server.takeRequest()
                assertTrue(
                    retrySubfolderReq.requestUrl
                        ?.queryParameter("q")
                        .orEmpty()
                        .contains("'root_b_retry_$statusCode' in parents"),
                )
                server.takeRequest()
            }
        }
}
