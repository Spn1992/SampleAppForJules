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
import com.mysmsapp.privatesms.feature.backup.ui.ActiveArchiveViewerSession
import com.mysmsapp.privatesms.feature.backup.ui.buildArchiveViewerOverviewState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1160ArchiveViewerConcurrentPhotoCachingTest {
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
    fun cachePendingSidecarImagePreviews_usesBoundedConcurrencyWhenSupported() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("concurrent_preview_cache")
            val fixture = buildEncryptedPhotoFixture(photoCount = 8)
            val maxObservedInFlight = AtomicInteger(0)
            val concurrentSource = buildConcurrencyTrackingSource(fixture.encryptedBlobs, maxObservedInFlight)

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request = SidecarPreviewWorkRequest(fixture.pendingBlobImages, fixture.blobTable, concurrentSource),
                    budget = ArchiveMediaPreviewSessionBudget(),
                    options =
                        SidecarPreviewCachingOptions(
                            ioDispatcher = Dispatchers.IO,
                            maxConcurrentDownloads = 3,
                            writeBatchSize = 4,
                        ),
                )

                assertTrue(
                    "Expected concurrent downloads (>= 2), observed maxInFlight=${maxObservedInFlight.get()}",
                    maxObservedInFlight.get() >= 2,
                )
                assertTrue(
                    "Expected bounded concurrency (<= 3), observed maxInFlight=${maxObservedInFlight.get()}",
                    maxObservedInFlight.get() <= 3,
                )
                for (sha in fixture.blobShas) {
                    assertNotNull("Expected cached preview for $sha", store.getMediaPreviewBlob(sha))
                }
            }
        }

    @Test
    fun cachePendingSidecarImagePreviews_preservesSequentialDownloadsWhenUnsupported() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("sequential_preview_cache")
            val fixture = buildEncryptedPhotoFixture(photoCount = 5)
            val inFlight = AtomicInteger(0)
            val maxObservedInFlight = AtomicInteger(0)
            val sequentialSource =
                object : SidecarBlobSource {
                    override val supportsConcurrentDownloads: Boolean = false

                    override fun blobExists(sha256Hex: String): Boolean = fixture.encryptedBlobs.containsKey(sha256Hex)

                    override fun openBlobInputStream(sha256Hex: String): InputStream =
                        ByteArrayInputStream(requireNotNull(fixture.encryptedBlobs[sha256Hex]))

                    override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
                        val current = inFlight.incrementAndGet()
                        maxObservedInFlight.accumulateAndGet(current, ::maxOf)
                        try {
                            delay(10L)
                            return ByteArrayInputStream(requireNotNull(fixture.encryptedBlobs[sha256Hex]))
                        } finally {
                            inFlight.decrementAndGet()
                        }
                    }
                }

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request = SidecarPreviewWorkRequest(fixture.pendingBlobImages, fixture.blobTable, sequentialSource),
                    budget = ArchiveMediaPreviewSessionBudget(),
                    options = SidecarPreviewCachingOptions(ioDispatcher = Dispatchers.IO, maxConcurrentDownloads = 4, writeBatchSize = 2),
                )

                assertEquals("Sequential source must never exceed 1 in-flight download", 1, maxObservedInFlight.get())
                for (sha in fixture.blobShas) {
                    assertNotNull("Expected cached preview for $sha", store.getMediaPreviewBlob(sha))
                }
            }
        }

    @Test
    fun cachePendingSidecarImagePreviews_enforcesSessionByteBudgetUnderConcurrency() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("budget_concurrent_cache")
            val fixture = buildEncryptedPhotoFixture(photoCount = 8)
            val probeTranscoded =
                requireNotNull(
                    ArchiveMediaPreviewTranscoder.transcodeToPreviewBytes(
                        rawImageBytes = fixture.samplePlaintextBytes,
                        budget = ArchiveMediaPreviewBudget(maxPreviewDimensionPx = 200),
                    ),
                )
            val maxSessionBytes = probeTranscoded.bytes.size.toLong() * 3L + 32L
            val tightBudget = ArchiveMediaPreviewBudget(maxPreviewDimensionPx = 200, maxSessionTotalBytes = maxSessionBytes)
            val concurrentSource = buildInMemoryBlobSource(fixture.encryptedBlobs, supportsConcurrent = true)

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertPhotoMessage(store, fixture.blobShas, fixture.samplePlaintextBytes.size.toLong())
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request = SidecarPreviewWorkRequest(fixture.pendingBlobImages, fixture.blobTable, concurrentSource),
                    budget = ArchiveMediaPreviewSessionBudget(tightBudget),
                    options = SidecarPreviewCachingOptions(ioDispatcher = Dispatchers.IO, maxConcurrentDownloads = 4, writeBatchSize = 2),
                )

                val cachedBlobs = fixture.blobShas.mapNotNull { sha -> store.getMediaPreviewBlob(sha) }
                val totalStoredBytes = cachedBlobs.sumOf { it.previewBytes.size.toLong() }
                assertTrue("Total stored bytes ($totalStoredBytes) must not exceed $maxSessionBytes", totalStoredBytes <= maxSessionBytes)
                assertEquals("Expected exactly 3 photos to fit in budget", 3, cachedBlobs.size)

                val nonNullKeys =
                    store
                        .getMessagesPage("+15551112222", includeProtected = false)
                        .items[0]
                        .attachments
                        .mapNotNull {
                            it.previewMediaKey
                        }.toSet()
                assertEquals(cachedBlobs.map { it.mediaKey }.toSet(), nonNullKeys)
            }
        }

    @Test
    fun cachePendingSidecarImagePreviews_isolatesMissingThrowingAndCorruptBlobsConcurrently() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("resilience_concurrent_cache")
            val backupId = UUID.randomUUID()
            val encryptedBlobs = LinkedHashMap<String, ByteArray>()
            val valid1 = encryptSidecarBlob(createSolidJpeg(Color.RED), backupId, encryptedBlobs)
            val valid2 = encryptSidecarBlob(createSolidJpeg(Color.GREEN), backupId, encryptedBlobs)
            val corrupt = encryptSidecarBlob("not-a-valid-image".toByteArray(StandardCharsets.UTF_8), backupId, encryptedBlobs)
            val throwing = encryptSidecarBlob(createSolidJpeg(Color.BLUE), backupId, encryptedBlobs)
            val missingSha = sha256Hex("missing-sidecar".toByteArray(StandardCharsets.UTF_8))

            val pending =
                linkedMapOf(
                    valid1.sha256Hex to "image/jpeg",
                    corrupt.sha256Hex to "image/jpeg",
                    throwing.sha256Hex to "image/jpeg",
                    missingSha to "image/jpeg",
                    valid2.sha256Hex to "image/jpeg",
                )
            val blobTable =
                mapOf(
                    valid1.sha256Hex to valid1,
                    corrupt.sha256Hex to corrupt,
                    throwing.sha256Hex to throwing,
                    valid2.sha256Hex to valid2,
                )
            val flakySource = buildInMemoryBlobSource(encryptedBlobs, supportsConcurrent = true, failingSha = throwing.sha256Hex)

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertPhotoMessage(store, pending.keys.toList(), byteSize = 128L)
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request = SidecarPreviewWorkRequest(pending, blobTable, flakySource),
                    budget = ArchiveMediaPreviewSessionBudget(),
                    options = SidecarPreviewCachingOptions(ioDispatcher = Dispatchers.IO, maxConcurrentDownloads = 4),
                )

                assertNotNull(store.getMediaPreviewBlob(valid1.sha256Hex))
                assertNotNull(store.getMediaPreviewBlob(valid2.sha256Hex))
                assertNull(store.getMediaPreviewBlob(corrupt.sha256Hex))
                assertNull(store.getMediaPreviewBlob(throwing.sha256Hex))
                assertNull(store.getMediaPreviewBlob(missingSha))

                val attachments = store.getMessagesPage("+15551112222", includeProtected = false).items[0].attachments
                assertEquals(valid1.sha256Hex, attachments[0].previewMediaKey)
                assertNull(attachments[1].previewMediaKey)
                assertEquals(throwing.sha256Hex, attachments[2].previewMediaKey)
                assertNull(attachments[3].previewMediaKey)
                assertEquals(valid2.sha256Hex, attachments[4].previewMediaKey)
            }
        }

    @Test
    fun deferredViewerSession_displaysConversationsPromptlyAndAwaitsOnDemandPreview() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("deferred_session_cache")
            val stagingDir = tempFolder.newFolder("deferred_session_staging")
            val archiveFile = File(tempFolder.root, "deferred-viewer.psmsbak")
            val passphrase = "deferred-viewer-passphrase"
            val fixture = buildEncryptedPhotoFixture(photoCount = 3)
            writeStreamingPhotoArchive(archiveFile, passphrase, fixture)

            val releaseGate = CompletableDeferred<Unit>()
            val downloadEntered = CompletableDeferred<Unit>()
            val gatedSource = buildGatedBlobSource(fixture.encryptedBlobs, downloadEntered, releaseGate)
            val indexed = indexDeferredArchive(archiveFile, passphrase, cacheRoot, stagingDir, gatedSource)
            assertNotNull("Expected deferred sidecar preview work", indexed.deferredSidecarPreviewWork)

            val session = ActiveArchiveViewerSession(indexed, null, "deferred-viewer.psmsbak", Dispatchers.IO)
            try {
                val overview = buildArchiveViewerOverviewState(session, isVaultUnlocked = false, showVaultUnlockBanner = false)
                assertEquals(1, overview.totalConversations)
                withTimeout(5_000L) { downloadEntered.await() }
                assertTrue("Background preview caching should still be active", session.isDeferredPreviewCachingActiveForTesting)

                val bitmapDeferred = async(Dispatchers.IO) { session.previewCache.loadPreviewBitmap(fixture.blobShas.first()) }
                delay(30L)
                releaseGate.complete(Unit)

                assertNotNull("On-demand preview load should resume once flushed", withTimeout(5_000L) { bitmapDeferred.await() })
                withTimeout(5_000L) { session.awaitDeferredPreviewCachingForTesting() }
            } finally {
                session.close(preserveHandoff = false)
            }
        }

    @Test
    fun deferredViewerSession_cancelsInFlightDownloadsAndCleansUpOnClose() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("deferred_cancel_cache")
            val stagingDir = tempFolder.newFolder("deferred_cancel_staging")
            val archiveFile = File(tempFolder.root, "deferred-cancel.psmsbak")
            val passphrase = "deferred-cancel-passphrase"
            val fixture = buildEncryptedPhotoFixture(photoCount = 3)
            writeStreamingPhotoArchive(archiveFile, passphrase, fixture)

            val neverReleasedGate = CompletableDeferred<Unit>()
            val downloadEntered = CompletableDeferred<Unit>()
            val stalledSource = buildGatedBlobSource(fixture.encryptedBlobs, downloadEntered, neverReleasedGate)
            val indexed = indexDeferredArchive(archiveFile, passphrase, cacheRoot, stagingDir, stalledSource)
            val session = ActiveArchiveViewerSession(indexed, null, "deferred-cancel.psmsbak", Dispatchers.IO)

            withTimeout(5_000L) { downloadEntered.await() }
            val waiterWhileClosing = async(Dispatchers.IO) { session.previewCache.loadPreviewBitmap(fixture.blobShas.first()) }
            delay(20L)

            session.close(preserveHandoff = false)

            assertNull("In-flight preview waiter must return null on session close", withTimeout(5_000L) { waiterWhileClosing.await() })
            withTimeout(5_000L) { session.awaitDeferredPreviewCachingForTesting() }
            assertTrue(session.indexed.store.isClosed)
            val residualFiles = cacheRoot.walkTopDown().filter { it.isFile }.toList()
            assertTrue("Expected zero residual files in cacheRoot after close, found: $residualFiles", residualFiles.isEmpty())
        }

    private suspend fun indexDeferredArchive(
        archiveFile: File,
        passphrase: String,
        cacheRoot: File,
        stagingDir: File,
        blobSource: SidecarBlobSource,
    ): IndexedArchiveViewerResult =
        withTimeout(5_000L) {
            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider).indexPsmsbakArchive(
                context = context,
                cacheRoot = cacheRoot,
                openArchiveStream = { archiveFile.inputStream() },
                credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                stagingDirectory = stagingDir,
                blobSource = blobSource,
                deferSidecarPreviewCaching = true,
            )
        }

    private fun insertPhotoMessage(
        store: EphemeralArchiveViewerStore,
        blobShas: List<String>,
        byteSize: Long,
    ) {
        store.insertMessageBatch(
            listOf(
                ArchiveMessageInsertRow(
                    conversationKey = "+15551112222",
                    senderLabel = "Alice",
                    senderAddress = "+15551112222",
                    timestampEpochMs = 1_000L,
                    isIncoming = true,
                    protocol = ArchiveMessageProtocol.MMS,
                    body = "Photos",
                    attachments =
                        blobShas.mapIndexed { idx, sha ->
                            ArchiveAttachmentMetadata("image/jpeg", "photo_$idx.jpg", byteSize, previewMediaKey = sha)
                        },
                ),
            ),
        )
    }

    private fun buildConcurrencyTrackingSource(
        encryptedBlobs: Map<String, ByteArray>,
        maxObservedInFlight: AtomicInteger,
    ): SidecarBlobSource {
        val inFlight = AtomicInteger(0)
        val twoConcurrentReached = CompletableDeferred<Unit>()
        return object : SidecarBlobSource {
            override val supportsConcurrentDownloads: Boolean = true

            override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

            override fun openBlobInputStream(sha256Hex: String): InputStream =
                ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))

            override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
                val current = inFlight.incrementAndGet()
                maxObservedInFlight.accumulateAndGet(current, ::maxOf)
                if (current >= 2) {
                    twoConcurrentReached.complete(Unit)
                } else {
                    withTimeoutOrNull(2_000L) { twoConcurrentReached.await() }
                }
                try {
                    delay(20L)
                    return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
    }

    private fun buildInMemoryBlobSource(
        encryptedBlobs: Map<String, ByteArray>,
        supportsConcurrent: Boolean,
        failingSha: String? = null,
    ): SidecarBlobSource =
        object : SidecarBlobSource {
            override val supportsConcurrentDownloads: Boolean = supportsConcurrent

            override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

            override fun openBlobInputStream(sha256Hex: String): InputStream {
                if (failingSha != null && sha256Hex == failingSha) {
                    throw IOException("Simulated Drive 503 error")
                }
                return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
            }
        }

    private fun buildGatedBlobSource(
        encryptedBlobs: Map<String, ByteArray>,
        downloadEntered: CompletableDeferred<Unit>,
        releaseGate: CompletableDeferred<Unit>,
    ): SidecarBlobSource =
        object : SidecarBlobSource {
            override val supportsConcurrentDownloads: Boolean = true

            override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

            override fun openBlobInputStream(sha256Hex: String): InputStream =
                ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))

            override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
                downloadEntered.complete(Unit)
                releaseGate.await()
                return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
            }
        }

    private data class EncryptedPhotoFixture(
        val backupId: UUID,
        val blobShas: List<String>,
        val pendingBlobImages: Map<String, String>,
        val blobTable: Map<String, SidecarBlobReference>,
        val encryptedBlobs: Map<String, ByteArray>,
        val samplePlaintextBytes: ByteArray,
    )

    private fun buildEncryptedPhotoFixture(photoCount: Int): EncryptedPhotoFixture {
        val backupId = UUID.randomUUID()
        val encryptedBlobs = LinkedHashMap<String, ByteArray>()
        val blobTable = LinkedHashMap<String, SidecarBlobReference>()
        val pendingBlobImages = LinkedHashMap<String, String>()
        val blobShas = mutableListOf<String>()
        var samplePlaintext = ByteArray(0)
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN, Color.MAGENTA, Color.YELLOW, Color.GRAY, Color.DKGRAY)
        for (idx in 0 until photoCount) {
            val plaintext = createSolidJpeg(colors[idx % colors.size], width = 200 + idx, height = 200)
            if (idx == 0) samplePlaintext = plaintext
            val ref = encryptSidecarBlob(plaintext, backupId, encryptedBlobs)
            blobShas += ref.sha256Hex
            blobTable[ref.sha256Hex] = ref
            pendingBlobImages[ref.sha256Hex] = "image/jpeg"
        }
        return EncryptedPhotoFixture(
            backupId = backupId,
            blobShas = blobShas,
            pendingBlobImages = pendingBlobImages,
            blobTable = blobTable,
            encryptedBlobs = encryptedBlobs,
            samplePlaintextBytes = samplePlaintext,
        )
    }

    private fun writeStreamingPhotoArchive(
        archiveFile: File,
        passphrase: String,
        fixture: EncryptedPhotoFixture,
    ) {
        val records = mutableListOf<NdjsonArchiveRecord>()
        records +=
            NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = fixture.backupId.toString(), createdAtEpochMs = 1_765_002_100_000L)
        records +=
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    timestampEpochMs = 5_000L,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    subject = "Album",
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15551112222")),
                    parts =
                        fixture.blobShas.mapIndexed { idx, sha ->
                            MmsPartRecord(
                                seq = idx,
                                contentType = "image/jpeg",
                                fileName = "photo_$idx.jpg",
                                byteSize = fixture.blobTable[sha]?.plaintextSizeBytes ?: 0L,
                                blobSha256 = sha,
                            )
                        },
                ),
            )
        fixture.blobTable.values.forEach { ref -> records += NdjsonArchiveRecord.BlobRef(ref) }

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
            backupId = fixture.backupId,
            createdAtEpochMillis = 1_765_002_100_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            records.forEach(writer::writeRecord)
            writer.flush()
        }
    }

    private fun createSolidJpeg(
        color: Int,
        width: Int = 200,
        height: Int = 200,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
        bitmap.recycle()
        return output.toByteArray()
    }

    private fun encryptSidecarBlob(
        plaintext: ByteArray,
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
            contentType = "image/jpeg",
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
}
