package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.clearSampledLocalImageCache
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.getCachedSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN36InboxGalleryPerfUxTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        clearSampledLocalImageCache()
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
    }

    @After
    fun tearDown() {
        clearSampledLocalImageCache()
        db.close()
    }

    // -------------------------------------------------------------------------
    // Finding 1: Stable gallery keys + thumbnail LruCache + erasure hook
    // -------------------------------------------------------------------------

    @Test
    fun galleryKeys_areStableAcrossSortDeleteAndDuplicateUrlsInSingleMessage() {
        val partA = ThreadMmsPart(10L, Uri.parse("content://mms/part/10"), "image/jpeg", "a.jpg")
        val partB = ThreadMmsPart(20L, Uri.parse("content://mms/part/20"), "image/jpeg", "b.jpg")
        val media =
            listOf(
                ThreadGalleryMediaItem("mms:1", partA, 1_000L, isVideo = false, sizeBytes = 500L),
                ThreadGalleryMediaItem("mms:2", partB, 2_000L, isVideo = false, sizeBytes = 5_000L),
            )
        val newestMediaKeys =
            ThreadGalleryStorageHelpers
                .sortMediaItems(media, ThreadGallerySortOrder.NEWEST_FIRST)
                .associate { it.part.partId to ThreadGalleryItemKeys.mediaKey(it) }
        val largestMediaKeys =
            ThreadGalleryStorageHelpers
                .sortMediaItems(media, ThreadGallerySortOrder.LARGEST_FIRST)
                .associate { it.part.partId to ThreadGalleryItemKeys.mediaKey(it) }
        assertEquals(newestMediaKeys, largestMediaKeys)
        assertEquals(newestMediaKeys[20L], ThreadGalleryItemKeys.mediaKey(media[1]))

        val fileA = ThreadGalleryFileItem("mms:3", partA, 1_000L, "a.pdf", "PDF", sizeBytes = 100L)
        assertEquals("mms:3:10:content://mms/part/10", ThreadGalleryItemKeys.fileKey(fileA))
        val starred = ThreadGalleryStarredItem("sms:42", "Alice", "Important note", 3_000L, false)
        assertEquals("sms:42", ThreadGalleryItemKeys.starredKey(starred))

        val duplicateLinks = buildDuplicateLinkItems()
        val keyedLinks = ThreadGalleryItemKeys.buildKeyedLinks(duplicateLinks)
        assertEquals(3, keyedLinks.map { it.stableKey }.toSet().size)
        assertEquals("sms:7:https://example.com:0", keyedLinks[0].stableKey)
        assertEquals("sms:7:https://example.com:1", keyedLinks[1].stableKey)
        assertEquals("sms:8:https://example.com:0", keyedLinks[2].stableKey)
        assertNotEquals(keyedLinks[0].stableKey, keyedLinks[1].stableKey)

        val remainingKeyedLinks = ThreadGalleryItemKeys.buildKeyedLinks(duplicateLinks.drop(2))
        assertEquals(keyedLinks[2].stableKey, remainingKeyedLinks[0].stableKey)
    }

    @Test
    fun galleryDialog_rendersDuplicateUrlsSortToggleAndFirstItemDeletionWithoutCrash() {
        val partA = ThreadMmsPart(10L, Uri.parse("content://mms/part/10"), "image/jpeg", "a.jpg")
        val partB = ThreadMmsPart(20L, Uri.parse("content://mms/part/20"), "image/jpeg", "b.jpg")
        val media =
            listOf(
                ThreadGalleryMediaItem("mms:1", partA, 1_000L, isVideo = false, sizeBytes = 500L),
                ThreadGalleryMediaItem("mms:2", partB, 2_000L, isVideo = false, sizeBytes = 5_000L),
            )
        var dialogContent by mutableStateOf(ThreadGalleryContent(media = media, links = buildDuplicateLinkItems()))
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationThreadGalleryDialog(
                        threadTitle = "Alex",
                        content = dialogContent,
                        isLoading = false,
                        initialTab = ThreadGalleryTab.LINKS,
                        onDismiss = {},
                        onOpenPhoto = { _, _ -> },
                        onOpenMediaFile = {},
                        onOpenLink = {},
                        onShowInChat = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_link_item_0").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_link_item_1").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_link_item_2").assertIsDisplayed()

        composeRule.onNodeWithTag("thread_gallery_tab_media").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_sort_toggle").performClick()
        composeRule.waitForIdle()
        dialogContent = dialogContent.copy(media = media.drop(1))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_media_item_0").assertIsDisplayed()
    }

    private fun buildDuplicateLinkItems(): List<ThreadGalleryLinkItem> =
        listOf(
            ThreadGalleryLinkItem("sms:7", "https://example.com", "https://example.com", "example.com", 1_000L, false, false),
            ThreadGalleryLinkItem("sms:7", "https://example.com", "https://example.com", "example.com", 1_000L, false, false),
            ThreadGalleryLinkItem("sms:8", "https://example.com", "https://example.com", "example.com", 2_000L, false, false),
        )

    @Test
    fun galleryThumbnailDecodeBenchmark_30ItemScrollAndSortRevisitPerformsZeroRepeatDecodes() {
        val pngBytes = createPngBytes(width = 256, height = 256)
        val openCounts = AtomicInteger(0)
        val shadowResolver = Shadows.shadowOf(context.contentResolver)
        val uris =
            (1..30).map { idx ->
                val uri = Uri.parse("content://mms/part/bench_$idx")
                shadowResolver.registerInputStreamSupplier(uri) {
                    openCounts.incrementAndGet()
                    ByteArrayInputStream(pngBytes)
                }
                uri.toString()
            }

        // Baseline (uncached): initial load + scroll revisit + sort toggle = 3 full passes x 30 items x 2 streams = 180
        val baselinePass1 =
            uris.sumOf { uri ->
                clearSampledLocalImageCache()
                val before = openCounts.get()
                assertNotNull(decodeSampledLocalImage(context, uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
                openCounts.get() - before
            }
        val baselineTotalStreams = baselinePass1 * 3 // 3 passes without cache = 180 openInputStream calls
        assertEquals(180, baselineTotalStreams)

        // Post-fix (cached): initial load + scroll revisit + sort toggle
        clearSampledLocalImageCache()
        openCounts.set(0)
        // Pass 1: cold decode (30 items x 2 streams = 60)
        uris.forEach { uri ->
            assertNotNull(decodeSampledLocalImage(context, uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
        }
        val afterColdLoad = openCounts.get()
        assertEquals(60, afterColdLoad)

        // Pass 2 (scroll revisit) & Pass 3 (reversed sort order): 0 openInputStream calls
        uris.forEach { uri ->
            assertNotNull(getCachedSampledLocalImage(uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
            assertNotNull(decodeSampledLocalImage(context, uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
        }
        uris.asReversed().forEach { uri ->
            assertNotNull(getCachedSampledLocalImage(uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
            assertNotNull(decodeSampledLocalImage(context, uri, THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
        }
        val postFixTotalStreams = openCounts.get()
        assertEquals(60, postFixTotalStreams)
        assertTrue(
            "Cached decode streams ($postFixTotalStreams) should be strictly less than baseline ($baselineTotalStreams)",
            postFixTotalStreams < baselineTotalStreams,
        )

        // Full data erasure clears the sampled image cache via DatabaseDataErasureNotifier hook
        ThreadGalleryImageCacheErasureHook.ensureRegistered()
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertNull(getCachedSampledLocalImage(uris.first(), THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX))
    }

    // -------------------------------------------------------------------------
    // Finding 2: Non-blocking two-stage gallery load, bounded parallel enrichment & cache
    // -------------------------------------------------------------------------

    @Test
    fun openThreadGallery_rendersTabsImmediatelyWithoutWaitingForSizeResolverAndCachesOnReopen() =
        runBlocking {
            val records = buildSyntheticMmsRecords(count = 20)
            val gate = CompletableDeferred<Unit>()
            val resolverCalls = AtomicInteger(0)
            val deletedUris = mutableListOf<Uri>()
            val vm =
                createTestViewModel(
                    records = records,
                    mmsPartSizeResolver = { part ->
                        resolverCalls.incrementAndGet()
                        gate.await()
                        part.partId * 1_024L
                    },
                    mmsPartDeleter = { uri ->
                        deletedUris += uri
                        1
                    },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()

            // Stage 1: tabs render immediately while size enrichment is still suspended
            val immediateState = vm.uiState.value
            assertTrue(immediateState.isThreadGalleryOpen)
            assertFalse("Gallery must not block tabs behind full-screen spinner", immediateState.isThreadGalleryLoading)
            assertTrue("Non-blocking enrichment indicator should be active", immediateState.isThreadGalleryEnrichingSizes)
            assertEquals(20, immediateState.threadGalleryContent.media.size)

            // Verify Compose dialog renders Media tab and subtle enriching indicator immediately
            renderGalleryDialogForState(immediateState)
            composeRule.onNodeWithTag("thread_gallery_media_grid").assertIsDisplayed()
            composeRule
                .onNodeWithTag("thread_gallery_storage_enriching")
                .assertIsDisplayed()
                .assertContentDescriptionEquals(context.getString(R.string.inbox_gallery_storage_enriching_cd))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

            // Release size lookups
            gate.complete(Unit)
            val enrichedState = vm.uiState.value
            assertFalse(enrichedState.isThreadGalleryEnrichingSizes)
            val expectedTotalBytes = (1L..20L).sumOf { it * 1_024L }
            assertEquals(expectedTotalBytes, enrichedState.threadGalleryContent.storageSummary.totalBytes)
            assertEquals(20, resolverCalls.get())

            // Reopen gallery: 0 repeat resolver calls (100% cache hit on first frame)
            vm.closeThreadGallery()
            vm.openThreadGallery()
            assertEquals(20, resolverCalls.get())
            assertFalse(vm.uiState.value.isThreadGalleryEnrichingSizes)
            assertEquals(expectedTotalBytes, vm.uiState.value.threadGalleryContent.storageSummary.totalBytes)

            // Delete part 1 -> evicts part 1 from size cache
            val partToDelete = records.first().mmsParts.first()
            val deleteResult = vm.deleteSelectedGalleryMmsParts(listOf(partToDelete))
            assertEquals(1, deleteResult.deletedCount)
            assertEquals(listOf(partToDelete.partUri), deletedUris)
            assertEquals(19, vm.uiState.value.threadGalleryContent.media.size)
        }

    private fun renderGalleryDialogForState(state: ConversationMoveUiState) {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationThreadGalleryDialog(
                        threadTitle = "Alex",
                        content = state.threadGalleryContent,
                        isLoading = state.isThreadGalleryLoading,
                        isEnrichingSizes = state.isThreadGalleryEnrichingSizes,
                        onDismiss = {},
                        onOpenPhoto = { _, _ -> },
                        onOpenMediaFile = {},
                        onOpenLink = {},
                        onShowInChat = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun enrichGalleryContentWithStorageSizes_boundedParallelBenchmarkMatchesSequentialTotalsAndOrder() =
        runBlocking {
            val rawContent = buildSyntheticMediaGalleryContent(count = 100)
            val sequentialMs =
                measureTimeMillis {
                    val seq =
                        ThreadGalleryStorageHelpers.enrichGalleryContentWithStorageSizes(
                            content = rawContent,
                            concurrencyLimit = 1,
                            ioDispatcher = Dispatchers.IO,
                        ) { part ->
                            delay(5L)
                            part.partId * 4_096L
                        }
                    assertEquals(100, seq.storageSummary.photosCount)
                }

            val inFlight = AtomicInteger(0)
            val maxObservedConcurrency = AtomicInteger(0)
            lateinit var parallelResult: ThreadGalleryContent
            val parallelMs =
                measureTimeMillis {
                    parallelResult =
                        ThreadGalleryStorageHelpers.enrichGalleryContentWithStorageSizes(
                            content = rawContent,
                            concurrencyLimit = 6,
                            ioDispatcher = Dispatchers.IO,
                        ) { part ->
                            val current = inFlight.incrementAndGet()
                            maxObservedConcurrency.accumulateAndGet(current, ::maxOf)
                            try {
                                delay(5L)
                                part.partId * 4_096L
                            } finally {
                                inFlight.decrementAndGet()
                            }
                        }
                }

            val expectedTotal = (1L..100L).sumOf { it * 4_096L }
            assertEquals(expectedTotal, parallelResult.storageSummary.totalBytes)
            assertEquals(100, parallelResult.storageSummary.photosCount)
            assertTrue(maxObservedConcurrency.get() in 2..6)
            assertTrue("Parallel ($parallelMs ms) < sequential ($sequentialMs ms)", parallelMs < sequentialMs)
            val sortedLargest =
                ThreadGalleryStorageHelpers.sortMediaItems(parallelResult.media, ThreadGallerySortOrder.LARGEST_FIRST)
            assertEquals(100L, sortedLargest.first().part.partId)
            assertEquals(1L, sortedLargest.last().part.partId)
        }

    private fun buildSyntheticMediaGalleryContent(count: Int): ThreadGalleryContent =
        ThreadGalleryContent(
            media =
                (1..count).map { idx ->
                    val part = ThreadMmsPart(idx.toLong(), Uri.parse("content://mms/part/$idx"), "image/jpeg", "p$idx.jpg")
                    ThreadGalleryMediaItem("mms:$idx", part, 1_700_000_000_000L + idx, isVideo = false)
                },
        )

    @Test
    fun openThreadGallery_cancelsInFlightEnrichmentOnCloseAndRebindAndDoesNotCacheTransientNull() =
        runBlocking {
            val records = buildSyntheticMmsRecords(count = 5)
            val gate = CompletableDeferred<Unit>()
            var shouldReturnNull = true
            val calls = AtomicInteger(0)
            val vm =
                createTestViewModel(
                    records = records,
                    mmsPartSizeResolver = { part ->
                        calls.incrementAndGet()
                        gate.await()
                        if (shouldReturnNull) null else part.partId * 2_048L
                    },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()
            assertTrue(vm.uiState.value.isThreadGalleryEnrichingSizes)

            // Closing gallery cancels in-flight enrichment
            vm.closeThreadGallery()
            assertFalse(vm.uiState.value.isThreadGalleryOpen)
            assertFalse(vm.uiState.value.isThreadGalleryEnrichingSizes)

            // Reopen with transient null response -> must NOT permanently cache null
            gate.complete(Unit)
            vm.openThreadGallery()
            assertEquals(0L, vm.uiState.value.threadGalleryContent.storageSummary.totalBytes)

            // Reopen after transient failure clears -> resolves sizes cleanly
            shouldReturnNull = false
            vm.closeThreadGallery()
            vm.openThreadGallery()
            val expectedTotal = (1L..5L).sumOf { it * 2_048L }
            assertEquals(expectedTotal, vm.uiState.value.threadGalleryContent.storageSummary.totalBytes)

            // Re-binding another conversation cancels gallery state cleanly
            vm.bindConversation(senderAddress = "+919820199999", threadId = 99L)
            assertFalse(vm.uiState.value.isThreadGalleryOpen)
            assertFalse(vm.uiState.value.isThreadGalleryEnrichingSizes)
        }

    // -------------------------------------------------------------------------
    // Finding 3: Conversation reply picker prefers multi-photo picker when onAddAttachments != null
    // -------------------------------------------------------------------------

    @Test
    fun conversationMoveRuleScreen_prefersBuiltInMultiPhotoPickerOverSingleItemOverrideWhenOnAddAttachmentsWired() {
        val dispatchedBatches = mutableListOf<List<Uri>>()
        var singleItemOverrideClicks = 0
        var launchedContract: ActivityResultContract<*, *>? = null
        val pickedUris =
            listOf(
                Uri.parse("content://media/picker/photo_1.jpg"),
                Uri.parse("content://media/picker/photo_2.jpg"),
                Uri.parse("content://media/picker/photo_3.jpg"),
            )
        var nextPickerResult: List<Uri> = pickedUris

        val fakeRegistryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            launchedContract = contract
                            assertTrue(
                                "Expected PickMultipleVisualMedia contract",
                                contract is ActivityResultContracts.PickMultipleVisualMedia,
                            )
                            assertTrue(
                                "Expected PickVisualMediaRequest input",
                                input is PickVisualMediaRequest,
                            )
                            dispatchResult(requestCode, nextPickerResult)
                        }
                    }
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeRegistryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = minimalConversationState(),
                        onAttachVisualMediaClick = { singleItemOverrideClicks++ },
                        onAddAttachments = { uris -> dispatchedBatches += uris },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open attach picker menu and tap Photos & videos
        composeRule.onNodeWithTag("conversation_attach_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_attach_menu_media").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            "Single-item onAttachVisualMediaClick override must NOT shadow built-in multi-photo picker",
            0,
            singleItemOverrideClicks,
        )
        assertNotNull(launchedContract)
        assertEquals(listOf(pickedUris), dispatchedBatches)

        // Empty picker result must respect uris.isNotEmpty() guard
        nextPickerResult = emptyList()
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_attach_menu_media").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dispatchedBatches.size)
    }

    @Test
    fun conversationMoveRuleScreen_fallsBackToOnAttachVisualMediaClickWhenOnAddAttachmentsIsNull() {
        var fallbackClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = minimalConversationState(),
                    onAttachVisualMediaClick = { fallbackClicks++ },
                    onAddAttachments = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_attach_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_attach_menu_media").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, fallbackClicks)
    }

    // -------------------------------------------------------------------------
    // Finding 4: Off-main-thread gallery extraction, order-aware sorting & OTP gating
    // -------------------------------------------------------------------------

    @Test
    fun openThreadGallery_cachedPathExtractsOffMainThread() {
        val mainThreadName = Thread.currentThread().name
        val harness = GatedBackgroundDispatcherHarness()
        try {
            val vm =
                createTestViewModel(
                    records = buildSyntheticMmsRecords(count = 8),
                    mmsPartSizeResolver = { part -> part.partId * 512L },
                    ioDispatcher = harness.dispatcher,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            harness.gateEnabled = true
            vm.openThreadGallery()

            assertTrue(vm.uiState.value.isThreadGalleryOpen)
            assertTrue(vm.uiState.value.isThreadGalleryLoading)
            assertTrue(
                vm.uiState.value.threadGalleryContent.media
                    .isEmpty(),
            )
            assertTrue(harness.startedLatch.await(5, TimeUnit.SECONDS))
            assertEquals("gallery-io-worker", harness.observedThreadName.get())
            assertNotEquals(mainThreadName, harness.observedThreadName.get())

            harness.releaseLatch.countDown()
            waitUntilMain { !vm.uiState.value.isThreadGalleryLoading }
            assertEquals(8, vm.uiState.value.threadGalleryContent.media.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun openThreadGallery_uncachedPathExtractsOffMainThreadAndCancelsOnThreadSwitch() {
        val harness = GatedBackgroundDispatcherHarness()
        val resolverCalls = AtomicInteger(0)
        try {
            val vm =
                createTestViewModel(
                    records = buildSyntheticMmsRecords(count = 8),
                    hasMoreOlder = true,
                    mmsPartSizeResolver = { part ->
                        resolverCalls.incrementAndGet()
                        part.partId * 1_024L
                    },
                    ioDispatcher = harness.dispatcher,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            harness.gateEnabled = true
            vm.openThreadGallery()

            assertTrue(vm.uiState.value.isThreadGalleryOpen)
            assertTrue(vm.uiState.value.isThreadGalleryLoading)
            assertTrue(harness.startedLatch.await(5, TimeUnit.SECONDS))
            assertEquals("gallery-io-worker", harness.observedThreadName.get())

            harness.gateEnabled = false
            vm.bindConversation(senderAddress = "+919820199999", threadId = 99L)
            harness.releaseLatch.countDown()
            ShadowLooper.idleMainLooper()
            assertFalse(vm.uiState.value.isThreadGalleryOpen)
            assertFalse(vm.uiState.value.isThreadGalleryLoading)
            assertEquals(0, resolverCalls.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun extractFromRecords_handlesAscendingDescendingUnsortedIdenticallyAndGatesOtpScans() {
        val ascending = buildOrderingAndOtpFixtureRecords()
        val descending = ascending.asReversed()
        val unsorted = listOf(ascending[2], ascending[0], ascending[3], ascending[1])

        val otpInvocations = AtomicInteger(0)
        val otpExtractor = DeterministicOtpExtractor()
        val fromAscending =
            ThreadGalleryExtractor.extractFromRecordsWithOtpDetector(
                records = ascending,
                isOtpBody = { body ->
                    otpInvocations.incrementAndGet()
                    otpExtractor.extract(body) != null
                },
            )
        assertEquals(2, otpInvocations.get())

        val fromDescending = ThreadGalleryExtractor.extractFromRecords(descending, false, false)
        val fromUnsorted = ThreadGalleryExtractor.extractFromRecords(unsorted, false, false)
        assertEquals(fromDescending, fromAscending)
        assertEquals(fromDescending, fromUnsorted)
        assertEquals(3, fromAscending.links.size)
        assertFalse(fromAscending.links[0].isOtpMessage)
        assertEquals("https://docs.example.com/guide", fromAscending.links[0].rawUrl)
        assertTrue(fromAscending.links[1].isOtpMessage)
        assertTrue(fromAscending.links[2].isOtpMessage)

        val urlOnly =
            ConversationLinkDetector.detectUrlLinks(
                "Contact test@example.com or +91 98201 44120 or visit https://example.org",
            )
        assertEquals(1, urlOnly.size)
        assertEquals(DetectedLinkKind.URL, urlOnly.first().kind)
        assertEquals("https://example.org", urlOnly.first().rawText)
    }

    @Test
    fun sortMediaAndFileItems_returnsInputInstanceWhenAlreadyNewestFirstAndSortsUnsorted() {
        val part1 = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "1.jpg")
        val part2 = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "image/jpeg", "2.jpg")
        val part3 = ThreadMmsPart(3L, Uri.parse("content://mms/part/3"), "application/pdf", "3.pdf")
        val part4 = ThreadMmsPart(4L, Uri.parse("content://mms/part/4"), "application/pdf", "4.pdf")

        val sortedMedia =
            listOf(
                ThreadGalleryMediaItem("mms:2", part2, 2_000L, isVideo = false, sizeBytes = 100L),
                ThreadGalleryMediaItem("mms:1", part1, 1_000L, isVideo = false, sizeBytes = 500L),
            )
        assertSame(sortedMedia, ThreadGalleryStorageHelpers.sortMediaItems(sortedMedia, ThreadGallerySortOrder.NEWEST_FIRST))
        assertEquals(
            listOf(2_000L, 1_000L),
            ThreadGalleryStorageHelpers
                .sortMediaItems(sortedMedia.asReversed(), ThreadGallerySortOrder.NEWEST_FIRST)
                .map { it.timestampEpochMs },
        )

        val sortedFiles =
            listOf(
                ThreadGalleryFileItem("mms:4", part4, 4_000L, "4.pdf", "PDF", sizeBytes = 100L),
                ThreadGalleryFileItem("mms:3", part3, 3_000L, "3.pdf", "PDF", sizeBytes = 500L),
            )
        assertSame(sortedFiles, ThreadGalleryStorageHelpers.sortFileItems(sortedFiles, ThreadGallerySortOrder.NEWEST_FIRST))
        assertEquals(
            listOf(4_000L, 3_000L),
            ThreadGalleryStorageHelpers
                .sortFileItems(sortedFiles.asReversed(), ThreadGallerySortOrder.NEWEST_FIRST)
                .map { it.timestampEpochMs },
        )
    }

    @Test
    fun extractFromRecords_500MessageBenchmark_skipsRedundantSortAndOtpScans() {
        val records = build500MessageBenchmarkRecords()
        ThreadGalleryExtractor.extractFromRecords(records, isSavedContact = false, hasPhishingBanner = false)

        val (baselineLinkCount, baselineMs) = runBaseline500MessageExtraction(records)
        var optimizedLinkCount = 0
        val optimizedMs =
            measureTimeMillis {
                repeat(10) {
                    optimizedLinkCount =
                        ThreadGalleryExtractor
                            .extractFromRecords(records, isSavedContact = false, hasPhishingBanner = false)
                            .links.size
                }
            }

        assertEquals(20, baselineLinkCount)
        assertEquals(baselineLinkCount, optimizedLinkCount)
        println(
            "ThreadGalleryExtractor 500-message benchmark (10 runs): baseline=${baselineMs}ms, optimized=${optimizedMs}ms",
        )
        assertTrue(
            "Optimized 500-message extraction ($optimizedMs ms) should be faster than baseline ($baselineMs ms)",
            optimizedMs <= baselineMs,
        )
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun minimalConversationState(): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820144120"),
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            isSmsRoleHeld = true,
        )

    private fun buildSyntheticMmsRecords(count: Int): List<ThreadSmsRecord> =
        (1..count).map { idx ->
            val part =
                ThreadMmsPart(
                    partId = idx.toLong(),
                    partUri = Uri.parse("content://mms/part/$idx"),
                    contentType = "image/jpeg",
                    filename = "photo_$idx.jpg",
                )
            ThreadSmsRecord(
                providerId = idx.toLong(),
                threadId = 7L,
                address = "+919820144120",
                body = "Caption $idx",
                timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
                isMms = true,
                mmsParts = listOf(part),
            )
        }

    private fun createTestViewModel(
        records: List<ThreadSmsRecord>,
        mmsPartSizeResolver: suspend (ThreadMmsPart) -> Long?,
        mmsPartDeleter: (suspend (Uri) -> Int)? = null,
        hasMoreOlder: Boolean = false,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()

                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = records

                override suspend fun loadMessagesPageForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                    beforeTimestampEpochMs: Long?,
                    pageSize: Int,
                    beforeCursor: ThreadMessageCursor?,
                ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = hasMoreOlder)

                override suspend fun resolveThreadId(address: String): Long = 7L

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0
            }
        return LiveConversationViewModel(
            telephonyThreadRepository = repo,
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                    override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
                },
            ioDispatcher = ioDispatcher,
            draftSaveDebounceMs = 0L,
            mmsPartSizeResolver = mmsPartSizeResolver,
            mmsPartDeleter = mmsPartDeleter,
        )
    }

    private fun createPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(32, 112, 214))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}

private class GatedBackgroundDispatcherHarness {
    private val workerExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "gallery-io-worker") }
    private val workerDispatcher = workerExecutor.asCoroutineDispatcher()
    val startedLatch = CountDownLatch(1)
    val releaseLatch = CountDownLatch(1)
    val observedThreadName = AtomicReference<String?>(null)

    @Volatile
    var gateEnabled: Boolean = false

    val dispatcher: CoroutineDispatcher =
        object : CoroutineDispatcher() {
            override fun dispatch(
                context: CoroutineContext,
                block: Runnable,
            ) {
                if (!gateEnabled) {
                    block.run()
                    return
                }
                workerDispatcher.dispatch(context) {
                    observedThreadName.set(Thread.currentThread().name)
                    startedLatch.countDown()
                    releaseLatch.await(5, TimeUnit.SECONDS)
                    block.run()
                }
            }
        }

    fun close() {
        releaseLatch.countDown()
        workerDispatcher.close()
        workerExecutor.shutdownNow()
    }
}

private fun waitUntilMain(
    timeoutMs: Long = 5_000L,
    predicate: () -> Boolean,
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate() && System.currentTimeMillis() < deadline) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(10L)
    }
    ShadowLooper.idleMainLooper()
    assertTrue("Timed out waiting for condition", predicate())
}

private fun buildOrderingAndOtpFixtureRecords(): List<ThreadSmsRecord> =
    listOf(
        smsRecord(1L, "Plain message with email test@example.com and phone +91 98201 44120", 1_700_000_001_000L),
        smsRecord(
            2L,
            "Your OTP is 482910. Verify at https://bank.example.com/verify or https://help.example.com",
            1_700_000_002_000L,
        ),
        smsRecord(3L, "Your OTP is 918273 for login (no link here)", 1_700_000_003_000L),
        smsRecord(4L, "Check docs at https://docs.example.com/guide", 1_700_000_004_000L),
    )

private fun build500MessageBenchmarkRecords(): List<ThreadSmsRecord> =
    (1..500).map { idx ->
        val body =
            if (idx % 25 == 0) {
                "Your OTP is ${100000 + idx}. Visit https://example.com/item/$idx for details."
            } else {
                "Regular chat message #$idx with number 9820144120 and email user$idx@example.com"
            }
        smsRecord(idx.toLong(), body, 1_700_000_000_000L + idx * 1_000L)
    }

private fun smsRecord(
    providerId: Long,
    body: String,
    timestampEpochMs: Long,
): ThreadSmsRecord =
    ThreadSmsRecord(
        providerId = providerId,
        threadId = 7L,
        address = "+919820144120",
        body = body,
        timestampEpochMs = timestampEpochMs,
        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
        subId = 1,
        isRead = true,
    )

private fun runBaseline500MessageExtraction(records: List<ThreadSmsRecord>): Pair<Int, Long> {
    val otpExtractor = DeterministicOtpExtractor()
    var linkCount = 0
    val elapsedMs =
        measureTimeMillis {
            repeat(10) {
                val sorted =
                    records.sortedWith(
                        compareByDescending<ThreadSmsRecord> { it.timestampEpochMs }
                            .thenByDescending { it.providerId },
                    )
                var count = 0
                for (record in sorted) {
                    val isOtp = otpExtractor.extract(record.body) != null
                    for (span in ConversationLinkDetector.detectLinks(record.body)) {
                        if (span.kind == DetectedLinkKind.URL) {
                            ConversationLinkDetector.assessUrlSafety(
                                url = span.normalizedTarget,
                                isSavedContact = false,
                                isOtpMessage = isOtp,
                                hasPhishingBanner = false,
                            )
                            count++
                        }
                    }
                }
                linkCount = count
            }
        }
    return linkCount to elapsedMs
}
