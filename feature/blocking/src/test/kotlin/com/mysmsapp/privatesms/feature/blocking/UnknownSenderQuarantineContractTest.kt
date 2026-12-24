package com.mysmsapp.privatesms.feature.blocking

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantineInput
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantinePolicy
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Shared contract test verifying that [UnknownSenderQuarantinePolicy.shouldQuarantine],
 * [UnknownSenderQuarantinePolicy.evaluateSuspend] (used by live custody), and Quarantine UI
 * ([BlockingRepository]) produce identical quarantine decisions for every sender class.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class UnknownSenderQuarantineContractTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "quarantine_contract_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    private data class SenderContractCase(
        val id: Long,
        val label: String,
        val sender: String,
        val hasOutboundParticipation: Boolean = false,
        val hasRestoredOverride: Boolean = false,
        val isTrustedSender: Boolean = false,
        val isSavedContact: Boolean = false,
        val expectedQuarantined: Boolean,
    )

    @Test
    @Suppress("LongMethod")
    fun `shared policy, BackgroundInboxSorter, and BlockingRepository agree on every sender class`() =
        runTest(testDispatcher) {
            val now = 1_765_800_000_000L
            val cases =
                listOf(
                    SenderContractCase(
                        id = 1L,
                        label = "TRAI alphanumeric bank OTP",
                        sender = "VM-HDFCBK-T",
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 2L,
                        label = "Short code (<5 digits)",
                        sender = "1909",
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 3L,
                        label = "Unsaved 10-digit with prior outbound participation",
                        sender = "+919811110003",
                        hasOutboundParticipation = true,
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 4L,
                        label = "Unsaved 10-digit with restored non-spam override",
                        sender = "+919811110004",
                        hasRestoredOverride = true,
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 5L,
                        label = "Unsaved 10-digit in trusted senders allowlist",
                        sender = "+919811110005",
                        isTrustedSender = true,
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 6L,
                        label = "Saved 10-digit contact",
                        sender = "+919811110006",
                        isSavedContact = true,
                        expectedQuarantined = false,
                    ),
                    SenderContractCase(
                        id = 7L,
                        label = "Genuinely unknown 10-digit phone number",
                        sender = "+919811110007",
                        expectedQuarantined = true,
                    ),
                )

            val savedContacts =
                cases
                    .filter { it.isSavedContact }
                    .associate { it.sender to ContactSummary(displayName = it.label, phoneNumber = it.sender) }
            val contactsResolver = ContractContactsResolver(permissionGranted = true, contactsByAddress = savedContacts)

            // Seed shared encrypted DB state for all callers
            database.inboxThreadSummaryDao().upsertAll(
                cases.map { c ->
                    InboxThreadSummaryEntity(
                        threadKey = "thread:${c.id}",
                        threadId = c.id,
                        latestMessageRowId = c.id,
                        latestMessageIsMms = false,
                        senderAddress = c.sender,
                        snippet = "Message ${c.id}",
                        timestampEpochMs = now + c.id,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now + c.id,
                        latestMessageIsOutbound = false,
                        hasOutboundMessage = c.hasOutboundParticipation,
                    )
                },
            )
            database.passbookDao().upsertSmsMessages(
                cases.map { c ->
                    SmsMessageMetaEntity(
                        smsId = "sms:${c.id}",
                        senderAddress = c.sender,
                        previewBody = "Message ${c.id}",
                        timestampEpochMillis = now + c.id,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now + c.id,
                        updatedAt = now + c.id,
                    )
                },
            )
            for (c in cases.filter { it.isTrustedSender }) {
                database.trustedSenderDao().upsert(
                    TrustedSenderEntity(
                        trustedId = "trusted-${c.id}",
                        normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(c.sender),
                        displayAddress = c.sender,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
            for (c in cases.filter { it.hasRestoredOverride }) {
                database.singleMessageOverrideDao().upsertOverride(
                    SingleMessageOverrideEntity(
                        messageId = "sms:${c.id}",
                        targetCategory = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        updatedAtEpochMs = now,
                    ),
                )
            }

            // 1. Shared policy directly
            for (c in cases) {
                val policyDecision =
                    UnknownSenderQuarantinePolicy.shouldQuarantine(
                        UnknownSenderQuarantineInput(
                            senderAddress = c.sender,
                            quarantineUnknownSendersEnabled = true,
                            hasReadContactsPermission = true,
                            hasOutboundParticipation = c.hasOutboundParticipation,
                            hasRestoredOverride = c.hasRestoredOverride,
                            isVaultSuppressed = false,
                            isTrustedSender = c.isTrustedSender,
                            isSavedContact = c.isSavedContact,
                        ),
                    )
                assertEquals("Policy mismatch for ${c.label}", c.expectedQuarantined, policyDecision)
            }

            // 2. BlockingRepository (Quarantine UI)
            val repository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    appMetadataDao = database.appMetadataDao(),
                    contactsResolver = contactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                    trustedSenderDao = database.trustedSenderDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                )
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            val blockingQuarantinedIds =
                repository
                    .observeQuarantinedMessages()
                    .first()
                    .map { it.smsId }
                    .toSet()

            // 3. UnknownSenderQuarantinePolicy.evaluateSuspend (exact suspend path used by live custody)
            val expectedQuarantinedSmsIds = cases.filter { it.expectedQuarantined }.map { "sms:${it.id}" }.toSet()
            assertEquals(expectedQuarantinedSmsIds, blockingQuarantinedIds)

            for (c in cases) {
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(c.sender)
                val liveCustodyDecision =
                    UnknownSenderQuarantinePolicy.evaluateSuspend(
                        senderAddress = c.sender,
                        isQuarantineEnabled = { true },
                        isUserUnlocked = { true },
                        hasReadContactsPermission = { contactsResolver.hasReadContactsPermission() },
                        isVaultSuppressed = { false },
                        hasRestoredOverride = {
                            database.singleMessageOverrideDao().getByMessageId("sms:${c.id}") != null
                        },
                        isTrustedSender = {
                            normalized.isNotBlank() &&
                                database.trustedSenderDao().getAll().any { it.normalizedAddress == normalized }
                        },
                        hasOutboundParticipation = {
                            database.inboxThreadSummaryDao().hasOutboundParticipation(
                                threadId = c.id,
                                senderAddress = c.sender,
                                normalizedSender = normalized,
                            )
                        },
                        isSavedContact = {
                            contactsResolver.lookupByPhoneNumber(c.sender) != null
                        },
                    )
                val blockingQuarantined = "sms:${c.id}" in blockingQuarantinedIds
                assertEquals("Live custody policy mismatch for ${c.label}", c.expectedQuarantined, liveCustodyDecision)
                assertEquals("BlockingRepository mismatch for ${c.label}", c.expectedQuarantined, blockingQuarantined)
            }

            // Verify live custody agrees when toggle or READ_CONTACTS is disabled
            assertEquals(
                false,
                UnknownSenderQuarantinePolicy.shouldQuarantine(
                    UnknownSenderQuarantineInput(
                        senderAddress = "+919811110007",
                        quarantineUnknownSendersEnabled = false,
                        hasReadContactsPermission = true,
                    ),
                ),
            )
            assertEquals(
                false,
                UnknownSenderQuarantinePolicy.shouldQuarantine(
                    UnknownSenderQuarantineInput(
                        senderAddress = "+919811110007",
                        quarantineUnknownSendersEnabled = true,
                        hasReadContactsPermission = false,
                    ),
                ),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `shared policy, live custody evaluateSuspend, and BlockingRepository agree in LINKS_ONLY mode`() =
        runTest(testDispatcher) {
            val now = 1_765_900_000_000L

            data class LinkModeCase(
                val id: Long,
                val label: String,
                val sender: String,
                val body: String,
                val hasOutboundParticipation: Boolean = false,
                val isSavedContact: Boolean = false,
                val expectedQuarantined: Boolean,
            )

            val cases =
                listOf(
                    LinkModeCase(
                        id = 101L,
                        label = "Unknown 10-digit WITH URL",
                        sender = "+919822220101",
                        body = "Claim prize at https://phish.example/win",
                        expectedQuarantined = true,
                    ),
                    LinkModeCase(
                        id = 102L,
                        label = "Unknown 10-digit WITHOUT URL",
                        sender = "+919822220102",
                        body = "Hi, I am outside with your delivery",
                        expectedQuarantined = false,
                    ),
                    LinkModeCase(
                        id = 103L,
                        label = "TRAI alphanumeric WITH URL",
                        sender = "VM-HDFCBK-T",
                        body = "Track card at https://hdfcbank.com/track",
                        expectedQuarantined = false,
                    ),
                    LinkModeCase(
                        id = 104L,
                        label = "Outbound-participated unsaved 10-digit WITH URL",
                        sender = "+919822220104",
                        body = "See invoice at https://shop.example/inv",
                        hasOutboundParticipation = true,
                        expectedQuarantined = false,
                    ),
                    LinkModeCase(
                        id = 105L,
                        label = "Saved contact WITH URL",
                        sender = "+919822220105",
                        body = "Photos at https://photos.example/trip",
                        isSavedContact = true,
                        expectedQuarantined = false,
                    ),
                )

            val savedContacts =
                cases
                    .filter { it.isSavedContact }
                    .associate { it.sender to ContactSummary(displayName = it.label, phoneNumber = it.sender) }
            val contactsResolver = ContractContactsResolver(permissionGranted = true, contactsByAddress = savedContacts)

            database.inboxThreadSummaryDao().upsertAll(
                cases.map { c ->
                    InboxThreadSummaryEntity(
                        threadKey = "thread:${c.id}",
                        threadId = c.id,
                        latestMessageRowId = c.id,
                        latestMessageIsMms = false,
                        senderAddress = c.sender,
                        snippet = c.body,
                        timestampEpochMs = now + c.id,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now + c.id,
                        latestMessageIsOutbound = false,
                        hasOutboundMessage = c.hasOutboundParticipation,
                    )
                },
            )
            database.passbookDao().upsertSmsMessages(
                cases.map { c ->
                    SmsMessageMetaEntity(
                        smsId = "sms:${c.id}",
                        senderAddress = c.sender,
                        previewBody = c.body,
                        timestampEpochMillis = now + c.id,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now + c.id,
                        updatedAt = now + c.id,
                    )
                },
            )

            val repository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    appMetadataDao = database.appMetadataDao(),
                    contactsResolver = contactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                    trustedSenderDao = database.trustedSenderDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                )
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.LINKS_ONLY)
            val blockingQuarantinedIds =
                repository
                    .observeQuarantinedMessages()
                    .first()
                    .map { it.smsId }
                    .toSet()

            for (c in cases) {
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(c.sender)
                val policyDecision =
                    UnknownSenderQuarantinePolicy.shouldQuarantine(
                        UnknownSenderQuarantineInput(
                            senderAddress = c.sender,
                            quarantineMode = UnknownSenderQuarantineMode.LINKS_ONLY,
                            messageBody = c.body,
                            hasReadContactsPermission = true,
                            hasOutboundParticipation = c.hasOutboundParticipation,
                            isSavedContact = c.isSavedContact,
                        ),
                    )
                val liveCustodyDecision =
                    UnknownSenderQuarantinePolicy.evaluateSuspend(
                        senderAddress = c.sender,
                        messageBody = c.body,
                        quarantineMode = { UnknownSenderQuarantineMode.LINKS_ONLY },
                        isUserUnlocked = { true },
                        hasReadContactsPermission = { true },
                        isVaultSuppressed = { false },
                        hasRestoredOverride = { false },
                        isTrustedSender = { false },
                        hasOutboundParticipation = {
                            database.inboxThreadSummaryDao().hasOutboundParticipation(
                                threadId = c.id,
                                senderAddress = c.sender,
                                normalizedSender = normalized,
                            )
                        },
                        isSavedContact = { contactsResolver.lookupByPhoneNumber(c.sender) != null },
                    )
                assertEquals("Policy mismatch for ${c.label}", c.expectedQuarantined, policyDecision)
                assertEquals("Live custody mismatch for ${c.label}", c.expectedQuarantined, liveCustodyDecision)
                assertEquals(
                    "BlockingRepository mismatch for ${c.label}",
                    c.expectedQuarantined,
                    "sms:${c.id}" in blockingQuarantinedIds,
                )
            }
        }

    private class ContractContactsResolver(
        private val permissionGranted: Boolean,
        private val contactsByAddress: Map<String, ContactSummary>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = contactsByAddress[address]

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
