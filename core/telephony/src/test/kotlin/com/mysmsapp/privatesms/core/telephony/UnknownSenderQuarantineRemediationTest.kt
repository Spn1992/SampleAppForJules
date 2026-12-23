package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.shouldQuarantineUnknownSenderSuspend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class UnknownSenderQuarantineRemediationTest {
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "quarantine_remediation_${System.nanoTime()}.db").apply { delete() }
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

    @Test
    @Suppress("LongMethod")
    fun `remediateIfNeeded unarchives and unmutes mis-quarantined ineligible threads while protecting user triage and idempotency`() =
        runTest {
            val now = 1_760_000_000_000L
            database.inboxThreadSummaryDao().upsertAll(
                listOf(
                    // 1. Mis-quarantined TRAI alphanumeric OTP (ineligible + has Passbook meta) -> REMEDIATE
                    summary(
                        threadKey = "thread:1",
                        threadId = 1L,
                        latestMessageRowId = 101L,
                        senderAddress = "VM-HDFCBK-T",
                        hasOutboundMessage = false,
                    ),
                    // 2. Mis-quarantined short code (ineligible + has Passbook meta) -> REMEDIATE
                    summary(
                        threadKey = "thread:2",
                        threadId = 2L,
                        latestMessageRowId = 102L,
                        senderAddress = "1909",
                        hasOutboundMessage = false,
                    ),
                    // 3. Mis-quarantined outbound-participated unsaved 10-digit thread -> REMEDIATE
                    summary(
                        threadKey = "thread:3",
                        threadId = 3L,
                        latestMessageRowId = 103L,
                        senderAddress = "+919800003333",
                        hasOutboundMessage = true,
                    ),
                    // 4. Genuinely unknown 10-digit number without outbound participation -> KEEP QUARANTINED
                    summary(
                        threadKey = "thread:4",
                        threadId = 4L,
                        latestMessageRowId = 104L,
                        senderAddress = "+919800004444",
                        hasOutboundMessage = false,
                    ),
                    // 5. Manually archived-only TRAI thread -> NEVER TOUCH
                    summary(
                        threadKey = "thread:5",
                        threadId = 5L,
                        latestMessageRowId = 105L,
                        senderAddress = "AX-ICICIB-S",
                        hasOutboundMessage = false,
                    ),
                    // 6. Manually muted-only TRAI thread -> NEVER TOUCH
                    summary(
                        threadKey = "thread:6",
                        threadId = 6L,
                        latestMessageRowId = 106L,
                        senderAddress = "JD-SBIBNK-T",
                        hasOutboundMessage = false,
                    ),
                    // 7. Archived + muted TRAI thread WITHOUT matching Passbook quarantine metadata -> NEVER TOUCH
                    summary(
                        threadKey = "thread:7",
                        threadId = 7L,
                        latestMessageRowId = 107L,
                        senderAddress = "VM-NOQMETA-T",
                        hasOutboundMessage = false,
                    ),
                ),
            )

            database.passbookDao().upsertSmsMessages(
                listOf(
                    meta("sms:101", "VM-HDFCBK-T", now),
                    meta("sms:102", "1909", now),
                    meta("sms:103", "+919800003333", now),
                    meta("sms:104", "+919800004444", now),
                    meta("sms:105", "AX-ICICIB-S", now),
                    meta("sms:106", "JD-SBIBNK-T", now),
                ),
            )

            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:1",
                        isPinned = true,
                        pinnedAtMillis = 55L,
                        isStarred = true,
                        isArchived = true,
                        isMuted = true,
                        updatedAtMillis = now - 10_000L,
                    ),
                    ThreadTriageStateEntity(threadKey = "thread:2", isArchived = true, isMuted = true, updatedAtMillis = now - 10_000L),
                    ThreadTriageStateEntity(threadKey = "thread:3", isArchived = true, isMuted = true, updatedAtMillis = now - 10_000L),
                    ThreadTriageStateEntity(threadKey = "thread:4", isArchived = true, isMuted = true, updatedAtMillis = now - 10_000L),
                    ThreadTriageStateEntity(threadKey = "thread:5", isArchived = true, isMuted = false, updatedAtMillis = now - 10_000L),
                    ThreadTriageStateEntity(threadKey = "thread:6", isArchived = false, isMuted = true, updatedAtMillis = now - 10_000L),
                    ThreadTriageStateEntity(threadKey = "thread:7", isArchived = true, isMuted = true, updatedAtMillis = now - 10_000L),
                ),
            )

            val remediator =
                UnknownSenderQuarantineRemediator(
                    appMetadataDao = database.appMetadataDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    passbookDao = database.passbookDao(),
                    isUserUnlocked = { true },
                )

            val firstResult = remediator.remediateIfNeeded(nowEpochMillis = now)
            assertEquals(UnknownSenderQuarantineRemediationResult.Completed(remediatedThreadCount = 3), firstResult)

            // Remediated threads are unarchived & unmuted while preserving pin/star
            val t1 = database.threadTriageStateDao().getByThreadKey("thread:1")!!
            assertFalse(t1.isArchived)
            assertFalse(t1.isMuted)
            assertTrue(t1.isPinned)
            assertEquals(55L, t1.pinnedAtMillis)
            assertTrue(t1.isStarred)

            val t2 = database.threadTriageStateDao().getByThreadKey("thread:2")!!
            assertFalse(t2.isArchived)
            assertFalse(t2.isMuted)

            val t3 = database.threadTriageStateDao().getByThreadKey("thread:3")!!
            assertFalse(t3.isArchived)
            assertFalse(t3.isMuted)

            // Untouched threads keep exact triage flags
            val t4 = database.threadTriageStateDao().getByThreadKey("thread:4")!!
            assertTrue(t4.isArchived && t4.isMuted)

            val t5 = database.threadTriageStateDao().getByThreadKey("thread:5")!!
            assertTrue(t5.isArchived && !t5.isMuted)

            val t6 = database.threadTriageStateDao().getByThreadKey("thread:6")!!
            assertTrue(!t6.isArchived && t6.isMuted)

            val t7 = database.threadTriageStateDao().getByThreadKey("thread:7")!!
            assertTrue(t7.isArchived && t7.isMuted)

            // Completion flag recorded in encrypted AppMetadataDao
            val flag =
                database.appMetadataDao().getByKey(
                    UnknownSenderQuarantineRemediator.KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE,
                )
            assertEquals("true", flag?.metadataValue)

            // Re-archiving/muting a thread and running a fresh remediator instance must NOT re-run
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:1", isArchived = true, isMuted = true, updatedAtMillis = now + 1_000L),
            )
            val freshRemediator =
                UnknownSenderQuarantineRemediator(
                    appMetadataDao = database.appMetadataDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    passbookDao = database.passbookDao(),
                    isUserUnlocked = { true },
                )
            val secondResult = freshRemediator.remediateIfNeeded(nowEpochMillis = now + 2_000L)
            assertEquals(UnknownSenderQuarantineRemediationResult.SkippedAlreadyCompleted, secondResult)
            val t1AfterSecondRun = database.threadTriageStateDao().getByThreadKey("thread:1")!!
            assertTrue(t1AfterSecondRun.isArchived && t1AfterSecondRun.isMuted)
        }

    @Test
    fun `remediateIfNeeded skips when locked in Direct Boot and retries after transient DB error`() =
        runTest {
            val now = 1_760_000_010_000L
            val lockedRemediator =
                UnknownSenderQuarantineRemediator(
                    appMetadataDao = database.appMetadataDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    passbookDao = database.passbookDao(),
                    isUserUnlocked = { false },
                )
            assertEquals(
                UnknownSenderQuarantineRemediationResult.SkippedLocked,
                lockedRemediator.remediateIfNeeded(nowEpochMillis = now),
            )
            assertNull(
                database.appMetadataDao().getByKey(
                    UnknownSenderQuarantineRemediator.KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE,
                ),
            )

            // Transient DB error does NOT record completion flag
            var shouldThrow = true
            val flakyTriageDao =
                object : ThreadTriageStateDao by database.threadTriageStateDao() {
                    override suspend fun getAll(): List<ThreadTriageStateEntity> {
                        if (shouldThrow) error("Transient SQLCipher error")
                        return database.threadTriageStateDao().getAll()
                    }
                }
            val retryRemediator =
                UnknownSenderQuarantineRemediator(
                    appMetadataDao = database.appMetadataDao(),
                    threadTriageStateDao = flakyTriageDao,
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    passbookDao = database.passbookDao(),
                    isUserUnlocked = { true },
                )
            assertEquals(
                UnknownSenderQuarantineRemediationResult.Failed,
                retryRemediator.remediateIfNeeded(nowEpochMillis = now),
            )
            assertNull(
                database.appMetadataDao().getByKey(
                    UnknownSenderQuarantineRemediator.KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE,
                ),
            )

            // Retry succeeds once DB recovers
            shouldThrow = false
            assertEquals(
                UnknownSenderQuarantineRemediationResult.Completed(remediatedThreadCount = 0),
                retryRemediator.remediateIfNeeded(nowEpochMillis = now + 1_000L),
            )
            assertEquals(
                "true",
                database
                    .appMetadataDao()
                    .getByKey(
                        UnknownSenderQuarantineRemediator.KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE,
                    )?.metadataValue,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `live custody, BackgroundInboxSorter, and policy agree on all sender classes and remediation restores inbox`() =
        runTest {
            val now = 1_760_000_050_000L
            val dispatcher = StandardTestDispatcher(testScheduler)
            val context = ApplicationProvider.getApplicationContext<Application>()

            data class ParityCase(
                val id: Long,
                val sender: String,
                val hasOutbound: Boolean = false,
                val hasRestoredOverride: Boolean = false,
                val isTrusted: Boolean = false,
                val isSavedContact: Boolean = false,
                val expectedQuarantined: Boolean,
            )

            val cases =
                listOf(
                    ParityCase(1L, "VM-HDFCBK-T", expectedQuarantined = false),
                    ParityCase(2L, "1909", expectedQuarantined = false),
                    ParityCase(3L, "+919822220003", hasOutbound = true, expectedQuarantined = false),
                    ParityCase(4L, "+919822220004", hasRestoredOverride = true, expectedQuarantined = false),
                    ParityCase(5L, "+919822220005", isTrusted = true, expectedQuarantined = false),
                    ParityCase(6L, "+919822220006", isSavedContact = true, expectedQuarantined = false),
                    ParityCase(7L, "+919822220007", expectedQuarantined = true),
                )

            database.inboxThreadSummaryDao().upsertAll(
                cases.map { c ->
                    summary(
                        threadKey = "thread:${c.id}",
                        threadId = c.id,
                        latestMessageRowId = c.id,
                        senderAddress = c.sender,
                        hasOutboundMessage = c.hasOutbound,
                    )
                },
            )
            database.passbookDao().upsertSmsMessages(
                listOf(
                    meta("sms:1", "VM-HDFCBK-T", now),
                    meta("sms:3", "+919822220003", now),
                ),
            )
            // Simulate pre-upgrade mis-quarantined triage rows for TRAI OTP & replied thread
            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(threadKey = "thread:1", isArchived = true, isMuted = true, updatedAtMillis = now - 1_000L),
                    ThreadTriageStateEntity(threadKey = "thread:3", isArchived = true, isMuted = true, updatedAtMillis = now - 1_000L),
                ),
            )
            for (c in cases.filter { it.isTrusted }) {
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

            val savedContacts =
                cases
                    .filter { it.isSavedContact }
                    .associate { it.sender to ContactSummary(displayName = "Saved ${it.id}", phoneNumber = it.sender) }
            val contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? = savedContacts[address]

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()
                }

            val prefs = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true)
            val remediator =
                UnknownSenderQuarantineRemediator(
                    appMetadataDao = database.appMetadataDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    passbookDao = database.passbookDao(),
                    isUserUnlocked = { true },
                )
            val watermarkStore = InMemoryTelephonySyncWatermarkStore().apply { setLastSmsId(999L) }
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard =
                        TelephonyAccessGuard(
                            onboardingStateStore =
                                object : OnboardingStateStore {
                                    private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                                    override val completionState = state.asStateFlow()

                                    override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                                    override fun isOnboardingCompletedSync(): Boolean = true

                                    override suspend fun markOnboardingCompleted() = Unit

                                    override suspend fun resetOnboarding() = Unit
                                },
                            smsRoleController =
                                object : SmsRoleController {
                                    override val packageName: String = "com.mysmsapp.privatesms"
                                    override val sdkInt: Int = 34

                                    override fun isSmsRoleHeld(): Boolean = true

                                    override fun isSmsRoleAvailable(): Boolean = true

                                    override fun isNotificationsPermissionGranted(): Boolean = true

                                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                                },
                        ),
                    ioDispatcher = dispatcher,
                    watermarkStore = watermarkStore,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    contactsResolver = contactsResolver,
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    preferenceReader = prefs,
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    unknownSenderQuarantineRemediator = remediator,
                )

            val loadedThreads = loader.loadThreadsReadOnly()
            val visibleByKey = loadedThreads.associateBy { it.threadKey }

            // Remediation unarchived the pre-upgrade mis-quarantined TRAI OTP and replied thread
            assertFalse(visibleByKey["thread:1"]!!.isArchived)
            assertFalse(visibleByKey["thread:3"]!!.isArchived)

            for (c in cases) {
                val liveDecision =
                    shouldQuarantineUnknownSenderSuspend(
                        context = context,
                        preferenceReader = prefs,
                        contactsResolver = contactsResolver,
                        senderAddress = c.sender,
                        trustedSenderDaoProvider = { database.trustedSenderDao() },
                        vaultTrashDaoProvider = { database.vaultTrashDao() },
                        inboxThreadSummaryDaoProvider = { database.inboxThreadSummaryDao() },
                        singleMessageOverrideDaoProvider = { database.singleMessageOverrideDao() },
                        quarantineMessageId = "sms:${c.id}",
                        threadId = c.id,
                        isUserUnlocked = { true },
                    )
                val sorterQuarantined = "thread:${c.id}" !in visibleByKey
                val policyDecision =
                    UnknownSenderQuarantinePolicy.shouldQuarantine(
                        UnknownSenderQuarantineInput(
                            senderAddress = c.sender,
                            quarantineUnknownSendersEnabled = true,
                            hasReadContactsPermission = true,
                            hasOutboundParticipation = c.hasOutbound,
                            hasRestoredOverride = c.hasRestoredOverride,
                            isVaultSuppressed = false,
                            isTrustedSender = c.isTrusted,
                            isSavedContact = c.isSavedContact,
                        ),
                    )
                assertEquals("Live custody mismatch for ${c.sender}", c.expectedQuarantined, liveDecision)
                assertEquals("Sorter mismatch for ${c.sender}", c.expectedQuarantined, sorterQuarantined)
                assertEquals("Policy mismatch for ${c.sender}", c.expectedQuarantined, policyDecision)
            }
        }

    private fun summary(
        threadKey: String,
        threadId: Long,
        latestMessageRowId: Long,
        senderAddress: String,
        hasOutboundMessage: Boolean,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = latestMessageRowId,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Body",
            timestampEpochMs = 1_760_000_000_000L,
            latestMessageIsRead = false,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = 1,
            isOtp = false,
            hasAutoPayNotice = false,
            category = SmsCategory.GENERAL.name,
            updatedAtEpochMs = 1_760_000_000_000L,
            latestMessageIsOutbound = false,
            hasOutboundMessage = hasOutboundMessage,
        )

    private fun meta(
        smsId: String,
        senderAddress: String,
        now: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = senderAddress,
            previewBody = "Preview",
            timestampEpochMillis = now,
            simSlot = 0,
            category = SmsCategory.GENERAL.name,
            createdAt = now,
            updatedAt = now,
        )
}
