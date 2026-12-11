package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeRecipientPickerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = 34
        override fun isSmsRoleAvailable(): Boolean = true
        override fun isSmsRoleHeld(): Boolean = true
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent(): Intent = Intent()
        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val sentAddresses = mutableListOf<String>()
        val sentBodies = mutableListOf<String>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentAddresses += destinationAddress
            sentBodies += body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private val noOpNotifications = object : SmsNotificationDispatcher {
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

        override fun notifyFailedMessage(messageUri: Uri?, recipient: String) = Unit
    }

    private val noOpSorter = object : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))
        override fun syncAuthorizationState() = Unit
        override fun startInitialSortIfAuthorized() = Unit
        override fun refreshInboxIfAuthorized() = Unit
    }

    private class FakeContactDirectoryProvider(
        private val granted: Boolean,
        private val contacts: List<ContactSuggestion>,
    ) : ContactDirectoryProvider {
        override fun hasReadContactsPermission(): Boolean = granted
        override fun searchContacts(query: String, limit: Int): List<ContactSuggestion> {
            if (!granted) return emptyList()
            val q = query.trim().lowercase()
            return contacts.filter {
                it.displayName.lowercase().contains(q) || it.phoneNumber.lowercase().contains(q)
            }.take(limit)
        }
    }

    @Test
    fun selectingContactSuggestionAddsChipAndSendsToSelectedContact() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = RecordingSmsTransportGateway()
        val custody = OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = noOpNotifications,
            backgroundInboxSorter = noOpSorter,
        )
        val contacts = FakeContactDirectoryProvider(
            granted = true,
            contacts = listOf(
                ContactSuggestion("c1", "Aarav Sharma", "+919820100101"),
                ContactSuggestion("c2", "Meera Nair", "+919820100202"),
            ),
        )
        val viewModel = ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            contactDirectoryProvider = contacts,
            ioDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onSelectContactSuggestion = viewModel::onSelectContactSuggestion,
                    onCommitTypedRecipient = viewModel::onCommitTypedRecipient,
                    onRemoveRecipientChip = viewModel::onRemoveRecipientChip,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("Aarav")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("contact_suggestion_c1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recipient_chip_+919820100101").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).performTextInput("On my way")
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("+919820100101"), gateway.sentAddresses)
        assertEquals(listOf("On my way"), gateway.sentBodies)
    }

    @Test
    fun withoutContactsPermissionUserCanStillTypeShortCodeOrRequestRationale() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = RecordingSmsTransportGateway()
        val custody = OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = noOpNotifications,
            backgroundInboxSorter = noOpSorter,
        )
        val contacts = FakeContactDirectoryProvider(granted = false, contacts = emptyList())
        val viewModel = ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            contactDirectoryProvider = contacts,
            ioDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onCommitTypedRecipient = viewModel::onCommitTypedRecipient,
                    onRequestContactsPermissionRationale = viewModel::onRequestContactsPermissionRationale,
                    onDismissContactsPermissionRationale = viewModel::dismissContactsPermissionRationale,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Not now").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("1909")
        composeRule.onNodeWithTag(ComposeTestTags.ADD_TYPED_RECIPIENT_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.selectedRecipients.any { it.address == "1909" })
    }
}
