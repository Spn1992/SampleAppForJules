package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.provider.Telephony
import android.view.View
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPresetResolver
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class ComposeScreenDualSimAndSegmentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
    }

    @Test
    fun `ComposeScreen displays 2 UCS-2 segments for 75-char Hindi draft and sends on selected SIM 2`() {
        val dispatchedSubIds = ArrayList<Int>()
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    dispatchedSubIds += subId
                }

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
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Airtel",
                            isDefaultSms = true,
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            carrierName = "Jio",
                            displayName = "Jio",
                            isDefaultSms = false,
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

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
            }

        val hindi75 = "नमस्ते आरव, मीटिंग 3 बजे शुरू होगी। कृपया समय पर जुड़ें और सभी नोट्स लाएं।!"
        assertEquals(75, hindi75.length)

        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = gateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        val viewModel =
            ComposeViewModel(
                savedStateHandle =
                    SavedStateHandle(
                        mapOf(
                            ComposeDestination::recipients.name to "+919820144120",
                            ComposeDestination::body.name to hindi75,
                        ),
                    ),
                smsRoleController = roleController,
                outboundSmsCustodyHandler = outboundHandler,
                activeSimProvider = simProvider,
                ioDispatcher = Dispatchers.Unconfined,
            )

        // Guardrail: external draft must never auto-send without explicit tap
        assertTrue(dispatchedSubIds.isEmpty())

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

        // 75-char Hindi string displays 2 SMS segments (Unicode) instead of 1
        composeRule.onNodeWithText("75 chars · 2 SMS (Unicode)").assertIsDisplayed()

        // Verify SIM selector chip exposes at least 48.dp x 48.dp touch bounds
        val simChipBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.SIM_CHIP)
                .fetchSemanticsNode()
                .touchBoundsInRoot
        val simChipWidthDp = with(composeRule.density) { simChipBounds.width.toDp() }
        val simChipHeightDp = with(composeRule.density) { simChipBounds.height.toDp() }
        assertTrue("SIM chip touch width ($simChipWidthDp) must be >= 48.dp", simChipWidthDp >= 48.dp)
        assertTrue("SIM chip touch height ($simChipHeightDp) must be >= 48.dp", simChipHeightDp >= 48.dp)

        val composeSimPng = File("/tmp/compose_sim_chip_screen.png")
        saveAllRootViewsScreenshot(composeSimPng)
        assertTrue("Compose SIM chip screenshot must be non-empty", composeSimPng.length() > 1024)

        // Select SIM 2 · Jio via the SIM chip dropdown
        composeRule.onNodeWithTag(ComposeTestTags.SIM_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SIM 2 · Jio").performClick()
        composeRule.waitForIdle()

        // Tap Send -> passes subscriptionId = 2 and records Telephony.Sms.SUBSCRIPTION_ID = 2
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(2), dispatchedSubIds)
        assertEquals(1, smsProvider.insertedRows.size)
        val row = smsProvider.insertedRows.single()
        assertEquals(2, row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID).toInt())
        assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, row.getAsInteger(Telephony.Sms.TYPE).toInt())
    }

    @Test
    fun `ComposeScreen opens Schedule send sheet with presets and captures Stitch screenshot`() {
        val scheduledRequests = ArrayList<Long>()
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Airtel",
                            isDefaultSms = true,
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            carrierName = "Jio",
                            displayName = "Jio",
                            isDefaultSms = false,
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

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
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
                        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
        val viewModel =
            ComposeViewModel(
                savedStateHandle =
                    SavedStateHandle(
                        mapOf(
                            ComposeDestination::recipients.name to "+91 98201 44120",
                            ComposeDestination::body.name to "Happy Diwali! Wishing you and your family health and prosperity.",
                        ),
                    ),
                smsRoleController = roleController,
                outboundSmsCustodyHandler = outboundHandler,
                activeSimProvider = simProvider,
                ioDispatcher = Dispatchers.Unconfined,
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+91 98201 44120",
                            body = "Happy Diwali! Wishing you and your family health and prosperity.",
                            isSmsRoleHeld = true,
                            availableSims = simProvider.getActiveSims(),
                            selectedSubscriptionId = 1,
                            hasReadPhoneStatePermission = true,
                            showScheduleSheet = true,
                            selectedPreset = SchedulePresetOption.TOMORROW_MORNING,
                            customScheduledEpochMillis =
                                ScheduleSendPresetResolver
                                    .resolvePreset(
                                        ScheduleSendPreset.TOMORROW_MORNING,
                                    ).epochMillis,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onConfirmSimPermissionRequest = {},
                    onDismissSimPermissionRationale = {},
                    onSendClick = {},
                    onScheduleClick = {},
                    onDismissScheduleSheet = {},
                    onSelectSchedulePreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmScheduleClick = { scheduledRequests += 1L },
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_SHEET).assertIsDisplayed()
        composeRule.onAllNodesWithText("Schedule send").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_PRESET_TONIGHT).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_PRESET_TOMORROW).assertIsDisplayed()
        composeRule.onNodeWithText("Tomorrow morning", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Pick date & time").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON).assertIsDisplayed()

        val confirmBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON)
                .fetchSemanticsNode()
                .boundsInRoot
        val confirmHeightDp = with(composeRule.density) { confirmBounds.height.toDp() }
        assertTrue("Confirm schedule button height ($confirmHeightDp) must be >= 48.dp", confirmHeightDp >= 48.dp)

        val screenshotFile = File("/tmp/compose_schedule_sheet.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Compose schedule sheet screenshot must be non-empty", screenshotFile.length() > 1024)

        composeRule.onNodeWithTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, scheduledRequests.size)

        // Verify ViewModel can toggle schedule sheet without auto-sending
        viewModel.onOpenScheduleSheet()
        assertTrue(viewModel.uiState.value.showScheduleSheet)
    }

    @Suppress("LongMethod")
    @Test
    fun `ComposeScreen role warning banner exposes polite live region when default SMS role is not held`() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = false,
                            recipients = "+919820144120",
                            body = "Draft text",
                        ),
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onAttachClick = {},
                    onRemoveAttachment = {},
                    onSendClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.ROLE_WARNING_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(ComposeTestTags.ROLE_WARNING_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun `ComposeScreen shows contact autocomplete suggestions, selects recipient, and captures Stitch screenshot`() {
        val fakeContacts =
            listOf(
                ContactSummary(
                    displayName = "Ananya Sharma",
                    phoneNumber = "+91 98201 44510",
                    phoneTypeLabel = "Mobile",
                ),
                ContactSummary(
                    displayName = "Anand Verma",
                    phoneNumber = "+91 98112 77320",
                    phoneTypeLabel = "Work",
                ),
                ContactSummary(
                    displayName = "Ananya Mehta",
                    phoneNumber = "+91 99001 23456",
                    phoneTypeLabel = "Mobile",
                ),
            )
        val viewModel = buildContactAutocompleteViewModel(fakeContacts)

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

        // Type "Anan" in the To field -> anchored suggestion card appears
        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("Anan")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS + 50L))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_SUGGESTIONS_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("Ananya Sharma").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98201 44510 · Mobile").assertIsDisplayed()
        composeRule.onNodeWithText("Anand Verma").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98112 77320 · Work").assertIsDisplayed()
        composeRule.onNodeWithText("Ananya Mehta").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.OPEN_SYSTEM_CONTACTS_BUTTON).assertIsDisplayed()

        val screenshotFile = File("/tmp/compose_recipient_picker.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Compose recipient picker screenshot must be non-empty", screenshotFile.length() > 1024)

        // Tap first suggestion -> populates phone number and dismisses card
        composeRule.onNodeWithTag(ComposeTestTags.contactSuggestionRow(0)).performClick()
        composeRule.waitForIdle()

        assertEquals("+91 98201 44510", viewModel.uiState.value.recipients)
        assertTrue(
            viewModel.uiState.value.contactSuggestions
                .isEmpty(),
        )

        // Picked contact with multiple phone numbers shows chooser dialog and appends chosen number
        viewModel.onPickedContactUri(Uri.parse("content://com.android.contacts/contacts/201"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag("compose_multi_number_option_1").performClick()
        composeRule.waitForIdle()

        assertEquals("+91 98201 44510, +91 98112 77320", viewModel.uiState.value.recipients)
    }

    private fun buildContactAutocompleteViewModel(fakeContacts: List<ContactSummary>): ComposeViewModel {
        val contactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> =
                    fakeContacts
                        .filter {
                            it.displayName.contains(query, ignoreCase = true) ||
                                it.phoneNumber.contains(query, ignoreCase = true)
                        }.take(limit)

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = listOf(fakeContacts[0], fakeContacts[1])
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio", isDefaultSms = true),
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

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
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
                        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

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

    @Test
    fun `ComposeScreen shows contacts rationale dialog when READ_CONTACTS is denied`() {
        val deniedResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = false

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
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
                        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
        val viewModel =
            ComposeViewModel(
                savedStateHandle = SavedStateHandle(),
                smsRoleController = roleController,
                outboundSmsCustodyHandler = outboundHandler,
                contactsResolver = deniedResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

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

        // Manual typing works without suggestions when permission is denied
        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("+919820144120")
        composeRule.waitForIdle()
        assertTrue(
            viewModel.uiState.value.contactSuggestions
                .isEmpty(),
        )

        // Tapping trailing picker button opens rationale dialog
        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Access contacts to find recipients").assertIsDisplayed()

        // Dismissing rationale keeps manual recipient intact
        composeRule.onNodeWithText("Not now").performClick()
        composeRule.waitForIdle()
        assertEquals("+919820144120", viewModel.uiState.value.recipients)
    }

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }

    class RecordingSmsProvider : ContentProvider() {
        private var nextId = 1L
        val insertedRows = ArrayList<ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val row =
                ContentValues(values ?: ContentValues()).apply {
                    put(Telephony.Sms._ID, id)
                }
            insertedRows += row
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(Telephony.Sms._ID))

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
