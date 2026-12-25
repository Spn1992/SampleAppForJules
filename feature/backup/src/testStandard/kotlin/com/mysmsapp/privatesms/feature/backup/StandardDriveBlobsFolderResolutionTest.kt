package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class StandardDriveBlobsFolderResolutionTest {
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

    private fun newClient(): OkHttpGoogleDriveSyncClient =
        OkHttpGoogleDriveSyncClient(
            logger = PrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
            httpClient = OkHttpClient(),
        )

    @Test
    fun listRemoteBlobs_handlesMissingFoldersAndDriveErrorsWithDistinctMessages() =
        runTest {
            val client = newClient()

            // Missing root -> emptySet
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertEquals(emptySet<String>(), client.listRemoteBlobs("tok-list-root-404", DriveSyncScopeMode.DRIVE_FILE_VISIBLE))

            // Missing blobs subfolder -> emptySet
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r1","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertEquals(emptySet<String>(), client.listRemoteBlobs("tok-list-blobs-404", DriveSyncScopeMode.DRIVE_FILE_VISIBLE))

            // Root error -> IOException with root message + diagnosticCode
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"root boom"}}"""))
            try {
                client.listRemoteBlobs("tok-list-root-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                fail("Expected IOException on root folder query error")
            } catch (e: IOException) {
                assertEquals("Failed to resolve Google Drive backup root folder (folder_query_500)", e.message)
            }

            // Blobs subfolder error -> IOException with blobs message + diagnosticCode
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r2","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"blobs boom"}}"""))
            try {
                client.listRemoteBlobs("tok-list-blobs-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                fail("Expected IOException on blobs subfolder query error")
            } catch (e: IOException) {
                assertEquals("Failed to resolve Google Drive blobs subfolder (subfolder_query_503)", e.message)
            }
        }

    @Test
    fun blobExists_returnsFalseOnMissingFoldersOrDriveErrors_andTrueWhenFound() =
        runTest {
            val client = newClient()
            val sha = "%064x".format(101)

            // Missing root -> false
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertFalse(client.blobExists("tok-exists-root-missing", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha))

            // Missing blobs subfolder -> false
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r1","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertFalse(client.blobExists("tok-exists-blobs-missing", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha))

            // Root Drive error -> false
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"fail"}}"""))
            assertFalse(client.blobExists("tok-exists-root-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha))

            // Blobs subfolder Drive error -> false
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r2","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"fail"}}"""))
            assertFalse(client.blobExists("tok-exists-blobs-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha))

            // Happy path -> true
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r3","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"b3","name":"blobs"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"f3","name":"$sha.psmsblob"}]}"""))
            assertTrue(client.blobExists("tok-exists-ok", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha))
        }

    @Test
    fun uploadEncryptedBlobStream_preservesQueryAndCreateErrorOutcomes() =
        runTest {
            val client = newClient()
            val sha = "%064x".format(202)
            val payload = "encrypted-sidecar-bytes".toByteArray()

            // Root query HTTP error -> folder_query_401
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"unauth"}}"""))
            val rootQueryFail =
                client.uploadEncryptedBlobStream(
                    accessToken = "tok-up-root-q",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha,
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                ) as DriveUploadOutcome.Failure
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, rootQueryFail.errorType)
            assertEquals("folder_query_401", rootQueryFail.diagnosticCode)

            // Blobs subfolder query HTTP error -> subfolder_query_503
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r1","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"unavailable"}}"""))
            val blobsQueryFail =
                client.uploadEncryptedBlobStream(
                    accessToken = "tok-up-blobs-q",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha,
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                ) as DriveUploadOutcome.Failure
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, blobsQueryFail.errorType)
            assertEquals("subfolder_query_503", blobsQueryFail.diagnosticCode)

            // Happy path creates missing folders and uploads
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"r2","name":"PrivateSMS Backups"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"b2","name":"blobs"}"""))
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", server.url("/upload/s1").toString()))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"blob_id_2","name":"$sha.psmsblob"}"""))
            val ok =
                client.uploadEncryptedBlobStream(
                    accessToken = "tok-up-ok",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha,
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                ) as DriveUploadOutcome.Success
            assertEquals("blob_id_2", ok.fileId)
            assertEquals("b2", ok.folderId)
        }

    @Test
    fun openRemoteBlobInputStream_fallbackThrowsDistinctMessagesForRootVsBlobsFailures() =
        runTest {
            val client = newClient()
            val sha = "%064x".format(303)

            // Missing root -> "Remote backup root folder not found"
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertOpenBlobFailsWith(client, "tok-dl-root-missing", sha, "Remote backup root folder not found")

            // Root HTTP error -> "Remote backup root folder not found"
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"err"}}"""))
            assertOpenBlobFailsWith(client, "tok-dl-root-err", sha, "Remote backup root folder not found")

            // Missing blobs subfolder -> "Remote blobs/ folder not found"
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r1","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertOpenBlobFailsWith(client, "tok-dl-blobs-missing", sha, "Remote blobs/ folder not found")

            // Blobs subfolder HTTP error -> "Remote blobs/ folder not found"
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r2","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"err"}}"""))
            assertOpenBlobFailsWith(client, "tok-dl-blobs-err", sha, "Remote blobs/ folder not found")

            // Happy path fallback download
            val expectedBytes = "remote-encrypted-blob-data".toByteArray()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r3","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"b3","name":"blobs"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"f3","name":"$sha.psmsblob"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(String(expectedBytes)))
            val actual =
                client
                    .openRemoteBlobInputStream("tok-dl-ok", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha)
                    .use { it.readBytes() }
            assertArrayEquals(expectedBytes, actual)
        }

    @Test
    fun pruneUnreferencedBlobs_returnsZeroOnMissingFoldersOrDriveErrors_andDeletesStaleWhenResolved() =
        runTest {
            val client = newClient()
            val keepSha = "%064x".format(401)
            val staleSha = "%064x".format(402)

            // Missing root -> 0
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertEquals(0, client.pruneUnreferencedBlobs("tok-prune-root-missing", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf(keepSha)))

            // Missing blobs subfolder -> 0
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r1","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertEquals(0, client.pruneUnreferencedBlobs("tok-prune-blobs-missing", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf(keepSha)))

            // Root HTTP error -> 0
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"err"}}"""))
            assertEquals(0, client.pruneUnreferencedBlobs("tok-prune-root-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf(keepSha)))

            // Blobs subfolder HTTP error -> 0
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r2","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"err"}}"""))
            assertEquals(0, client.pruneUnreferencedBlobs("tok-prune-blobs-err", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf(keepSha)))

            // Happy path -> deletes stale blob
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"r3","name":"PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"b3","name":"blobs"}]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files":[{"id":"f_keep","name":"$keepSha.psmsblob"},{"id":"f_stale","name":"$staleSha.psmsblob"}]}""",
                ),
            )
            server.enqueue(MockResponse().setResponseCode(204))
            val pruned = client.pruneUnreferencedBlobs("tok-prune-ok", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf(keepSha))
            assertEquals(1, pruned)
        }

    private suspend fun assertOpenBlobFailsWith(
        client: OkHttpGoogleDriveSyncClient,
        token: String,
        sha: String,
        expectedMessage: String,
    ) {
        try {
            client.openRemoteBlobInputStream(token, DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha)
            fail("Expected IOException with message '$expectedMessage'")
        } catch (e: IOException) {
            assertEquals(expectedMessage, e.message)
        }
    }
}
