package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ2InboxA11yDeliveryAndMultiSelectTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun roleBannerInactiveTitle_hasHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = false,
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 1,
                            vaultMessageCount = 3,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = false,
                            recycleBinMessageCount = 2,
                            recycleBinMmsCount = 0,
                            recycleBinLeadItemTitle = null,
                            hiddenThreads = emptyList(),
                        ),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }

        composeRule
            .onNodeWithText("Default SMS role paused")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun threadSearchBar_usesPrivateSmsSearchFieldWithPersistentLabelAndClear() {
        var latestQuery = ""
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadSearchTopBar(
                    query = "invoice",
                    matchCount = 2,
                    activeMatchIndex = 0,
                    hasMoreOlderMessages = false,
                    isLoadingOlderMessages = false,
                    onQueryChange = { latestQuery = it },
                    onCloseClick = {},
                    onPreviousMatchClick = {},
                    onNextMatchClick = {},
                    onLoadOlderClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_thread_search_input").assertIsDisplayed()
        composeRule.onNodeWithText("Search in thread").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_thread_search_clear").assertIsDisplayed().performClick()
        assertEquals("", latestQuery)
    }

    @Test
    fun statusBanners_exposeAccessibleLiveRegions() {
        val state =
            sampleConversationState().copy(
                actionFeedbackMessage = "Message copied",
                mmsStatusMessage = "MMS attachment exceeds carrier limit",
                scheduleConfirmationMessage = "Scheduled for tomorrow 9:00 AM",
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }

        composeRule
            .onNodeWithTag("conversation_action_feedback_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Message copied")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_mms_status_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("MMS attachment exceeds carrier limit")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule
            .onNodeWithTag("conversation_schedule_confirmation_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Scheduled for tomorrow 9:00 AM")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun scheduleSheet_rendersAsModalBottomSheet() {
        val scheduleState = sampleConversationState().copy(showScheduleSheet = true, replyDraft = "Hello")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = scheduleState)
            }
        }
        composeRule.onNodeWithTag("conversation_schedule_scrim").assertIsDisplayed()
    }

    @Test
    fun customFolderDialog_migratedToMySmsModalDialog() {
        var selectedFolder: String? = null
        val folderState =
            sampleConversationState().copy(
                showCustomFolderDialog = true,
                customFolders = listOf("Bills", "Travel"),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = folderState,
                    onSelectCustomFolder = { selectedFolder = it },
                )
            }
        }

        composeRule.onNodeWithTag("custom_folder_picker_card").assertIsDisplayed()
        composeRule
            .onNodeWithText("Choose or create folder")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("custom_folder_name_input").performTextInput("Receipts")
        composeRule.onNodeWithTag("custom_folder_save_button").performClick()
        assertEquals("Receipts", selectedFolder)
    }

    @Test
    fun mmsPhotoViewerDialog_failedLoadUsesAccessibleStatePlaceholder() {
        val part =
            ThreadMmsPart(
                partId = 42L,
                contentType = "image/jpeg",
                partUri = Uri.parse("content://mms/part/42"),
                filename = "broken.jpg",
            )
        composeRule.setContent {
            MySmsTheme {
                MmsPhotoViewerDialog(
                    part = part,
                    onDismiss = {},
                    onShareClick = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            ShadowLooper.idleMainLooper()
            val displayed =
                composeRule
                    .onAllNodesWithText("Unable to load photo")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            if (!displayed) {
                Thread.sleep(15)
            }
            displayed
        }
        composeRule.onNodeWithText("Unable to load photo").assertIsDisplayed()
    }

    @Test
    fun outboundDeliveryStatus_rendersDeliveredPendingAndFailedIndicators() {
        val messages =
            evaluateSampleMessages(
                listOf(
                    IncomingSms("out-delivered", "+919876543210", "Delivered text", 1000L, "10:00 AM"),
                    IncomingSms("out-pending", "+919876543210", "Pending text", 2000L, "10:01 AM"),
                    IncomingSms("out-failed-report", "+919876543210", "Delivery failed text", 3000L, "10:02 AM"),
                ),
            )
        val outboundMeta =
            mapOf(
                "out-delivered" to
                    OutboundMessageMeta(
                        providerUri = "content://sms/1",
                        status = OutboundMessageStatus.SENT,
                        deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                    ),
                "out-pending" to
                    OutboundMessageMeta(
                        providerUri = "content://sms/2",
                        status = OutboundMessageStatus.SENT,
                        deliveryReportStatus = SmsDeliveryReportStatus.PENDING,
                    ),
                "out-failed-report" to
                    OutboundMessageMeta(
                        providerUri = "content://sms/3",
                        status = OutboundMessageStatus.SENT,
                        deliveryReportStatus = SmsDeliveryReportStatus.FAILED,
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        sampleConversationState(messages = messages).copy(
                            outboundMetaByMessageId = outboundMeta,
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("delivery_status_indicator_out-delivered", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithTag("delivery_status_indicator_out-pending", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithTag("delivery_status_indicator_out-failed-report", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        composeRule.onNodeWithText("10:00 AM · Delivered", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("10:01 AM · Sent · Pending", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("10:02 AM · Delivery failed", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun outboundMmsDeliveryStatus_rendersDeliveredPendingAndFailedIndicatorsFromHydratedRecords() {
        val baseRecord =
            com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord(
                providerId = 101L,
                threadId = 9L,
                address = "+919876543210",
                body = "Photo delivered",
                timestampEpochMs = 1000L,
                smsType = android.provider.Telephony.Sms.MESSAGE_TYPE_SENT,
                subId = 1,
                isRead = true,
                isMms = true,
                mmsStatus = com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus.RETRIEVED.wireOctet,
                mmsDeliveryReport = com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers.BOOL_YES,
            )
        val records =
            listOf(
                baseRecord to "11:00 AM",
                baseRecord.copy(providerId = 102L, body = "Photo pending", timestampEpochMs = 2000L, mmsStatus = 0) to "11:01 AM",
                baseRecord.copy(
                    providerId = 103L,
                    body = "Photo expired",
                    timestampEpochMs = 3000L,
                    mmsStatus = com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus.EXPIRED.wireOctet,
                ) to "11:02 AM",
            )
        val messages =
            evaluateSampleMessages(
                records.map { (rec, time) -> IncomingSms(rec.stableMessageId, rec.address, rec.body, rec.timestampEpochMs, time) },
            )
        val outboundMeta =
            records.associate { (rec, _) ->
                rec.stableMessageId to
                    OutboundMessageMeta(
                        providerUri = "content://mms/${rec.providerId}",
                        status = OutboundMessageStatus.SENT,
                        deliveryReportStatus = rec.deliveryReportStatus,
                    )
            }
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleConversationState(messages = messages).copy(outboundMetaByMessageId = outboundMeta),
                )
            }
        }

        composeRule.onNodeWithText("11:00 AM · Delivered", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("11:01 AM · Sent · Pending", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("11:02 AM · Delivery failed", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun multiSelectTopBar_batchDeleteDialogAndUndoBanner_workEndToEnd() {
        var cleared = false
        var batchStarred = false
        var batchDeleted = false
        var undone = false
        val state =
            sampleConversationState().copy(
                selectedMessageIds = setOf("m1"),
                pendingUndoAction =
                    ConversationUndoAction.BatchStar(
                        messageIds = setOf("m1"),
                        appliedStarred = true,
                        summaryMessage = "Starred 1 message",
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onClearMessageSelection = { cleared = true },
                    onBatchToggleStarSelected = { batchStarred = true },
                    onBatchDeleteSelected = { batchDeleted = true },
                    onUndoLastAction = { undone = true },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_multiselect_top_bar").assertIsDisplayed()
        composeRule
            .onNodeWithTag("multiselect_count_label")
            .assertTextContains("1 selected")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("sms_bubble_m1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()

        composeRule.onNodeWithTag("multiselect_star_btn").performClick()
        assertTrue(batchStarred)

        composeRule.onNodeWithTag("multiselect_delete_btn").performClick()
        composeRule.onNodeWithTag("conversation_batch_delete_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("batch_delete_confirm_btn").performClick()
        assertTrue(batchDeleted)

        composeRule.onNodeWithTag("conversation_undo_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_undo_btn").performClick()
        assertTrue(undone)

        composeRule.onNodeWithTag("multiselect_clear_btn").performClick()
        assertTrue(cleared)
    }

    @Test
    fun multiSelectUiState_computedPropertiesMatchSelection() {
        val state =
            sampleConversationState().copy(
                selectedMessageIds = setOf("m1", "m2"),
                starredMessageIds = setOf("m1", "m2"),
            )
        assertEquals(2, state.selectedCount)
    }

    private fun evaluateSampleMessages(messages: List<IncomingSms>): List<EvaluatedSmsMessage> =
        runBlocking { repository.evaluateAndPersistBatch(messages) }

    private fun sampleConversationState(
        messages: List<EvaluatedSmsMessage> =
            evaluateSampleMessages(
                listOf(
                    IncomingSms("m1", "+919876543210", "Hello there", 1000L, "10:00 AM"),
                    IncomingSms("m2", "+919876543210", "How are you?", 2000L, "10:01 AM"),
                ),
            ),
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919876543210"),
            messages = messages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            selectedDestination = SmsCategory.PROMOTIONS,
            selectedScope = RuleScope.SIMILAR_MESSAGES,
        )
}
