package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN643ComposeQuickReplyManagerTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun composeInlineManager_updatesStripLiveReordersAndPreservesDraftText() {
        val dao = FakeComposeMetadataDao()
        val viewModel = buildViewModel(dao)
        viewModel.onBodyChanged("Keep my active compose draft")

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onInsertQuickReplyTemplate = viewModel::onInsertQuickReplyTemplate,
                    onAddQuickReplyTemplate = viewModel::onAddQuickReplyTemplate,
                    onEditQuickReplyTemplate = viewModel::onEditQuickReplyTemplate,
                    onDeleteQuickReplyTemplate = viewModel::onDeleteQuickReplyTemplate,
                    onReorderQuickReplyTemplate = viewModel::onReorderQuickReplyTemplate,
                    onResetQuickReplyTemplates = viewModel::onResetQuickReplyTemplatesToDefaults,
                )
            }
        }

        // Expand strip and open Manage sheet
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.QUICK_REPLY_MANAGE_CHIP)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Verify TalkBack labels & boundary disabling
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(0))
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply On my way up")
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(0))
            .assertIsEnabled()
            .assertContentDescriptionEquals("Move quick reply On my way down")
            .performClick()
        composeRule.waitForIdle()

        // Edit index 0 ("Call you back shortly" -> "Calling in 5 mins")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.editButton(0)).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Calling in 5 mins")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Dismiss sheet and verify live strip + preserved draft
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DONE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("Keep my active compose draft", viewModel.uiState.value.body)
        assertEquals(
            "Calling in 5 mins",
            viewModel.uiState.value.quickReplyTemplates
                .first(),
        )
        composeRule.onNodeWithText("Calling in 5 mins").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun composeInlineManager_recoversFromEmptyListViaManageChip() {
        val dao =
            FakeComposeMetadataDao(
                initial =
                    mapOf(
                        CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES to
                            AppMetadataEntity(
                                metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                                metadataValue = "[]",
                                createdAtEpochMillis = 1L,
                                updatedAtEpochMillis = 1L,
                            ),
                    ),
            )
        val viewModel = buildViewModel(dao)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onInsertQuickReplyTemplate = viewModel::onInsertQuickReplyTemplate,
                    onAddQuickReplyTemplate = viewModel::onAddQuickReplyTemplate,
                    onEditQuickReplyTemplate = viewModel::onEditQuickReplyTemplate,
                    onDeleteQuickReplyTemplate = viewModel::onDeleteQuickReplyTemplate,
                    onReorderQuickReplyTemplate = viewModel::onReorderQuickReplyTemplate,
                    onResetQuickReplyTemplates = viewModel::onResetQuickReplyTemplatesToDefaults,
                )
            }
        }

        assertEquals(emptyList<String>(), viewModel.uiState.value.quickReplyTemplates)
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_MANAGE_CHIP).assertIsDisplayed().performClick()

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Fresh template")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DONE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("Fresh template"), viewModel.uiState.value.quickReplyTemplates)
        composeRule.onNodeWithTag(ComposeTestTags.quickReplyChip(0)).assertIsDisplayed()
        composeRule.onNodeWithText("Fresh template").assertIsDisplayed()
    }

    @Test
    fun composeInlineManager_hidesManageChipDuringSendCountdown() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+15551234567",
                            body = "Countdown message",
                            isSmsRoleHeld = true,
                            pendingSmsSendCountdownSeconds = 5,
                            quickReplyTemplates = listOf("On my way"),
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onAddQuickReplyTemplate = {},
                    onEditQuickReplyTemplate = { _, _ -> },
                    onDeleteQuickReplyTemplate = {},
                    onReorderQuickReplyTemplate = { _, _ -> },
                    onResetQuickReplyTemplates = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_MANAGE_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertDoesNotExist()
    }

    @Test
    fun composeInlineManager_surfacesPersistenceErrorWithRetryAndRecovers() {
        val dao = FakeComposeMetadataDao()
        val viewModel = buildViewModel(dao)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onInsertQuickReplyTemplate = viewModel::onInsertQuickReplyTemplate,
                    onAddQuickReplyTemplate = viewModel::onAddQuickReplyTemplate,
                    onEditQuickReplyTemplate = viewModel::onEditQuickReplyTemplate,
                    onDeleteQuickReplyTemplate = viewModel::onDeleteQuickReplyTemplate,
                    onReorderQuickReplyTemplate = viewModel::onReorderQuickReplyTemplate,
                    onResetQuickReplyTemplates = viewModel::onResetQuickReplyTemplatesToDefaults,
                    onRetryQuickReplyMutation = viewModel::onRetryQuickReplyMutation,
                    onDismissQuickReplyError = viewModel::onDismissQuickReplyError,
                )
            }
        }

        // Open strip and verify pinned Manage chip is immediately visible without horizontal scrolling
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_MANAGE_CHIP).assertIsDisplayed().performClick()

        // Simulate store failure on add
        dao.failNextWrite = IllegalStateException("Disk full")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Saved after retry")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Previous list preserved and inline error banner with Retry displayed
        assertEquals(
            false,
            viewModel.uiState.value.quickReplyTemplates
                .contains("Saved after retry"),
        )
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Retry succeeds and clears error banner
        assertEquals(
            true,
            viewModel.uiState.value.quickReplyTemplates
                .contains("Saved after retry"),
        )
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_BANNER).assertDoesNotExist()
    }

    private fun buildViewModel(dao: AppMetadataDao): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val noOpGateway =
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
            }
        val noOpNotifications =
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
            }
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = noOpGateway,
                    notificationDispatcher = noOpNotifications,
                    backgroundInboxSorter = noOpSorter,
                ),
            appMetadataDao = dao,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class FakeComposeMetadataDao(
        initial: Map<String, AppMetadataEntity> = emptyMap(),
        var failNextWrite: Throwable? = null,
    ) : AppMetadataDao {
        private val entries = MutableStateFlow(initial)

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            failNextWrite?.let { error ->
                failNextWrite = null
                throw error
            }
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            failNextWrite?.let { error ->
                failNextWrite = null
                throw error
            }
            entries.value = entries.value - key
        }
    }
}
