package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import android.provider.Telephony
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultDateHeadersAndSearchUiTest {
    @get:Rule
    val composeRule = createComposeRule()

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

    private fun assertActiveMatchState(tag: String) {
        composeRule.onNodeWithTag(tag).assert(
            SemanticsMatcher("active match state") { node ->
                node.config.getOrNull(SemanticsProperties.StateDescription) == "Current search match"
            },
        )
    }

    private fun setVaultConversationContent(
        messages: List<PrivateVaultConversationItem>,
        onUserInteraction: () -> Unit = {},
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
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    onUserInteraction = onUserInteraction,
                )
            }
        }
    }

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

        val counter = composeRule.onNodeWithTag("vault_thread_search_counter")
        counter.assertIsDisplayed().assertTextEquals("3 / 3")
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
        composeRule.waitForIdle()
        counter.assertTextEquals("0 / 0")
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
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_counter").assertTextEquals("1 / 1")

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
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_counter").assertTextEquals("1 / 1")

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
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Close search").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Clear search").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Previous match").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Next match").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("vault_thread_search_counter").assertIsDisplayed().assertTextEquals("1 / 1")
    }
}
