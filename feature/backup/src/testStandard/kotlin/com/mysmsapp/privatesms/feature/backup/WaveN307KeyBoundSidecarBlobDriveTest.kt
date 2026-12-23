package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.prefetchSidecarBlobs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class WaveN307KeyBoundSidecarBlobDriveTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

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
    fun okHttpDriveClient_restoresKeyBoundAndLegacyBlobs_withDirectAndPrefetchedSources() =
        runTest {
            val passphrase = "wave-n307-okhttp-drive!".toCharArray()
            val fixture = createKeyBoundAndLegacyFixture(passphrase)
            installDriveDispatcher(archiveBytes = fixture.archiveBytes, remoteBlobs = fixture.remoteBlobs)

            val logger = PrivacySafeLogger()
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = logger,
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val listed = client.listRemoteBlobs("ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertEquals(setOf(fixture.keyBoundStorageId, fixture.legacySha), listed)
            assertTrue(client.blobExists("ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, fixture.keyBoundStorageId))
            assertTrue(client.blobExists("ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, fixture.legacySha))

            val directSource = DriveSidecarBlobSource(client, "ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertDriveRestoreMatchesFixture(client, directSource, passphrase, fixture, logger)

            val prefetchedSource =
                prefetchSidecarBlobs(
                    requestedShas = setOf(fixture.keyBoundSha, fixture.legacySha),
                    blobTable = mapOf(fixture.keyBoundSha to fixture.keyBoundRef, fixture.legacySha to fixture.legacyRef),
                    blobSource = DriveSidecarBlobSource(client, "ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                )
            prefetchedSource.use { source ->
                assertDriveRestoreMatchesFixture(client, source, passphrase, fixture, logger)
            }
        }

    private suspend fun assertDriveRestoreMatchesFixture(
        client: OkHttpGoogleDriveSyncClient,
        blobSource: SidecarBlobSource,
        passphrase: CharArray,
        fixture: KeyBoundAndLegacyDriveFixture,
        logger: PrivacySafeLogger,
    ) {
        val store = InMemorySmsRestoreStore()
        val outcome =
            BackupRestoreManager(store, logger).restoreFromArchiveStream(
                openArchiveStream = {
                    runBlocking {
                        client.openRemoteArchiveInputStream("ya29.n307", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, "remote_archive_1")
                    }
                },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                blobSource = blobSource,
                stagingDirectory = tempFolder.newFolder(),
                storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
            ) as RestoreOutcome.Completed

        assertEquals(2, outcome.summary.attachmentsRestored)
        assertEquals(0, outcome.summary.missingAttachments)
        assertArrayEquals(fixture.keyBoundPlaintext, store.restoredAttachmentBytes(fixture.keyBoundSha))
        assertArrayEquals(fixture.legacyPlaintext, store.restoredAttachmentBytes(fixture.legacySha))
    }

    private fun createKeyBoundAndLegacyFixture(passphrase: CharArray): KeyBoundAndLegacyDriveFixture {
        val keyBoundPlaintext = "key-bound-drive-attachment-payload".toByteArray(Charsets.UTF_8)
        val legacyPlaintext = "legacy-sha256-drive-attachment-payload".toByteArray(Charsets.UTF_8)
        val keyBoundSha = PartPayloadHasher.sha256Hex(keyBoundPlaintext)
        val legacySha = PartPayloadHasher.sha256Hex(legacyPlaintext)
        val backupId = UUID.randomUUID()

        val keyBoundCipherOut = ByteArrayOutputStream()
        val keyBoundEncrypted =
            SidecarBlobCipher.encryptBlob(ByteArrayInputStream(keyBoundPlaintext), keyBoundCipherOut, keyBoundSha, backupId)
        val legacyCipherOut = ByteArrayOutputStream()
        val legacyEncrypted =
            SidecarBlobCipher.encryptBlob(ByteArrayInputStream(legacyPlaintext), legacyCipherOut, legacySha, backupId)

        val keyBoundRef =
            SidecarBlobReference(
                sha256Hex = keyBoundSha,
                contentType = "image/jpeg",
                plaintextSizeBytes = keyBoundPlaintext.size.toLong(),
                encryptedSizeBytes = keyBoundEncrypted.encryptedSizeBytes,
                keyBase64 = keyBoundEncrypted.keyBase64,
                originBackupId = backupId.toString(),
            )
        val legacyRef =
            SidecarBlobReference(
                sha256Hex = legacySha,
                contentType = "image/png",
                plaintextSizeBytes = legacyPlaintext.size.toLong(),
                encryptedSizeBytes = legacyEncrypted.encryptedSizeBytes,
                keyBase64 = legacyEncrypted.keyBase64,
                originBackupId = backupId.toString(),
            )
        val archiveBytes = buildTwoAttachmentArchive(passphrase, backupId, keyBoundRef, legacyRef)
        val remoteBlobs =
            mapOf(
                "blob_keybound" to (SidecarBlobCipher.blobFileName(keyBoundEncrypted.storageId) to keyBoundCipherOut.toByteArray()),
                "blob_legacy" to (SidecarBlobCipher.blobFileName(legacySha) to legacyCipherOut.toByteArray()),
            )
        return KeyBoundAndLegacyDriveFixture(
            archiveBytes = archiveBytes,
            remoteBlobs = remoteBlobs,
            keyBoundPlaintext = keyBoundPlaintext,
            legacyPlaintext = legacyPlaintext,
            keyBoundSha = keyBoundSha,
            legacySha = legacySha,
            keyBoundStorageId = keyBoundEncrypted.storageId,
            keyBoundRef = keyBoundRef,
            legacyRef = legacyRef,
        )
    }

    private fun buildTwoAttachmentArchive(
        passphrase: CharArray,
        backupId: UUID,
        keyBoundRef: SidecarBlobReference,
        legacyRef: SidecarBlobReference,
    ): ByteArray {
        val mms =
            MmsMessageRecord(
                timestampEpochMs = 1_766_100_000_000L,
                messageBox = 1,
                messageId = "mms-n307",
                addresses = listOf(MmsAddressRecord(137, "+919876543210")),
                parts =
                    listOf(
                        MmsPartRecord(
                            0,
                            "image/jpeg",
                            "keybound.jpg",
                            blobSha256 = keyBoundRef.sha256Hex,
                            byteSize = keyBoundRef.plaintextSizeBytes,
                        ),
                        MmsPartRecord(
                            1,
                            "image/png",
                            "legacy.png",
                            blobSha256 = legacyRef.sha256Hex,
                            byteSize = legacyRef.plaintextSizeBytes,
                        ),
                    ),
            )
        val archiveOut = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = { archiveOut.apply { reset() } },
                inputOpener = { ByteArrayInputStream(archiveOut.toByteArray()) },
            )
        StreamingBackupEngine(allowCloudBackup = true).createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_766_100_000_000L,
        ) { plaintextOut ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
            writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = 1_766_100_000_000L))
            writer.writeRecord(NdjsonArchiveRecord.Sms(SmsMessageRecord("+919876543210", 1_766_100_000_000L, "Wave N307 Drive Restore")))
            writer.writeRecord(NdjsonArchiveRecord.Mms(mms))
            writer.writeRecord(NdjsonArchiveRecord.BlobRef(keyBoundRef))
            writer.writeRecord(NdjsonArchiveRecord.BlobRef(legacyRef))
            writer.flush()
        }
        return archiveOut.toByteArray()
    }

    private fun installDriveDispatcher(
        archiveBytes: ByteArray,
        remoteBlobs: Map<String, Pair<String, ByteArray>>,
    ) {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.contains("/drive/v3/files/remote_archive_1") && path.contains("alt=media") ->
                            MockResponse().setResponseCode(200).setBody(Buffer().write(archiveBytes))

                        path.contains("alt=media") -> {
                            val fileId = path.substringAfter("/drive/v3/files/").substringBefore("?")
                            val bytes = remoteBlobs[fileId]?.second ?: return MockResponse().setResponseCode(404)
                            MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
                        }

                        path.contains("blobs_folder_1") -> {
                            val items =
                                remoteBlobs.entries.joinToString(separator = ",") { (id, pair) ->
                                    """{"id":"$id","name":"${pair.first}"}"""
                                }
                            MockResponse().setResponseCode(200).setBody("""{"files":[$items]}""")
                        }

                        path.contains("visible_folder_1") ->
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"blobs_folder_1","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}]}""")

                        path.contains("/drive/v3/files") -> {
                            val folderName = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                            MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"visible_folder_1","name":"$folderName"}]}""")
                        }

                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
    }

    @Suppress("LongParameterList")
    private class KeyBoundAndLegacyDriveFixture(
        val archiveBytes: ByteArray,
        val remoteBlobs: Map<String, Pair<String, ByteArray>>,
        val keyBoundPlaintext: ByteArray,
        val legacyPlaintext: ByteArray,
        val keyBoundSha: String,
        val legacySha: String,
        val keyBoundStorageId: String,
        val keyBoundRef: SidecarBlobReference,
        val legacyRef: SidecarBlobReference,
    )
}
