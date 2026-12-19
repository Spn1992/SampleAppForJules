package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAl3ComposeParityTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `ComposeAttachmentValidator allows contacts vCard URI while blocking raw contacts provider URIs`() {
        assertTrue(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.android.contacts/contacts/as_vcard/0r1-ABC123",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.android.contacts/contacts/1",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.android.contacts/contacts/as_vcard/",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.android.contacts/contacts/as_vcard/a/b",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.android.contacts/contacts/as_vcard/../1",
            ),
        )
    }

    @Test
    fun `ComposeViewModel onAddAttachments stages multiple photos in one batch and deduplicates existing URIs`() {
        val uri1 = Uri.parse("content://media/external/images/media/101")
        val uri2 = Uri.parse("content://media/external/images/media/102")
        val uri3 = Uri.parse("content://media/external/images/media/103")
        val loader =
            FakeMultiUriLoader(
                mapOf(
                    uri1.toString() to
                        DraftMmsAttachment(
                            uri = uri1.toString(),
                            contentType = "image/jpeg",
                            displayName = "one.jpg",
                            sizeBytes = 2_048L,
                        ),
                    uri2.toString() to
                        DraftMmsAttachment(
                            uri = uri2.toString(),
                            contentType = "image/jpeg",
                            displayName = "two.jpg",
                            sizeBytes = 3_072L,
                        ),
                    uri3.toString() to
                        DraftMmsAttachment(
                            uri = uri3.toString(),
                            contentType = "image/jpeg",
                            displayName = "three.jpg",
                            sizeBytes = 4_096L,
                        ),
                ),
            )
        val vm = buildViewModel(attachmentLoader = loader)

        vm.stageSharedAttachmentUris(listOf(uri1, uri2, uri1, uri3))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 3 && vm.uiState.value.mmsBudget != null
        }

        assertEquals(
            listOf("one.jpg", "two.jpg", "three.jpg"),
            vm.uiState.value.pendingAttachments
                .map { it.displayName },
        )

        // Adding already-staged URIs does not create duplicates
        vm.stageSharedAttachmentUris(listOf(uri2, uri3))
        composeRule.waitForIdle()
        assertEquals(3, vm.uiState.value.pendingAttachments.size)
    }

    @Test
    fun `ComposeAttachPickerMenu shows Photos & videos, Contact, and Audio & files when contact action is wired`() {
        var mediaClicks = 0
        var contactClicks = 0
        var fileClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onAttachVisualMediaClick = { mediaClicks++ },
                    onAttachContactClick = { contactClicks++ },
                    onAttachDocumentClick = { fileClicks++ },
                    onFallbackAttachClick = {},
                    testTags = ComposeAttachPickerMenuTestTags,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_MEDIA).assertIsDisplayed()
        composeRule.onNodeWithText("Photos & videos").assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.ATTACH_MENU_CONTACT)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_FILES).assertIsDisplayed()
        composeRule.onNodeWithText("Audio & files").assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_CONTACT).performClick()
        assertEquals(1, contactClicks)
        assertEquals(0, mediaClicks)
        assertEquals(0, fileClicks)
    }

    @Test
    fun `ComposeAttachPickerMenu hides Contact item when onAttachContactClick is null`() {
        var fileClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = null,
                    onAttachDocumentClick = { fileClicks++ },
                    onFallbackAttachClick = {},
                    testTags = ComposeAttachPickerMenuTestTags,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_MEDIA).assertIsDisplayed()
        composeRule.onAllNodesWithTag(ComposeTestTags.ATTACH_MENU_CONTACT).assertCountEquals(0)
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_FILES).assertIsDisplayed()
        composeRule.onNodeWithText("Audio & contact card").assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_FILES).performClick()
        assertEquals(1, fileClicks)
    }

    @Test
    fun `ComposeViewModel loadRecentContacts rethrows CancellationException instead of swallowing it`() {
        var getAllCalls = 0
        val cancellingDao =
            object : InboxThreadSummaryDao {
                override suspend fun getAll(): List<InboxThreadSummaryEntity> {
                    getAllCalls += 1
                    throw CancellationException("Simulated cancellation")
                }

                override suspend fun countAll(): Int = 0

                override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) = Unit

                override suspend fun updateUnreadCount(
                    threadKey: String,
                    unreadCount: Int,
                    updatedAtEpochMs: Long,
                ) = Unit

                override suspend fun clearAll() = Unit
            }
        var lookupCalled = false
        val trackingResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary> {
                    lookupCalled = true
                    return emptyMap()
                }

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        val vm =
            buildViewModel(
                contactsResolver = trackingResolver,
                customThreadDao = cancellingDao,
            )

        composeRule.waitUntil(timeoutMillis = 3_000L) { getAllCalls == 1 }
        composeRule.waitForIdle()
        assertFalse("CancellationException should abort coroutine before lookup", lookupCalled)
        assertTrue(
            vm.uiState.value.recentContacts
                .isEmpty(),
        )
    }

    @Test
    fun `ComposeViewModel loads up to 8 deduplicated recent phone contacts and excludes selected`() {
        runBlocking {
            val dao = db.inboxThreadSummaryDao()
            val entities =
                listOf(
                    threadSummary(1L, "AD-HDFCBK-S", 1_000_020L),
                    threadSummary(2L, "+919820100101", 1_000_019L),
                    threadSummary(3L, "9820100101", 1_000_018L), // duplicate of +919820100101
                    threadSummary(4L, "+919820100102", 1_000_017L),
                    threadSummary(5L, "VK-OTPMSG-T", 1_000_016L),
                    threadSummary(6L, "+919820100103", 1_000_015L),
                    threadSummary(7L, "+919820100104", 1_000_014L),
                    threadSummary(8L, "+919820100105", 1_000_013L),
                    threadSummary(9L, "+919820100106", 1_000_012L),
                    threadSummary(10L, "+919820100107", 1_000_011L),
                    threadSummary(11L, "+919820100108", 1_000_010L),
                    threadSummary(12L, "+919820100109", 1_000_009L),
                )
            dao.upsertAll(entities)
        }
        val contactsResolver =
            FakeBatchContactsResolver(
                granted = true,
                byPhone =
                    mapOf(
                        "+919820100101" to ContactSummary(displayName = "Aarav Sharma", phoneNumber = "+919820100101"),
                        "+919820100102" to ContactSummary(displayName = "Meera Nair", phoneNumber = "+919820100102"),
                    ),
            )
        val vm =
            buildViewModel(
                contactsResolver = contactsResolver,
                includeThreadDao = true,
            )

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.recentContacts.size == 8
        }

        val recent = vm.uiState.value.recentContacts
        assertEquals(8, recent.size)
        assertEquals("Aarav Sharma", recent[0].displayName)
        assertEquals("Meera Nair", recent[1].displayName)
        assertTrue(recent.none { it.phoneNumber.contains("HDFCBK") || it.phoneNumber.contains("OTPMSG") })

        // Selecting Aarav adds a chip and hides Aarav from visible suggestions
        vm.onSelectContactSuggestion(recent[0])
        assertEquals(1, vm.uiState.value.selectedRecipients.size)
        assertEquals(
            "Aarav Sharma",
            vm.uiState.value.selectedRecipients
                .single()
                .displayName,
        )
        assertTrue(
            vm.uiState.value.displayedContactSuggestions
                .none { contact -> contact.phoneNumber == "+919820100101" },
        )
    }

    @Test
    fun `ComposeViewModel degrades cleanly to phone-only recent contacts when READ_CONTACTS is denied`() {
        runBlocking {
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    threadSummary(1L, "+919820100201", 2_000_002L),
                    threadSummary(2L, "+919820100202", 2_000_001L),
                ),
            )
        }
        val deniedResolver = FakeBatchContactsResolver(granted = false, byPhone = emptyMap())
        val vm = buildViewModel(contactsResolver = deniedResolver, includeThreadDao = true)

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.recentContacts.size == 2
        }

        assertEquals(
            listOf("+919820100201", "+919820100202"),
            vm.uiState.value.recentContacts
                .map { it.phoneNumber },
        )
        assertEquals(
            "+919820100201",
            vm.uiState.value.recentContacts
                .first()
                .displayName,
        )
    }

    @Test
    fun `ComposeScreen renders recent contacts header, removable recipient chips, and commits uncommitted query on Send`() {
        val gateway = RecordingGateway()
        val vm = buildRecentContactsChipViewModel(gateway)

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = vm::onRecipientsChanged,
                    onRecipientQueryChanged = vm::onRecipientQueryChanged,
                    onCommitRecipientQuery = vm::onCommitRecipientQuery,
                    onRemoveRecipientChip = vm::onRemoveRecipientChip,
                    onBodyChanged = vm::onBodyChanged,
                    onSendClick = vm::onSendClicked,
                    onBackClick = {},
                    onSelectContactSuggestion = vm::onSelectContactSuggestion,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.recentContacts.size == 2 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.RECENT_CONTACTS_HEADER).assertIsDisplayed()
        composeRule.onNodeWithText("Recent contacts").assertIsDisplayed()
        composeRule.onNodeWithText("Priya Verma").assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.contactSuggestionRow(0)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.recipientChip(0)).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT)
            .assertIsDisplayed()
            .assertTextContains("+919820100301")

        composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(ComposeTestTags.recipientChip(0)).assertCountEquals(0)

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("+919876500001")
        composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).performTextInput("Hello from chips test")
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) { gateway.sentAddresses.size == 1 }
        assertEquals(listOf("+919876500001"), gateway.sentAddresses)
        assertEquals(listOf("Hello from chips test"), gateway.sentBodies)
    }

    private fun buildRecentContactsChipViewModel(gateway: RecordingGateway): ComposeViewModel {
        runBlocking {
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    threadSummary(1L, "+919820100301", 3_000_002L),
                    threadSummary(2L, "+919820100302", 3_000_001L),
                ),
            )
        }
        val contactsResolver =
            FakeBatchContactsResolver(
                granted = true,
                byPhone =
                    mapOf(
                        "+919820100301" to ContactSummary(displayName = "Priya Verma", phoneNumber = "+919820100301"),
                        "+919820100302" to ContactSummary(displayName = "Rohan Das", phoneNumber = "+919820100302"),
                    ),
            )
        return buildViewModel(
            contactsResolver = contactsResolver,
            gateway = gateway,
            includeThreadDao = true,
        )
    }

    private fun threadSummary(
        threadId: Long,
        address: String,
        timestampMs: Long,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = threadId,
            latestMessageIsMms = false,
            senderAddress = address,
            snippet = "Hi there",
            timestampEpochMs = timestampMs,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NONE",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = timestampMs,
        )

    private fun buildViewModel(
        contactsResolver: ContactsResolver = FakeBatchContactsResolver(granted = false, byPhone = emptyMap()),
        attachmentLoader: MmsAttachmentUriLoader = FakeMultiUriLoader(emptyMap()),
        gateway: RecordingGateway = RecordingGateway(),
        includeThreadDao: Boolean = false,
        customThreadDao: InboxThreadSummaryDao? = null,
    ): ComposeViewModel {
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = gateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            mmsTransportCoordinator = NoOpMmsCoordinator(),
            mmsAttachmentUriLoader = attachmentLoader,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            mmsCarrierConfigResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        MmsCarrierConfig(
                            subscriptionId = subscriptionId,
                            maxMessageSizeBytes = 300 * 1024,
                        )
                },
            contactsResolver = contactsResolver,
            inboxThreadSummaryDao = customThreadDao ?: if (includeThreadDao) db.inboxThreadSummaryDao() else null,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class RecordingGateway : SmsTransportGateway {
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

    private class FakeMultiUriLoader(
        private val items: Map<String, DraftMmsAttachment>,
    ) : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment? = items[uri.toString()]

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
            val item = items[uri.toString()] ?: return null
            return MmsAttachmentInput(
                contentType = item.contentType,
                bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                filename = item.displayName,
            )
        }
    }

    private class FakeBatchContactsResolver(
        private val granted: Boolean,
        private val byPhone: Map<String, ContactSummary>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = if (granted) byPhone[address] else null

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary> {
            if (!granted) return emptyMap()
            return addresses.mapNotNull { addr -> byPhone[addr]?.let { addr to it } }.toMap()
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> {
            if (!granted) return emptyList()
            val q = query.trim().lowercase()
            return byPhone.values
                .filter { it.displayName.lowercase().contains(q) || it.phoneNumber.lowercase().contains(q) }
                .take(limit)
        }

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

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

    private class NoOpMmsCoordinator : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
            MmsSubmissionResult.InFlight(
                transferId = "tx-1",
                mmsId = 1L,
                stagedContentUri = Uri.parse("content://mms/staged/1"),
                slotId = "slot-1",
            )

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Not used")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

    private val noOpNotifications =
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

    private val noOpSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }
}
