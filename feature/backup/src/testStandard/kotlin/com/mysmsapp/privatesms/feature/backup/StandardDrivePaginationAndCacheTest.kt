package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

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
}
