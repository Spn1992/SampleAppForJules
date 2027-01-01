package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.ui.ActiveArchiveViewerSession
import com.mysmsapp.privatesms.feature.backup.ui.ArchiveViewerEnvironment
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.DeferredSidecarPreviewCoordinator
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1327ArchiveViewerSplitPreviewQueuesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }
    private var viewModelStore: ViewModelStore? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        viewModelStore?.let { store ->
            tearDownBackupViewModelTest(viewModelStore = store)
            viewModelStore = null
        }
    }

    @Test
    fun lockedIndexing_skipsProtectedOnlyVaultAndTrashBlobs_cachesPublicAndSharedBlobs_andPreservesProtectedKeys() =
        runBlocking {
            val fixture = buildMixedScopeArchiveFixture(tempFolder, "locked-skip.psmsbak", "locked-skip-passphrase")
            val openedShas = Collections.synchronizedList(mutableListOf<String>())

            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                .indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("locked_skip_cache"),
                    openArchiveStream = { fixture.archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(fixture.passphrase.toCharArray()),
                    stagingDirectory = tempFolder.newFolder("locked_skip_staging"),
                    includeProtectedVaultInPreview = false,
                    blobSource = buildTrackingBlobSource(fixture.encryptedBlobs, openedShas),
                ).use { indexed ->
                    assertEquals(
                        "Locked archive must download ONLY public and shared INBOX blobs",
                        setOf(fixture.publicSha, fixture.sharedSha),
                        openedShas.toSet(),
                    )
                    assertNotNull(indexed.store.getMediaPreviewBlob(fixture.publicSha, includeProtected = false))
                    assertNotNull(indexed.store.getMediaPreviewBlob(fixture.sharedSha, includeProtected = false))
                    assertNull(indexed.store.getMediaPreviewBlob(fixture.vaultedThreadSha, includeProtected = true))
                    assertNull(indexed.store.getMediaPreviewBlob(fixture.vaultTrashSha, includeProtected = true))
                    val vaultedMsg =
                        indexed.store
                            .getMessagesPage("+15552000002", includeProtected = true)
                            .items
                            .single()
                    val trashMsg =
                        indexed.store
                            .getMessagesPage("+15553000003", includeProtected = true)
                            .items
                            .single()
                    assertEquals(fixture.vaultedThreadSha, vaultedMsg.attachments[0].previewMediaKey)
                    assertEquals(fixture.vaultTrashSha, trashMsg.attachments[0].previewMediaKey)
                }
        }

    @Test
    fun indexNdjsonStream_propagatesIncludeProtectedVaultInPreview() =
        runBlocking {
            val fixture = buildMixedScopeArchiveFixture(tempFolder, "ndjson-prop.psmsbak", "ndjson-prop-passphrase")
            val ndjsonBytes = serializeNdjson(fixture.records)

            val lockedOpens = Collections.synchronizedList(mutableListOf<String>())
            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                .indexNdjsonStream(
                    context = context,
                    cacheRoot = tempFolder.newFolder("ndjson_locked_cache"),
                    ndjsonInputStream = ByteArrayInputStream(ndjsonBytes),
                    includeProtectedVaultInPreview = false,
                    blobSource = buildTrackingBlobSource(fixture.encryptedBlobs, lockedOpens),
                ).use { indexed ->
                    assertEquals(setOf(fixture.publicSha, fixture.sharedSha), lockedOpens.toSet())
                    assertNull(indexed.store.getMediaPreviewBlob(fixture.vaultedThreadSha, includeProtected = true))
                }

            val unlockedOpens = Collections.synchronizedList(mutableListOf<String>())
            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                .indexNdjsonStream(
                    context = context,
                    cacheRoot = tempFolder.newFolder("ndjson_unlocked_cache"),
                    ndjsonInputStream = ByteArrayInputStream(ndjsonBytes),
                    includeProtectedVaultInPreview = true,
                    blobSource = buildTrackingBlobSource(fixture.encryptedBlobs, unlockedOpens),
                ).use { indexed ->
                    assertEquals(
                        setOf(fixture.publicSha, fixture.sharedSha, fixture.vaultedThreadSha, fixture.vaultTrashSha),
                        unlockedOpens.toSet(),
                    )
                    assertNotNull(indexed.store.getMediaPreviewBlob(fixture.vaultedThreadSha, includeProtected = true))
                    assertNotNull(indexed.store.getMediaPreviewBlob(fixture.vaultTrashSha, includeProtected = true))
                }
        }

    @Test
    fun publicPreviewQueue_hasBudgetPriorityOverVaultImages_whenVaultExceedsSessionBudget() =
        runBlocking {
            val fixture = buildBudgetPriorityFixture()

            val syncOrder = Collections.synchronizedList(mutableListOf<String>())
            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider, previewBudget = fixture.tightBudget)
                .indexNdjsonStream(
                    context = context,
                    cacheRoot = tempFolder.newFolder("budget_priority_sync_cache"),
                    ndjsonInputStream = ByteArrayInputStream(fixture.ndjsonBytes),
                    includeProtectedVaultInPreview = true,
                    blobSource = buildTrackingBlobSource(fixture.encryptedBlobs, syncOrder, supportsConcurrent = false),
                ).use { indexed ->
                    assertEquals(fixture.publicSha, syncOrder.first())
                    assertNotNull(indexed.store.getMediaPreviewBlob(fixture.publicSha, includeProtected = false))
                }

            val deferredOrder = Collections.synchronizedList(mutableListOf<String>())
            val indexedDeferred =
                BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider, previewBudget = fixture.tightBudget)
                    .indexNdjsonStream(
                        context = context,
                        cacheRoot = tempFolder.newFolder("budget_priority_deferred_cache"),
                        ndjsonInputStream = ByteArrayInputStream(fixture.ndjsonBytes),
                        includeProtectedVaultInPreview = true,
                        blobSource = buildTrackingBlobSource(fixture.encryptedBlobs, deferredOrder, supportsConcurrent = false),
                        deferSidecarPreviewCaching = true,
                    )
            val session =
                ActiveArchiveViewerSession(
                    indexed = indexedDeferred,
                    handoffPreviewTemplate = null,
                    displayName = "budget-priority.psmsbak",
                    ioDispatcher = Dispatchers.IO,
                    initialVaultUnlocked = true,
                )
            try {
                withTimeout(5_000L) { session.awaitDeferredPreviewCachingForTesting() }
                assertEquals(fixture.publicSha, deferredOrder.first())
                assertNotNull(session.indexed.store.getMediaPreviewBlob(fixture.publicSha, includeProtected = false))
            } finally {
                session.close(preserveHandoff = false)
            }
        }

    @Test
    fun midSessionUnlock_triggersProtectedQueueCaching_andAllowsOnDemandProtectedRetries() =
        runBlocking {
            val fixture = buildMidSessionUnlockFixture()
            val openedShas = Collections.synchronizedList(mutableListOf<String>())
            val source = buildFailOnceBlobSource(fixture.encryptedBlobs, fixture.vaultSha2, openedShas)

            val indexed =
                BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                    .indexNdjsonStream(
                        context = context,
                        cacheRoot = tempFolder.newFolder("mid_session_unlock_cache"),
                        ndjsonInputStream = ByteArrayInputStream(fixture.ndjsonBytes),
                        includeProtectedVaultInPreview = false,
                        blobSource = source,
                        deferSidecarPreviewCaching = true,
                    )
            val session =
                ActiveArchiveViewerSession(
                    indexed = indexed,
                    handoffPreviewTemplate = null,
                    displayName = "mid-session-unlock.psmsbak",
                    ioDispatcher = Dispatchers.IO,
                    initialVaultUnlocked = false,
                )
            try {
                withTimeout(5_000L) { session.awaitDeferredPreviewCachingForTesting() }
                assertEquals(listOf(fixture.publicSha), openedShas.toList())
                assertNull(session.previewCache.loadPreviewBitmap(fixture.vaultSha1, includeProtected = false))
                assertEquals(1, openedShas.size)

                session.onVaultUnlocked()
                withTimeout(5_000L) { session.awaitDeferredPreviewCachingForTesting() }
                assertNotNull(withTimeout(5_000L) { session.previewCache.loadPreviewBitmap(fixture.vaultSha1, includeProtected = true) })
                assertNotNull(withTimeout(5_000L) { session.previewCache.loadPreviewBitmap(fixture.vaultSha2, includeProtected = true) })
            } finally {
                session.close(preserveHandoff = false)
            }
        }

    @Test
    fun lockingVaultDuringProtectedDownload_cancelsProtectedWithoutCancellingPublic_abortsWriteAndEvictsCache() =
        runBlocking {
            val fixture = buildLockCancellationFixture()
            EphemeralArchiveViewerStore.open(context, tempFolder.newFolder("lock_cancel_cache"), testFactoryProvider).use { store ->
                store.insertMessageBatch(fixture.rows)
                val coordinator =
                    DeferredSidecarPreviewCoordinator(store, fixture.work, Dispatchers.IO, initialVaultUnlocked = true)
                val cache =
                    ArchiveMediaPreviewCache(
                        store = store,
                        ioDispatcher = Dispatchers.IO,
                        awaitPendingMediaKey = { key -> coordinator.awaitOrRetryMediaKey(key) },
                        onCacheCleared = coordinator::onVaultLocked,
                    )
                try {
                    withTimeout(5_000L) { fixture.publicEntered.await() }
                    coordinator.onVaultLocked()
                    cache.clear()
                    assertTrue("Public caching must stay active when Vault locks", coordinator.isPublicActive)
                    assertFalse("Protected caching must be inactive when Vault locks", coordinator.isProtectedActive)
                    fixture.publicRelease.complete(Unit)
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertNotNull(store.getMediaPreviewBlob(fixture.publicSha, includeProtected = false))
                    assertNull(store.getMediaPreviewBlob(fixture.cachedVaultSha, includeProtected = true))

                    coordinator.onVaultUnlocked()
                    withTimeout(5_000L) { fixture.stalledVaultEntered.await() }
                    assertNotNull(withTimeout(5_000L) { cache.loadPreviewBitmap(fixture.cachedVaultSha, includeProtected = true) })
                    assertNotNull(cache.getCachedForTesting(fixture.cachedVaultSha))

                    val inFlightWaiter = async(Dispatchers.IO) { cache.loadPreviewBitmap(fixture.stalledVaultSha, includeProtected = true) }
                    delay(20L)
                    coordinator.onVaultLocked()
                    cache.clear()
                    assertNull(withTimeout(5_000L) { inFlightWaiter.await() })
                    assertNull(cache.getCachedForTesting(fixture.cachedVaultSha))
                    assertNull(store.getMediaPreviewBlob(fixture.stalledVaultSha, includeProtected = true))

                    fixture.gatedShas.remove(fixture.stalledVaultSha)
                    coordinator.onVaultUnlocked()
                    withTimeout(5_000L) { coordinator.awaitCompletion() }
                    assertNotNull(withTimeout(5_000L) { cache.loadPreviewBitmap(fixture.stalledVaultSha, includeProtected = true) })
                } finally {
                    coordinator.cancel()
                }
            }
        }

    @Test
    fun failClosedVaultMetadata_continuesToSkipAllSidecarCachingWhileLocked() =
        runBlocking {
            val backupId = UUID.randomUUID()
            val encryptedBlobs = LinkedHashMap<String, ByteArray>()
            val publicRef = encryptSidecarBlob(createSolidJpeg(Color.YELLOW), backupId, encryptedBlobs)
            val records =
                listOf(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = 1_765_004_300_000L,
                        settings = mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to "{malformed-json"),
                    ),
                    buildInboxMmsRecord("+15551110004", 10_000L, "Ambiguous photo", listOf(publicRef.sha256Hex)),
                    NdjsonArchiveRecord.BlobRef(publicRef),
                )
            val openedShas = Collections.synchronizedList(mutableListOf<String>())
            BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
                .indexNdjsonStream(
                    context = context,
                    cacheRoot = tempFolder.newFolder("fail_closed_cache"),
                    ndjsonInputStream = ByteArrayInputStream(serializeNdjson(records)),
                    includeProtectedVaultInPreview = false,
                    blobSource = buildTrackingBlobSource(encryptedBlobs, openedShas),
                    deferSidecarPreviewCaching = true,
                ).use { indexed ->
                    assertNull(indexed.deferredSidecarPreviewWork)
                    assertTrue(openedShas.isEmpty())
                }
        }

    @Test
    fun viewModel_onArchiveViewerVaultAccessChanged_triggersProtectedCachingOnUnlock_andEvictsOnLock() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val store = ViewModelStore()
            viewModelStore = store
            val env = buildViewModelSplitQueueHarness(context, tempFolder, testFactoryProvider, testDispatcher, store)
            advanceUntilIdle()

            env.viewModel.onViewSafArchive(env.archiveEntry)
            env.viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(env.passphrase.toCharArray()))
            advanceUntilIdle()

            assertNotNull(env.viewModel.uiState.value.archiveViewer)
            assertNotNull(env.viewModel.loadArchiveViewerPreviewBitmap(env.publicSha))
            assertNull(env.viewModel.loadArchiveViewerPreviewBitmap(env.vaultSha))

            env.viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()
            assertNotNull(env.viewModel.loadArchiveViewerPreviewBitmap(env.vaultSha))

            env.viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = false, showUnlockBanner = true)
            advanceUntilIdle()
            assertNull(env.viewModel.loadArchiveViewerPreviewBitmap(env.vaultSha))
            assertNotNull(env.viewModel.loadArchiveViewerPreviewBitmap(env.publicSha))
        }

    @Test
    fun lockingVaultWithBufferedProtectedPreviews_releasesBudget_andRefetchesAndDecodesAfterUnlock() =
        runBlocking {
            val fixture = buildBufferedVaultLockFixture()
            val initialBudgetBytes = fixture.work.previewBudget.maxSessionTotalBytes
            EphemeralArchiveViewerStore.open(context, tempFolder.newFolder("buffered_vault_lock_cache"), testFactoryProvider).use { store ->
                store.insertMessageBatch(fixture.rows)
                val coordinator =
                    DeferredSidecarPreviewCoordinator(store, fixture.work, Dispatchers.IO, initialVaultUnlocked = true)
                val cache =
                    ArchiveMediaPreviewCache(
                        store = store,
                        ioDispatcher = Dispatchers.IO,
                        awaitPendingMediaKey = { key -> coordinator.awaitOrRetryMediaKey(key) },
                        onCacheCleared = coordinator::onVaultLocked,
                    )
                try {
                    withTimeout(5_000L) { fixture.stalledVaultEntered.await() }
                    assertNull(
                        "Buffered Vault preview must not be flushed to SQLite before batch threshold",
                        store.getMediaPreviewBlob(fixture.bufferedVaultSha, includeProtected = true),
                    )
                    assertTrue(
                        "Buffered Vault preview must reserve session budget before flush",
                        coordinator.remainingBudgetBytesForTesting < initialBudgetBytes,
                    )

                    coordinator.onVaultLocked()
                    cache.clear()
                    assertEquals(
                        "Locking Vault must release reserved bytes for unpersisted buffered previews",
                        initialBudgetBytes,
                        coordinator.remainingBudgetBytesForTesting,
                    )
                    assertNull(store.getMediaPreviewBlob(fixture.bufferedVaultSha, includeProtected = true))

                    fixture.gatedShas.remove(fixture.stalledVaultSha)
                    coordinator.onVaultUnlocked()
                    withTimeout(5_000L) { coordinator.awaitCompletion() }

                    assertNotNull(
                        "Previously buffered Vault preview must re-fetch and decode after Vault unlock",
                        withTimeout(5_000L) { cache.loadPreviewBitmap(fixture.bufferedVaultSha, includeProtected = true) },
                    )
                    assertNotNull(
                        withTimeout(5_000L) { cache.loadPreviewBitmap(fixture.stalledVaultSha, includeProtected = true) },
                    )
                    val bufferedBlob = store.getMediaPreviewBlob(fixture.bufferedVaultSha, includeProtected = true)
                    val stalledBlob = store.getMediaPreviewBlob(fixture.stalledVaultSha, includeProtected = true)
                    assertNotNull(bufferedBlob)
                    assertNotNull(stalledBlob)
                    val expectedRemaining =
                        initialBudgetBytes -
                            requireNotNull(bufferedBlob).previewBytes.size.toLong() -
                            requireNotNull(stalledBlob).previewBytes.size.toLong()
                    assertEquals(expectedRemaining, coordinator.remainingBudgetBytesForTesting)
                } finally {
                    coordinator.cancel()
                }
            }
        }

    @Test
    fun sessionBudgetRelease_isIdempotent_preventsUnderflow_andRollsBackFailedStoreAndAbortedFlush() {
        val maxBytes = 10_000L
        val budget = ArchiveMediaPreviewSessionBudget(ArchiveMediaPreviewBudget(maxSessionTotalBytes = maxBytes))

        assertTrue(budget.tryReserve("k1", 1_000L))
        assertTrue(budget.tryReserve("k2", 2_500L))
        assertEquals(6_500L, budget.remainingBytes)

        budget.release("k1")
        budget.release("k1")
        assertFalse(budget.isCached("k1"))
        assertEquals(7_500L, budget.remainingBytes)

        budget.releaseAll(listOf("k1", "k2", "k2", "unknown"))
        budget.release("k2")
        assertFalse(budget.isCached("k2"))
        assertEquals(maxBytes, budget.remainingBytes)

        EphemeralArchiveViewerStore.open(context, tempFolder.newFolder("budget_rollback_cache"), testFactoryProvider).use { store ->
            assertTrue(budget.tryReserve("b1", 1_000L))
            assertTrue(budget.tryReserve("b2", 1_500L))
            val batch =
                listOf(
                    ArchiveMediaBlob("b1", "image/jpeg", ByteArray(1_000)),
                    ArchiveMediaBlob("b2", "image/jpeg", ByteArray(1_500)),
                )
            assertFalse(
                flushBufferedPreviewBatch(
                    store = store,
                    batch = batch,
                    budget = budget,
                    onKeysReady = {},
                    shouldFlush = { false },
                ),
            )
            assertFalse(budget.isCached("b1"))
            assertFalse(budget.isCached("b2"))
            assertEquals(maxBytes, budget.remainingBytes)

            store.markClosed()
            val preview = TranscodedArchivePreview("image/jpeg", ByteArray(512))
            val threw =
                try {
                    budget.tryStore(store, "closed-key", preview)
                    false
                } catch (_: IllegalStateException) {
                    true
                }
            assertTrue("tryStore must propagate IllegalStateException from closed store", threw)
            assertFalse(budget.isCached("closed-key"))
            assertEquals(maxBytes, budget.remainingBytes)
        }
    }
}

private const val TEST_SAF_TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
private val FAST_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

private data class MixedScopeArchiveFixture(
    val archiveFile: File,
    val passphrase: String,
    val records: List<NdjsonArchiveRecord>,
    val encryptedBlobs: Map<String, ByteArray>,
    val publicSha: String,
    val sharedSha: String,
    val vaultedThreadSha: String,
    val vaultTrashSha: String,
)

private fun buildMixedScopeArchiveFixture(
    tempFolder: TemporaryFolder,
    fileName: String,
    passphrase: String,
): MixedScopeArchiveFixture {
    val backupId = UUID.randomUUID()
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val publicRef = encryptSidecarBlob(createSolidJpeg(Color.RED), backupId, encryptedBlobs)
    val sharedRef = encryptSidecarBlob(createSolidJpeg(Color.GREEN), backupId, encryptedBlobs)
    val vaultedThreadRef = encryptSidecarBlob(createSolidJpeg(Color.BLUE), backupId, encryptedBlobs)
    val vaultTrashRef = encryptSidecarBlob(createSolidJpeg(Color.MAGENTA), backupId, encryptedBlobs)
    val records =
        listOf(
            NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_004_000_000L),
            buildInboxMmsRecord("+15551000001", 10_000L, "Public photo", listOf(publicRef.sha256Hex, sharedRef.sha256Hex)),
            buildInboxMmsRecord("+15552000002", 11_000L, "Vaulted thread photo", listOf(vaultedThreadRef.sha256Hex, sharedRef.sha256Hex)),
            buildVaultTrashMmsRecord("+15553000003", 12_000L, vaultTrashRef),
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(threadId = 7L, normalizedAddressKey = "+15552000002", lockedAtMillis = 1_000L),
            ),
            NdjsonArchiveRecord.BlobRef(publicRef),
            NdjsonArchiveRecord.BlobRef(sharedRef),
            NdjsonArchiveRecord.BlobRef(vaultedThreadRef),
            NdjsonArchiveRecord.BlobRef(vaultTrashRef),
        )
    val archiveFile = File(tempFolder.root, fileName)
    writeStreamingArchive(archiveFile, passphrase, backupId, records)
    return MixedScopeArchiveFixture(
        archiveFile = archiveFile,
        passphrase = passphrase,
        records = records,
        encryptedBlobs = encryptedBlobs,
        publicSha = publicRef.sha256Hex,
        sharedSha = sharedRef.sha256Hex,
        vaultedThreadSha = vaultedThreadRef.sha256Hex,
        vaultTrashSha = vaultTrashRef.sha256Hex,
    )
}

private data class BudgetPriorityFixture(
    val ndjsonBytes: ByteArray,
    val encryptedBlobs: Map<String, ByteArray>,
    val publicSha: String,
    val tightBudget: ArchiveMediaPreviewBudget,
)

private fun buildBudgetPriorityFixture(): BudgetPriorityFixture {
    val backupId = UUID.randomUUID()
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val vaultRefs =
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).map { color ->
            encryptSidecarBlob(createSolidJpeg(color), backupId, encryptedBlobs)
        }
    val publicRef = encryptSidecarBlob(createSolidJpeg(Color.CYAN), backupId, encryptedBlobs)
    val probePreview =
        requireNotNull(
            ArchiveMediaPreviewTranscoder.transcodeToPreviewBytes(
                rawImageBytes = createSolidJpeg(Color.CYAN),
                budget = ArchiveMediaPreviewBudget(maxPreviewDimensionPx = 200),
            ),
        )
    val tightBudget =
        ArchiveMediaPreviewBudget(
            maxPreviewDimensionPx = 200,
            maxSessionTotalBytes = probePreview.bytes.size.toLong() * 2L + 64L,
        )
    val records =
        buildList {
            add(NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_004_100_000L))
            add(buildInboxMmsRecord("+15559990001", 10_000L, "Vault gallery", vaultRefs.map { it.sha256Hex }))
            add(buildInboxMmsRecord("+15551110001", 11_000L, "Public photo", listOf(publicRef.sha256Hex)))
            add(
                NdjsonArchiveRecord.VaultedThread(
                    VaultedThreadRecord(threadId = 99L, normalizedAddressKey = "+15559990001", lockedAtMillis = 1_000L),
                ),
            )
            vaultRefs.forEach { add(NdjsonArchiveRecord.BlobRef(it)) }
            add(NdjsonArchiveRecord.BlobRef(publicRef))
        }
    return BudgetPriorityFixture(serializeNdjson(records), encryptedBlobs, publicRef.sha256Hex, tightBudget)
}

private data class MidSessionUnlockFixture(
    val ndjsonBytes: ByteArray,
    val encryptedBlobs: Map<String, ByteArray>,
    val publicSha: String,
    val vaultSha1: String,
    val vaultSha2: String,
)

private fun buildMidSessionUnlockFixture(): MidSessionUnlockFixture {
    val backupId = UUID.randomUUID()
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val publicRef = encryptSidecarBlob(createSolidJpeg(Color.RED), backupId, encryptedBlobs)
    val vaultRef1 = encryptSidecarBlob(createSolidJpeg(Color.BLUE), backupId, encryptedBlobs)
    val vaultRef2 = encryptSidecarBlob(createSolidJpeg(Color.MAGENTA), backupId, encryptedBlobs)
    val records =
        listOf(
            NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_004_200_000L),
            buildInboxMmsRecord("+15551110002", 10_000L, "Public", listOf(publicRef.sha256Hex)),
            buildInboxMmsRecord("+15559990002", 11_000L, "Vault", listOf(vaultRef1.sha256Hex, vaultRef2.sha256Hex)),
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(threadId = 10L, normalizedAddressKey = "+15559990002", lockedAtMillis = 1_000L),
            ),
            NdjsonArchiveRecord.BlobRef(publicRef),
            NdjsonArchiveRecord.BlobRef(vaultRef1),
            NdjsonArchiveRecord.BlobRef(vaultRef2),
        )
    return MidSessionUnlockFixture(
        ndjsonBytes = serializeNdjson(records),
        encryptedBlobs = encryptedBlobs,
        publicSha = publicRef.sha256Hex,
        vaultSha1 = vaultRef1.sha256Hex,
        vaultSha2 = vaultRef2.sha256Hex,
    )
}

private data class LockCancellationFixture(
    val rows: List<ArchiveMessageInsertRow>,
    val work: DeferredSidecarPreviewWork,
    val publicSha: String,
    val cachedVaultSha: String,
    val stalledVaultSha: String,
    val publicEntered: CompletableDeferred<Unit>,
    val publicRelease: CompletableDeferred<Unit>,
    val stalledVaultEntered: CompletableDeferred<Unit>,
    val gatedShas: ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>,
)

private fun buildLockCancellationFixture(): LockCancellationFixture {
    val backupId = UUID.randomUUID()
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val publicRef = encryptSidecarBlob(createSolidJpeg(Color.GREEN), backupId, encryptedBlobs)
    val cachedVaultRef = encryptSidecarBlob(createSolidJpeg(Color.BLUE), backupId, encryptedBlobs)
    val stalledVaultRef = encryptSidecarBlob(createSolidJpeg(Color.RED), backupId, encryptedBlobs)
    val publicEntered = CompletableDeferred<Unit>()
    val publicRelease = CompletableDeferred<Unit>()
    val stalledVaultEntered = CompletableDeferred<Unit>()
    val gatedShas = ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
    gatedShas[publicRef.sha256Hex] = publicEntered to publicRelease
    gatedShas[stalledVaultRef.sha256Hex] = stalledVaultEntered to CompletableDeferred()
    val source = buildGatedSource(encryptedBlobs, gatedShas)
    val rows =
        listOf(
            sampleMmsRow("+15551110003", ArchiveMessageScope.INBOX, publicRef.sha256Hex),
            sampleMmsRow("+15559990003", ArchiveMessageScope.VAULT, cachedVaultRef.sha256Hex),
            sampleMmsRow("+15559990003", ArchiveMessageScope.VAULT, stalledVaultRef.sha256Hex),
        )
    val work =
        DeferredSidecarPreviewWork(
            publicPendingBlobImages = mapOf(publicRef.sha256Hex to "image/jpeg"),
            protectedPendingBlobImages =
                linkedMapOf(
                    cachedVaultRef.sha256Hex to "image/jpeg",
                    stalledVaultRef.sha256Hex to "image/jpeg",
                ),
            blobTable =
                mapOf(
                    publicRef.sha256Hex to publicRef,
                    cachedVaultRef.sha256Hex to cachedVaultRef,
                    stalledVaultRef.sha256Hex to stalledVaultRef,
                ),
            blobSource = source,
        )
    return LockCancellationFixture(
        rows = rows,
        work = work,
        publicSha = publicRef.sha256Hex,
        cachedVaultSha = cachedVaultRef.sha256Hex,
        stalledVaultSha = stalledVaultRef.sha256Hex,
        publicEntered = publicEntered,
        publicRelease = publicRelease,
        stalledVaultEntered = stalledVaultEntered,
        gatedShas = gatedShas,
    )
}

private data class BufferedVaultLockFixture(
    val rows: List<ArchiveMessageInsertRow>,
    val work: DeferredSidecarPreviewWork,
    val bufferedVaultSha: String,
    val stalledVaultSha: String,
    val stalledVaultEntered: CompletableDeferred<Unit>,
    val gatedShas: ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>,
)

private fun buildBufferedVaultLockFixture(): BufferedVaultLockFixture {
    val backupId = UUID.randomUUID()
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val bufferedVaultRef = encryptSidecarBlob(createSolidJpeg(Color.BLUE), backupId, encryptedBlobs)
    val stalledVaultRef = encryptSidecarBlob(createSolidJpeg(Color.RED), backupId, encryptedBlobs)
    val stalledVaultEntered = CompletableDeferred<Unit>()
    val gatedShas = ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
    gatedShas[stalledVaultRef.sha256Hex] = stalledVaultEntered to CompletableDeferred()
    val source = buildGatedSource(encryptedBlobs, gatedShas)
    val rows =
        listOf(
            sampleMmsRow("+15559990006", ArchiveMessageScope.VAULT, bufferedVaultRef.sha256Hex),
            sampleMmsRow("+15559990006", ArchiveMessageScope.VAULT, stalledVaultRef.sha256Hex),
        )
    val work =
        DeferredSidecarPreviewWork(
            publicPendingBlobImages = emptyMap(),
            protectedPendingBlobImages =
                linkedMapOf(
                    bufferedVaultRef.sha256Hex to "image/jpeg",
                    stalledVaultRef.sha256Hex to "image/jpeg",
                ),
            blobTable =
                mapOf(
                    bufferedVaultRef.sha256Hex to bufferedVaultRef,
                    stalledVaultRef.sha256Hex to stalledVaultRef,
                ),
            blobSource = source,
        )
    return BufferedVaultLockFixture(
        rows = rows,
        work = work,
        bufferedVaultSha = bufferedVaultRef.sha256Hex,
        stalledVaultSha = stalledVaultRef.sha256Hex,
        stalledVaultEntered = stalledVaultEntered,
        gatedShas = gatedShas,
    )
}

private data class ViewModelSplitQueueHarness(
    val viewModel: BackupSettingsViewModel,
    val archiveEntry: com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry,
    val passphrase: String,
    val publicSha: String,
    val vaultSha: String,
)

private data class ViewModelSplitQueueArchive(
    val safGateway: DirectoryBackedSafTreeGateway,
    val archiveBytes: ByteArray,
    val archiveEntry: com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry,
    val publicSha: String,
    val vaultSha: String,
)

private fun createViewModelSplitQueueArchive(
    tempFolder: TemporaryFolder,
    passphrase: String,
): ViewModelSplitQueueArchive {
    val backupId = UUID.randomUUID()
    val safGateway =
        DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf_vm_split_dir")).apply {
            grantPersistablePermission(TEST_SAF_TREE_URI)
        }
    val encryptedBlobs = LinkedHashMap<String, ByteArray>()
    val publicRef = encryptSidecarBlob(createSolidJpeg(Color.GREEN), backupId, encryptedBlobs)
    val vaultRef = encryptSidecarBlob(createSolidJpeg(Color.MAGENTA), backupId, encryptedBlobs)
    for ((sha, ciphertext) in encryptedBlobs) {
        safGateway.writeBlobStream(TEST_SAF_TREE_URI, sha) { out -> out.write(ciphertext) }
    }
    val records =
        listOf(
            NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_004_400_000L),
            buildInboxMmsRecord("+15551110005", 10_000L, "Public", listOf(publicRef.sha256Hex)),
            buildVaultTrashMmsRecord("+15559990005", 11_000L, vaultRef),
            NdjsonArchiveRecord.BlobRef(publicRef),
            NdjsonArchiveRecord.BlobRef(vaultRef),
        )
    val archiveFile = File(tempFolder.root, "vm-split-queue.psmsbak")
    writeStreamingArchive(archiveFile, passphrase, backupId, records)
    val archiveBytes = archiveFile.readBytes()
    val writeSession = safGateway.openArchiveOutputStream(TEST_SAF_TREE_URI, "vm-split-queue.psmsbak", 1_700_000_000_000L)
    writeSession.outputStream.use { it.write(archiveBytes) }
    return ViewModelSplitQueueArchive(safGateway, archiveBytes, writeSession.complete(), publicRef.sha256Hex, vaultRef.sha256Hex)
}

private fun buildViewModelSplitQueueHarness(
    context: Context,
    tempFolder: TemporaryFolder,
    factoryProvider: ArchiveViewerOpenHelperFactoryProvider,
    testDispatcher: CoroutineDispatcher,
    store: ViewModelStore,
): ViewModelSplitQueueHarness {
    val passphrase = "vm-split-queue-passphrase"
    val archive = createViewModelSplitQueueArchive(tempFolder, passphrase)
    val dispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
        }
    val configRepo =
        FakeBackupConfigRepository(
            safFolderConfig =
                SafFolderConfig(
                    treeUri = TEST_SAF_TREE_URI,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
        )
    val logger = PrivacySafeLogger()
    val safStorage = SafBackupStorage(archive.safGateway, logger)
    val vm =
        registerBackupViewModelInStore(
            store,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = safStorage,
                        driveSyncClient = NoOpDriveSyncClient,
                        logger = logger,
                        dispatcherProvider = dispatcherProvider,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = InMemorySmsRestoreStore(),
                        logger = logger,
                        dispatcherProvider = dispatcherProvider,
                    ),
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archive.archiveBytes) },
                restoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { tempFolder.newFolder("vm_split_staging") },
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                archiveViewerEnvironment = ArchiveViewerEnvironment(context, tempFolder.newFolder("vm_split_cache"), factoryProvider),
            ),
        )
    return ViewModelSplitQueueHarness(vm, archive.archiveEntry, passphrase, archive.publicSha, archive.vaultSha)
}

private fun buildTrackingBlobSource(
    encryptedBlobs: Map<String, ByteArray>,
    openedShas: MutableList<String>,
    supportsConcurrent: Boolean = true,
): SidecarBlobSource =
    object : SidecarBlobSource {
        override val supportsConcurrentDownloads: Boolean = supportsConcurrent

        override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

        override fun openBlobInputStream(sha256Hex: String): InputStream {
            openedShas += sha256Hex
            return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
        }
    }

private fun buildFailOnceBlobSource(
    encryptedBlobs: Map<String, ByteArray>,
    failOnceSha: String,
    openedShas: MutableList<String>,
): SidecarBlobSource {
    val shouldFailOnce = AtomicBoolean(true)
    return object : SidecarBlobSource {
        override val supportsConcurrentDownloads: Boolean = true

        override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

        override fun openBlobInputStream(sha256Hex: String): InputStream {
            openedShas += sha256Hex
            if (sha256Hex == failOnceSha && shouldFailOnce.getAndSet(false)) {
                throw IOException("Transient error on $failOnceSha")
            }
            return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
        }
    }
}

private fun buildGatedSource(
    encryptedBlobs: Map<String, ByteArray>,
    gatedShas: ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>,
): SidecarBlobSource =
    object : SidecarBlobSource {
        override val supportsConcurrentDownloads: Boolean = false

        override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

        override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))

        override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
            gatedShas[sha256Hex]?.let { (entered, release) ->
                entered.complete(Unit)
                release.await()
            }
            return ByteArrayInputStream(requireNotNull(encryptedBlobs[sha256Hex]))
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
        attachments = listOf(ArchiveAttachmentMetadata("image/jpeg", "$mediaKey.jpg", 512L, previewMediaKey = mediaKey)),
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
                                contentType = "image/jpeg",
                                fileName = "photo_$index.jpg",
                                byteSize = 512L,
                                blobSha256 = sha,
                            ),
                        )
                    }
                },
        ),
    )

private fun buildVaultTrashMmsRecord(
    address: String,
    timestampMs: Long,
    blobRef: SidecarBlobReference,
): NdjsonArchiveRecord.VaultTrashMms =
    NdjsonArchiveRecord.VaultTrashMms(
        VaultTrashMmsRecord(
            originalMessageMetaId = 77L,
            threadId = 88L,
            address = address,
            storageState = "VAULT",
            timestampMillis = timestampMs,
            createdAtMillis = timestampMs,
            updatedAtMillis = timestampMs,
            pdu = ArchivedMmsPduRecord(msgBox = Telephony.Mms.MESSAGE_BOX_INBOX, subject = "Vault Trash Photo"),
            addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = address, addrType = 137)),
            parts =
                listOf(
                    ArchivedMmsPartRecord(seqOrder = 0, seq = 0, contentType = "text/plain", textContent = "Secret"),
                    ArchivedMmsPartRecord(
                        seqOrder = 1,
                        seq = 1,
                        contentType = "image/jpeg",
                        fileName = "secret.jpg",
                        blobSha256 = blobRef.sha256Hex,
                        plaintextByteSize = blobRef.plaintextSizeBytes,
                    ),
                ),
        ),
    )

private fun createSolidJpeg(color: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
    bitmap.recycle()
    return out.toByteArray()
}

private fun encryptSidecarBlob(
    plaintext: ByteArray,
    backupId: UUID,
    encryptedBlobs: MutableMap<String, ByteArray>,
): SidecarBlobReference {
    val sha =
        MessageDigest
            .getInstance("SHA-256")
            .digest(plaintext)
            .joinToString("") { "%02x".format(it) }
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
        contentType = "image/jpeg",
    )
}

private fun serializeNdjson(records: List<NdjsonArchiveRecord>): ByteArray {
    val out = ByteArrayOutputStream()
    val writer = BackupArchiveNdjsonCodec.openWriter(out)
    records.forEach(writer::writeRecord)
    writer.flush()
    return out.toByteArray()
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
        argon2Config = FAST_ARGON2,
        backupId = backupId,
        createdAtEpochMillis = 1_765_004_000_000L,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        records.forEach(writer::writeRecord)
        writer.flush()
    }
}
