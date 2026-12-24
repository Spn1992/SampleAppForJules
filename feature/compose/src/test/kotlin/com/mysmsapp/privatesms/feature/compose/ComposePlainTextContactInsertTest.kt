package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ComposePlainTextContactInsertTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `Compose AttachmentPickerMenu renders Contact as text (SMS) alongside Contact card (MMS)`() {
        var textClicks = 0
        var cardClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onFallbackAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = { cardClicks++ },
                    onAttachDocumentClick = {},
                    testTags = ComposeAttachPickerMenuTestTags,
                    onInsertContactTextClick = { textClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.ATTACH_MENU_CONTACT_TEXT)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact as text (SMS)").assertIsDisplayed()

        composeRule
            .onNodeWithTag(ComposeTestTags.ATTACH_MENU_CONTACT)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact card (MMS)").assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_CONTACT_TEXT).performClick()
        assertEquals(1, textClicks)
        assertEquals(0, cardClicks)
    }

    @Test
    fun `onPickedContactForTextInsert appends formatted contact to empty and non-empty drafts in SMS mode`() {
        val singleContactUri = Uri.parse("content://com.android.contacts/contacts/101")
        val blankNameUri = Uri.parse("content://com.android.contacts/contacts/102")
        val viewModel =
            buildViewModel(
                resolvedContactsByUri =
                    mapOf(
                        singleContactUri to
                            listOf(
                                ContactSummary(
                                    displayName = "Ananya Sharma",
                                    phoneNumber = "+91 98201 44510",
                                ),
                            ),
                        blankNameUri to
                            listOf(
                                ContactSummary(
                                    displayName = "",
                                    phoneNumber = "+91 98112 77320",
                                ),
                            ),
                    ),
            )

        viewModel.onPickedContactForTextInsert(singleContactUri)
        assertEquals("Ananya Sharma: +91 98201 44510", viewModel.uiState.value.body)
        assertTrue(
            viewModel.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertFalse(viewModel.uiState.value.isMmsMode)

        // Non-empty draft without trailing space gets a space separator
        viewModel.onPickedContactForTextInsert(blankNameUri)
        assertEquals("Ananya Sharma: +91 98201 44510 +91 98112 77320", viewModel.uiState.value.body)
        assertTrue(
            viewModel.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertFalse(viewModel.uiState.value.isMmsMode)

        // Non-empty draft ending in newline preserves newline separator
        viewModel.onBodyChanged("Call her:\n")
        viewModel.onPickedContactForTextInsert(singleContactUri)
        assertEquals("Call her:\nAnanya Sharma: +91 98201 44510", viewModel.uiState.value.body)
        assertTrue(
            viewModel.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertFalse(viewModel.uiState.value.isMmsMode)
    }

    @Test
    fun `onPickedContactForTextInsert shows error without modifying draft when contact has no phone number`() {
        val noPhoneUri = Uri.parse("content://com.android.contacts/contacts/404")
        val viewModel = buildViewModel(resolvedContactsByUri = mapOf(noPhoneUri to emptyList()))
        viewModel.onBodyChanged("Existing draft")

        viewModel.onPickedContactForTextInsert(noPhoneUri)

        assertEquals("Existing draft", viewModel.uiState.value.body)
        assertTrue(
            viewModel.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertTrue(viewModel.uiState.value.isStatusError)
        assertEquals(
            ComposeUiText.Resource(R.string.compose_contact_no_phone_number),
            viewModel.uiState.value.statusText,
        )
    }

    @Test
    fun `onPickedContactForTextInsert reuses multi-number dialog and inserts chosen number into body`() {
        val multiUri = Uri.parse("content://com.android.contacts/contacts/201")
        val choices =
            listOf(
                ContactSummary(
                    displayName = "Anand Verma",
                    phoneNumber = "+91 98112 77320",
                    phoneTypeLabel = "Work",
                ),
                ContactSummary(
                    displayName = "Anand Verma",
                    phoneNumber = "+91 98112 00001",
                    phoneTypeLabel = "Home",
                ),
            )
        val viewModel = buildViewModel(resolvedContactsByUri = mapOf(multiUri to choices))
        viewModel.onBodyChanged("Reach out to")

        composeRule.setContent {
            MySmsTheme {
                ComposeRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onMessageSent = {},
                )
            }
        }
        composeRule.waitForIdle()

        viewModel.onPickedContactForTextInsert(multiUri)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag("compose_multi_number_option_1").performClick()
        composeRule.waitForIdle()

        assertEquals("Reach out to Anand Verma: +91 98112 00001", viewModel.uiState.value.body)
        assertTrue(
            viewModel.uiState.value.selectedRecipients
                .isEmpty(),
        )
        assertTrue(
            viewModel.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertFalse(viewModel.uiState.value.isMmsMode)
        assertTrue(
            viewModel.uiState.value.multiNumberContactChoices
                .isEmpty(),
        )
    }

    private fun buildViewModel(resolvedContactsByUri: Map<Uri, List<ContactSummary>>): ComposeViewModel {
        val contactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> =
                    resolvedContactsByUri[contactUri].orEmpty()
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Jio",
                            displayName = "Jio",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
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
        val outboundHandler =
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
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = outboundHandler,
            activeSimProvider = simProvider,
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
