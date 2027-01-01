package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.ui.DeferredSidecarPreviewCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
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
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1249ArchiveViewerPhotoRetryCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun deferredCoordinator_retriesFailedBlobOnDemand_andCachesPreview() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("retry_recover_cache")
            val fixture = buildEncryptedSingleBlobFixture(Color.BLUE)
            val shouldFail = AtomicBoolean(true)
            val openCount = AtomicInteger(0)
            val flakySource = buildFlakyBlobSource(fixture.encryptedBlobs, shouldFail, openCount)

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertTestPhotoMessage(store, fixture.sha, ArchiveMessageScope.INBOX)
                val work = buildDeferredWork(fixture, flakySource)
                val coordinator = DeferredSidecarPreviewCoordinator(store, work, Dispatchers.IO)
                val cache =
                    ArchiveMediaPreviewCache(
                        store = store,
                        ioDispatcher = Dispatchers.IO,
                        awaitPendingMediaKey = { key -> coordinator.awaitOrRetryMediaKey(key) },
                        onCacheCleared = coordinator::cancelInFlightRetries,
                    )
                try {
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertNull("Initial failed download should not cache blob", store.getMediaPreviewBlob(fixture.sha))
                    assertEquals(
                        "Retriable failure must preserve previewMediaKey",
                        fixture.sha,
                        store
                            .getMessagesPage("+15550001111", includeProtected = false)
                            .items[0]
                            .attachments[0]
                            .previewMediaKey,
                    )
                    assertEquals(1, openCount.get())

                    shouldFail.set(false)
                    val recovered = withTimeout(5_000L) { cache.loadPreviewBitmap(fixture.sha) }
                    assertNotNull("On-demand retry should recover and decode bitmap", recovered)
                    assertNotNull("Recovered blob should be stored", store.getMediaPreviewBlob(fixture.sha))
                    assertEquals(2, openCount.get())
                } finally {
                    coordinator.cancel()
                }
            }
        }

    @Test
    fun deferredCoordinator_deduplicatesConcurrentRetriesForSameMediaKey() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("retry_dedup_cache")
            val fixture = buildEncryptedSingleBlobFixture(Color.GREEN)
            val shouldFail = AtomicBoolean(true)
            val openCount = AtomicInteger(0)
            val retryEntered = CompletableDeferred<Unit>()
            val releaseRetry = CompletableDeferred<Unit>()
            val gatedSource =
                buildGatedRetryBlobSource(
                    blobs = fixture.encryptedBlobs,
                    shouldFail = shouldFail,
                    openCount = openCount,
                    retryEntered = retryEntered,
                    releaseRetry = releaseRetry,
                )

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertTestPhotoMessage(store, fixture.sha, ArchiveMessageScope.INBOX)
                val coordinator = DeferredSidecarPreviewCoordinator(store, buildDeferredWork(fixture, gatedSource), Dispatchers.IO)
                try {
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertEquals(1, openCount.get())
                    shouldFail.set(false)

                    val callers = List(4) { async(Dispatchers.IO) { coordinator.retryMediaKey(fixture.sha) } }
                    withTimeout(5_000L) { retryEntered.await() }
                    releaseRetry.complete(Unit)
                    val results = withTimeout(5_000L) { callers.awaitAll() }

                    assertTrue("All concurrent retry callers should succeed", results.all { it })
                    assertEquals("Concurrent retries for the same mediaKey must deduplicate to 1 fetch", 2, openCount.get())
                } finally {
                    coordinator.cancel()
                }
            }
        }

    @Test
    fun deferredCoordinator_enforcesSessionBudgetDuringOnDemandRetry() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("retry_budget_cache")
            val fixture = buildEncryptedSingleBlobFixture(Color.RED)
            val shouldFail = AtomicBoolean(true)
            val openCount = AtomicInteger(0)
            val source = buildFlakyBlobSource(fixture.encryptedBlobs, shouldFail, openCount)
            val tinyBudget = ArchiveMediaPreviewBudget(maxSessionTotalBytes = 16L)

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertTestPhotoMessage(store, fixture.sha, ArchiveMessageScope.INBOX)
                val work = buildDeferredWork(fixture, source, budget = tinyBudget)
                val coordinator = DeferredSidecarPreviewCoordinator(store, work, Dispatchers.IO)
                try {
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    shouldFail.set(false)
                    val retried = withTimeout(5_000L) { coordinator.retryMediaKey(fixture.sha) }
                    assertFalse("Retry exceeding session byte budget must fail cleanly", retried)
                    assertNull(store.getMediaPreviewBlob(fixture.sha))
                } finally {
                    coordinator.cancel()
                }
            }
        }

    @Test
    fun deferredCoordinator_abortsCleanlyOnStoreCloseAndVaultLock() =
        runBlocking {
            val cacheRoot = tempFolder.newFolder("retry_abort_cache")
            val fixture = buildEncryptedSingleBlobFixture(Color.MAGENTA)
            val shouldFail = AtomicBoolean(true)
            val openCount = AtomicInteger(0)
            val retryEntered = CompletableDeferred<Unit>()
            val neverReleased = CompletableDeferred<Unit>()
            val gatedSource =
                buildGatedRetryBlobSource(
                    blobs = fixture.encryptedBlobs,
                    shouldFail = shouldFail,
                    openCount = openCount,
                    retryEntered = retryEntered,
                    releaseRetry = neverReleased,
                )

            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertTestPhotoMessage(store, fixture.sha, ArchiveMessageScope.VAULT)
                val coordinator =
                    DeferredSidecarPreviewCoordinator(
                        store = store,
                        work = buildDeferredWork(fixture, gatedSource, isProtected = true),
                        ioDispatcher = Dispatchers.IO,
                    )
                val cache =
                    ArchiveMediaPreviewCache(
                        store = store,
                        ioDispatcher = Dispatchers.IO,
                        awaitPendingMediaKey = { key -> coordinator.awaitOrRetryMediaKey(key) },
                        onCacheCleared = coordinator::onVaultLocked,
                    )
                try {
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertEquals("Locked Vault must not download protected-only blobs", 0, openCount.get())

                    assertNull(
                        "Locked Vault must reject protected-only retry without touching sidecar source",
                        cache.loadPreviewBitmap(fixture.sha, includeProtected = false),
                    )
                    assertEquals(0, openCount.get())

                    coordinator.onVaultUnlocked()
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertEquals(1, openCount.get())
                    shouldFail.set(false)

                    val inFlight = async(Dispatchers.IO) { cache.loadPreviewBitmap(fixture.sha, includeProtected = true) }
                    withTimeout(5_000L) { retryEntered.await() }
                    cache.clear()
                    assertNull("Vault lock clear() must abort in-flight retry", withTimeout(5_000L) { inFlight.await() })

                    store.markClosed()
                    assertFalse("Closed store must abort retry immediately", coordinator.retryMediaKey(fixture.sha))
                } finally {
                    coordinator.cancel()
                }
            }
        }
}

private data class SingleBlobFixture(
    val sha: String,
    val blobRef: SidecarBlobReference,
    val encryptedBlobs: Map<String, ByteArray>,
)

private fun buildEncryptedSingleBlobFixture(color: Int): SingleBlobFixture {
    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
    bitmap.recycle()
    val plaintext = out.toByteArray()
    val backupId = UUID.randomUUID()
    val sha =
        MessageDigest
            .getInstance("SHA-256")
            .digest(plaintext)
            .joinToString("") { "%02x".format(it) }
    val encryptedOut = ByteArrayOutputStream()
    val encryptedMeta =
        SidecarBlobCipher.encryptBlob(
            plaintextInput = ByteArrayInputStream(plaintext),
            ciphertextOutput = encryptedOut,
            expectedSha256Hex = sha,
            backupId = backupId,
        )
    val ciphertextBytes = encryptedOut.toByteArray()
    val ref =
        SidecarBlobReference(
            sha256Hex = sha,
            keyBase64 = encryptedMeta.keyBase64,
            originBackupId = backupId.toString(),
            plaintextSizeBytes = plaintext.size.toLong(),
            encryptedSizeBytes = ciphertextBytes.size.toLong(),
            contentType = "image/jpeg",
        )
    return SingleBlobFixture(
        sha = sha,
        blobRef = ref,
        encryptedBlobs = mapOf(sha to ciphertextBytes),
    )
}

private fun buildDeferredWork(
    fixture: SingleBlobFixture,
    blobSource: SidecarBlobSource,
    budget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
    isProtected: Boolean = false,
): DeferredSidecarPreviewWork =
    DeferredSidecarPreviewWork(
        publicPendingBlobImages = if (isProtected) emptyMap() else mapOf(fixture.sha to "image/jpeg"),
        protectedPendingBlobImages = if (isProtected) mapOf(fixture.sha to "image/jpeg") else emptyMap(),
        blobTable = mapOf(fixture.sha to fixture.blobRef),
        blobSource = blobSource,
        previewBudget = budget,
    )

private fun insertTestPhotoMessage(
    store: EphemeralArchiveViewerStore,
    sha: String,
    scope: ArchiveMessageScope,
) {
    store.insertMessageBatch(
        listOf(
            ArchiveMessageInsertRow(
                conversationKey = "+15550001111",
                senderLabel = "Alice",
                senderAddress = "+15550001111",
                timestampEpochMs = 1_700_000_000_000L,
                isIncoming = true,
                storageScope = scope,
                protocol = ArchiveMessageProtocol.MMS,
                body = "Photo",
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "photo.jpg", 2048L, previewMediaKey = sha),
                    ),
            ),
        ),
    )
}

private fun buildFlakyBlobSource(
    blobs: Map<String, ByteArray>,
    shouldFail: AtomicBoolean,
    openCount: AtomicInteger,
): SidecarBlobSource =
    object : SidecarBlobSource {
        override val supportsConcurrentDownloads: Boolean = true

        override fun blobExists(sha256Hex: String): Boolean = blobs.containsKey(sha256Hex)

        override fun openBlobInputStream(sha256Hex: String): InputStream {
            openCount.incrementAndGet()
            if (shouldFail.get()) throw IOException("Transient network error")
            return ByteArrayInputStream(requireNotNull(blobs[sha256Hex]))
        }
    }

private fun buildGatedRetryBlobSource(
    blobs: Map<String, ByteArray>,
    shouldFail: AtomicBoolean,
    openCount: AtomicInteger,
    retryEntered: CompletableDeferred<Unit>,
    releaseRetry: CompletableDeferred<Unit>,
): SidecarBlobSource =
    object : SidecarBlobSource {
        override val supportsConcurrentDownloads: Boolean = true

        override fun blobExists(sha256Hex: String): Boolean = blobs.containsKey(sha256Hex)

        override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(requireNotNull(blobs[sha256Hex]))

        override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
            val attempt = openCount.incrementAndGet()
            if (shouldFail.get()) throw IOException("Initial transient failure")
            if (attempt >= 2) {
                retryEntered.complete(Unit)
                releaseRetry.await()
            }
            return ByteArrayInputStream(requireNotNull(blobs[sha256Hex]))
        }
    }
