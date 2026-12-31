package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import android.os.Looper
import android.provider.Telephony
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultDateHeadersAndSearchUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun assertActiveMatchState(tag: String) {
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(tag)) and
                    SemanticsMatcher("active match state on merged message content") { node ->
                        node.config.getOrNull(SemanticsProperties.StateDescription) == "Current search match" &&
                            !node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty()
                    },
            ).assertIsDisplayed()
    }

    private fun setVaultConversationContent(
        messages: List<PrivateVaultConversationItem>,
        onUserInteraction: () -> Unit = {},
        onOpenMessageDetails: (MessageMetaRecord) -> Unit = {},
        searchDebounceMs: Long = VAULT_SEARCH_DEBOUNCE_MS,
        searchDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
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
                    onOpenMessageDetails = onOpenMessageDetails,
                    onNavigateBack = {},
                    onUserInteraction = onUserInteraction,
                    searchDebounceMs = searchDebounceMs,
                    searchDispatcher = searchDispatcher,
                )
            }
        }
    }

    private fun awaitDebouncedSearchCounter(expectedText: String) {
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_search_counter").assertTextEquals(expectedText)
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("vault_thread_search_counter").assertIsDisplayed().assertTextEquals(expectedText)
    }

    @Test
    fun multiDayThread_rendersDateHeadersAboveEachDaysFirstMessage_andSingleDayHidesHeaders() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val yesterday = today.minusDays(1)
        var currentMessages by mutableStateOf(
            listOf(
                itemAt(1L, epochAt(yesterday, 10), "Yesterday message"),
                itemAt(2L, epochAt(today, 9), "Today first"),
                itemAt(3L, epochAt(today, 14), "Today second", isOutbound = true),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = currentMessages,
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

        val yesterdayHeader = composeRule.onNodeWithTag("vault_thread_date_header_$yesterday")
        val todayHeader = composeRule.onNodeWithTag("vault_thread_date_header_$today")
        yesterdayHeader.assertIsDisplayed()
        todayHeader.assertIsDisplayed()
        composeRule.onNodeWithText("Yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("Today").assertIsDisplayed()

        // Verify each header renders visually ABOVE its day's earliest message in reverseLayout=true
        val yesterdayHeaderBounds = yesterdayHeader.getUnclippedBoundsInRoot()
        val yesterdayMsgBounds = composeRule.onNodeWithTag("vault_thread_msg_1").getUnclippedBoundsInRoot()
        val todayHeaderBounds = todayHeader.getUnclippedBoundsInRoot()
        val todayFirstMsgBounds = composeRule.onNodeWithTag("vault_thread_msg_2").getUnclippedBoundsInRoot()
        assertTrue(yesterdayHeaderBounds.top < yesterdayMsgBounds.top)
        assertTrue(todayHeaderBounds.top < todayFirstMsgBounds.top)

        // Switching to a single-day thread suppresses all day headers
        composeRule.runOnIdle {
            currentMessages =
                listOf(
                    itemAt(2L, epochAt(today, 9), "Today first"),
                    itemAt(3L, epochAt(today, 14), "Today second", isOutbound = true),
                )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_date_header_$today").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_date_header_$yesterday").assertDoesNotExist()
    }

    @Test
    fun searchTopBar_matchesBodyAndSubject_cyclesMatches_andNotifiesInactivityTimer() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val interactionCount = AtomicInteger(0)
        val messages =
            listOf(
                itemAt(1L, epochAt(today, 9), "First secret code 111"),
                itemAt(2L, epochAt(today, 10), "Unrelated note"),
                itemAt(3L, epochAt(today, 11), "Body without keyword", subject = "SECRET dossier"),
                itemAt(4L, epochAt(today, 12), "Latest secret code 999", isOutbound = true),
            )

        setVaultConversationContent(
            messages = messages,
            onUserInteraction = { interactionCount.incrementAndGet() },
        )

        val searchBtn = composeRule.onNodeWithTag("vault_thread_search_btn")
        searchBtn.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        searchBtn.performClick()
        composeRule.waitForIdle()
        val afterOpen = interactionCount.get()
        assertTrue(afterOpen >= 1)

        composeRule.onNodeWithTag("vault_thread_search_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_thread_search_prev").assertIsNotEnabled()
        composeRule.onNodeWithTag("vault_thread_search_next").assertIsNotEnabled()

        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
        composeRule.waitForIdle()
        val afterType = interactionCount.get()
        assertTrue(afterType > afterOpen)

        awaitDebouncedSearchCounter("3 / 3")
        val counter = composeRule.onNodeWithTag("vault_thread_search_counter")
        counter.assert(
            SemanticsMatcher("LiveRegionMode.Polite") { node ->
                node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
            },
        )
        assertActiveMatchState("vault_thread_msg_4")

        composeRule.onNodeWithTag("vault_thread_search_prev").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        val afterPrev = interactionCount.get()
        assertTrue(afterPrev > afterType)
        counter.assertTextEquals("2 / 3")
        assertActiveMatchState("vault_thread_msg_3")

        composeRule.onNodeWithTag("vault_thread_search_next").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue(interactionCount.get() > afterPrev)
        counter.assertTextEquals("3 / 3")

        composeRule.onNodeWithTag("vault_thread_search_input").performTextClearance()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("nomatchxyz")
        awaitDebouncedSearchCounter("0 / 0")
        composeRule.onNodeWithTag("vault_thread_search_prev").assertIsNotEnabled()
        composeRule.onNodeWithTag("vault_thread_search_next").assertIsNotEnabled()

        val beforeClose = interactionCount.get()
        composeRule.onNodeWithTag("vault_thread_search_close").performClick()
        composeRule.waitForIdle()
        assertTrue(interactionCount.get() > beforeClose)
        composeRule.onNodeWithTag("vault_thread_search_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_search_btn").assertIsDisplayed()
    }

    @Test
    fun systemBack_clearsQueryFirst_thenClosesSearchMode() {
        val today = LocalDate.now(ZoneId.systemDefault())
        var backDispatcher: OnBackPressedDispatcher? = null
        var navigatedBack = false

        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(itemAt(1L, epochAt(today, 9), "Vault alpha")),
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
                    onNavigateBack = { navigatedBack = true },
                )
            }
        }

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("alpha")
        awaitDebouncedSearchCounter("1 / 1")

        // First Back clears query while keeping search bar open
        composeRule.runOnIdle { requireNotNull(backDispatcher).onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_thread_search_counter").assertDoesNotExist()

        // Second Back closes search bar and restores VaultTopBar
        composeRule.runOnIdle { requireNotNull(backDispatcher).onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_search_btn").assertIsDisplayed()
        assertTrue(!navigatedBack)
    }

    @Test
    fun switchingThread_andVaultLock_clearInMemorySearchState() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val (msg, envelope) = buildLockedVaultFixture(epochAt(today, 10))
        var isUnlocked by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = isUnlocked,
                    vaultMessages = listOf(msg),
                    onObserveThreadSmsEnvelopes = { flowOf(listOf(envelope)) },
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_501").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("Classified")
        awaitDebouncedSearchCounter("1 / 1")

        composeRule.runOnIdle { isUnlocked = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { isUnlocked = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_501").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_search_btn").assertIsDisplayed()
    }

    @Test
    fun searchTopBar_supportsLargeFontScaleReflowAndAccessibleControls() {
        val today = LocalDate.now(ZoneId.systemDefault())
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PrivateVaultConversationScreen(
                        thread = testThread(),
                        messages = listOf(itemAt(1L, epochAt(today, 9), "Large font match")),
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
        }

        composeRule.onNodeWithContentDescription("Search in conversation").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("match")
        awaitDebouncedSearchCounter("1 / 1")

        composeRule.onNodeWithContentDescription("Close search").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Clear search").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Previous match").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Next match").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun rapidKeystrokes_coalesceIntoSingleOffMainThreadScan_andAvoidFalseZeroFlash() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val messages =
            listOf(
                itemAt(1L, epochAt(today, 9), "First secret code"),
                itemAt(2L, epochAt(today, 10), "Regular note"),
                itemAt(3L, epochAt(today, 11), "Latest secret code"),
            )
        val dispatchCount = AtomicInteger(0)
        val ranOffMainThread = AtomicBoolean(false)
        val executor = Executors.newSingleThreadExecutor()
        val trackingDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    dispatchCount.incrementAndGet()
                    executor.execute {
                        if (Thread.currentThread() !== Looper.getMainLooper().thread) {
                            ranOffMainThread.set(true)
                        }
                        block.run()
                    }
                }
            }

        try {
            setVaultConversationContent(
                messages = messages,
                searchDebounceMs = VAULT_SEARCH_DEBOUNCE_MS,
                searchDispatcher = trackingDispatcher,
            )

            composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false
            val input = composeRule.onNodeWithTag("vault_thread_search_input")
            input.performTextInput("s")
            composeRule.mainClock.advanceTimeBy(60L)
            input.performTextInput("e")
            composeRule.mainClock.advanceTimeBy(60L)
            input.performTextInput("c")
            composeRule.mainClock.advanceTimeBy(60L)
            input.performTextInput("ret")
            composeRule.mainClock.advanceTimeByFrame()

            // Before debounce settles: no background scan has fired and no false "0 / 0" counter flashes.
            assertEquals(0, dispatchCount.get())
            composeRule.onNodeWithTag("vault_thread_search_counter").assertDoesNotExist()

            composeRule.mainClock.autoAdvance = true
            awaitDebouncedSearchCounter("2 / 2")
            assertEquals(1, dispatchCount.get())
            assertTrue(ranOffMainThread.get())
            assertActiveMatchState("vault_thread_msg_3")
        } finally {
            composeRule.mainClock.autoAdvance = true
            executor.shutdownNow()
        }
    }

    @Test
    fun closingOrClearingSearch_cancelsPendingDebouncedWork() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val messages = listOf(itemAt(1L, epochAt(today, 9), "Vault secret payload"))
        val dispatchCount = AtomicInteger(0)
        val executor = Executors.newSingleThreadExecutor()
        val trackingDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    dispatchCount.incrementAndGet()
                    executor.execute(block)
                }
            }

        try {
            setVaultConversationContent(
                messages = messages,
                searchDebounceMs = VAULT_SEARCH_DEBOUNCE_MS,
                searchDispatcher = trackingDispatcher,
            )

            composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.onNodeWithTag("vault_thread_search_clear").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 100L)
            composeRule.waitForIdle()
            assertEquals(0, dispatchCount.get())
            composeRule.onNodeWithTag("vault_thread_search_counter").assertDoesNotExist()

            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.onNodeWithTag("vault_thread_search_close").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 100L)
            composeRule.waitForIdle()
            assertEquals(0, dispatchCount.get())
            composeRule.onNodeWithTag("vault_thread_search_bar").assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
            executor.shutdownNow()
        }
    }

    @Test
    fun messagesUpdate_whileSearchOpen_preservesAndClampsActiveMatchIndex() {
        val today = LocalDate.now(ZoneId.systemDefault())
        var currentMessages by mutableStateOf(
            listOf(
                itemAt(1L, epochAt(today, 9), "First secret"),
                itemAt(2L, epochAt(today, 10), "Second secret"),
                itemAt(3L, epochAt(today, 11), "Third secret"),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = currentMessages,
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

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
        awaitDebouncedSearchCounter("3 / 3")

        composeRule.onNodeWithTag("vault_thread_search_prev").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_counter").assertTextEquals("2 / 3")
        assertActiveMatchState("vault_thread_msg_2")

        // Appending an unrelated message preserves the user's active match index without jumping.
        composeRule.runOnIdle {
            currentMessages = currentMessages + itemAt(4L, epochAt(today, 12), "Unrelated update")
        }
        awaitDebouncedSearchCounter("2 / 3")
        assertActiveMatchState("vault_thread_msg_2")

        // Shrinking matches below the active index clamps cleanly to the last remaining match.
        composeRule.runOnIdle {
            currentMessages = listOf(itemAt(1L, epochAt(today, 9), "First secret"))
        }
        awaitDebouncedSearchCounter("1 / 1")
        assertActiveMatchState("vault_thread_msg_1")
    }

    @Test
    fun accessibility_headingsFocusImeActionLiveCounterAndMergedBubbleState() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val yesterday = today.minusDays(1)
        var openedDetailsId: Long? = null
        val messages =
            listOf(
                itemAt(1L, epochAt(yesterday, 10), "Yesterday secret 111"),
                itemAt(2L, epochAt(today, 9), "Today secret 222", subject = "Vault Subject"),
                itemAt(3L, epochAt(today, 14), "Latest secret 333", isOutbound = true),
            )
        setVaultConversationContent(messages = messages, onOpenMessageDetails = { openedDetailsId = it.messageMetaId })
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_thread_date_header_$yesterday")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("vault_thread_date_header_$today")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        val input = composeRule.onNodeWithTag("vault_thread_search_input").assertIsDisplayed().assertIsFocused()

        input.performTextInput("secret")
        awaitDebouncedSearchCounter("3 / 3")
        val counter = composeRule.onNodeWithTag("vault_thread_search_counter")
        counter
            .assertContentDescriptionEquals("Match 3 of 3")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        input.performImeAction()
        composeRule.waitForIdle()
        counter.assertTextEquals("1 / 3").assertContentDescriptionEquals("Match 1 of 3")

        input.performImeAction()
        composeRule.waitForIdle()
        counter.assertTextEquals("2 / 3").assertContentDescriptionEquals("Match 2 of 3")
        assertMergedActiveMatchWithTexts("vault_thread_msg_2", "Vault Subject", "Today secret 222")

        composeRule
            .onNodeWithTag("vault_msg_details_btn_2")
            .assertIsDisplayed()
            .assert(hasClickAction())
            .performClick()
        composeRule.waitForIdle()
        assertEquals(2L, openedDetailsId)

        input.performTextClearance()
        input.performTextInput("nomatchxyz")
        awaitDebouncedSearchCounter("0 / 0")
        counter
            .assertContentDescriptionEquals("No matches")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        input.performImeAction()
        composeRule.waitForIdle()
        counter.assertTextEquals("0 / 0").assertContentDescriptionEquals("No matches")
    }

    @Test
    fun conversationBubble_formatsTimestampUsingLocalLocaleAndRecomposesOnLocaleChange() {
        val context = RuntimeEnvironment.getApplication()
        val timestampMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val expectedFr = formatVaultReaderTimestamp(context = context, timestampMillis = timestampMillis, locale = Locale.FRANCE)
        val expectedUs = formatVaultReaderTimestamp(context = context, timestampMillis = timestampMillis, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        val messages = listOf(itemAt(1L, timestampMillis, "Locale sensitive bubble"))
        var localeTag by mutableStateOf("fr-FR")

        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    PrivateVaultConversationScreen(
                        thread = testThread(),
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
                        onUserInteraction = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertIsDisplayed()

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun assertMergedActiveMatchWithTexts(
        tag: String,
        vararg expectedSnippets: String,
    ) {
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(tag)) and
                    SemanticsMatcher("merged active match message content") { node ->
                        val texts =
                            node.config
                                .getOrNull(SemanticsProperties.Text)
                                ?.map { it.text }
                                .orEmpty()
                        node.config.getOrNull(SemanticsProperties.StateDescription) == "Current search match" &&
                            expectedSnippets.all { snippet -> texts.any { it.contains(snippet) } }
                    },
            ).assertIsDisplayed()
    }
}

private fun testThread(
    threadKey: String = "thread:10",
    title: String = "Alice Vance",
): PrivateVaultThreadSummary =
    PrivateVaultThreadSummary(
        threadKey = threadKey,
        threadId = 10L,
        address = "+15551112222",
        normalizedAddress = "+15551112222",
        displayTitle = title,
    )

private fun epochAt(
    date: LocalDate,
    hour: Int,
): Long =
    date
        .atTime(hour, 0)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

private fun itemAt(
    id: Long,
    timestampMillis: Long,
    body: String,
    subject: String? = null,
    isOutbound: Boolean = false,
): PrivateVaultConversationItem =
    PrivateVaultConversationItem(
        meta =
            MessageMetaRecord(
                messageMetaId = id,
                threadId = 10L,
                address = "+15551112222",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = "Alice Vance",
                previewSummary = body,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                isOutbound = isOutbound,
            ),
        bodyText = body,
        subject = subject,
        isOutbound = isOutbound,
        timestampMillis = timestampMillis,
    )

private fun buildLockedVaultFixture(timestampMillis: Long): Pair<MessageMetaRecord, ArchivedSmsEnvelopeEntity> {
    val msg =
        MessageMetaRecord(
            messageMetaId = 501L,
            threadId = 50L,
            address = "+15557778888",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = "Dana",
            previewSummary = "Classified payload",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )
    val envelope =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = 501L,
            originalProviderId = 1L,
            originalThreadId = 50L,
            address = "+15557778888",
            body = "Classified payload",
            dateMillis = timestampMillis,
            dateSentMillis = timestampMillis,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            read = true,
            seen = true,
            status = Telephony.Sms.STATUS_NONE,
            subject = null,
            serviceCenter = null,
            protocolId = null,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = 0,
            creator = null,
            person = null,
        )
    return msg to envelope
}
