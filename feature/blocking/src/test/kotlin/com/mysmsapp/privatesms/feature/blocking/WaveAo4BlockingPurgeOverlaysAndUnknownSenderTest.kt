package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.PassbookCleanupHook
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAo4BlockingPurgeOverlaysAndUnknownSenderTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeTelephonyProviderGateway(
        var allowDelete: Boolean = true,
    ) : TelephonyProviderGateway {
        val smsMap = LinkedHashMap<Long, SmsEnvelope>()
        val deletedSmsIds = mutableListOf<Long>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsMap[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean {
            if (!allowDelete) return false
            deletedSmsIds += providerSmsId
            return smsMap.remove(providerSmsId) != null
        }

        override fun deleteMms(providerPduId: Long): Boolean = allowDelete

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            smsMap[envelope.originalProviderId] = envelope
            return InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                threadId = envelope.originalThreadId,
                providerUri = canonicalUri(MessageProtocol.SMS, envelope.originalProviderId),
            )
        }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw UnsupportedOperationException("Not used in test")

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }

    private fun fakeContactsResolver(
        permissionGranted: Boolean,
        savedNumbers: Set<String>,
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = permissionGranted

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (permissionGranted && address in savedNumbers) {
                    ContactSummary(displayName = "Saved Contact", phoneNumber = address)
                } else {
                    null
                }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private suspend fun seedProviderBackedSpamSms(
        providerGateway: FakeTelephonyProviderGateway,
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long = 1_740_000_000_000L,
    ): Long {
        val smsId = "sms:$providerId"
        providerGateway.smsMap[providerId] =
            SmsEnvelope(
                originalProviderId = providerId,
                originalThreadId = 7L,
                address = sender,
                body = body,
                dateMillis = timestampMillis,
                dateSentMillis = timestampMillis,
                smsType = 1,
                read = false,
                seen = false,
            )
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 7L,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = false,
                    displayTitle = sender,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        database.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = sender,
                displayTitle = sender,
                searchableBody = body,
            ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = timestampMillis,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = timestampMillis,
                    updatedAt = timestampMillis,
                ),
            ),
        )
        return metaId
    }

    private fun createStateMachine(providerGateway: FakeTelephonyProviderGateway): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = database.vaultTrashDao(),
            providerGateway = providerGateway,
            attachmentCrypto = mockk<TinkStreamingAttachmentCrypto>(relaxed = true),
            passbookCleanupHook =
                PassbookCleanupHook { ids ->
                    database.passbookDao().deleteMessagesAndDerivedByIds(ids)
                },
        )

    private fun createRepository(
        stateMachine: VaultTrashStateMachine? = null,
        contactsResolver: ContactsResolver = fakeContactsResolver(permissionGranted = true, savedNumbers = emptySet()),
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            scanConfig = QuarantinedScanConfig(computeDispatcher = computeDispatcher),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            vaultTrashStateMachine = stateMachine,
            contactsResolver = contactsResolver,
        )

    private suspend fun seedUnknownSenderSampleMessages(now: Long) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:1",
                    senderAddress = "+919800001111",
                    previewBody = "Hi from saved friend",
                    timestampEpochMillis = now + 4_000L,
                    simSlot = 0,
                    category = SmsCategory.PERSONAL.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms:2",
                    senderAddress = "+919800009999",
                    previewBody = "Unsaved caller number",
                    timestampEpochMillis = now + 3_000L,
                    simSlot = 0,
                    category = SmsCategory.PERSONAL.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms:3",
                    senderAddress = "VM-HDFCBK-T",
                    previewBody = "Your bank balance is Rs 5000",
                    timestampEpochMillis = now + 2_000L,
                    simSlot = 0,
                    category = SmsCategory.TRANSACTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms:4",
                    senderAddress = "VM-LOANAD-P",
                    previewBody = "Pre-approved loan",
                    timestampEpochMillis = now + 1_000L,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    private suspend fun awaitSingleQuarantinedItem(viewModel: BlockingViewModel): QuarantinedMessageItem =
        withTimeout(5_000L) {
            (
                viewModel.uiState
                    .first { it.quarantinedState is QuarantinedContentState.Populated }
                    .quarantinedState as QuarantinedContentState.Populated
            ).messages.single()
        }

    @Test
    fun deleteQuarantinedMessage_defaultsToMoveToRecycleBinAndRemovesFromProviderFtsAndPassbook() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val providerGateway = FakeTelephonyProviderGateway(allowDelete = true)
                val metaId =
                    seedProviderBackedSpamSms(
                        providerGateway = providerGateway,
                        providerId = 42L,
                        sender = "VM-SCAMLO-P",
                        body = "Instant guaranteed prize claim uniquetoken42",
                    )
                val repository =
                    createRepository(
                        stateMachine = createStateMachine(providerGateway),
                        computeDispatcher = dispatcher,
                    )
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)
                assertEquals(1, database.vaultTrashDao().searchProviderBackedMessages("uniquetoken42").size)

                val item = awaitSingleQuarantinedItem(viewModel)
                assertEquals("sms:42", item.smsId)
                viewModel.deleteQuarantinedMessage(item)

                val finalState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first {
                            it.quarantinedState is QuarantinedContentState.Empty &&
                                it.statusBannerMessage != null
                        }
                    }
                assertEquals("Moved 1 quarantined message to Recycle Bin.", finalState.statusBannerMessage)
                assertEquals(
                    BlockingTextResource.Plural(R.plurals.blocking_status_bulk_moved_to_bin, 1),
                    finalState.statusBannerRes,
                )
                assertFalse(finalState.statusBannerIsError)
                assertEquals(listOf(42L), providerGateway.deletedSmsIds)
                assertNull(providerGateway.readSmsEnvelope(42L))
                assertEquals(
                    MessageStorageState.TRASH_OWNED,
                    database.vaultTrashDao().getMessageMetaById(metaId)?.storageState,
                )
                assertTrue(database.vaultTrashDao().searchProviderBackedMessages("uniquetoken42").isEmpty())
                assertNull(database.passbookDao().getSmsById("sms:42"))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun deleteQuarantinedMessage_permanentDeletePurgesTelephonyMetaFtsAndPassbookRows() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val providerGateway = FakeTelephonyProviderGateway(allowDelete = true)
                val metaId =
                    seedProviderBackedSpamSms(
                        providerGateway = providerGateway,
                        providerId = 43L,
                        sender = "VM-SCAMLO-P",
                        body = "Instant guaranteed prize claim uniquetoken43",
                    )
                val repository =
                    createRepository(
                        stateMachine = createStateMachine(providerGateway),
                        computeDispatcher = dispatcher,
                    )
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                val item = awaitSingleQuarantinedItem(viewModel)
                viewModel.requestDeleteQuarantinedMessage(item)
                assertEquals(BlockingOverlayState.ConfirmDeleteQuarantined(item), viewModel.uiState.value.activeOverlay)
                viewModel.requestPermanentDeleteQuarantinedMessage()
                assertEquals(
                    BlockingOverlayState.ConfirmPermanentDeleteQuarantined(item),
                    viewModel.uiState.value.activeOverlay,
                )
                viewModel.deleteQuarantinedMessage(item, QuarantineBatchDeleteMode.DELETE_PERMANENTLY)

                val finalState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first {
                            it.quarantinedState is QuarantinedContentState.Empty &&
                                it.statusBannerMessage != null
                        }
                    }
                assertEquals(BlockingOverlayState.None, finalState.activeOverlay)
                assertEquals("Permanently deleted 1 quarantined message.", finalState.statusBannerMessage)
                assertEquals(
                    BlockingTextResource.Plural(R.plurals.blocking_status_bulk_deleted_permanently, 1),
                    finalState.statusBannerRes,
                )
                assertFalse(finalState.statusBannerIsError)
                assertEquals(listOf(43L), providerGateway.deletedSmsIds)
                assertNull(providerGateway.readSmsEnvelope(43L))
                assertNull(database.vaultTrashDao().getMessageMetaById(metaId))
                assertTrue(database.vaultTrashDao().searchProviderBackedMessages("uniquetoken43").isEmpty())
                assertNull(database.passbookDao().getSmsById("sms:43"))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun confirmPermanentDeleteQuarantined_clearsOverlayWhenMessageIsRestoredOrRemovedExternally() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val now = 1_740_000_000_000L
                database.passbookDao().upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms:44",
                            senderAddress = "VM-STALE-P",
                            previewBody = "Stale permanent delete test",
                            timestampEpochMillis = now,
                            simSlot = 0,
                            category = SmsCategory.SPAM.name,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                val repository = createRepository(computeDispatcher = dispatcher)
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                val item =
                    withTimeout(5_000L) {
                        (
                            viewModel.uiState
                                .first { it.quarantinedState is QuarantinedContentState.Populated }
                                .quarantinedState as QuarantinedContentState.Populated
                        ).messages.single()
                    }

                viewModel.requestDeleteQuarantinedMessage(item)
                viewModel.requestPermanentDeleteQuarantinedMessage()
                assertEquals(
                    BlockingOverlayState.ConfirmPermanentDeleteQuarantined(item),
                    viewModel.uiState.value.activeOverlay,
                )

                // External removal triggers reconcileQuarantinedOverlay -> clears stale permanent delete dialog
                database.passbookDao().deleteMessagesAndDerivedByIds(listOf("sms:44"))

                val clearedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first {
                            it.quarantinedState is QuarantinedContentState.Empty &&
                                it.activeOverlay == BlockingOverlayState.None
                        }
                    }
                assertEquals(BlockingOverlayState.None, clearedState.activeOverlay)
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun deleteQuarantinedMessage_cleansUpOrphanedLocalPassbookRowWhenNoMessageMetaExists() =
        runBlocking {
            val now = 1_740_000_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:999",
                        senderAddress = "VM-ORPHAN-P",
                        previewBody = "Orphaned spam message",
                        timestampEpochMillis = now,
                        simSlot = 0,
                        category = SmsCategory.SPAM.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
            val providerGateway = FakeTelephonyProviderGateway(allowDelete = true)
            val repository = createRepository(stateMachine = createStateMachine(providerGateway))

            val result = repository.deleteQuarantinedMessage("sms:999")

            assertEquals(
                BatchDeleteResult(
                    affectedCount = 1,
                    movedToRecycleBinCount = 0,
                    permanentlyDeletedCount = 0,
                    orphanedCount = 1,
                ),
                result,
            )
            assertNull(database.passbookDao().getSmsById("sms:999"))
            assertTrue(providerGateway.deletedSmsIds.isEmpty())
        }

    @Test
    fun deleteQuarantinedMessage_propagatesProviderFailureToErrorBannerAndKeepsRowsIntact() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val providerGateway = FakeTelephonyProviderGateway(allowDelete = false)
                val metaId =
                    seedProviderBackedSpamSms(
                        providerGateway = providerGateway,
                        providerId = 77L,
                        sender = "VM-NODELETE-P",
                        body = "Cannot delete without default SMS role",
                    )
                val repository =
                    createRepository(
                        stateMachine = createStateMachine(providerGateway),
                        computeDispatcher = dispatcher,
                    )
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                val item =
                    withTimeout(5_000L) {
                        (
                            viewModel.uiState
                                .first { it.quarantinedState is QuarantinedContentState.Populated }
                                .quarantinedState as QuarantinedContentState.Populated
                        ).messages.single()
                    }

                viewModel.deleteQuarantinedMessage(item)

                val failedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.statusBannerMessage != null }
                    }
                assertTrue(failedState.statusBannerIsError)
                assertFalse(failedState.statusBannerMessage == "Quarantined message deleted.")
                assertTrue(failedState.statusBannerMessage.orEmpty().contains("default SMS", ignoreCase = true))
                assertNotNull(providerGateway.readSmsEnvelope(77L))
                assertEquals(
                    MessageStorageState.PROVIDER_BACKED,
                    database.vaultTrashDao().getMessageMetaById(metaId)?.storageState,
                )
                assertNotNull(database.passbookDao().getSmsById("sms:77"))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun failedReport1909_writesErrorOnlyInsideModalAndLeavesStatusBannerEmptyOnDismiss() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val repository =
                    BlockingRepository(
                        blockRuleDao = database.blockRuleDao(),
                        passbookDao = null,
                        singleMessageOverrideDao = null,
                        blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                        scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                    )
                viewModel =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = { _, _ -> Report1909DispatchResult.Failed("SIM not ready") },
                        ioDispatcher = dispatcher,
                    )

                viewModel.openReport1909Dialog(
                    senderAddress = "VM-SPAMCO-P",
                    messageExcerpt = "Unsolicited promotional spam",
                )
                viewModel.confirmSendReport1909()

                val failedOverlay =
                    withTimeout(5_000L) {
                        viewModel.uiState
                            .first { state ->
                                val report = state.activeOverlay as? BlockingOverlayState.Report1909
                                report != null && !report.isSubmitting && report.errorMessage != null
                            }.activeOverlay as BlockingOverlayState.Report1909
                    }
                assertTrue(failedOverlay.errorMessage.orEmpty().contains("SIM not ready"))
                assertNull(viewModel.uiState.value.statusBannerMessage)
                assertFalse(viewModel.uiState.value.statusBannerIsError)

                viewModel.dismissReport1909Dialog()
                assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
                assertNull(viewModel.uiState.value.statusBannerMessage)
                assertFalse(viewModel.uiState.value.statusBannerIsError)
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun blockingRoute_reviewModalDeleteTransitionsExclusivelyToConfirmDialogWithoutStacking() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val now = 1_740_000_000_000L
                database.passbookDao().upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms:101",
                            senderAddress = "VM-SPAMCO-P",
                            previewBody = "Spam content for review",
                            timestampEpochMillis = now,
                            simSlot = 0,
                            category = SmsCategory.SPAM.name,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                viewModel =
                    BlockingViewModel(
                        createRepository(computeDispatcher = dispatcher),
                        { _, _ -> Report1909DispatchResult.Queued },
                        dispatcher,
                    )
                viewModel.selectTab(BlockingTab.QUARANTINED)
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.quarantinedState is QuarantinedContentState.Populated }
                }

                composeRule.setContent {
                    MySmsTheme { BlockingRoute(onBackClick = {}, viewModel = viewModel) }
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("quarantined_review_sms:101").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertDoesNotExist()

                composeRule.onNodeWithTag("quarantined_review_delete_button").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_confirm_permanent_delete_message_dialog").assertDoesNotExist()

                composeRule.onNodeWithTag("blocking_confirm_delete_message_permanent_option").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_confirm_permanent_delete_message_dialog").assertIsDisplayed()

                composeRule.onNodeWithTag("blocking_confirm_permanent_delete_message_cancel").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_confirm_permanent_delete_message_dialog").assertDoesNotExist()
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun unknownSenderQuarantine_readsToggleResolvesContactsAndRespectsRestoreOverride() =
        runBlocking {
            seedUnknownSenderSampleMessages(now = 1_740_000_000_000L)

            val repositoryWithPermission =
                createRepository(
                    contactsResolver =
                        fakeContactsResolver(
                            permissionGranted = true,
                            savedNumbers = setOf("+919800001111"),
                        ),
                )

            val toggleOffItems = repositoryWithPermission.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:4"), toggleOffItems.map { it.smsId })
            assertEquals(QuarantineReason.Spam, toggleOffItems.single().reason)

            repositoryWithPermission.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            val toggleOnItems = repositoryWithPermission.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:2", "sms:4"), toggleOnItems.map { it.smsId })
            assertEquals(QuarantineReason.UnknownSender, toggleOnItems[0].reason)
            assertEquals(QuarantineReason.Spam, toggleOnItems[1].reason)

            repositoryWithPermission.restoreQuarantinedMessage(toggleOnItems[0])
            val afterRestoreItems = repositoryWithPermission.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:4"), afterRestoreItems.map { it.smsId })

            val repositoryWithoutPermission =
                createRepository(
                    contactsResolver = fakeContactsResolver(permissionGranted = false, savedNumbers = emptySet()),
                )
            val noPermItems = repositoryWithoutPermission.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:4"), noPermItems.map { it.smsId })
        }

    @Test
    fun blockingScreen_rendersUnknownSenderReasonBadgeAndReviewDetail() {
        val unknownItem =
            QuarantinedMessageItem(
                smsId = "sms:500",
                senderAddress = "+919800009999",
                body = "Hello from an unsaved number",
                timestampEpochMillis = 1_740_000_000_000L,
                reason = QuarantineReason.UnknownSender,
            )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.QUARANTINED,
                            contentState = BlockingContentState.Empty,
                            quarantinedState = QuarantinedContentState.Populated(listOf(unknownItem)),
                            activeOverlay = BlockingOverlayState.ReviewingQuarantined(unknownItem),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unknown sender").assertIsDisplayed()
        composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Sender not in contacts", substring = true).assertIsDisplayed()
    }
}
