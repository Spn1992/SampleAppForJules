package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1314ComposeThreadRoutingAndJumpTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun selectingSingleNonVaultedContact_resolvesExistingConversationTarget_andSecondRecipientClearsIt() =
        runTest {
            val now = 1_767_400_000_000L
            seedProviderBackedMessage(
                threadId = 42L,
                address = "+1 (555) 010-2222",
                displayTitle = "Alice",
                now = now,
            )

            val vm = createViewModel()
            vm.onSelectContactSuggestion(
                ContactSummary(
                    displayName = "Alice",
                    phoneNumber = "+15550102222",
                ),
            )

            val target = vm.uiState.value.existingConversationTarget
            assertNotNull("Expected existing non-vaulted thread to be resolved", target)
            assertEquals(42L, target?.threadId)
            assertEquals("Alice", target?.displayName)

            // Adding a second recipient clears the single-thread jump banner.
            vm.onSelectContactSuggestion(
                ContactSummary(
                    displayName = "Bob",
                    phoneNumber = "+15550103333",
                ),
            )
            assertNull(vm.uiState.value.existingConversationTarget)
        }

    @Test
    fun committingSingleVaultedOrPreRegisteredOrCorruptedVault_suppressesExistingConversationTarget() =
        runTest {
            val now = 1_767_400_100_000L
            // Case 1: vaulted_thread_rule
            seedInboxSummary(threadId = 51L, address = "+15550105151", now = now)
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 51L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+15550105151"),
                    lockedAtMillis = now,
                ),
            )
            // Case 2: pre-registered Vault contact
            seedInboxSummary(threadId = 52L, address = "+15550105252", now = now)
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = "+15550105252",
                displayName = "PreReg Secret",
                nowMillis = now,
            )

            val vm = createViewModel()
            vm.onRecipientQueryChanged("+15550105151")
            vm.onCommitRecipientQuery()
            assertNull("Vaulted thread must never surface in compose banner", vm.uiState.value.existingConversationTarget)

            vm.onRemoveRecipientChip("+15550105151")
            vm.onRecipientQueryChanged("+15550105252")
            vm.onCommitRecipientQuery()
            assertNull(
                "Pre-registered Vault contact must never surface in compose banner",
                vm.uiState.value.existingConversationTarget,
            )

            // Case 3: corrupted Vault JSON fails closed even for a public contact
            seedProviderBackedMessage(threadId = 53L, address = "+15550105353", displayTitle = "Public", now = now)
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val failClosedVm = createViewModel()
            failClosedVm.onRecipientQueryChanged("+15550105353")
            failClosedVm.onCommitRecipientQuery()
            assertNull(
                "Corrupted Vault metadata must fail closed and suppress existing-thread banner",
                failClosedVm.uiState.value.existingConversationTarget,
            )
        }

    @Test
    fun trashedOnlyThread_doesNotSurfaceExistingConversationTarget() =
        runTest {
            val now = 1_767_400_200_000L
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    providerMessageId = 9001L,
                    protocol = MessageProtocol.SMS,
                    threadId = 61L,
                    address = "+15550106161",
                    normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize("+15550106161"),
                    displayTitle = "Trashed Chat",
                    previewSummary = "Deleted message",
                    timestampMillis = now,
                    isRead = true,
                    storageState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )

            val vm = createViewModel()
            vm.onRecipientQueryChanged("+15550106161")
            vm.onCommitRecipientQuery()
            assertNull(
                "Trashed-only thread must not surface as an existing conversation",
                vm.uiState.value.existingConversationTarget,
            )
        }

    @Test
    fun singleRecipientSmsSend_emitsStructuredCompletionWithResolvedThreadId() =
        runTest {
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+15550107777") } returns 77L

            val vm = createViewModel(telephonyThreadRepository = threadRepo)
            vm.onRecipientQueryChanged("+15550107777")
            vm.onCommitRecipientQuery()
            vm.onBodyChanged("Hello thread routing")
            vm.onSendClicked()

            val state = vm.uiState.value
            assertTrue(state.sentSuccessfully)
            val completion = state.sentCompletion
            assertNotNull(completion)
            assertEquals(listOf("+15550107777"), completion?.recipientAddresses)
            assertEquals(77L, completion?.threadId)
            assertFalse(completion?.isTargetVaulted ?: true)
            assertTrue(completion?.canOpenConversationThread == true)
        }

    @Test
    fun singleRecipientVaultedSmsSend_failsClosedAndPreventsThreadAutoNavigation() =
        runTest {
            val now = 1_767_400_300_000L
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = "+15550108888",
                displayName = "Vaulted",
                nowMillis = now,
            )
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+15550108888") } returns 88L

            val vm = createViewModel(telephonyThreadRepository = threadRepo)
            vm.onRecipientQueryChanged("+15550108888")
            vm.onCommitRecipientQuery()
            vm.onBodyChanged("Secret message")
            vm.onSendClicked()

            val completion = vm.uiState.value.sentCompletion
            assertNotNull(completion)
            assertTrue(completion?.isTargetVaulted == true)
            assertNull(completion?.threadId)
            assertFalse(completion?.canOpenConversationThread == true)
        }

    @Test
    fun multiRecipientSmsSend_setsCanOpenConversationThreadFalse() =
        runTest {
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId(any()) } returns 99L

            val vm = createViewModel(telephonyThreadRepository = threadRepo)
            vm.onRecipientQueryChanged("+15550101111")
            vm.onCommitRecipientQuery()
            vm.onRecipientQueryChanged("+15550102222")
            vm.onCommitRecipientQuery()
            vm.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            vm.onBodyChanged("Broadcast message")
            vm.onSendClicked()

            val completion = vm.uiState.value.sentCompletion
            assertNotNull(completion)
            assertEquals(2, completion?.recipientAddresses?.size)
            assertNull(completion?.threadId)
            assertFalse(completion?.canOpenConversationThread == true)
        }

    @Test
    fun singleRecipientMmsSend_emitsStructuredCompletionWithResolvedThreadId() =
        runTest {
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+15550109999") } returns 91L
            val mmsCoordinator = mockk<MmsTransportCoordinator>(relaxed = true)
            val mmsInFlight =
                MmsSubmissionResult.InFlight(
                    transferId = "tx-1",
                    mmsId = 1001L,
                    stagedContentUri = Uri.parse("content://mms/staged/1001"),
                    slotId = "slot-1",
                )
            every { mmsCoordinator.sendMultimediaMessage(any()) } returns mmsInFlight
            coEvery { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) } returns mmsInFlight
            val attachmentLoader = mockk<MmsAttachmentUriLoader>(relaxed = true)

            val vm =
                createViewModel(
                    telephonyThreadRepository = threadRepo,
                    mmsTransportCoordinator = mmsCoordinator,
                    mmsAttachmentUriLoader = attachmentLoader,
                )
            vm.onRecipientQueryChanged("+15550109999")
            vm.onCommitRecipientQuery()
            vm.onToggleSubjectFieldVisibility()
            vm.onSubjectChanged("Photos")
            vm.onBodyChanged("Here is the MMS")
            vm.onSendClicked()

            val completion = vm.uiState.value.sentCompletion
            assertNotNull(completion)
            assertEquals(listOf("+15550109999"), completion?.recipientAddresses)
            assertEquals(91L, completion?.threadId)
            assertTrue(completion?.canOpenConversationThread == true)
        }

    @Test
    fun existingConversationJumpBanner_meets48dpAccessibilityAndInvokesCallbackWithoutSending() =
        runTest {
            val now = 1_767_400_400_000L
            seedProviderBackedMessage(
                threadId = 123L,
                address = "+15550101234",
                displayTitle = "Alice",
                now = now,
            )
            val sentMessages = mutableListOf<String>()
            val vm = createViewModel(onSmsDispatched = { sentMessages += it })
            vm.onSelectContactSuggestion(
                ContactSummary(
                    displayName = "Alice",
                    phoneNumber = "+15550101234",
                ),
            )
            vm.onBodyChanged("Unsent draft text")

            var openedTarget: ComposeExistingConversationTarget? = null
            composeRule.setContent {
                val state by vm.uiState.collectAsState()
                MySmsTheme(darkTheme = false) {
                    ComposeScreen(
                        uiState = state,
                        onRecipientsChanged = vm::onRecipientsChanged,
                        onBodyChanged = vm::onBodyChanged,
                        onSendClick = vm::onSendClicked,
                        onBackClick = {},
                        onOpenExistingConversation = { openedTarget = it },
                    )
                }
            }

            composeRule.onNodeWithTag(ComposeTestTags.EXISTING_CONVERSATION_BANNER).assertIsDisplayed()
            val buttonNode = composeRule.onNodeWithTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON)
            buttonNode.assertIsDisplayed()
            buttonNode.assertHeightIsAtLeast(48.dp)
            buttonNode.assert(
                SemanticsMatcher("has open existing conversation content description") { node ->
                    val desc = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    desc?.any { it.contains("Open existing conversation with Alice") } == true
                },
            )

            buttonNode.performClick()
            composeRule.waitForIdle()

            assertEquals(123L, openedTarget?.threadId)
            assertEquals("+15550101234", openedTarget?.senderAddress)
            assertTrue("Opening existing conversation must not trigger an unconfirmed send", sentMessages.isEmpty())
            assertFalse(vm.uiState.value.sentSuccessfully)
        }

    @Test
    fun existingConversationJumpBanner_isHiddenWhenNoTargetMatches() =
        runTest {
            val vm = createViewModel()
            vm.onRecipientQueryChanged("+15550100000")
            vm.onCommitRecipientQuery()

            composeRule.setContent {
                val state by vm.uiState.collectAsState()
                MySmsTheme(darkTheme = false) {
                    ComposeScreen(
                        uiState = state,
                        onRecipientsChanged = vm::onRecipientsChanged,
                        onBodyChanged = vm::onBodyChanged,
                        onSendClick = vm::onSendClicked,
                        onBackClick = {},
                        onOpenExistingConversation = {},
                    )
                }
            }

            assertTrue(
                composeRule
                    .onAllNodes(hasTestTag(ComposeTestTags.EXISTING_CONVERSATION_BANNER))
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )
        }

    private suspend fun seedProviderBackedMessage(
        threadId: Long,
        address: String,
        displayTitle: String,
        now: Long,
    ) {
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                providerMessageId = threadId * 100L,
                protocol = MessageProtocol.SMS,
                threadId = threadId,
                address = address,
                normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(address),
                displayTitle = displayTitle,
                previewSummary = "Previous message",
                timestampMillis = now,
                isRead = true,
                storageState = MessageStorageState.PROVIDER_BACKED,
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
    }

    private suspend fun seedInboxSummary(
        threadId: Long,
        address: String,
        now: Long,
    ) {
        db.inboxThreadSummaryDao().upsertAll(
            listOf(
                InboxThreadSummaryEntity(
                    threadKey = "thread:$threadId",
                    threadId = threadId,
                    latestMessageRowId = threadId * 10L,
                    latestMessageIsMms = false,
                    senderAddress = address,
                    snippet = "Summary snippet",
                    timestampEpochMs = now,
                    latestMessageIsRead = true,
                    subId = 1,
                    mmsDownloadState = "",
                    unreadCount = 0,
                    isOtp = false,
                    hasAutoPayNotice = false,
                    category = "PERSONAL",
                    updatedAtEpochMs = now,
                ),
            ),
        )
    }

    private fun createViewModel(
        telephonyThreadRepository: TelephonyThreadRepository? = null,
        mmsTransportCoordinator: MmsTransportCoordinator? = null,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
        onSmsDispatched: (String) -> Unit = {},
    ): ComposeViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val transport =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSmsDispatched(destinationAddress)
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

                override fun refreshInboxIfAuthorized() = Unit
            }
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transport,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            mmsTransportCoordinator = mmsTransportCoordinator,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = telephonyThreadRepository,
            ioDispatcher = Dispatchers.Unconfined,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            recipientSignatureDebounceMs = 0L,
            vaultMembershipResolver =
                VaultMembershipResolver(
                    vaultTrashDao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                ),
        )
    }
}
