package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.Telephony
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1095ArchiveViewerPhotoPreviewTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }
    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun indexSynctechXml_decodesAndDownscalesBase64Images_andFallsBackOnCorruptAndUnsupportedParts() =
        runTest {
            val cacheRoot = tempFolder.newFolder("xml_photo_preview_cache")
            val xml = buildSampleXmlWithMixedAttachments()
            val indexer =
                BackupArchiveViewerIndexer(
                    factoryProvider = testFactoryProvider,
                    previewBudget = ArchiveMediaPreviewBudget(maxPreviewDimensionPx = 320),
                )

            val result =
                indexer.indexSyncTechXmlStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    xmlInputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                )

            result.use { indexed ->
                val messages = indexed.store.getMessagesPage("+15551234567", includeProtected = false)
                assertEquals(1, messages.totalCount)
                val attachments = messages.items[0].attachments
                assertEquals(6, attachments.size)
                assertDownscaledImageCached(indexed.store, attachments[0], maxDimensionPx = 320)
                assertNotNull("Expected previewMediaKey for valid PNG", attachments[1].previewMediaKey)
                assertNotNull(indexed.store.getMediaPreviewBlob(attachments[1].previewMediaKey!!))
                assertNull(attachments[2].previewMediaKey)
                assertNull(attachments[3].previewMediaKey)
                assertNull(attachments[4].previewMediaKey)
                assertNull(attachments[5].previewMediaKey)
            }

            val residualFiles = cacheRoot.walkTopDown().filter { it.isFile }.toList()
            assertTrue("Expected zero residual files after closing viewer result, found: $residualFiles", residualFiles.isEmpty())
        }

    private fun buildSampleXmlWithMixedAttachments(): String {
        val oversizedJpeg = createSolidImageBytes(width = 1600, height = 1200, color = Color.BLUE, format = Bitmap.CompressFormat.JPEG)
        val pngBytes = createSolidImageBytes(width = 120, height = 80, color = Color.GREEN, format = Bitmap.CompressFormat.PNG)
        val corruptBytes = "this-is-not-a-valid-image-payload".toByteArray(StandardCharsets.UTF_8)
        return """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <smses count="1">
              <mms date="1700000000000" msg_box="1" address="+15551234567" contact_name="Alice Photo" sub="Vacation">
                <parts>
                  <part seq="0" ct="text/plain" text="Look at these photos!" />
                  <part seq="1" ct="image/jpeg" name="beach.jpg" data="${Base64.getEncoder().encodeToString(oversizedJpeg)}" />
                  <part seq="2" ct="image/png" name="ticket.png" data="${Base64.getEncoder().encodeToString(pngBytes)}" />
                  <part seq="3" ct="image/jpeg" name="corrupt.jpg" data="${Base64.getEncoder().encodeToString(corruptBytes)}" />
                  <part seq="4" ct="image/jpeg" name="badbase64.jpg" data="!!!not-valid-base64!!!" />
                  <part seq="5" ct="application/pdf" name="itinerary.pdf" data="JVBERi0xLjQ=" />
                  <part seq="6" ct="image/svg+xml" name="vector.svg" data="PHN2Zz48L3N2Zz4=" />
                </parts>
              </mms>
            </smses>
            """.trimIndent()
    }

    private fun assertDownscaledImageCached(
        store: EphemeralArchiveViewerStore,
        attachment: ArchiveAttachmentMetadata,
        maxDimensionPx: Int,
    ) {
        assertNotNull("Expected previewMediaKey for ${attachment.fileName}", attachment.previewMediaKey)
        val blob = store.getMediaPreviewBlob(attachment.previewMediaKey!!)
        assertNotNull(blob)
        val bitmap = BitmapFactory.decodeByteArray(blob!!.previewBytes, 0, blob.previewBytes.size)
        assertNotNull(bitmap)
        assertTrue("Expected width <= $maxDimensionPx, got ${bitmap!!.width}", bitmap.width <= maxDimensionPx)
        assertTrue("Expected height <= $maxDimensionPx, got ${bitmap.height}", bitmap.height <= maxDimensionPx)
        bitmap.recycle()
    }

    @Test
    fun indexPsmsbakStreaming_decryptsInboxAndVaultTrashBlobImages_andHidesVaultWhileLocked() =
        runTest {
            val cacheRoot = tempFolder.newFolder("psmsbak_photo_preview_cache")
            val stagingDir = tempFolder.newFolder("psmsbak_photo_staging")
            val archiveFile = File(tempFolder.root, "photo-preview.psmsbak")
            val passphrase = "photo-preview-passphrase"
            val fixture = buildStreamingPhotoArchiveFixture(archiveFile, passphrase)

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = cacheRoot,
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                    stagingDirectory = stagingDir,
                    includeProtectedVaultInPreview = true,
                    blobSource = fixture.blobSource,
                )

            result.use { indexed ->
                val inboxPage = indexed.store.getMessagesPage("+15551112222", includeProtected = false)
                assertEquals(1, inboxPage.totalCount)
                val inboxAttachments = inboxPage.items[0].attachments
                assertEquals(3, inboxAttachments.size)
                assertEquals(fixture.inboxBlobSha, inboxAttachments[0].previewMediaKey)
                assertNotNull(indexed.store.getMediaPreviewBlob(fixture.inboxBlobSha))
                assertNull("Corrupt sidecar blob must fall back to null previewMediaKey", inboxAttachments[1].previewMediaKey)
                assertNull("Missing sidecar blob must fall back to null previewMediaKey", inboxAttachments[2].previewMediaKey)

                assertEquals(0, indexed.store.getMessagesPage("+15559998888", includeProtected = false).totalCount)
                val unlockedVaultPage = indexed.store.getMessagesPage("+15559998888", includeProtected = true)
                assertEquals(1, unlockedVaultPage.totalCount)
                assertEquals(fixture.vaultBlobSha, unlockedVaultPage.items[0].attachments[0].previewMediaKey)
                assertNull(indexed.store.getMediaPreviewBlob(fixture.vaultBlobSha, includeProtected = false))
                assertNotNull(indexed.store.getMediaPreviewBlob(fixture.vaultBlobSha, includeProtected = true))
            }

            val residualFiles = cacheRoot.walkTopDown().filter { it.isFile }.toList()
            assertTrue("Expected zero residual files in cacheRoot, found: $residualFiles", residualFiles.isEmpty())
        }

    private data class StreamingPhotoArchiveFixture(
        val inboxBlobSha: String,
        val vaultBlobSha: String,
        val blobSource: SidecarBlobSource,
    )

    private fun buildStreamingPhotoArchiveFixture(
        archiveFile: File,
        passphrase: String,
    ): StreamingPhotoArchiveFixture {
        val backupId = UUID.randomUUID()
        val inboxPhoto = createSolidImageBytes(width = 640, height = 480, color = Color.RED, format = Bitmap.CompressFormat.JPEG)
        val vaultPhoto = createSolidImageBytes(width = 480, height = 480, color = Color.MAGENTA, format = Bitmap.CompressFormat.PNG)
        val corruptBytes = "not-a-jpeg".toByteArray(StandardCharsets.UTF_8)
        val encryptedBlobs = mutableMapOf<String, ByteArray>()
        val inboxBlobRef = encryptSidecarBlob(inboxPhoto, "image/jpeg", backupId, encryptedBlobs)
        val vaultBlobRef = encryptSidecarBlob(vaultPhoto, "image/png", backupId, encryptedBlobs)
        val corruptBlobRef = encryptSidecarBlob(corruptBytes, "image/jpeg", backupId, encryptedBlobs)
        val missingBlobSha = sha256Hex("missing-blob".toByteArray(StandardCharsets.UTF_8))

        val records =
            listOf(
                NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_002_100_000L),
                buildInboxMmsRecord(inboxBlobRef, corruptBlobRef, missingBlobSha, inboxPhoto.size.toLong(), corruptBytes.size.toLong()),
                buildVaultMmsRecord(vaultBlobRef, vaultPhoto.size.toLong()),
                NdjsonArchiveRecord.BlobRef(inboxBlobRef),
                NdjsonArchiveRecord.BlobRef(vaultBlobRef),
                NdjsonArchiveRecord.BlobRef(corruptBlobRef),
            )
        writeStreamingArchive(archiveFile, passphrase, backupId, records)

        val blobSource =
            object : SidecarBlobSource {
                override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

                override fun openBlobInputStream(sha256Hex: String): InputStream =
                    ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
            }
        return StreamingPhotoArchiveFixture(inboxBlobRef.sha256Hex, vaultBlobRef.sha256Hex, blobSource)
    }

    private fun buildInboxMmsRecord(
        inboxBlobRef: SidecarBlobReference,
        corruptBlobRef: SidecarBlobReference,
        missingBlobSha: String,
        inboxSize: Long,
        corruptSize: Long,
    ): NdjsonArchiveRecord.Mms =
        NdjsonArchiveRecord.Mms(
            MmsMessageRecord(
                timestampEpochMs = 5_000L,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                subject = "Inbox Photo",
                addresses = listOf(MmsAddressRecord(type = 137, address = "+15551112222")),
                parts =
                    listOf(
                        MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "Here is the receipt"),
                        MmsPartRecord(
                            seq = 1,
                            contentType = "image/jpeg",
                            fileName = "receipt.jpg",
                            byteSize = inboxSize,
                            blobSha256 = inboxBlobRef.sha256Hex,
                        ),
                        MmsPartRecord(
                            seq = 2,
                            contentType = "image/jpeg",
                            fileName = "broken.jpg",
                            byteSize = corruptSize,
                            blobSha256 = corruptBlobRef.sha256Hex,
                        ),
                        MmsPartRecord(
                            seq = 3,
                            contentType = "image/jpeg",
                            fileName = "missing.jpg",
                            byteSize = 512L,
                            blobSha256 = missingBlobSha,
                        ),
                    ),
            ),
        )

    private fun buildVaultMmsRecord(
        vaultBlobRef: SidecarBlobReference,
        vaultSize: Long,
    ): NdjsonArchiveRecord.VaultTrashMms =
        NdjsonArchiveRecord.VaultTrashMms(
            VaultTrashMmsRecord(
                originalMessageMetaId = 77L,
                threadId = 99L,
                address = "+15559998888",
                storageState = "VAULT",
                timestampMillis = 6_000L,
                createdAtMillis = 6_000L,
                updatedAtMillis = 6_000L,
                pdu = ArchivedMmsPduRecord(msgBox = Telephony.Mms.MESSAGE_BOX_INBOX, subject = "Secret Photo"),
                addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+15559998888", addrType = 137)),
                parts =
                    listOf(
                        ArchivedMmsPartRecord(seqOrder = 0, seq = 0, contentType = "text/plain", textContent = "Vault caption"),
                        ArchivedMmsPartRecord(
                            seqOrder = 1,
                            seq = 1,
                            contentType = "image/png",
                            fileName = "secret.png",
                            blobSha256 = vaultBlobRef.sha256Hex,
                            plaintextByteSize = vaultSize,
                        ),
                    ),
            ),
        )

    @Test
    fun indexSynctechXml_enforcesSessionPreviewByteBudgetAndFallsBackWithoutFailingIndex() =
        runTest {
            val cacheRoot = tempFolder.newFolder("xml_budget_cache")
            val photo1 = createSolidImageBytes(width = 200, height = 200, color = Color.RED, format = Bitmap.CompressFormat.JPEG)
            val photo2 = createSolidImageBytes(width = 200, height = 200, color = Color.CYAN, format = Bitmap.CompressFormat.JPEG)

            val xml =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="1">
                  <mms date="1700000000000" msg_box="1" address="+15550009999" contact_name="Budget Test">
                    <parts>
                      <part seq="0" ct="image/jpeg" name="first.jpg" data="${Base64.getEncoder().encodeToString(photo1)}" />
                      <part seq="1" ct="image/jpeg" name="second.jpg" data="${Base64.getEncoder().encodeToString(photo2)}" />
                    </parts>
                  </mms>
                </smses>
                """.trimIndent()

            // Measure exact transcoded size of photo1 so we set a session budget that fits only the first image
            val probeBudget = ArchiveMediaPreviewBudget(maxPreviewDimensionPx = 200)
            val probeBytes = ArchiveMediaPreviewTranscoder.transcodeToPreviewBytes(photo1, probeBudget)
            assertNotNull(probeBytes)
            val tightSessionBudget =
                ArchiveMediaPreviewBudget(
                    maxPreviewDimensionPx = 200,
                    maxSessionTotalBytes = probeBytes!!.bytes.size.toLong() + 16L,
                )

            val indexer =
                BackupArchiveViewerIndexer(
                    factoryProvider = testFactoryProvider,
                    previewBudget = tightSessionBudget,
                )
            val result =
                indexer.indexSyncTechXmlStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    xmlInputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                )

            result.use { indexed ->
                val page = indexed.store.getMessagesPage("+15550009999", includeProtected = false)
                assertEquals(1, page.totalCount)
                val attachments = page.items[0].attachments
                assertEquals(2, attachments.size)
                assertNotNull("First image should fit within session budget", attachments[0].previewMediaKey)
                assertNull("Second image should fall back cleanly when session budget is exhausted", attachments[1].previewMediaKey)
            }
        }

    @Test
    fun archiveMediaPreviewCache_loadsAsynchronouslyCachesEvictsAndClearsCleanly() =
        runTest {
            val cacheRoot = tempFolder.newFolder("preview_lru_cache")
            val jpegBytes = createSolidImageBytes(width = 100, height = 100, color = Color.YELLOW, format = Bitmap.CompressFormat.JPEG)
            val store = EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider)
            store.putMediaPreviewBlob(
                mediaKey = "photo-1",
                contentType = "image/jpeg",
                previewBytes = jpegBytes,
            )
            store.putMediaPreviewBlob(
                mediaKey = "photo-2",
                contentType = "image/jpeg",
                previewBytes = jpegBytes,
            )

            val cache =
                ArchiveMediaPreviewCache(
                    store = store,
                    ioDispatcher = Dispatchers.IO,
                    maxCacheKiB = 4 * 1024,
                )

            val firstLoad = cache.loadPreviewBitmap("photo-1")
            assertNotNull(firstLoad)
            val secondLoad = cache.loadPreviewBitmap("photo-1")
            assertSame("Second load should return cached Bitmap instance", firstLoad, secondLoad)
            assertNull(cache.loadPreviewBitmap("nonexistent-key"))

            cache.clear()
            store.close()
            assertNull("Loading after store close should return null gracefully", cache.loadPreviewBitmap("photo-1"))
        }

    @Test
    fun decodeBase64Bounded_handlesLineWrappedValidBase64_andRejectsInvalidEmptyOrOversizedInputs() {
        val payload = "Hello, wrapped archive preview bytes! 0123456789".toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.getEncoder().encodeToString(payload)
        val wrapped =
            "  ${encoded.substring(0, 12)}\r\n\t${encoded.substring(12, 24)} \u000C${encoded.substring(24)}\n"

        assertArrayEquals(
            payload,
            ArchiveMediaPreviewTranscoder.decodeBase64Bounded(wrapped, maxDecodedBytes = payload.size.toLong()),
        )

        // Invalid characters must be rejected strictly (unlike Base64.getMimeDecoder()).
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded("!!!not-valid-base64!!!", maxDecodedBytes = 1024L))
        assertNull(
            ArchiveMediaPreviewTranscoder.decodeBase64Bounded(
                "${encoded.substring(0, 8)}!${encoded.substring(8)}",
                maxDecodedBytes = 1024L,
            ),
        )

        // Empty, whitespace-only, non-positive limits, and oversized payloads must return null.
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded("", maxDecodedBytes = 1024L))
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded(" \t\r\n\u000C ", maxDecodedBytes = 1024L))
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded(encoded, maxDecodedBytes = 0L))
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded(encoded, maxDecodedBytes = -1L))
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded(encoded, maxDecodedBytes = payload.size.toLong() - 1L))

        val hugeEncoded = Base64.getEncoder().encodeToString(ByteArray(4096) { 0x5A })
        assertNull(ArchiveMediaPreviewTranscoder.decodeBase64Bounded(hugeEncoded, maxDecodedBytes = 64L))
    }

    private fun createSolidImageBytes(
        width: Int,
        height: Int,
        color: Int,
        format: Bitmap.CompressFormat,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val output = ByteArrayOutputStream()
        bitmap.compress(format, 90, output)
        bitmap.recycle()
        return output.toByteArray()
    }

    private fun encryptSidecarBlob(
        plaintext: ByteArray,
        contentType: String,
        backupId: UUID,
        encryptedBlobs: MutableMap<String, ByteArray>,
    ): SidecarBlobReference {
        val sha256Hex = sha256Hex(plaintext)
        val ciphertextOut = ByteArrayOutputStream()
        val encrypted =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = sha256Hex,
                backupId = backupId,
            )
        val ciphertextBytes = ciphertextOut.toByteArray()
        encryptedBlobs[sha256Hex] = ciphertextBytes
        return SidecarBlobReference(
            sha256Hex = sha256Hex,
            keyBase64 = encrypted.keyBase64,
            originBackupId = backupId.toString(),
            plaintextSizeBytes = plaintext.size.toLong(),
            encryptedSizeBytes = ciphertextBytes.size.toLong(),
            contentType = contentType,
        )
    }

    private fun writeStreamingArchive(
        archiveFile: File,
        passphrase: String,
        backupId: UUID,
        records: List<NdjsonArchiveRecord>,
    ) {
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_002_100_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            records.forEach(writer::writeRecord)
            writer.flush()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
}
