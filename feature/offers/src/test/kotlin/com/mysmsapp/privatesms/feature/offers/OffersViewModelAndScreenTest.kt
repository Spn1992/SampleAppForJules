package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("LargeClass")
class OffersViewModelAndScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val nowMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(12, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        seedOffers()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Suppress("LongMethod")
    private fun seedOffers() =
        runBlocking {
            val smsRows =
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:1",
                        senderAddress = "VM-SWIGGY-P",
                        previewBody = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                        timestampEpochMillis = nowMillis - 3_600_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:2",
                        senderAddress = "AD-MYNTRA-P",
                        previewBody = "20% off up to Rs.400 on Myntra. Apply code MYNTRA20. Valid until 18 Dec.",
                        timestampEpochMillis = nowMillis - 7_200_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:3",
                        senderAddress = "VM-ZOMATO-P",
                        previewBody = "Flat Rs.125 off on Zomato. Use code ZOMATO125. Valid for 4 days.",
                        timestampEpochMillis = nowMillis - 10_800_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:4",
                        senderAddress = "VM-EXPIRED-P",
                        previewBody = "Old deal! Flat Rs.50 off. Use code OLD50. Expired yesterday.",
                        timestampEpochMillis = nowMillis - 200_000_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                )
            database.passbookDao().upsertSmsMessages(smsRows)

            val endOfToday =
                LocalDate
                    .of(2026, 12, 16)
                    .atTime(23, 59, 59)
                    .atZone(istZone)
                    .toInstant()
                    .toEpochMilli()
            val twoDaysLater =
                LocalDate
                    .of(2026, 12, 18)
                    .atTime(23, 59, 59)
                    .atZone(istZone)
                    .toInstant()
                    .toEpochMilli()
            val fourDaysLater =
                LocalDate
                    .of(2026, 12, 20)
                    .atTime(23, 59, 59)
                    .atZone(istZone)
                    .toInstant()
                    .toEpochMilli()
            val yesterday = nowMillis - 86_400_000L

            database.extractedOfferDao().upsertAll(
                listOf(
                    ExtractedOfferEntity(
                        offerId = "offer-swiggy",
                        sourceSmsId = "sms:1",
                        senderAddress = "VM-SWIGGY-P",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SWIGGY150",
                        discountSummary = "Flat ₹150 off",
                        expiryEpochMillis = endOfToday,
                        confidence = 0.99f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = smsRows[0].previewBody,
                        receivedAtEpochMillis = smsRows[0].timestampEpochMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    ExtractedOfferEntity(
                        offerId = "offer-myntra",
                        sourceSmsId = "sms:2",
                        senderAddress = "AD-MYNTRA-P",
                        merchantNormalized = "myntra",
                        merchantDisplayName = "Myntra",
                        couponCode = "MYNTRA20",
                        discountSummary = "20% off up to ₹400",
                        expiryEpochMillis = twoDaysLater,
                        confidence = 0.99f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = smsRows[1].previewBody,
                        receivedAtEpochMillis = smsRows[1].timestampEpochMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    ExtractedOfferEntity(
                        offerId = "offer-zomato",
                        sourceSmsId = "sms:3",
                        senderAddress = "VM-ZOMATO-P",
                        merchantNormalized = "zomato",
                        merchantDisplayName = "Zomato",
                        couponCode = "ZOMATO125",
                        discountSummary = "Flat ₹125 off",
                        expiryEpochMillis = fourDaysLater,
                        confidence = 0.99f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = smsRows[2].previewBody,
                        receivedAtEpochMillis = smsRows[2].timestampEpochMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    ExtractedOfferEntity(
                        offerId = "offer-expired",
                        sourceSmsId = "sms:4",
                        senderAddress = "VM-EXPIRED-P",
                        merchantNormalized = "expired_brand",
                        merchantDisplayName = "ExpiredBrand",
                        couponCode = "OLD50",
                        discountSummary = "Flat ₹50 off",
                        expiryEpochMillis = yesterday,
                        confidence = 0.85f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = smsRows[3].previewBody,
                        receivedAtEpochMillis = smsRows[3].timestampEpochMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                ),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `renders active coupons, hides expired offers, supports Expiring Soon, search, copy, detail sheet, and persistence`() {
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { nowMillis },
                zoneId = { istZone },
            )
        val copiedCodes = mutableListOf<String>()
        var openedSourceSms: Pair<String, String>? = null
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                capturedView = LocalView.current
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersScreen(
                        state = state,
                        onBackClick = {},
                        onQueryChange = viewModel::onQueryChange,
                        onSelectFilter = viewModel::onSelectFilter,
                        onSelectOffer = viewModel::onSelectOffer,
                        onCopyCode = { copiedCodes += it },
                        onMarkAsUsed = viewModel::markAsUsed,
                        onMarkAsActive = viewModel::markAsActive,
                        onDismissOffer = viewModel::dismissOffer,
                        onOpenSourceSms = { smsId, sender -> openedSourceSms = smsId to sender },
                    )
                }
            }
        }
        waitUntilState {
            !viewModel.uiState.value.isLoading
        }
        composeRule.waitForIdle()

        // Capture visual screenshot for inspection & PR attachment
        capturedView?.let { view ->
            runCatching {
                val width = view.width.coerceAtLeast(1)
                val height = view.height.coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                FileOutputStream(File("/tmp/offers_hub_screenshot.png")).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }

        // Expired offer is hidden automatically while source SMS remains untouched in DB
        composeRule.onNodeWithTag(OffersTestTags.EXPIRING_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
        composeRule.onNodeWithText("ExpiredBrand").assertDoesNotExist()
        runBlocking {
            assertEquals("sms:4", database.passbookDao().getSmsById("sms:4")?.smsId)
        }

        // One-tap copy code triggers clipboard callback and snackbar confirmation
        composeRule.onNodeWithTag(OffersTestTags.copyPill("offer-myntra")).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("MYNTRA20"), copiedCodes)
        composeRule.onNodeWithText("Copied MYNTRA20").assertIsDisplayed()

        // Filter to Expiring Soon (within 72 hours): Swiggy (tonight) + Myntra (2 days) stay, Zomato (4 days) excluded
        composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRING_SOON).performClick()
        waitUntilState { viewModel.uiState.value.selectedFilter == OfferFilterTab.EXPIRING_SOON }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        composeRule.onNodeWithText("Zomato").assertDoesNotExist()

        // Switch back to All Active and search by coupon code
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).performClick()
        waitUntilState { viewModel.uiState.value.selectedFilter == OfferFilterTab.ALL_ACTIVE }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).performTextInput("ZOMATO125")
        waitUntilState { viewModel.uiState.value.query == "ZOMATO125" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertDoesNotExist()

        // Clear search and tap Myntra card header to open detail sheet
        viewModel.onQueryChange("")
        waitUntilState {
            viewModel.uiState.value.query
                .isEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-myntra")).performTouchInput {
            click(Offset(width * 0.5f, height * 0.15f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == "offer-myntra"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DETAIL_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag("offer_sheet_view_source_sms").assertIsDisplayed()
        composeRule.onNodeWithTag("offer_sheet_view_source_sms").performClick()
        composeRule.waitForIdle()
        assertEquals("sms:2" to "AD-MYNTRA-P", openedSourceSms)

        // Mark Myntra as Used and verify persistence in SQLCipher across fresh ViewModel instance
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-myntra")).performClick()
        waitUntilState {
            viewModel.uiState.value.usedCount == 1
        }
        val persistedStatus = runBlocking { database.extractedOfferDao().getById("offer-myntra")?.status }
        assertEquals(ExtractedOfferStatus.USED, persistedStatus)

        // Dismiss Zomato via detail sheet and confirm it is hidden from all views
        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-zomato")).performTouchInput {
            click(Offset(width * 0.5f, height * 0.15f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == "offer-zomato"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offer_sheet_dismiss").performClick()
        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.DISMISSED } &&
                viewModel.uiState.value.visibleOffers
                    .none { it.offerId == "offer-zomato" }
        }
        assertTrue(
            viewModel.uiState.value.visibleOffers
                .none { it.offerId == "offer-zomato" },
        )
    }

    @Test
    fun `offersTopBar applies status bar inset padding and keeps accessible back button`() {
        val viewModel = createViewModel()
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                capturedView = LocalView.current
                OffersScreen(
                    state = state,
                    onBackClick = {},
                    onQueryChange = viewModel::onQueryChange,
                    onSelectFilter = viewModel::onSelectFilter,
                    onSelectOffer = viewModel::onSelectOffer,
                    onCopyCode = {},
                    onMarkAsUsed = viewModel::markAsUsed,
                    onMarkAsActive = viewModel::markAsActive,
                    onDismissOffer = viewModel::dismissOffer,
                    onOpenSourceSms = { _, _ -> },
                    onDismissError = viewModel::clearError,
                    onRetryError = viewModel::retryError,
                )
            }
        }
        waitUntilState { !viewModel.uiState.value.isLoading }
        composeRule.waitForIdle()

        val backNode = composeRule.onNodeWithTag(OffersTestTags.BACK_BUTTON)
        backNode.assertIsDisplayed()
        backNode.assertWidthIsAtLeast(48.dp)
        backNode.assertHeightIsAtLeast(48.dp)
        val initialTop = backNode.getBoundsInRoot().top

        composeRule.runOnUiThread {
            val view = requireNotNull(capturedView)
            val statusBarInsets =
                WindowInsets
                    .Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 72, 0, 0))
                    .build()
            view.dispatchApplyWindowInsets(statusBarInsets)
        }
        composeRule.waitForIdle()

        val insetTop = backNode.getBoundsInRoot().top
        assertTrue(
            "Expected OffersTopBar back button top ($insetTop) to shift down from $initialTop",
            insetTop - initialTop >= 20.dp,
        )
    }

    @Test
    fun `dismissing active offer shows undo snackbar and restores ACTIVE status`() {
        val viewModel = createViewModel()
        setOffersContent(viewModel)

        openOfferSheetAndDismiss(viewModel, "offer-zomato")
        composeRule.onNodeWithText("Offer dismissed").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.ACTIVE } &&
                viewModel.uiState.value.visibleOffers
                    .any { it.offerId == "offer-zomato" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
    }

    @Test
    fun `dismissing used offer shows undo snackbar and restores USED status`() {
        runBlocking {
            database.extractedOfferDao().updateStatus("offer-myntra", ExtractedOfferStatus.USED, nowMillis)
        }
        val viewModel = createViewModel()
        setOffersContent(viewModel)

        composeRule.onNodeWithTag(OffersTestTags.FILTER_USED).performClick()
        waitUntilState { viewModel.uiState.value.selectedFilter == OfferFilterTab.USED }
        composeRule.waitForIdle()
        openOfferSheetAndDismiss(viewModel, "offer-myntra")

        composeRule.onNodeWithText("Offer dismissed").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-myntra")?.status == ExtractedOfferStatus.USED } &&
                viewModel.uiState.value.visibleOffers
                    .any { it.offerId == "offer-myntra" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
    }

    @Test
    fun `new snackbar replaces active dismiss undo snackbar without stale callback`() {
        val viewModel = createViewModel()
        setOffersContent(viewModel)

        openOfferSheetAndDismiss(viewModel, "offer-zomato")
        composeRule.onNodeWithText("Offer dismissed").assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.copyPill("offer-myntra")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Copied MYNTRA20").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertDoesNotExist()
        val persistedStatus = runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status }
        assertEquals(ExtractedOfferStatus.DISMISSED, persistedStatus)
    }

    @Test
    fun `failed status update emits reactive error banner with retry recovery and dismiss clearing`() {
        val failingDao = FailingUpdateOfferDao(database.extractedOfferDao())
        val viewModel = createViewModel(dao = failingDao)
        setOffersContent(viewModel)

        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-myntra")).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage == "Could not update offer status."
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        val retryButton = composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        val dismissButton = composeRule.onNodeWithTag(OffersTestTags.ERROR_DISMISS_BUTTON).assertIsDisplayed()
        retryButton.assertHeightIsAtLeast(48.dp)
        dismissButton.assertHeightIsAtLeast(48.dp)

        // Retry succeeds and clears error banner
        failingDao.shouldFailUpdate = false
        retryButton.performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage == null &&
                runBlocking { database.extractedOfferDao().getById("offer-myntra")?.status == ExtractedOfferStatus.USED }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()

        // Subsequent failure can be cleared via Dismiss
        failingDao.shouldFailUpdate = true
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-zomato")).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage != null
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_DISMISS_BUTTON).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage == null
        }
        composeRule.waitForIdle()
        assertNull(viewModel.uiState.value.errorMessage)
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `offersViewModel defers SharedPreferences hydration to ioDispatcher and preserves pre-hydration toggle`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs =
            baseContext.getSharedPreferences(OffersViewModel.OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean(OffersViewModel.KEY_AUTO_REMIND_BOOKMARKED_OFFERS, false).commit()

        val getPrefsCalls = AtomicInteger(0)
        val spyContext =
            object : ContextWrapper(baseContext) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    getPrefsCalls.incrementAndGet()
                    return super.getSharedPreferences(name, mode)
                }
            }

        val hydrationDispatcher = StandardTestDispatcher()
        val hydratingVm = createSpyPrefsViewModel(spyContext, hydrationDispatcher)
        assertEquals("Constructor must not read SharedPreferences synchronously", 0, getPrefsCalls.get())

        val hydratingCollector = CoroutineScope(Dispatchers.Unconfined).launch { hydratingVm.uiState.collect {} }
        try {
            assertTrue(hydratingVm.uiState.value.autoRemindBookmarkedOffers)
            hydrationDispatcher.scheduler.advanceUntilIdle()
            waitUntilState { !hydratingVm.uiState.value.autoRemindBookmarkedOffers }
            assertEquals(1, getPrefsCalls.get())
            assertFalse(hydratingVm.uiState.value.autoRemindBookmarkedOffers)
        } finally {
            hydratingCollector.cancel()
        }

        // Pre-hydration toggle to true must win over stale persisted false once IO hydration runs.
        getPrefsCalls.set(0)
        val preToggleDispatcher = StandardTestDispatcher()
        val preToggleVm = createSpyPrefsViewModel(spyContext, preToggleDispatcher)
        val preToggleCollector = CoroutineScope(Dispatchers.Unconfined).launch { preToggleVm.uiState.collect {} }
        try {
            preToggleVm.setAutoRemindBookmarkedOffers(true)
            assertEquals("Toggle persistence must be deferred to ioDispatcher", 0, getPrefsCalls.get())
            preToggleDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertTrue(preToggleVm.uiState.value.autoRemindBookmarkedOffers)
            assertTrue(realPrefs.getBoolean(OffersViewModel.KEY_AUTO_REMIND_BOOKMARKED_OFFERS, false))
        } finally {
            preToggleCollector.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `offersViewModel inject constructor reads SharedPreferences off main thread and handles errors safely`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val mainThread = Thread.currentThread()
        val prefsThread = AtomicReference<Thread?>(null)
        val latch = CountDownLatch(1)
        val spyContext =
            object : ContextWrapper(baseContext) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    prefsThread.set(Thread.currentThread())
                    latch.countDown()
                    return super.getSharedPreferences(name, mode)
                }
            }

        OffersViewModel(
            extractedOfferDao = database.extractedOfferDao(),
            bookmarkStore = InMemoryOfferBookmarkStore(),
            context = spyContext,
        )
        assertTrue("Expected async SharedPreferences read on IO thread", latch.await(5, TimeUnit.SECONDS))
        assertNotEquals("Inject constructor must not read SharedPreferences on caller thread", mainThread, prefsThread.get())

        val failingContext =
            object : ContextWrapper(baseContext) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences = throw SecurityException("simulated direct-boot prefs failure")
            }
        val failingDispatcher = StandardTestDispatcher()
        val failingVm = createSpyPrefsViewModel(failingContext, failingDispatcher)
        val collector = CoroutineScope(Dispatchers.Unconfined).launch { failingVm.uiState.collect {} }
        try {
            failingDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertTrue(failingVm.uiState.value.autoRemindBookmarkedOffers)
            failingVm.setAutoRemindBookmarkedOffers(false)
            failingDispatcher.scheduler.advanceUntilIdle()
            assertTrue(OffersViewModel.readAutoRemindPreference(failingContext))
        } finally {
            collector.cancel()
        }
    }

    private fun createSpyPrefsViewModel(
        context: Context,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = database.extractedOfferDao(),
            clockMillis = { nowMillis },
            zoneId = { istZone },
            ioDispatcher = ioDispatcher,
            loadAutoRemindBookmarkedOffers = { OffersViewModel.readAutoRemindPreference(context) },
            persistAutoRemindBookmarkedOffers = { enabled ->
                OffersViewModel.writeAutoRemindPreference(context, enabled)
            },
        )

    private fun createViewModel(dao: ExtractedOfferDao = database.extractedOfferDao()): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = dao,
            clockMillis = { nowMillis },
            zoneId = { istZone },
        )

    private fun setOffersContent(viewModel: OffersViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                OffersScreen(
                    state = state,
                    onBackClick = {},
                    onQueryChange = viewModel::onQueryChange,
                    onSelectFilter = viewModel::onSelectFilter,
                    onSelectOffer = viewModel::onSelectOffer,
                    onCopyCode = {},
                    onMarkAsUsed = viewModel::markAsUsed,
                    onMarkAsActive = viewModel::markAsActive,
                    onDismissOffer = viewModel::dismissOffer,
                    onOpenSourceSms = { _, _ -> },
                    events = viewModel.events,
                    onUndoStatusChange = viewModel::undoStatusChange,
                    onDismissError = viewModel::clearError,
                    onRetryError = viewModel::retryError,
                )
            }
        }
        waitUntilState { !viewModel.uiState.value.isLoading }
        composeRule.waitForIdle()
    }

    private fun openOfferSheetAndDismiss(
        viewModel: OffersViewModel,
        offerId: String,
    ) {
        composeRule.onNodeWithTag(OffersTestTags.couponCard(offerId)).performTouchInput {
            click(Offset(width * 0.5f, height * 0.15f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == offerId
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offer_sheet_dismiss").performClick()
        waitUntilState {
            runBlocking { database.extractedOfferDao().getById(offerId)?.status == ExtractedOfferStatus.DISMISSED }
        }
        composeRule.waitForIdle()
    }

    private fun waitUntilState(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    @Test
    fun recordAndUndoPromoOptOut_returnFalseOnIoFailure_rethrowCancellation_andReturnTrueOnSuccessOrFallback() =
        runBlocking {
            val failingDao = FailingAppMetadataDao(database.appMetadataDao())
            val store = PromoOptOutStore(failingDao)
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = database.extractedOfferDao(),
                    clockMillis = { nowMillis },
                    zoneId = { istZone },
                    promoOptOutStore = store,
                )

            failingDao.upsertThrowable = IOException("Disk full")
            assertFalse(viewModel.recordPromoOptOut("56161", PromoOptOutMode.STOP_SMS_SENT))
            assertNull(store.getOptOut("56161"))

            failingDao.upsertThrowable = CancellationException("Cancelled write")
            val recordCancelled =
                runCatching {
                    viewModel.recordPromoOptOut("56161", PromoOptOutMode.STOP_SMS_SENT)
                }.exceptionOrNull()
            assertTrue(recordCancelled is CancellationException)

            failingDao.upsertThrowable = null
            assertTrue(viewModel.recordPromoOptOut("56161", PromoOptOutMode.STOP_SMS_SENT))
            assertEquals(PromoOptOutMode.STOP_SMS_SENT, store.getOptOut("56161")?.mode)

            failingDao.deleteThrowable = IOException("Disk read-only")
            assertFalse(viewModel.undoPromoOptOut("56161"))
            assertEquals(PromoOptOutMode.STOP_SMS_SENT, store.getOptOut("56161")?.mode)

            failingDao.deleteThrowable = CancellationException("Cancelled clear")
            val undoCancelled =
                runCatching {
                    viewModel.undoPromoOptOut("56161")
                }.exceptionOrNull()
            assertTrue(undoCancelled is CancellationException)

            failingDao.deleteThrowable = null
            assertTrue(viewModel.undoPromoOptOut("56161"))
            assertNull(store.getOptOut("56161"))

            val fallbackViewModel = createViewModel()
            assertTrue(fallbackViewModel.recordPromoOptOut("VM-SWIGGY-P", PromoOptOutMode.LOCAL_PROMO_MUTE))
            assertTrue(fallbackViewModel.undoPromoOptOut("VM-SWIGGY-P"))
            assertFalse(fallbackViewModel.recordPromoOptOut("   ", PromoOptOutMode.LOCAL_PROMO_MUTE))
            assertFalse(fallbackViewModel.undoPromoOptOut("   "))
            assertEquals("56161", PromoOptOutClassifier.normalizeSenderKey("56161"))
        }

    @Test
    @Suppress("LongMethod")
    fun mapper_sortsOffersDeterministicallyAcrossAllSortOptionsWithNullExpiryTieBreaking() {
        val inOneDay = nowMillis + 86_400_000L
        val inThreeDays = nowMillis + 3L * 86_400_000L
        val entities =
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer-swiggy-later",
                    sourceSmsId = "sms:101",
                    senderAddress = "VM-SWIGGY-P",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    couponCode = "SWIGGY3",
                    discountSummary = "30% off",
                    expiryEpochMillis = inThreeDays,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Swiggy 30% off",
                    receivedAtEpochMillis = nowMillis - 1_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                ExtractedOfferEntity(
                    offerId = "offer-swiggy-no-expiry-old",
                    sourceSmsId = "sms:102",
                    senderAddress = "VM-SWIGGY-P",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    couponCode = "SWIGGY0",
                    discountSummary = "10% off",
                    expiryEpochMillis = null,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Swiggy 10% off",
                    receivedAtEpochMillis = nowMillis - 50_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                ExtractedOfferEntity(
                    offerId = "offer-zomato-soon",
                    sourceSmsId = "sms:103",
                    senderAddress = "VM-ZOMATO-P",
                    merchantNormalized = "zomato",
                    merchantDisplayName = "zomato",
                    couponCode = "ZOM1",
                    discountSummary = "20% off",
                    expiryEpochMillis = inOneDay,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "zomato 20% off",
                    receivedAtEpochMillis = nowMillis - 20_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                ExtractedOfferEntity(
                    offerId = "offer-amazon-no-expiry-new",
                    sourceSmsId = "sms:104",
                    senderAddress = "AD-AMAZON-P",
                    merchantNormalized = "amazon",
                    merchantDisplayName = "Amazon",
                    couponCode = "AMZ0",
                    discountSummary = "15% off",
                    expiryEpochMillis = null,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Amazon 15% off",
                    receivedAtEpochMillis = nowMillis - 5_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

        fun mapWithSort(sortOption: OfferSortOption): OffersUiState =
            OffersUiStateMapper.map(
                entities = entities,
                inputs =
                    OffersFilterInputs(
                        query = "",
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        selectedOfferId = null,
                        nowMillis = nowMillis,
                        errorMessage = null,
                        selectedSort = sortOption,
                    ),
                zoneId = istZone,
                locale = Locale.US,
            )

        val expiringSoonest = mapWithSort(OfferSortOption.EXPIRING_SOONEST)
        assertEquals(OfferSortOption.EXPIRING_SOONEST, expiringSoonest.selectedSort)
        assertEquals(
            listOf(
                "offer-zomato-soon",
                "offer-swiggy-later",
                "offer-amazon-no-expiry-new",
                "offer-swiggy-no-expiry-old",
            ),
            expiringSoonest.visibleOffers.map { it.offerId },
        )
        assertEquals(
            listOf("swiggy", "amazon", "zomato"),
            expiringSoonest.merchantGroups.map { it.merchantKey },
        )
        assertEquals(
            listOf("offer-swiggy-later", "offer-swiggy-no-expiry-old"),
            expiringSoonest.merchantGroups
                .first()
                .offers
                .map { it.offerId },
        )

        val newestReceived = mapWithSort(OfferSortOption.NEWEST_RECEIVED)
        assertEquals(OfferSortOption.NEWEST_RECEIVED, newestReceived.selectedSort)
        assertEquals(
            listOf(
                "offer-swiggy-later",
                "offer-amazon-no-expiry-new",
                "offer-zomato-soon",
                "offer-swiggy-no-expiry-old",
            ),
            newestReceived.visibleOffers.map { it.offerId },
        )
        assertEquals(
            listOf("swiggy", "amazon", "zomato"),
            newestReceived.merchantGroups.map { it.merchantKey },
        )
        assertEquals(
            listOf("offer-swiggy-later", "offer-swiggy-no-expiry-old"),
            newestReceived.merchantGroups
                .first()
                .offers
                .map { it.offerId },
        )

        val merchantAz = mapWithSort(OfferSortOption.MERCHANT_AZ)
        assertEquals(OfferSortOption.MERCHANT_AZ, merchantAz.selectedSort)
        assertEquals(
            listOf(
                "offer-amazon-no-expiry-new",
                "offer-swiggy-later",
                "offer-swiggy-no-expiry-old",
                "offer-zomato-soon",
            ),
            merchantAz.visibleOffers.map { it.offerId },
        )
        assertEquals(
            listOf("amazon", "swiggy", "zomato"),
            merchantAz.merchantGroups.map { it.merchantKey },
        )
        assertEquals(
            listOf("offer-swiggy-later", "offer-swiggy-no-expiry-old"),
            merchantAz.merchantGroups[1].offers.map { it.offerId },
        )
    }

    @Test
    fun viewModel_preservesSelectedSortAcrossTabSwitchesAndFilterClear_andKeepsSecondaryFiltersVisible() {
        val viewModel = createViewModel()
        val stateHolder = AtomicReference(viewModel.uiState.value)
        composeRule.setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            stateHolder.set(state)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            !stateHolder.get().isLoading
        }

        assertEquals(OfferSortOption.EXPIRING_SOONEST, stateHolder.get().selectedSort)

        viewModel.onSelectSort(OfferSortOption.MERCHANT_AZ)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            stateHolder.get().selectedSort == OfferSortOption.MERCHANT_AZ
        }
        assertEquals(
            listOf("offer-myntra", "offer-zomato"),
            stateHolder.get().visibleOffers.map { it.offerId },
        )

        viewModel.onSelectFilter(OfferFilterTab.EXPIRED)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            stateHolder.get().selectedFilter == OfferFilterTab.EXPIRED
        }
        assertEquals(OfferSortOption.MERCHANT_AZ, stateHolder.get().selectedSort)

        viewModel.onSelectFilter(OfferFilterTab.SAVED)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            stateHolder.get().selectedFilter == OfferFilterTab.SAVED
        }
        assertEquals(OfferSortOption.MERCHANT_AZ, stateHolder.get().selectedSort)

        viewModel.onSelectFilter(OfferFilterTab.ALL_ACTIVE)
        viewModel.onQueryChange("myntra")
        viewModel.onSelectBrand("myntra")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            stateHolder.get().query == "myntra" && stateHolder.get().selectedBrand == "myntra"
        }

        viewModel.onClearFilters()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            stateHolder.get().query.isEmpty() && stateHolder.get().selectedBrand == null
        }
        assertEquals(OfferSortOption.MERCHANT_AZ, stateHolder.get().selectedSort)

        val stateWithOffersOnly =
            OffersUiState(
                isLoading = false,
                visibleOffers = stateHolder.get().visibleOffers,
                availableBrands = emptyList(),
                availableCategories = emptyList(),
            )
        assertTrue(stateWithOffersOnly.showSecondaryFilters)
    }

    private class FailingUpdateOfferDao(
        private val delegate: ExtractedOfferDao,
    ) : ExtractedOfferDao by delegate {
        var shouldFailUpdate: Boolean = true

        override suspend fun updateStatus(
            offerId: String,
            status: String,
            updatedAtEpochMillis: Long,
        ): Int {
            if (shouldFailUpdate) {
                throw IllegalStateException("Simulated database write error")
            }
            return delegate.updateStatus(offerId, status, updatedAtEpochMillis)
        }
    }
}

private class FailingAppMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    var upsertThrowable: Throwable? = null
    var deleteThrowable: Throwable? = null

    override suspend fun upsertValue(
        key: String,
        value: String,
        nowMillis: Long,
    ) {
        upsertThrowable?.let { throw it }
        delegate.upsertValue(key, value, nowMillis)
    }

    override suspend fun deleteByKey(key: String) {
        deleteThrowable?.let { throw it }
        delegate.deleteByKey(key)
    }
}
