package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
@Suppress("LargeClass", "TooManyFunctions", "LongMethod")
class PrivateVaultThreadGalleryTest {
    private val tempFolder = TemporaryFolder()
    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(composeRule)

    @Test
    fun extractor_extractsMediaFilesAndLinksInNewestFirstOrder_andExcludesSmil() {
        val olderMsg =
            sampleConversationItem(
                id = 10L,
                timestampMillis = 1_700_000_000_000L,
                body = "Check https://older.example.com/report.html and email support@example.com or Rs.500.00/month.",
                attachments =
                    listOf(
                        sampleAttachment("old_photo.jpg", "image/jpeg", 2048L, "vault/old.tink", "sha-old"),
                        sampleAttachment("layout.smil", "application/smil", 120L, null, null),
                        sampleAttachment("contract_v1.pdf", "application/pdf", 12_000L, "vault/c1.tink", "sha-c1"),
                    ),
            )
        val newerMsg =
            sampleConversationItem(
                id = 20L,
                timestampMillis = 1_700_000_090_000L,
                subject = "Docs at www.newer.example.org/docs",
                body = "Also see bit.ly/vault123! Duplicate: https://www.newer.example.org/docs",
                attachments =
                    listOf(
                        sampleAttachment("new_photo.png", "image/png", 4096L, "vault/new.tink", "sha-new"),
                        sampleAttachment("invoice_q4.pdf", "application/pdf", 24_000L, "vault/inv.tink", "sha-inv"),
                    ),
            )

        val content = PrivateVaultThreadGalleryExtractor.extract(listOf(olderMsg, newerMsg))

        assertEquals(listOf(20L, 10L), content.media.map { it.messageMetaId })
        assertEquals(listOf("new_photo.png", "old_photo.jpg"), content.media.map { it.displayName })

        assertEquals(listOf(20L, 10L), content.files.map { it.messageMetaId })
        assertEquals(listOf("invoice_q4.pdf", "contract_v1.pdf"), content.files.map { it.displayName })

        assertEquals(
            listOf(
                "www.newer.example.org/docs",
                "bit.ly/vault123",
                "https://older.example.com/report.html",
            ),
            content.links.map { it.displayUrl },
        )
        assertEquals(listOf(20L, 20L, 10L), content.links.map { it.messageMetaId })
    }

    @Test
    fun filterHelpers_filterMediaFilesAndLinksByFilenameCaptionAndUrl() {
        val msg1 =
            sampleConversationItem(
                id = 1L,
                timestampMillis = 1_700_000_010_000L,
                body = "Passport scan https://portal.example.org/travel",
                attachments =
                    listOf(
                        sampleAttachment("passport_front.jpg", "image/jpeg", 2048L, "vault/p1.tink", "sha-1"),
                        sampleAttachment("tax_return_2025.pdf", "application/pdf", 8192L, "vault/f1.tink", "sha-f1"),
                    ),
            )
        val msg2 =
            sampleConversationItem(
                id = 2L,
                timestampMillis = 1_700_000_020_000L,
                body = "Receipt https://receipts.bank.test/inv/42",
                attachments =
                    listOf(
                        sampleAttachment("dinner.png", "image/png", 1024L, "vault/p2.tink", "sha-2"),
                        sampleAttachment("notes.txt", "text/plain", 512L, "vault/f2.tink", "sha-f2"),
                    ),
            )

        val content = PrivateVaultThreadGalleryExtractor.extract(listOf(msg1, msg2))

        assertEquals(
            listOf("passport_front.jpg"),
            PrivateVaultThreadGalleryFilterHelpers.filterMedia(content.media, "PASSPORT").map { it.displayName },
        )
        assertEquals(
            listOf("tax_return_2025.pdf"),
            PrivateVaultThreadGalleryFilterHelpers.filterFiles(content.files, "tax_return").map { it.displayName },
        )
        assertEquals(
            listOf("https://receipts.bank.test/inv/42"),
            PrivateVaultThreadGalleryFilterHelpers.filterLinks(content.links, "bank.test").map { it.displayUrl },
        )
    }

    @Test
    fun galleryThumbnailCache_enforcesBudget_negativeCaches_limitsConcurrency_andRecyclesOnClear() =
        runBlocking {
            val cache =
                PrivateVaultGalleryThumbnailCache(
                    maxSizeKiB = 40,
                    maxConcurrentDecodes = 2,
                    decodeDispatcher = Dispatchers.IO,
                    entrySizeKiBEstimator = { entry ->
                        val bmp = entry.decoded?.imageBitmap ?: return@PrivateVaultGalleryThumbnailCache 1
                        bmp.width
                    },
                )

            val bitmaps = mutableListOf<Bitmap>()
            val activeDecodes = AtomicInteger(0)
            val maxConcurrentObserved = AtomicInteger(0)

            val jobs =
                (1..5).map { idx ->
                    async(Dispatchers.Default) {
                        cache.getOrLoad(
                            metadata = sampleEncryptedMeta("vault/img_$idx.tink", "sha-$idx"),
                            decode = { _, _ ->
                                val now = activeDecodes.incrementAndGet()
                                maxConcurrentObserved.accumulateAndGet(now, ::maxOf)
                                delay(25L)
                                activeDecodes.decrementAndGet()
                                val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
                                synchronized(bitmaps) { bitmaps.add(bmp) }
                                DecodedVaultBitmap(bmp)
                            },
                        )
                    }
                }
            val loaded = jobs.awaitAll()
            assertTrue("All 5 decodes should succeed", loaded.all { it != null })
            assertTrue("Cache must stay within 40 KiB budget", cache.sizeKiB <= 40)
            assertTrue("Concurrent decodes must not exceed 2", maxConcurrentObserved.get() <= 2)

            // Negative-cache corrupt attachment
            val corruptMeta = sampleEncryptedMeta("vault/corrupt.tink", "sha-corrupt")
            val corruptDecodeCalls = AtomicInteger(0)
            assertNull(
                cache.getOrLoad(corruptMeta) { _, _ ->
                    corruptDecodeCalls.incrementAndGet()
                    null
                },
            )
            assertNull(
                cache.getOrLoad(corruptMeta) { _, _ ->
                    corruptDecodeCalls.incrementAndGet()
                    null
                },
            )
            assertEquals("Corrupt file should be negative-cached", 1, corruptDecodeCalls.get())

            // Late decode after clearAndRecycle must be immediately recycled
            val gate = CompletableDeferred<Unit>()
            lateinit var lateBitmap: Bitmap
            val lateJob =
                async(Dispatchers.Default) {
                    cache.getOrLoad(sampleEncryptedMeta("vault/late.tink", "sha-late")) { _, _ ->
                        gate.await()
                        lateBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                        DecodedVaultBitmap(lateBitmap)
                    }
                }
            delay(20L)
            cache.clearAndRecycle()
            gate.complete(Unit)
            assertNull("Late decode completing after clear must return null", lateJob.await())

            assertEquals(0, cache.sizeKiB)
            assertEquals(0, cache.trackedBitmapCount)
            assertTrue("All cached bitmaps must be recycled on clearAndRecycle", bitmaps.all { it.isRecycled })
            assertTrue("Late in-flight bitmap must be recycled immediately", lateBitmap.isRecycled)
        }

    @Test
    fun galleryThumbnailCache_boundsStrongTrackingToLruEntries_handlesOversizedBitmaps_andRecyclesLiveWeakBitmapsOnClear() =
        runBlocking {
            val cache =
                PrivateVaultGalleryThumbnailCache(
                    maxSizeKiB = 40,
                    maxConcurrentDecodes = 1,
                    decodeDispatcher = Dispatchers.Unconfined,
                    entrySizeKiBEstimator = { entry ->
                        val bmp = entry.decoded?.imageBitmap ?: return@PrivateVaultGalleryThumbnailCache 1
                        bmp.width
                    },
                )

            val sessionBitmaps = mutableListOf<Bitmap>()
            // Decode 12 distinct 10 KiB thumbnails into a 40 KiB cache (max 4 entries).
            for (idx in 1..12) {
                val loaded =
                    cache.getOrLoad(sampleEncryptedMeta("vault/scroll_$idx.tink", "sha-scroll-$idx")) { _, _ ->
                        val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
                        sessionBitmaps.add(bmp)
                        DecodedVaultBitmap(bmp)
                    }
                assertNotNull("Thumbnail $idx should decode", loaded)
            }

            assertTrue("Cache size must stay within 40 KiB budget", cache.sizeKiB <= 40)
            assertTrue(
                "Strong trackedBitmapCount must remain bounded to active LRU entries (was ${cache.trackedBitmapCount})",
                cache.trackedBitmapCount <= 4,
            )
            assertTrue(
                "LRU eviction must not recycle bitmaps while tiles may still be mounted",
                sessionBitmaps.none { it.isRecycled },
            )

            // Re-decoding previously evicted keys must not accumulate duplicate strong references.
            for (idx in 1..4) {
                val reloaded =
                    cache.getOrLoad(sampleEncryptedMeta("vault/scroll_$idx.tink", "sha-scroll-$idx")) { _, _ ->
                        val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
                        sessionBitmaps.add(bmp)
                        DecodedVaultBitmap(bmp)
                    }
                assertNotNull("Evicted thumbnail $idx should re-decode", reloaded)
            }
            assertTrue(
                "Re-decoding evicted keys must keep trackedBitmapCount bounded (was ${cache.trackedBitmapCount})",
                cache.trackedBitmapCount <= 4,
            )

            // Oversized entry (15 KiB > maxEntryKiB of 10 KiB) must return ImageBitmap without increasing strong count.
            val countBeforeOversized = cache.trackedBitmapCount
            val sizeBeforeOversized = cache.sizeKiB
            lateinit var oversizedBitmap: Bitmap
            val oversizedImage =
                cache.getOrLoad(sampleEncryptedMeta("vault/oversized.tink", "sha-oversized")) { _, _ ->
                    oversizedBitmap = Bitmap.createBitmap(15, 15, Bitmap.Config.ARGB_8888)
                    DecodedVaultBitmap(oversizedBitmap)
                }
            assertNotNull("Oversized thumbnail should still be returned to caller", oversizedImage)
            assertEquals(
                "Oversized bitmap must not increase strongly tracked cache entries",
                countBeforeOversized,
                cache.trackedBitmapCount,
            )
            assertEquals("Oversized bitmap must not be inserted into LruCache", sizeBeforeOversized, cache.sizeKiB)
            assertFalse("Oversized bitmap should remain live before clearAndRecycle", oversizedBitmap.isRecycled)

            // Vault lock / disposal must clear LRU and recycle every still-live session bitmap via weak registry.
            cache.clearAndRecycle()
            assertEquals(0, cache.sizeKiB)
            assertEquals(0, cache.trackedBitmapCount)
            assertTrue("All still-live session bitmaps must be recycled on clear", sessionBitmaps.all { it.isRecycled })
            assertTrue("Live oversized session bitmap must be recycled on clear", oversizedBitmap.isRecycled)
        }

    @Test
    fun extractor_fastPathSkipsLinkFreeMessages_preservesExactOutput_andHandlesLongThreadQuickly() {
        assertTrue(
            "Plain text without '.' or '://' should short-circuit to empty",
            PrivateVaultThreadGalleryExtractor.extractUrlsOffline("Meeting at 5pm tomorrow bring snacks").isEmpty(),
        )
        assertTrue(
            "Whitespace-only text should return empty",
            PrivateVaultThreadGalleryExtractor.extractUrlsOffline("   \n\t  ").isEmpty(),
        )
        assertEquals(
            listOf("https://example.org/docs", "www.example.com/a", "bit.ly/abc"),
            PrivateVaultThreadGalleryExtractor
                .extractUrlsOffline("See https://example.org/docs, www.example.com/a and bit.ly/abc!")
                .map { it.displayUrl },
        )

        val messages =
            (1..1_000).map { idx ->
                val hasLink = idx % 20 == 0
                val hasPhoto = idx % 50 == 0
                val hasFile = idx % 100 == 0
                sampleConversationItem(
                    id = idx.toLong(),
                    timestampMillis = 1_700_000_000_000L + idx * 1_000L,
                    body =
                        if (hasLink) {
                            "Check   report\n\thttps://vault.example.test/doc/$idx   for details"
                        } else {
                            "Encrypted chat message number $idx without any links or punctuation"
                        },
                    attachments =
                        buildList {
                            if (hasPhoto) {
                                add(
                                    sampleAttachment(
                                        "photo_$idx.jpg",
                                        "image/jpeg",
                                        2048L,
                                        "vault/p_$idx.tink",
                                        "sha-p-$idx",
                                    ),
                                )
                            }
                            if (hasFile) {
                                add(
                                    sampleAttachment(
                                        "file_$idx.pdf",
                                        "application/pdf",
                                        4096L,
                                        "vault/f_$idx.tink",
                                        "sha-f-$idx",
                                    ),
                                )
                            }
                        },
                )
            }

        val startNanos = System.nanoTime()
        val content = PrivateVaultThreadGalleryExtractor.extract(messages)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(20, content.media.size)
        assertEquals(10, content.files.size)
        assertEquals(50, content.links.size)
        assertEquals(1000L, content.links.first().messageMetaId)
        assertEquals(20L, content.links.last().messageMetaId)
        assertEquals(
            "Check report https://vault.example.test/doc/1000 for details",
            content.links.first().messageSnippet,
        )
        assertTrue("1,000-message extraction should complete quickly (took ${elapsedMs}ms)", elapsedMs < 5_000L)
    }

    @Test
    fun galleryDialog_extractsOnInjectedDispatcher_avoidsEmptyFlash_andRetainsContentDuringUpdates() {
        val pendingTasks = ArrayDeque<Runnable>()
        val dispatchCount = AtomicInteger(0)
        val manualDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    dispatchCount.incrementAndGet()
                    synchronized(pendingTasks) {
                        pendingTasks.addLast(block)
                    }
                }
            }

        fun drainManualDispatcher() {
            while (true) {
                val next =
                    synchronized(pendingTasks) {
                        if (pendingTasks.isEmpty()) null else pendingTasks.removeFirst()
                    } ?: break
                next.run()
            }
        }

        val initialMessage =
            sampleConversationItem(
                id = 1L,
                timestampMillis = 1_700_000_001_000L,
                body = "First link https://one.vault.test/a",
                attachments =
                    listOf(
                        sampleAttachment("photo_1.png", "image/png", 1024L, null, null),
                        sampleAttachment("doc_1.pdf", "application/pdf", 2048L, "vault/d1.tink", "sha-d1"),
                    ),
            )
        var messagesState by mutableStateOf(listOf(initialMessage))

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:bg-extract",
                    threadTitle = "Alice",
                    messages = messagesState,
                    isVaultUnlocked = true,
                    onDismiss = {},
                    onShowInChat = {},
                    onUserInteraction = {},
                    extractionDispatcher = manualDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        // Initial extraction is queued on manualDispatcher: loading state is shown, empty state does not flash.
        assertTrue("Extraction must be dispatched to extractionDispatcher", dispatchCount.get() >= 1)
        composeRule.onNodeWithTag("vault_gallery_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_gallery_empty_media").assertDoesNotExist()

        // Complete initial extraction.
        drainManualDispatcher()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_gallery_loading").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_gallery_tab_media").assertTextContains("Media (1)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_files").assertTextContains("Files (1)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_links").assertTextContains("Links (1)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_media_item_0").assertIsDisplayed()

        // Update messages: prior content stays visible while re-extraction is in flight.
        val secondMessage =
            sampleConversationItem(
                id = 2L,
                timestampMillis = 1_700_000_002_000L,
                body = "Second link https://two.vault.test/b",
                attachments =
                    listOf(
                        sampleAttachment("doc_2.pdf", "application/pdf", 4096L, "vault/d2.tink", "sha-d2"),
                    ),
            )
        messagesState = listOf(initialMessage, secondMessage)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_gallery_loading").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_gallery_empty_media").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_gallery_media_item_0").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_gallery_tab_links").assertTextContains("Links (1)", substring = true)

        // Complete re-extraction and verify updated counts.
        drainManualDispatcher()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_gallery_tab_media").assertTextContains("Media (1)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_files").assertTextContains("Files (2)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_links").assertTextContains("Links (2)", substring = true)
    }

    @Test
    fun topBarGalleryButton_hiddenWhenEmpty_and48dpAccessibleWhenMessagesExist() {
        var messagesState by mutableStateOf<List<PrivateVaultConversationItem>>(emptyList())
        var interactionCount = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThreadSummary(),
                    messages = messagesState,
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
                    onUserInteraction = { interactionCount += 1 },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_gallery_btn").assertDoesNotExist()

        messagesState =
            listOf(
                sampleConversationItem(
                    id = 101L,
                    timestampMillis = 1_700_000_000_000L,
                    body = "Hello vault",
                ),
            )
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_thread_gallery_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_gallery_dialog").assertIsDisplayed()
        assertTrue("Opening gallery must reset vault inactivity timer", interactionCount > 0)
    }

    @Test
    fun mediaTab_decryptsRealTinkImageInMemory_showsCorruptFallback_andOpensThreadWideLightbox() {
        val baseDir = tempFolder.newFolder("vault_gallery_tink")
        val crypto = TinkStreamingAttachmentCrypto(baseDir, EphemeralAesGcmKeyWrapper())

        val validMeta1 = encryptSamplePng(crypto, stem = "gallery_photo_1", width = 128, height = 96, color = Color.BLUE)
        val validMeta2 = encryptSamplePng(crypto, stem = "gallery_photo_2", width = 96, height = 128, color = Color.GREEN)
        val corruptMeta = sampleEncryptedMeta("vault_attachments/missing_corrupt.tink", "deadbeef")

        val messages =
            listOf(
                sampleConversationItem(
                    id = 1L,
                    timestampMillis = 1_700_000_001_000L,
                    body = "First photo",
                    attachments = listOf(sampleAttachment("first.png", "image/png", 1024L, validMeta1)),
                ),
                sampleConversationItem(
                    id = 2L,
                    timestampMillis = 1_700_000_002_000L,
                    body = "Corrupt photo",
                    attachments = listOf(sampleAttachment("broken.png", "image/png", 512L, corruptMeta)),
                ),
                sampleConversationItem(
                    id = 3L,
                    timestampMillis = 1_700_000_003_000L,
                    body = "Latest photo",
                    attachments = listOf(sampleAttachment("latest.png", "image/png", 2048L, validMeta2)),
                ),
            )

        val filesBefore =
            baseDir
                .walkTopDown()
                .filter { it.isFile }
                .map { it.absolutePath }
                .toSet()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThreadSummary(),
                    messages = messages,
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
                    onDecodeVaultImage = { metadata, maxDim ->
                        decodeEncryptedVaultImage(
                            attachmentCrypto = crypto,
                            metadata = metadata,
                            maxDimensionPx = maxDim,
                        )
                    },
                )
            }
        }

        composeRule.onNodeWithTag("vault_thread_gallery_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_gallery_media_image_0", useUnmergedTree = true).assertIsDisplayed()
                composeRule.onNodeWithTag("vault_gallery_media_fallback_1", useUnmergedTree = true).assertIsDisplayed()
                composeRule.onNodeWithTag("vault_gallery_media_image_2", useUnmergedTree = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Confirm zero plaintext files were written to disk
        val filesAfter =
            baseDir
                .walkTopDown()
                .filter { it.isFile }
                .map { it.absolutePath }
                .toSet()
        assertEquals("Zero plaintext files may be written to disk", filesBefore, filesAfter)

        // Confirm no Save / Share export actions exist in gallery
        assertEquals(0, composeRule.onAllNodesWithText("Save", ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Share", ignoreCase = true).fetchSemanticsNodes().size)

        // Tap 3rd tile (index 2 = oldest photo) -> opens PrivateVaultPhotoLightboxDialog with full thread photo list (3 photos) at page 3 / 3
        composeRule.onNodeWithTag("vault_gallery_media_item_2").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("3 / 3")
    }

    @Test
    fun filesAndLinksTabs_filterByQuery_showEmptyStates_andJumpToMessageInChat() {
        // Build 25 messages so the earliest message (id = 1L) is off-screen initially in reverseLayout LazyColumn.
        val messages =
            buildList {
                add(
                    sampleConversationItem(
                        id = 1L,
                        timestampMillis = 1_700_000_001_000L,
                        body = "Archive doc link https://archive.vault.test/old-file",
                        attachments =
                            listOf(
                                sampleAttachment("old_statement.pdf", "application/pdf", 16_384L, "vault/old.tink", "sha-old"),
                            ),
                    ),
                )
                for (i in 2..24) {
                    add(
                        sampleConversationItem(
                            id = i.toLong(),
                            timestampMillis = 1_700_000_000_000L + i * 1_000L,
                            body = "Filler encrypted message #$i with enough text to occupy vertical height in the timeline.",
                        ),
                    )
                }
                add(
                    sampleConversationItem(
                        id = 25L,
                        timestampMillis = 1_700_000_025_000L,
                        body = "Newest link https://recent.vault.test/latest",
                        attachments =
                            listOf(
                                sampleAttachment("recent_budget.csv", "text/csv", 2048L, "vault/rec.tink", "sha-rec"),
                            ),
                    ),
                )
            }

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThreadSummary(),
                    messages = messages,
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
                )
            }
        }
        composeRule.waitForIdle()

        // Open gallery -> Media tab is empty
        composeRule.onNodeWithTag("vault_thread_gallery_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_empty_media").assertIsDisplayed()

        // Switch to Files tab -> newest-first ordering
        composeRule.onNodeWithTag("vault_gallery_tab_files").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("vault_gallery_file_item_0")
            .assert(hasAnyDescendant(hasText("recent_budget.csv", substring = true)))
        composeRule
            .onNodeWithTag("vault_gallery_file_item_1")
            .assert(hasAnyDescendant(hasText("old_statement.pdf", substring = true)))

        // Filter to non-matching query -> filtered empty state -> clear search
        composeRule.onNodeWithTag("vault_gallery_search_toggle_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_search_field").performTextInput("does-not-exist")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_filter_count").assertTextContains("0 of 2", substring = true)
        composeRule
            .onNodeWithTag("vault_gallery_filtered_empty")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("No matching items")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("vault_gallery_clear_search_btn")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule.onNodeWithTag("vault_gallery_clear_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_file_item_0").assertIsDisplayed()

        // Switch to Links tab, filter for "archive", and tap "Show in chat" to jump to message 1L
        composeRule.onNodeWithTag("vault_gallery_tab_links").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_search_field").performTextInput("archive")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_filter_count").assertTextContains("1 of 2", substring = true)
        composeRule
            .onNodeWithTag("vault_gallery_link_item_0")
            .assert(hasAnyDescendant(hasText("archive.vault.test", substring = true)))

        composeRule.onNodeWithTag("vault_gallery_link_show_in_chat_0").performClick()
        composeRule.waitForIdle()

        // Gallery dismissed and conversation scrolled to message 1L
        composeRule.onNodeWithTag("vault_thread_gallery_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_msg_1").assertIsDisplayed()
    }

    @Test
    fun vaultLock_immediatelyDismissesGallery_clearsSearchState_andRecyclesCachedBitmaps() {
        var isUnlocked by mutableStateOf(true)
        var dismissedCount = 0
        val cache = PrivateVaultGalleryThumbnailCache(maxSizeKiB = 256)
        lateinit var decodedBitmap: Bitmap

        val messages =
            listOf(
                sampleConversationItem(
                    id = 50L,
                    timestampMillis = 1_700_000_050_000L,
                    body = "Secret photo",
                    attachments =
                        listOf(
                            sampleAttachment("secret.png", "image/png", 1024L, "vault/secret.tink", "sha-secret"),
                        ),
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:50",
                    threadTitle = "Alice",
                    messages = messages,
                    isVaultUnlocked = isUnlocked,
                    onDismiss = { dismissedCount += 1 },
                    onShowInChat = {},
                    onUserInteraction = {},
                    onDecodeVaultImage = { _, _ ->
                        decodedBitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
                        DecodedVaultBitmap(decodedBitmap)
                    },
                    thumbnailCache = cache,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_gallery_media_image_0").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertFalse("Bitmap should be live while gallery is open", decodedBitmap.isRecycled)

        // Expand search and enter text
        composeRule.onNodeWithTag("vault_gallery_search_toggle_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_search_field").performTextInput("secret")
        composeRule.waitForIdle()

        // Lock the vault
        isUnlocked = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_gallery_dialog").assertDoesNotExist()
        assertTrue("Vault lock must trigger dismissal", dismissedCount >= 1)
        assertTrue("Vault lock must recycle all cached gallery bitmaps", decodedBitmap.isRecycled)
        assertEquals(0, cache.sizeKiB)
        assertEquals(0, cache.trackedBitmapCount)

        // Re-unlock: transient in-memory search state must be cleared
        isUnlocked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_search_field").assertDoesNotExist()
    }

    @Test
    fun fileAndLinkRows_provideItemSpecificShowInChatContentDescriptions_andSatisfyVoiceLabelInvariants() {
        val messages =
            listOf(
                sampleConversationItem(
                    id = 1L,
                    timestampMillis = 1_700_000_001_000L,
                    body = "Archive doc https://archive.vault.test/old-file",
                    attachments =
                        listOf(
                            sampleAttachment("old_statement.pdf", "application/pdf", 16_384L, "vault/old.tink", "sha-old"),
                        ),
                ),
                sampleConversationItem(
                    id = 2L,
                    timestampMillis = 1_700_000_002_000L,
                    body = "Latest link https://recent.vault.test/latest",
                    attachments =
                        listOf(
                            sampleAttachment("recent_budget.csv", "text/csv", 2048L, "vault/rec.tink", "sha-rec"),
                        ),
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:a11y-cd",
                    threadTitle = "Alice",
                    messages = messages,
                    isVaultUnlocked = true,
                    onDismiss = {},
                    onShowInChat = {},
                    onUserInteraction = {},
                    initialTab = PrivateVaultGalleryTab.FILES,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_gallery_file_show_in_chat_0")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Show in chat: recent_budget.csv")
        composeRule
            .onNodeWithTag("vault_gallery_file_show_in_chat_1")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Show in chat: old_statement.pdf")
        composeRule
            .onNodeWithTag("vault_thread_gallery_dialog")
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag("vault_gallery_tab_links").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_gallery_link_show_in_chat_0")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Show in chat: https://recent.vault.test/latest")
        composeRule
            .onNodeWithTag("vault_gallery_link_show_in_chat_1")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Show in chat: https://archive.vault.test/old-file")
        composeRule
            .onNodeWithTag("vault_thread_gallery_dialog")
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun emptyMediaState_mergesDescendantsIntoPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:a11y-empty",
                    threadTitle = "Alice",
                    messages = emptyList(),
                    isVaultUnlocked = true,
                    onDismiss = {},
                    onShowInChat = {},
                    onUserInteraction = {},
                    initialTab = PrivateVaultGalleryTab.MEDIA,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_gallery_empty_media")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("No encrypted photos yet", substring = true)
            .assertTextContains("Photos shared in this Private Vault thread", substring = true)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h480dp-xxhdpi", fontScale = 2.0f)
    fun filteredEmptyState_at200PercentFontScaleAnd320dp_scrollsToClearSearchButton() {
        val messages =
            listOf(
                sampleConversationItem(
                    id = 1L,
                    timestampMillis = 1_700_000_001_000L,
                    body = "Budget file",
                    attachments =
                        listOf(
                            sampleAttachment("recent_budget.csv", "text/csv", 2048L, "vault/rec.tink", "sha-rec"),
                        ),
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:a11y-filtered-scroll",
                    threadTitle = "Long Private Vault Conversation Title For Reflow",
                    messages = messages,
                    isVaultUnlocked = true,
                    onDismiss = {},
                    onShowInChat = {},
                    onUserInteraction = {},
                    initialTab = PrivateVaultGalleryTab.FILES,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_gallery_search_toggle_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_gallery_search_field").performTextInput("does-not-exist")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_gallery_filtered_empty")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("vault_gallery_clear_search_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_gallery_file_item_0").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi", fontScale = 2.0f)
    fun reflowAt200PercentFontScaleAnd320dp_preservesTabCounts_twoColumnGrid_andNonOverlappingFallbackText() {
        val messages =
            listOf(
                sampleConversationItem(
                    id = 1L,
                    timestampMillis = 1_700_000_001_000L,
                    body = "https://one.vault.test https://two.vault.test https://three.vault.test",
                    attachments =
                        listOf(
                            sampleAttachment("broken_photo_preview.png", "image/png", 512L, null, null),
                            sampleAttachment("second_broken.png", "image/png", 512L, null, null),
                            sampleAttachment("third_broken.png", "image/png", 512L, null, null),
                            sampleAttachment("doc_1.pdf", "application/pdf", 1024L, "vault/d1.tink", "sha-d1"),
                            sampleAttachment("doc_2.pdf", "application/pdf", 1024L, "vault/d2.tink", "sha-d2"),
                        ),
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultThreadGalleryDialog(
                    threadKey = "thread:a11y-reflow",
                    threadTitle = "Very Long Encrypted Thread Title For Reflow Check",
                    messages = messages,
                    isVaultUnlocked = true,
                    onDismiss = {},
                    onShowInChat = {},
                    onUserInteraction = {},
                    initialTab = PrivateVaultGalleryTab.MEDIA,
                )
            }
        }
        composeRule.waitForIdle()

        // Tab counts remain intact under PrimaryScrollableTabRow reflow
        composeRule.onNodeWithTag("vault_gallery_tab_media").assertTextContains("Media (3)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_files").assertTextContains("Files (2)", substring = true)
        composeRule.onNodeWithTag("vault_gallery_tab_links").assertTextContains("Links (3)", substring = true)

        // Media grid drops to 2 columns under reflow: items 0 & 1 on row 0, item 2 on row 1
        val tile0Bounds = composeRule.onNodeWithTag("vault_gallery_media_item_0").fetchSemanticsNode().boundsInRoot
        val tile1Bounds = composeRule.onNodeWithTag("vault_gallery_media_item_1").fetchSemanticsNode().boundsInRoot
        val tile2Bounds = composeRule.onNodeWithTag("vault_gallery_media_item_2").fetchSemanticsNode().boundsInRoot
        assertEquals("Items 0 and 1 should share row 0 in 2-column reflow grid", tile0Bounds.top, tile1Bounds.top, 2f)
        assertTrue(
            "Item 2 should wrap to row 1 in 2-column reflow grid (tile0.bottom=${tile0Bounds.bottom}, tile2.top=${tile2Bounds.top})",
            tile2Bounds.top >= tile0Bounds.bottom - 1f,
        )

        // Failed-tile fallback text does not overlap the 48dp Show in chat badge
        val fallbackBounds =
            composeRule
                .onNodeWithTag("vault_gallery_media_fallback_0", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val badgeBounds =
            composeRule
                .onNodeWithTag("vault_gallery_media_show_in_chat_0", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Fallback content (bottom=${fallbackBounds.bottom}) must stay above Show in chat badge (top=${badgeBounds.top})",
            fallbackBounds.bottom <= badgeBounds.top + 1f,
        )
    }

    private fun encryptSamplePng(
        crypto: TinkStreamingAttachmentCrypto,
        stem: String,
        width: Int,
        height: Int,
        color: Int,
    ): EncryptedAttachmentMetadata {
        val bitmap =
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(color)
            }
        val bytes =
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        bitmap.recycle()
        return crypto.encryptAndVerifyAttachment(
            plaintextSource = ByteArrayInputStream(bytes),
            associatedData = "vault:gallery:aad:$stem",
            attachmentFileStem = stem,
        )
    }

    private fun sampleThreadSummary(): PrivateVaultThreadSummary =
        PrivateVaultThreadSummary(
            threadKey = "thread:42",
            threadId = 42L,
            address = "+15551234567",
            normalizedAddress = "15551234567",
            displayTitle = "Alice",
        )

    private fun sampleConversationItem(
        id: Long,
        timestampMillis: Long,
        body: String,
        subject: String? = null,
        attachments: List<VaultAttachmentMetadata> = emptyList(),
    ): PrivateVaultConversationItem =
        PrivateVaultConversationItem(
            meta =
                MessageMetaRecord(
                    messageMetaId = id,
                    threadId = 42L,
                    address = "+15551234567",
                    protocol = if (attachments.isNotEmpty()) MessageProtocol.MMS else MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Alice",
                    previewSummary = body,
                    attachmentCount = attachments.size,
                    mmsPhotoCount = attachments.count { it.isImageAttachment },
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    isOutbound = false,
                ),
            bodyText = body,
            subject = subject,
            attachments = attachments,
            timestampMillis = timestampMillis,
        )

    private fun sampleAttachment(
        displayName: String,
        mimeType: String,
        byteSize: Long,
        relativePath: String?,
        sha256: String?,
    ): VaultAttachmentMetadata =
        VaultAttachmentMetadata(
            displayName = displayName,
            mimeType = mimeType,
            byteSize = byteSize,
            encryptedAttachment =
                if (relativePath != null && sha256 != null) {
                    sampleEncryptedMeta(relativePath, sha256, byteSize)
                } else {
                    null
                },
        )

    private fun sampleAttachment(
        displayName: String,
        mimeType: String,
        byteSize: Long,
        encryptedAttachment: EncryptedAttachmentMetadata,
    ): VaultAttachmentMetadata =
        VaultAttachmentMetadata(
            displayName = displayName,
            mimeType = mimeType,
            byteSize = byteSize,
            encryptedAttachment = encryptedAttachment,
        )

    private fun sampleEncryptedMeta(
        relativePath: String,
        sha256: String,
        byteSize: Long = 1024L,
    ): EncryptedAttachmentMetadata =
        EncryptedAttachmentMetadata(
            relativeFilePath = relativePath,
            plaintextSha256 = "plain-$sha256",
            ciphertextSha256 = sha256,
            plaintextByteSize = byteSize,
            associatedData = "vault:aad:$relativePath",
        )
}
