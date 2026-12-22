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
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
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
                ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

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
            ioDispatcher = Dispatchers.Unconfined,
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
