package com.mysmsapp.privatesms.feature.settings

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("LargeClass", "TooManyFunctions")
class VaultPhotoThumbnailCacheAndUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        VaultPhotoThumbnailCache.evictAll()
    }

    @After
    fun tearDown() {
        VaultPhotoThumbnailCache.evictAll()
    }

    @Test
    fun memoryCache_enforcesKiBBudgetEviction_singleEntryCap_andNeverRecyclesBitmaps() {
        // Budget = 40 KiB => max single entry = 10 KiB.
        val cache =
            VaultPhotoThumbnailMemoryCache(
                maxSizeKiB = 40,
                entrySizeKiBEstimator = { entry ->
                    val bitmap = entry.imageBitmap ?: return@VaultPhotoThumbnailMemoryCache 1
                    bitmap.width
                },
            )

        val key1 = VaultPhotoThumbnailCacheKey("vault/a.tink", "sha-a", 640)
        val key2 = VaultPhotoThumbnailCacheKey("vault/b.tink", "sha-b", 640)
        val key3 = VaultPhotoThumbnailCacheKey("vault/c.tink", "sha-c", 640)
        val key4 = VaultPhotoThumbnailCacheKey("vault/d.tink", "sha-d", 640)
        val key5 = VaultPhotoThumbnailCacheKey("vault/e.tink", "sha-e", 640)
        val oversizedKey = VaultPhotoThumbnailCacheKey("vault/huge.tink", "sha-huge", 640)

        val bmp1 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val bmp2 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val bmp3 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val bmp4 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val bmp5 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val oversizedBmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)

        assertFalse(
            "Single entry exceeding maxEntryKiB must be rejected",
            cache.put(oversizedKey, oversizedBmp.asImageBitmap()),
        )
        assertNull(cache.get(oversizedKey))

        assertTrue(cache.put(key1, bmp1.asImageBitmap()))
        assertTrue(cache.put(key2, bmp2.asImageBitmap()))
        assertTrue(cache.put(key3, bmp3.asImageBitmap()))
        assertTrue(cache.put(key4, bmp4.asImageBitmap()))
        assertEquals(40, cache.sizeKiB)

        // Adding a 5th 10 KiB entry evicts key1 (LRU) while keeping budget <= 40 KiB.
        assertTrue(cache.put(key5, bmp5.asImageBitmap()))
        assertTrue("Cache size must stay within KiB budget", cache.sizeKiB <= 40)
        assertNull("Oldest LRU entry must be evicted", cache.get(key1))
        assertNotNull(cache.get(key5))
        assertFalse("Evicted bitmap must NOT be recycled while Compose may draw it", bmp1.isRecycled)

        cache.evictAll()
        assertEquals(0, cache.sizeKiB)
        assertFalse("evictAll must NOT recycle cached bitmaps", bmp5.isRecycled)
    }

    @Test
    fun memoryCache_cachesNegativeResultsForCurrentSession_andRetriesAfterEviction() =
        runTest {
            val cache = VaultPhotoThumbnailMemoryCache(maxSizeKiB = 64)
            val metadata = sampleEncryptedAttachment("vault/corrupt.tink", "sha-corrupt")
            val decodeCalls = AtomicInteger(0)

            val first =
                cache.getOrLoad(
                    metadata = metadata,
                    decode = { _, _ ->
                        decodeCalls.incrementAndGet()
                        null
                    },
                )
            val second =
                cache.getOrLoad(
                    metadata = metadata,
                    decode = { _, _ ->
                        decodeCalls.incrementAndGet()
                        null
                    },
                )

            assertNull(first)
            assertNull(second)
            assertEquals("Failed decode must be negative-cached within the session", 1, decodeCalls.get())

            cache.evictAll()
            cache.getOrLoad(
                metadata = metadata,
                decode = { _, _ ->
                    decodeCalls.incrementAndGet()
                    null
                },
            )
            assertEquals("After session eviction, decode may run again", 2, decodeCalls.get())
        }

    @Test
    fun memoryCache_limitsConcurrentDecodesOnIoDispatcher() =
        runBlocking {
            val maxPermits = 2
            val cache =
                VaultPhotoThumbnailMemoryCache(
                    maxSizeKiB = 4 * 1024,
                    maxConcurrentDecodes = maxPermits,
                    decodeDispatcher = Dispatchers.IO,
                )
            val activeCount = AtomicInteger(0)
            val maxObservedActive = AtomicInteger(0)

            val jobs =
                (1..6).map { idx ->
                    async(Dispatchers.Default) {
                        cache.getOrLoad(
                            metadata = sampleEncryptedAttachment("vault/p$idx.tink", "sha-$idx"),
                            decode = { _, _ ->
                                val current = activeCount.incrementAndGet()
                                maxObservedActive.accumulateAndGet(current, ::maxOf)
                                delay(40L)
                                activeCount.decrementAndGet()
                                DecodedVaultBitmap(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
                            },
                        )
                    }
                }

            val results = jobs.awaitAll()
            assertTrue("All decodes should complete", results.all { it != null })
            assertTrue(
                "Concurrent decodes (${maxObservedActive.get()}) must not exceed $maxPermits",
                maxObservedActive.get() <= maxPermits,
            )
        }

    @Test
    fun memoryCache_evictsOnTrimMemoryAndDiscardsInFlightDecodesAcrossLockBoundary() =
        runBlocking {
            val cache =
                VaultPhotoThumbnailMemoryCache(
                    maxSizeKiB = 4 * 1024,
                    decodeDispatcher = Dispatchers.IO,
                )
            val meta1 = sampleEncryptedAttachment("vault/trim1.tink", "sha-trim1")
            val meta2 = sampleEncryptedAttachment("vault/trim2.tink", "sha-trim2")

            cache.getOrLoad(metadata = meta1) { _, _ ->
                DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
            assertTrue(cache.sizeKiB > 0)

            cache.handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertEquals("TRIM_MEMORY_UI_HIDDEN must evict all cached thumbnails", 0, cache.sizeKiB)

            cache.getOrLoad(metadata = meta2) { _, _ ->
                DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
            assertTrue(cache.sizeKiB > 0)

            cache.handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            assertEquals("TRIM_MEMORY_BACKGROUND must evict all cached thumbnails", 0, cache.sizeKiB)

            // Verify in-flight decode finishing after evictAll() is discarded and not cached.
            val decodeStarted = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val inflightMeta = sampleEncryptedAttachment("vault/inflight.tink", "sha-inflight")

            val inflightJob =
                async(Dispatchers.Default) {
                    cache.getOrLoad(metadata = inflightMeta) { _, _ ->
                        decodeStarted.complete(Unit)
                        allowFinish.await()
                        DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
                    }
                }

            decodeStarted.await()
            cache.evictAll()
            allowFinish.complete(Unit)

            assertNull("In-flight decode finishing after lock/eviction must be discarded", inflightJob.await())
            assertEquals("Evicted cache must remain empty", 0, cache.sizeKiB)

            // Verify isAllowed == false gates decoding completely.
            val gatedCalls = AtomicInteger(0)
            val gatedResult =
                cache.getOrLoad(
                    metadata = inflightMeta,
                    isAllowed = { false },
                    decode = { _, _ ->
                        gatedCalls.incrementAndGet()
                        DecodedVaultBitmap(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
                    },
                )
            assertNull(gatedResult)
            assertEquals(0, gatedCalls.get())
        }

    @Test
    fun settingsDataMaintenanceController_eraseAllAppManagedDataEvictsVaultThumbnailCacheAndInvokesHook() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val meta = sampleEncryptedAttachment("vault/erase.tink", "sha-erase")
                VaultPhotoThumbnailCache.getOrLoad(metadata = meta) { _, _ ->
                    DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
                }
                assertTrue("Expected cache populated before erasure", VaultPhotoThumbnailCache.sizeKiB > 0)

                val defaultController =
                    SettingsDataMaintenanceController(
                        context = context,
                        database = database,
                        contactsResolver = NoOpThumbnailTestContactsResolver(),
                        scopedMoveRuleDao = database.scopedMoveRuleDao(),
                        customFolderDao = database.customFolderDao(),
                        erasureHooks =
                            SettingsErasureHooks(
                                eraseTelephonyState = {},
                                notifyAllAppDataErased = {},
                                clearDirectBootIndexFallback = {},
                            ),
                    )
                defaultController.eraseAllAppManagedData()
                assertEquals(
                    "eraseAllAppManagedData must evict VaultPhotoThumbnailCache by default",
                    0,
                    VaultPhotoThumbnailCache.sizeKiB,
                )

                var customHookCalled = false
                val hookedController =
                    SettingsDataMaintenanceController(
                        context = context,
                        database = database,
                        contactsResolver = NoOpThumbnailTestContactsResolver(),
                        scopedMoveRuleDao = database.scopedMoveRuleDao(),
                        customFolderDao = database.customFolderDao(),
                        erasureHooks =
                            SettingsErasureHooks(
                                eraseTelephonyState = {},
                                notifyAllAppDataErased = {},
                                clearDirectBootIndexFallback = {},
                                clearVaultPhotoThumbnailCache = { customHookCalled = true },
                            ),
                    )
                hookedController.eraseAllAppManagedData()
                assertTrue("Custom clearVaultPhotoThumbnailCache hook must be invoked", customHookCalled)
            } finally {
                database.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun conversationBubble_showsLoadingThenInlineThumbnail_triggersPreviewAndFallbackOnFailure() {
        val gate = CompletableDeferred<Unit>()
        val loadedBitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).asImageBitmap()
        val goodMeta = sampleEncryptedAttachment("vault/good.tink", "sha-good")
        val badMeta = sampleEncryptedAttachment("vault/bad.tink", "sha-bad")
        val pdfAttachment =
            VaultAttachmentMetadata(
                displayName = "statement.pdf",
                mimeType = "application/pdf",
                byteSize = 8192L,
                encryptedAttachment = sampleEncryptedAttachment("vault/statement.tink", "sha-pdf"),
            )
        val item =
            PrivateVaultConversationItem(
                meta = sampleVaultMmsRecord(messageMetaId = 701L),
                bodyText = "Vault media",
                subject = null,
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "vacation.jpg",
                            mimeType = "image/jpeg",
                            byteSize = 4096L,
                            encryptedAttachment = goodMeta,
                        ),
                        VaultAttachmentMetadata(
                            displayName = "corrupt.png",
                            mimeType = "image/png",
                            byteSize = 2048L,
                            encryptedAttachment = badMeta,
                        ),
                        pdfAttachment,
                    ),
                isOutbound = false,
                sendStatus = VaultMessageSendStatus.INBOUND,
                timestampMillis = 1_760_000_000_000L,
            )
        val thread =
            PrivateVaultThreadSummary(
                threadKey = "thread:77",
                threadId = 77L,
                address = "+15550001234",
                normalizedAddress = "+15550001234",
                displayTitle = "Private Contact",
                latestMessage = item.meta,
                messages = listOf(item.meta),
            )

        var openedIndex = -1
        var interactionCount = 0
        var pdfDecodeAttempted = false

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = thread,
                    messages = listOf(item),
                    isLoading = false,
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    onUserInteraction = { interactionCount++ },
                    onOpenPhotoPreview = { _, idx -> openedIndex = idx },
                    onLoadVaultThumbnail = { metadata, maxDim ->
                        assertEquals(VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX, maxDim)
                        when (metadata.relativeFilePath) {
                            goodMeta.relativeFilePath -> {
                                gate.await()
                                loadedBitmap
                            }
                            badMeta.relativeFilePath -> null
                            else -> {
                                pdfDecodeAttempted = true
                                null
                            }
                        }
                    },
                )
            }
        }

        // Loading placeholder is visible while decoding is suspended.
        composeRule.onNodeWithTag("vault_thread_attachment_loading_701_0", useUnmergedTree = true).assertIsDisplayed()
        // Corrupt photo immediately falls back to filename row.
        composeRule.onNodeWithTag("vault_thread_attachment_701_1").assertIsDisplayed()
        composeRule.onNodeWithText("corrupt.png", substring = true).assertIsDisplayed()
        // Non-image PDF attachment remains on existing file metadata row without decoding.
        composeRule.onNodeWithTag("vault_thread_attachment_701_2").assertIsDisplayed()
        composeRule.onNodeWithText("statement.pdf", substring = true).assertIsDisplayed()
        assertFalse("Non-image attachments must not invoke thumbnail decoder", pdfDecodeAttempted)

        // Complete decode -> inline 172.dp thumbnail renders and tapping opens lightbox at index 0.
        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_attachment_thumbnail_701_0", useUnmergedTree = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        val thumbContainer =
            composeRule
                .onNodeWithTag("vault_thread_attachment_701_0")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(172.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "View encrypted photo vacation.jpg in vault",
            thumbContainer
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label,
        )

        thumbContainer.performClick()
        composeRule.waitForIdle()
        assertEquals(0, openedIndex)
        assertTrue("Tapping thumbnail must trigger onUserInteraction", interactionCount > 0)
    }

    @Test
    @Suppress("LongMethod")
    fun readerAttachmentsSection_rendersInlineThumbnailAndFallsBackOnDecodeFailure() {
        val loadedBitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).asImageBitmap()
        val goodMeta = sampleEncryptedAttachment("vault/reader_ok.tink", "sha-reader-ok")
        val badMeta = sampleEncryptedAttachment("vault/reader_bad.tink", "sha-reader-bad")
        val mmsItem = sampleVaultMmsRecord(messageMetaId = 902L)
        val content =
            VaultArchivedMessageContent(
                meta = mmsItem,
                senderAddress = mmsItem.address,
                timestampMillis = mmsItem.timestampMillis,
                subject = "Photos",
                bodyText = "See attached",
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "receipt.png",
                            mimeType = "image/png",
                            byteSize = 4096L,
                            encryptedAttachment = goodMeta,
                        ),
                        VaultAttachmentMetadata(
                            displayName = "broken.png",
                            mimeType = "image/png",
                            byteSize = 1024L,
                            encryptedAttachment = badMeta,
                        ),
                    ),
            )

        var openedIndex = -1
        var interactions = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = mmsItem,
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                    onUserInteraction = { interactions++ },
                    onOpenPhotoPreview = { _, idx -> openedIndex = idx },
                    onLoadVaultThumbnail = { metadata, _ ->
                        if (metadata.relativeFilePath == goodMeta.relativeFilePath) loadedBitmap else null
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_reader_attachment_thumbnail_0", useUnmergedTree = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        val readerNode =
            composeRule
                .onNodeWithTag("vault_reader_attachment_0")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(172.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertNull(
            "Merged clickable Surface must not override visible text with ContentDescription",
            readerNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
        )
        readerNode.performClick()
        composeRule.waitForIdle()
        assertEquals(0, openedIndex)
        assertTrue(interactions > 0)

        // Failed attachment falls back to icon/filename row without thumbnail tag.
        composeRule.onNodeWithTag("vault_reader_attachment_1").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_reader_attachment_thumbnail_1", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("broken.png", substring = true).assertIsDisplayed()
    }

    @Test
    fun privateVaultManagementScreen_evictsThumbnailCacheWhenIsRealUnlockedBecomesFalse() =
        runBlocking {
            val meta = sampleEncryptedAttachment("vault/lock_evict.tink", "sha-lock-evict")
            VaultPhotoThumbnailCache.getOrLoad(metadata = meta) { _, _ ->
                DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
            assertTrue(VaultPhotoThumbnailCache.sizeKiB > 0)

            var isUnlocked by mutableStateOf(true)
            var isDecoyMode by mutableStateOf(false)

            composeRule.setContent {
                MySmsTheme {
                    PrivateVaultManagementScreen(
                        isUnlocked = isUnlocked,
                        isDecoyMode = isDecoyMode,
                        vaultMessages = emptyList(),
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                    )
                }
            }
            composeRule.waitForIdle()
            assertTrue("Cache should remain populated while real-unlocked", VaultPhotoThumbnailCache.sizeKiB > 0)

            // Transition to decoy mode -> isRealUnlocked becomes false -> cache evicted immediately.
            isDecoyMode = true
            composeRule.waitForIdle()
            assertEquals("Switching to decoy mode must evict all cached thumbnails", 0, VaultPhotoThumbnailCache.sizeKiB)

            // Re-populate while unlocked, then lock -> cache evicted immediately.
            isDecoyMode = false
            composeRule.waitForIdle()
            VaultPhotoThumbnailCache.getOrLoad(metadata = meta) { _, _ ->
                DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
            assertTrue(VaultPhotoThumbnailCache.sizeKiB > 0)

            isUnlocked = false
            composeRule.waitForIdle()
            assertEquals("Locking vault must evict all cached thumbnails", 0, VaultPhotoThumbnailCache.sizeKiB)
        }

    @Test
    fun privateVaultManagementScreen_evictsThumbnailCacheOnRouteExitBeforeLaunchedEffectCanRun() =
        runBlocking {
            var now = 500_000L
            val session = createConfiguredVaultSession { now }
            val meta = sampleEncryptedAttachment("vault/back_exit.tink", "sha-back-exit")
            val bitmap = populateSingletonThumbnailCache(meta)
            var showVault by mutableStateOf(true)

            composeRule.setContent {
                MySmsTheme {
                    val isUnlocked by session.isUnlocked.collectAsState()
                    if (showVault) {
                        DisposableEffect(Unit) {
                            onDispose {
                                session.lockVaultSession()
                            }
                        }
                        PrivateVaultManagementScreen(
                            isUnlocked = isUnlocked,
                            isDecoyMode = false,
                            vaultMessages = emptyList(),
                            onNavigateBack = { showVault = false },
                            onRequestBiometricUnlock = {},
                            onUnvaultMessageToInbox = {},
                            onMoveVaultMessageToTrash = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            assertTrue("Cache should remain populated while unlocked on screen", VaultPhotoThumbnailCache.sizeKiB > 0)

            // Simulate Back navigation leaving composition so LaunchedEffect is cancelled before onDispose locks session.
            showVault = false
            composeRule.waitForIdle()

            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertEquals("Back navigation exit must evict all cached thumbnails", 0, VaultPhotoThumbnailCache.sizeKiB)
            assertNull(VaultPhotoThumbnailCache.getCached(meta))
            assertFalse("Eviction on exit must not recycle cached bitmaps", bitmap.isRecycled)
        }

    @Test
    fun vaultAuthSessionManager_lockPathsEvictThumbnailCacheWithoutMountedComposable() =
        runBlocking {
            var now = 1_000_000L
            val session = createConfiguredVaultSession { now }
            val meta = sampleEncryptedAttachment("vault/headless_lock.tink", "sha-headless-lock")
            val bitmap = populateSingletonThumbnailCache(meta)

            session.lockVaultSession()
            assertEquals("lockVaultSession must evict cache without mounted UI", 0, VaultPhotoThumbnailCache.sizeKiB)
            assertNull(VaultPhotoThumbnailCache.getCached(meta))
            assertFalse("Eviction must not recycle cached bitmaps", bitmap.isRecycled)

            session.unlockVaultWithBiometricSuccess()
            populateSingletonThumbnailCache(meta)
            session.lockSession()
            assertEquals("lockSession must evict cache without mounted UI", 0, VaultPhotoThumbnailCache.sizeKiB)

            session.unlockVaultWithBiometricSuccess()
            populateSingletonThumbnailCache(meta)
            now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            session.checkVaultAutoLockOnTimeout()
            assertEquals("Inactivity timeout must evict cache without mounted UI", 0, VaultPhotoThumbnailCache.sizeKiB)

            session.unlockVaultWithBiometricSuccess()
            populateSingletonThumbnailCache(meta)
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("9999".toCharArray()))
            assertEquals("Switching to decoy mode must evict cached thumbnails immediately", 0, VaultPhotoThumbnailCache.sizeKiB)

            session.unlockVaultWithBiometricSuccess()
            populateSingletonThumbnailCache(meta)
            assertEquals(VaultSessionMode.LOCKED, session.unlockVaultWithPinForMode("0000".toCharArray()))
            assertEquals("Failed PIN lockout must evict cached thumbnails", 0, VaultPhotoThumbnailCache.sizeKiB)

            now += 10_000L
            session.unlockVaultWithBiometricSuccess()
            populateSingletonThumbnailCache(meta)
            session.clearForErasure()
            assertEquals("clearForErasure must evict cached thumbnails", 0, VaultPhotoThumbnailCache.sizeKiB)
        }

    @Test
    fun vaultAuthSessionManager_lockEvictsInFlightDecodeAndIsolatesThrowingListener() =
        runBlocking {
            var now = 2_000_000L
            val session = createConfiguredVaultSession { now }
            val meta = sampleEncryptedAttachment("vault/inflight_session_lock.tink", "sha-inflight-session")
            val decodeStarted = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val throwingListener: () -> Unit = { error("Simulated listener error") }

            VaultAuthSessionManager.registerLockListener(throwingListener)
            try {
                session.unlockVaultWithBiometricSuccess()
                val inflightJob =
                    async(Dispatchers.Default) {
                        VaultPhotoThumbnailCache.getOrLoad(metadata = meta) { _, _ ->
                            decodeStarted.complete(Unit)
                            allowFinish.await()
                            DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
                        }
                    }

                decodeStarted.await()
                session.lockVaultSession()
                assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
                allowFinish.complete(Unit)

                assertNull("In-flight decode started before lock must not return bitmap after eviction", inflightJob.await())
                assertEquals("In-flight decode must not repopulate cache after lock", 0, VaultPhotoThumbnailCache.sizeKiB)
                assertNull(VaultPhotoThumbnailCache.getCached(meta))
            } finally {
                VaultAuthSessionManager.unregisterLockListener(throwingListener)
            }
        }

    private fun createConfiguredVaultSession(clockMillis: () -> Long): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            clockMillis = clockMillis,
            inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            pbkdf2Iterations = 10_000,
        ).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin("1234".toCharArray())
            configureDecoyVaultPin("9999".toCharArray())
        }

    private suspend fun populateSingletonThumbnailCache(meta: EncryptedAttachmentMetadata): Bitmap {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        VaultPhotoThumbnailCache.getOrLoad(metadata = meta) { _, _ ->
            DecodedVaultBitmap(bitmap)
        }
        assertTrue("Expected thumbnail cache populated before lock", VaultPhotoThumbnailCache.sizeKiB > 0)
        assertNotNull(VaultPhotoThumbnailCache.getCached(meta))
        return bitmap
    }

    private fun sampleEncryptedAttachment(
        relativePath: String,
        ciphertextSha256: String,
    ): EncryptedAttachmentMetadata =
        EncryptedAttachmentMetadata(
            relativeFilePath = relativePath,
            plaintextSha256 = "plain-$ciphertextSha256",
            ciphertextSha256 = ciphertextSha256,
            plaintextByteSize = 4096L,
            associatedData = "vault:aad:$relativePath",
        )

    private fun sampleVaultMmsRecord(messageMetaId: Long): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = messageMetaId,
            threadId = 77L,
            address = "+15550001234",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_760_000_000_000L,
            isRead = true,
            displayTitle = "Private Contact",
            previewSummary = "Encrypted photo",
            attachmentCount = 2,
            mmsPhotoCount = 2,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )
}

private class NoOpThumbnailTestContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = false

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}
