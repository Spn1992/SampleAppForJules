package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Telephony
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.security.MessageDigest
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1175ArchiveViewerVaultLockBypassStoreTest {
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
    fun getMediaPreviewBlob_deniesVaultAndTrashOnlyBlobsWhenLocked_andAllowsSharedDeduplicatedBlobs() {
        val cacheRoot = tempFolder.newFolder("store_scope_gating_cache")
        val sampleBytes = createSolidPngBytes(Color.RED)
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(
                listOf(
                    sampleMmsRow("+15550001111", ArchiveMessageScope.INBOX, "inbox-only"),
                    sampleMmsRow("+15550001111", ArchiveMessageScope.VAULT, "vault-only"),
                    sampleMmsRow("+15550001111", ArchiveMessageScope.TRASH, "trash-only"),
                    sampleMmsRow("+15550001111", ArchiveMessageScope.INBOX, "shared-dedup"),
                    sampleMmsRow("+15550001111", ArchiveMessageScope.VAULT, "shared-dedup"),
                ),
            )
            for (key in listOf("inbox-only", "vault-only", "trash-only", "shared-dedup")) {
                store.putMediaPreviewBlob(key, "image/png", sampleBytes)
            }

            assertNotNull(store.getMediaPreviewBlob("inbox-only", includeProtected = false))
            assertFalse(store.getMediaPreviewBlob("inbox-only", includeProtected = true)!!.isProtectedOnly)

            assertNull(store.getMediaPreviewBlob("vault-only", includeProtected = false))
            val unlockedVault = store.getMediaPreviewBlob("vault-only", includeProtected = true)
            assertNotNull(unlockedVault)
            assertTrue(unlockedVault!!.isProtectedOnly)

            assertNull(store.getMediaPreviewBlob("trash-only", includeProtected = false))
            val unlockedTrash = store.getMediaPreviewBlob("trash-only", includeProtected = true)
            assertNotNull(unlockedTrash)
            assertTrue(unlockedTrash!!.isProtectedOnly)

            val lockedShared = store.getMediaPreviewBlob("shared-dedup", includeProtected = false)
            assertNotNull("Deduplicated blob referenced by an INBOX message must remain readable while locked", lockedShared)
            assertFalse(lockedShared!!.isProtectedOnly)
        }
    }

    @Test
    fun markConversationsAsVault_revokesLockedBlobAccessForVaultedThread_whilePreservingSharedInboxBlob() =
        runTest {
            val cacheRoot = tempFolder.newFolder("vaulted_thread_blob_cache")
            val stagingDir = tempFolder.newFolder("vaulted_thread_blob_staging")
            val archiveFile = File(tempFolder.root, "vaulted-thread-blobs.psmsbak")
            val passphrase = "vaulted-thread-passphrase"
            val backupId = UUID.randomUUID()
            val encryptedBlobs = mutableMapOf<String, ByteArray>()

            val vaultedOnlyRef = encryptSidecarBlob(createSolidPngBytes(Color.MAGENTA), backupId, encryptedBlobs)
            val sharedRef = encryptSidecarBlob(createSolidPngBytes(Color.CYAN), backupId, encryptedBlobs)

            val records =
                listOf(
                    NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_003_000_000L),
                    buildInboxMmsRecord(
                        address = "+15557770001",
                        timestampMs = 10_000L,
                        body = "Vaulted thread photo",
                        blobShas = listOf(vaultedOnlyRef.sha256Hex, sharedRef.sha256Hex),
                    ),
                    buildInboxMmsRecord(
                        address = "+15557770002",
                        timestampMs = 11_000L,
                        body = "Public thread sharing blob",
                        blobShas = listOf(sharedRef.sha256Hex),
                    ),
                    NdjsonArchiveRecord.VaultedThread(
                        VaultedThreadRecord(
                            threadId = 42L,
                            normalizedAddressKey = "+15557770001",
                            lockedAtMillis = 1_900L,
                        ),
                    ),
                    NdjsonArchiveRecord.BlobRef(vaultedOnlyRef),
                    NdjsonArchiveRecord.BlobRef(sharedRef),
                )
            writeStreamingArchive(archiveFile, passphrase, backupId, records)

            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                .indexPsmsbakArchive(
                    context = context,
                    cacheRoot = cacheRoot,
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                    stagingDirectory = stagingDir,
                    includeProtectedVaultInPreview = true,
                    blobSource = inMemoryBlobSource(encryptedBlobs),
                ).use { indexed ->
                    assertNull(
                        "Blob referenced only by a thread marked via markConversationsAsVault must be blocked when locked",
                        indexed.store.getMediaPreviewBlob(vaultedOnlyRef.sha256Hex, includeProtected = false),
                    )
                    assertNotNull(
                        "Blob in vaulted thread must still be readable when unlocked",
                        indexed.store.getMediaPreviewBlob(vaultedOnlyRef.sha256Hex, includeProtected = true),
                    )
                    assertNotNull(
                        "Deduplicated blob also referenced by a non-vaulted thread must remain readable when locked",
                        indexed.store.getMediaPreviewBlob(sharedRef.sha256Hex, includeProtected = false),
                    )
                }
        }

    private fun inMemoryBlobSource(encryptedBlobs: Map<String, ByteArray>): SidecarBlobSource =
        object : SidecarBlobSource {
            override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

            override fun openBlobInputStream(sha256Hex: String): InputStream =
                ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
        }

    @Test
    fun archiveMediaPreviewCache_blocksLockedReadsOfCachedProtectedEntries_andEvictsOnClear() =
        runTest {
            val cacheRoot = tempFolder.newFolder("cache_lock_gating")
            val pngBytes = createSolidPngBytes(Color.GREEN)
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                store.insertMessageBatch(
                    listOf(
                        sampleMmsRow("+15551234567", ArchiveMessageScope.INBOX, "public-img"),
                        sampleMmsRow("+15551234567", ArchiveMessageScope.VAULT, "vault-img"),
                    ),
                )
                store.putMediaPreviewBlob("public-img", "image/png", pngBytes)
                store.putMediaPreviewBlob("vault-img", "image/png", pngBytes)

                val cache = ArchiveMediaPreviewCache(store = store, ioDispatcher = Dispatchers.IO)

                val unlockedVaultBitmap = cache.loadPreviewBitmap("vault-img", includeProtected = true)
                val unlockedPublicBitmap = cache.loadPreviewBitmap("public-img", includeProtected = true)
                assertNotNull(unlockedVaultBitmap)
                assertNotNull(unlockedPublicBitmap)
                assertNotNull(cache.getCachedForTesting("vault-img"))

                // Even before clear() is called, locked callers must not read protected-only entries from RAM.
                assertNull(cache.loadPreviewBitmap("vault-img", includeProtected = false))
                assertNotNull(cache.loadPreviewBitmap("public-img", includeProtected = false))

                // Calling clear() must evict Vault bitmaps from RAM completely.
                cache.clear()
                assertNull(cache.getCachedForTesting("vault-img"))
                assertNull(cache.loadPreviewBitmap("vault-img", includeProtected = false))
                assertNotNull(cache.loadPreviewBitmap("public-img", includeProtected = false))
            }
        }

    private fun sampleMmsRow(
        conversationKey: String,
        scope: ArchiveMessageScope,
        mediaKey: String,
    ): ArchiveMessageInsertRow =
        ArchiveMessageInsertRow(
            conversationKey = conversationKey,
            senderLabel = "Alice",
            senderAddress = conversationKey,
            timestampEpochMs = 1_000L,
            isIncoming = true,
            protocol = ArchiveMessageProtocol.MMS,
            body = "Photo $mediaKey",
            storageScope = scope,
            attachments =
                listOf(
                    ArchiveAttachmentMetadata(
                        contentType = "image/png",
                        fileName = "$mediaKey.png",
                        byteSize = 512L,
                        previewMediaKey = mediaKey,
                    ),
                ),
        )

    private fun buildInboxMmsRecord(
        address: String,
        timestampMs: Long,
        body: String,
        blobShas: List<String>,
    ): NdjsonArchiveRecord.Mms =
        NdjsonArchiveRecord.Mms(
            MmsMessageRecord(
                timestampEpochMs = timestampMs,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                addresses = listOf(MmsAddressRecord(type = 137, address = address)),
                parts =
                    buildList {
                        add(MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = body))
                        blobShas.forEachIndexed { index, sha ->
                            add(
                                MmsPartRecord(
                                    seq = index + 1,
                                    contentType = "image/png",
                                    fileName = "photo_$index.png",
                                    byteSize = 512L,
                                    blobSha256 = sha,
                                ),
                            )
                        }
                    },
            ),
        )

    private fun createSolidPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun encryptSidecarBlob(
        plaintext: ByteArray,
        backupId: UUID,
        encryptedBlobs: MutableMap<String, ByteArray>,
    ): SidecarBlobReference {
        val sha = sha256Hex(plaintext)
        val ciphertextOut = ByteArrayOutputStream()
        val encrypted =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = sha,
                backupId = backupId,
            )
        val ciphertextBytes = ciphertextOut.toByteArray()
        encryptedBlobs[sha] = ciphertextBytes
        return SidecarBlobReference(
            sha256Hex = sha,
            keyBase64 = encrypted.keyBase64,
            originBackupId = backupId.toString(),
            plaintextSizeBytes = plaintext.size.toLong(),
            encryptedSizeBytes = ciphertextBytes.size.toLong(),
            contentType = "image/png",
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
            createdAtEpochMillis = 1_765_003_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            records.forEach(writer::writeRecord)
            writer.flush()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
