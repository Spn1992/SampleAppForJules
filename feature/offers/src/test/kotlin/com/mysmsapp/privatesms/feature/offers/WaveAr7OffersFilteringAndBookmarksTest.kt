package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAr7OffersFilteringAndBookmarksTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var tempDir: File

    private val nowMillis = 1_750_000_000_000L
    private val futureExpiry = nowMillis + 5L * 24L * 60L * 60L * 1000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        tempDir = File(context.cacheDir, "wave_ar7_offers_bookmarks_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `category classifier maps merchants and descriptions to expected categories`() {
        assertEquals(
            OfferCategory.FOOD_AND_DINING,
            OfferCategoryClassifier.classify("swiggy", "Swiggy", "50% OFF", "Order food now"),
        )
        assertEquals(
            OfferCategory.SHOPPING,
            OfferCategoryClassifier.classify("myntra", "Myntra", "20% OFF", "Fashion sale"),
        )
        assertEquals(
            OfferCategory.TRAVEL,
            OfferCategoryClassifier.classify("uber", "Uber", "Rs 100 OFF", "Book a cab ride"),
        )
        assertEquals(
            OfferCategory.ELECTRONICS,
            OfferCategoryClassifier.classify("croma", "Croma", "10% OFF", "Save on laptops"),
        )
        assertEquals(
            OfferCategory.ENTERTAINMENT,
            OfferCategoryClassifier.classify("bookmyshow", "BookMyShow", "Buy 1 Get 1", "Movie tickets"),
        )
        assertEquals(
            OfferCategory.OTHER,
            OfferCategoryClassifier.classify("localco", "Local Co", "Flat 15% OFF", "Special offer"),
        )
    }

    @Test
    fun `file bookmark store persists across instances and clears on data erasure`() =
        runBlocking {
            val file = File(tempDir, "bookmarks.txt")
            val store1 = FileOfferBookmarkStore(bookmarksFile = file, ioDispatcher = Dispatchers.Unconfined)
            assertTrue(store1.toggleBookmark("offer-1"))
            assertTrue(store1.toggleBookmark("offer-2"))
            assertEquals(setOf("offer-1", "offer-2"), store1.bookmarkedOfferIds.value)

            val store2 = FileOfferBookmarkStore(bookmarksFile = file, ioDispatcher = Dispatchers.Unconfined)
            assertEquals(setOf("offer-1", "offer-2"), store2.bookmarkedOfferIds.value)

            assertFalse(store2.toggleBookmark("offer-1"))
            assertEquals(setOf("offer-2"), store2.bookmarkedOfferIds.value)

            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store2.bookmarkedOfferIds.value.isEmpty())
            assertFalse(file.exists())
        }

    @Test
    fun `offers screen supports brand picker, category filter, and deal bookmarking`() {
        seedSampleOffers()
        val viewModel = mountOffersRoute()

        // 1. Bookmark Swiggy and verify Saved tab shows only Swiggy
        composeRule.onNodeWithTag(OffersTestTags.bookmarkButton("offer-swiggy")).performClick()
        waitUntilState { viewModel.uiState.value.savedCount == 1 }
        composeRule.onNodeWithTag(OffersTestTags.FILTER_SAVED).performScrollTo().performClick()
        waitUntilState {
            viewModel.uiState.value.selectedFilter == OfferFilterTab.SAVED &&
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId } == listOf("offer-swiggy")
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(OffersTestTags.FILTER_SAVED)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertDoesNotExist()

        // 2. Switch back to All Active and filter by Travel category -> only Uber
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).performScrollTo().performClick()
        waitUntilState { viewModel.uiState.value.selectedFilter == OfferFilterTab.ALL_ACTIVE }
        composeRule.onNodeWithTag(OffersTestTags.categoryFilterChip(OfferCategory.TRAVEL)).performScrollTo().performClick()
        waitUntilState {
            viewModel.uiState.value.selectedCategory == OfferCategory.TRAVEL &&
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId } == listOf("offer-uber")
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag(OffersTestTags.categoryFilterChip(OfferCategory.TRAVEL))),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Uber").assertIsDisplayed()
        composeRule.onNodeWithText("Swiggy").assertDoesNotExist()

        // 3. Clear category filter by tapping Travel again, then filter by Brand picker sheet -> Myntra
        composeRule.onNodeWithTag(OffersTestTags.categoryFilterChip(OfferCategory.TRAVEL)).performScrollTo().performClick()
        waitUntilState { viewModel.uiState.value.selectedCategory == null }
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.brandFilterChip("myntra")).performClick()
        waitUntilState {
            viewModel.uiState.value.selectedBrand == "myntra" &&
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId } == listOf("offer-myntra")
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(OffersTestTags.BRAND_FILTER_CHIP)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        composeRule.onNodeWithText("Uber").assertDoesNotExist()
    }

    @Test
    fun `unbookmarking on Saved tab emits undo snackbar and Undo restores bookmark`() {
        seedSampleOffers()
        val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = setOf("offer-swiggy"))
        val viewModel = mountOffersRoute(bookmarkStore = bookmarkStore)

        // Switch to Saved tab -> Swiggy is shown
        composeRule.onNodeWithTag(OffersTestTags.FILTER_SAVED).performScrollTo().performClick()
        waitUntilState {
            viewModel.uiState.value.selectedFilter == OfferFilterTab.SAVED &&
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId } == listOf("offer-swiggy")
        }
        composeRule.waitForIdle()

        // Unbookmark Swiggy -> removed from Saved and Undo snackbar is shown
        composeRule.onNodeWithTag(OffersTestTags.bookmarkButton("offer-swiggy")).performClick()
        waitUntilState {
            viewModel.uiState.value.savedCount == 0 &&
                viewModel.uiState.value.visibleOffers
                    .isEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Offer removed from Saved").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        // Undo restores the bookmark and Swiggy reappears in Saved tab
        waitUntilState {
            viewModel.uiState.value.savedCount == 1 &&
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId } == listOf("offer-swiggy")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
    }

    @Test
    fun `toggleBookmark failure surfaces error banner without crashing and retry recovers`() {
        seedSampleOffers()
        val flakyStore = FlakyOfferBookmarkStore(InMemoryOfferBookmarkStore())
        val viewModel = mountOffersRoute(bookmarkStore = flakyStore)

        // Bookmarking fails -> error banner shown, no crash, no undo snackbar
        composeRule.onNodeWithTag(OffersTestTags.bookmarkButton("offer-swiggy")).performClick()
        waitUntilState { viewModel.uiState.value.errorMessage != null }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Could not update saved offer.").assertIsDisplayed()
        composeRule.onNodeWithText("Offer removed from Saved").assertDoesNotExist()
        assertEquals(0, viewModel.uiState.value.savedCount)

        // Retry succeeds -> clears error banner and persists bookmark
        flakyStore.shouldFail = false
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage == null && viewModel.uiState.value.savedCount == 1
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
        assertTrue("offer-swiggy" in flakyStore.bookmarkedOfferIds.value)
    }

    private fun mountOffersRoute(bookmarkStore: OfferBookmarkStore = InMemoryOfferBookmarkStore()): OffersViewModel {
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { nowMillis },
                zoneId = { ZoneOffset.UTC },
                bookmarkStore = bookmarkStore,
            )
        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        waitUntilState {
            !viewModel.uiState.value.isLoading && viewModel.uiState.value.visibleOffers.size == 3
        }
        composeRule.waitForIdle()
        return viewModel
    }

    private fun seedSampleOffers() {
        runBlocking {
            database.passbookDao().upsertSmsMessages(
                listOf(
                    sampleSms("sms:1", "AX-SWIGGY", "Use SWIGGY50 for 50% off food delivery", nowMillis - 1_000L),
                    sampleSms("sms:2", "AD-MYNTRA", "Use MYNTRA20 on fashion orders", nowMillis - 2_000L),
                    sampleSms("sms:3", "VM-UBERIN", "Save Rs 100 on your next cab ride", nowMillis - 3_000L),
                ),
            )
            database.extractedOfferDao().upsertAll(
                listOf(
                    sampleOffer("offer-swiggy", "sms:1", "AX-SWIGGY", "swiggy", "Swiggy", "SWIGGY50", "50% OFF", nowMillis - 1_000L),
                    sampleOffer("offer-myntra", "sms:2", "AD-MYNTRA", "myntra", "Myntra", "MYNTRA20", "20% OFF", nowMillis - 2_000L),
                    sampleOffer("offer-uber", "sms:3", "VM-UBERIN", "uber", "Uber", "RIDE100", "Rs 100 OFF", nowMillis - 3_000L),
                ),
            )
        }
    }

    private fun sampleSms(
        smsId: String,
        sender: String,
        body: String,
        ts: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = ts,
            simSlot = 0,
            category = "PROMOTIONS",
            createdAt = nowMillis,
            updatedAt = nowMillis,
        )

    @Suppress("LongParameterList")
    private fun sampleOffer(
        offerId: String,
        smsId: String,
        sender: String,
        normalized: String,
        displayName: String,
        code: String,
        discount: String,
        ts: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = smsId,
            senderAddress = sender,
            merchantNormalized = normalized,
            merchantDisplayName = displayName,
            couponCode = code,
            discountSummary = discount,
            expiryEpochMillis = futureExpiry,
            sourceBodyPreview = "$displayName $code $discount",
            receivedAtEpochMillis = ts,
            status = ExtractedOfferStatus.ACTIVE,
            confidence = 0.90f,
            createdAtEpochMillis = ts,
            updatedAtEpochMillis = ts,
        )

    private fun waitUntilState(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private class FlakyOfferBookmarkStore(
        private val delegate: OfferBookmarkStore,
    ) : OfferBookmarkStore {
        @Volatile
        var shouldFail: Boolean = true

        override val bookmarkedOfferIds: StateFlow<Set<String>>
            get() = delegate.bookmarkedOfferIds

        override suspend fun toggleBookmark(offerId: String): Boolean {
            if (shouldFail) {
                throw IllegalStateException("Simulated bookmark persistence failure")
            }
            return delegate.toggleBookmark(offerId)
        }

        override suspend fun setBookmarked(
            offerId: String,
            bookmarked: Boolean,
        ) {
            if (shouldFail) {
                throw IllegalStateException("Simulated bookmark persistence failure")
            }
            delegate.setBookmarked(offerId, bookmarked)
        }

        override suspend fun clearAll() {
            delegate.clearAll()
        }
    }
}
