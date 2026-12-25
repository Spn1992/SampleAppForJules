package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.ScheduledSmsBatchRestoreResult
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

private const val ALICE_NUMBER = "+15551110001"
private const val BOB_NUMBER = "+15552220002"
private val ALICE_KEY = RestoreConversationKeyNormalizer.smsKey(ALICE_NUMBER)
private val BOB_KEY = RestoreConversationKeyNormalizer.smsKey(BOB_NUMBER)
private const val T_DAY_1 = 1_765_000_000_000L
private const val T_DAY_2 = 1_765_086_400_000L
private const val T_DAY_3 = 1_765_172_800_000L

private val FAST_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelectiveRestoreMetadataScopingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    private fun buildPersistentStore(
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>? = null,
        clockMillis: () -> Long = { T_DAY_2 },
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = scheduleCoordinatorProvider,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = null,
            attachmentCrypto = null,
            externalPreferencesContributors = emptySet(),
            clockMillis = clockMillis,
        )

    private suspend fun runSelectiveRestore(
        archiveBytes: ByteArray,
        passphrase: CharArray,
        stagingName: String,
        selection: RestoreContentSelection,
    ): Pair<RestoreOutcome, TrackingRestoreStore> {
        val store = TrackingRestoreStore()
        val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())
        val outcome =
            manager.restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                stagingDirectory = tempFolder.newFolder(stagingName),
                requirePreview = false,
                contentSelection = selection,
            )
        return outcome to store
    }

    @Test
    fun singleConversationRestore_scopesAllNineOrganizationRecordTypes_andIsolatesUnselectedThreads() =
        runBlocking {
            val passphrase = "selective-single-conv".toCharArray()
            val (outcome, store) =
                runSelectiveRestore(
                    archiveBytes = buildMultiThreadMetadataArchive(passphrase),
                    passphrase = passphrase,
                    stagingName = "staging-single-conv",
                    selection =
                        RestoreContentSelection(
                            includeSms = true,
                            includeSettings = true,
                            selectedConversationKeys = setOf(ALICE_KEY),
                        ),
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            assertEquals(listOf("thread:10"), store.capturedTriage.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedNotifPrefs.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedCustomizations.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedTimers.map { it.threadKey })
            assertEquals(listOf("sched-alice-day3"), store.capturedScheduled.map { it.scheduleUuid })
            assertEquals(listOf("sms:101", "sms:102"), store.capturedStarred.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedPinned.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedOverrides.map { it.messageId })
            assertEquals(listOf("offer-alice-day2"), store.capturedOffers.map { it.offerId })
        }

    @Test
    fun dateRangeRestore_scopesThreadStatePendingSchedulesAndMessageMetadata() =
        runBlocking {
            val passphrase = "selective-date-range".toCharArray()
            val (outcome, store) =
                runSelectiveRestore(
                    archiveBytes = buildMultiThreadMetadataArchive(passphrase),
                    passphrase = passphrase,
                    stagingName = "staging-date-range",
                    selection =
                        RestoreContentSelection(
                            includeSms = true,
                            includeSettings = true,
                            dateRangeStartEpochMs = T_DAY_2,
                            dateRangeEndEpochMs = T_DAY_2,
                        ),
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            assertTrue(store.capturedTriage.isEmpty())
            assertEquals(listOf("thread:10"), store.capturedNotifPrefs.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedTimers.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedCustomizations.map { it.threadKey })
            assertEquals(listOf("sched-bob-day2"), store.capturedScheduled.map { it.scheduleUuid })
            assertEquals(listOf("sms:102"), store.capturedStarred.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedPinned.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedOverrides.map { it.messageId })
            assertEquals(listOf("offer-alice-day2"), store.capturedOffers.map { it.offerId })
        }

    @Test
    fun combinedConversationAndDateRangeRestore_skipsScheduledBatchWhenNoInScopeSchedule() =
        runBlocking {
            val passphrase = "selective-combined".toCharArray()
            val (outcome, store) =
                runSelectiveRestore(
                    archiveBytes = buildMultiThreadMetadataArchive(passphrase),
                    passphrase = passphrase,
                    stagingName = "staging-combined",
                    selection =
                        RestoreContentSelection(
                            includeSms = true,
                            includeSettings = true,
                            selectedConversationKeys = setOf(ALICE_KEY),
                            dateRangeStartEpochMs = T_DAY_2,
                            dateRangeEndEpochMs = T_DAY_2,
                        ),
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            assertTrue(store.capturedTriage.isEmpty())
            assertEquals(listOf("thread:10"), store.capturedNotifPrefs.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedTimers.map { it.threadKey })
            assertEquals(listOf("thread:10"), store.capturedCustomizations.map { it.threadKey })
            assertTrue(store.capturedScheduled.isEmpty())
            assertEquals(
                "restorePendingScheduledSmsBatch must not be invoked when no in-scope scheduled SMS exist",
                0,
                store.scheduledBatchCalls.get(),
            )
            assertEquals(listOf("sms:102"), store.capturedStarred.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedPinned.map { it.messageId })
            assertEquals(listOf("sms:102"), store.capturedOverrides.map { it.messageId })
            assertEquals(listOf("offer-alice-day2"), store.capturedOffers.map { it.offerId })
        }

    @Test
    fun addrKeysAndIncludeSettingsWithConversationFilter_doNotLeakThreadCustomizations() =
        runBlocking {
            val passphrase = "selective-addr-keys".toCharArray()
            val (outcome, store) =
                runSelectiveRestore(
                    archiveBytes = buildAddrKeyCustomizationArchive(passphrase),
                    passphrase = passphrase,
                    stagingName = "staging-addr-keys",
                    selection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeSettings = true,
                            selectedConversationKeys = setOf(ALICE_KEY),
                        ),
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            assertEquals(listOf("addr:$ALICE_NUMBER"), store.capturedCustomizations.map { it.threadKey })
        }

    @Test
    fun persistentStore_defenseInDepth_blocksFilteredThreadAndAddrKeys_andSkipsReconcileAll() =
        runBlocking {
            seedPreExistingBobState(database)
            var coordinatorQueried = false
            val coordinatorProvider =
                Provider<DirectBootScheduleCoordinator> {
                    coordinatorQueried = true
                    throw AssertionError("reconcileAll must not be invoked when no in-scope scheduled SMS are restored")
                }
            val store = buildPersistentStore(scheduleCoordinatorProvider = coordinatorProvider, clockMillis = { T_DAY_2 })
            val resolveThreadId: (String) -> Long? = { key ->
                when (key) {
                    ALICE_KEY -> 10L
                    BOB_KEY -> 20L
                    else -> null
                }
            }
            val allowOnlyAlice: (String) -> Boolean = { it == ALICE_KEY }

            verifyFilteredTimersAndTriage(store, database, resolveThreadId, allowOnlyAlice)
            verifyFilteredNotifPrefsAndCustomizations(store, database, resolveThreadId, allowOnlyAlice)
            verifyFilteredScheduledSmsSkipsReconcile(store, database, resolveThreadId, allowOnlyAlice)
            assertFalse("reconcileAll must not be called when 0 scheduled SMS are restored", coordinatorQueried)
        }

    @Test
    fun fullUnfilteredRestore_restoresAllNineOrganizationRecordTypesIdentically() =
        runBlocking {
            val passphrase = "selective-full-unfiltered".toCharArray()
            val (outcome, store) =
                runSelectiveRestore(
                    archiveBytes = buildMultiThreadMetadataArchive(passphrase),
                    passphrase = passphrase,
                    stagingName = "staging-full",
                    selection = RestoreContentSelection(),
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            assertEquals(listOf("thread:10", "thread:20", "thread:999"), store.capturedTriage.map { it.threadKey })
            assertEquals(listOf("thread:10", "thread:20"), store.capturedNotifPrefs.map { it.threadKey })
            assertEquals(listOf("thread:10", "thread:20"), store.capturedCustomizations.map { it.threadKey })
            assertEquals(listOf("thread:10", "thread:20"), store.capturedTimers.map { it.threadKey })
            assertEquals(listOf("sched-bob-day2", "sched-alice-day3"), store.capturedScheduled.map { it.scheduleUuid })
            assertEquals(listOf("sms:101", "sms:102", "sms:201", "sms:999"), store.capturedStarred.map { it.messageId })
            assertEquals(listOf("sms:102", "sms:201"), store.capturedPinned.map { it.messageId })
            assertEquals(listOf("sms:102", "sms:201"), store.capturedOverrides.map { it.messageId })
            assertEquals(listOf("offer-alice-day2", "offer-bob-day1"), store.capturedOffers.map { it.offerId })
        }
}

private class TrackingRestoreStore(
    private val delegate: InMemorySmsRestoreStore = InMemorySmsRestoreStore(),
) : SmsRestoreStore by delegate {
    val capturedTriage = mutableListOf<ThreadTriageStateBackupRecord>()
    val capturedNotifPrefs = mutableListOf<ConversationNotificationPreferenceBackupRecord>()
    val capturedCustomizations = mutableListOf<ThreadCustomizationBackupRecord>()
    val capturedTimers = mutableListOf<ThreadAutoDeleteTimerBackupRecord>()
    val capturedScheduled = mutableListOf<PendingScheduledSmsBackupRecord>()
    val capturedStarred = mutableListOf<StarredMessageBackupRecord>()
    val capturedPinned = mutableListOf<PinnedMessageBackupRecord>()
    val capturedOverrides = mutableListOf<SingleMessageOverrideBackupRecord>()
    val capturedOffers = mutableListOf<SavedOfferBookmarkBackupRecord>()
    val scheduledBatchCalls = AtomicInteger(0)

    override suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        capturedTriage.addAll(states)
        return delegate.restoreThreadTriageStatesBatch(states, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadTriageStatesBatch(states, resolveThreadIdByNormalizedAddress)

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        capturedNotifPrefs.addAll(preferences)
        return delegate.restoreConversationNotificationPreferencesBatch(preferences, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreConversationNotificationPreferencesBatch(preferences, resolveThreadIdByNormalizedAddress)

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        capturedCustomizations.addAll(customizations)
        return delegate.restoreThreadCustomizationsBatch(customizations, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadCustomizationsBatch(customizations, resolveThreadIdByNormalizedAddress)

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        capturedTimers.addAll(timers)
        return delegate.restoreThreadAutoDeleteTimersBatch(timers, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadAutoDeleteTimersBatch(timers, resolveThreadIdByNormalizedAddress)

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        scheduledBatchCalls.incrementAndGet()
        capturedScheduled.addAll(records)
        return delegate.restorePendingScheduledSmsBatch(records, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): ScheduledSmsBatchRestoreResult {
        val count = restorePendingScheduledSmsBatch(records, resolveThreadIdByNormalizedAddress)
        return ScheduledSmsBatchRestoreResult(restoredCount = count)
    }

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): ScheduledSmsBatchRestoreResult = restorePendingScheduledSmsBatch(records, resolveThreadIdByNormalizedAddress, blobTable, blobSource)

    override suspend fun restoreStarredMessagesBatch(
        items: List<StarredMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        capturedStarred.addAll(items)
        return delegate.restoreStarredMessagesBatch(items, resolveSmsProviderId)
    }

    override suspend fun restorePinnedMessagesBatch(
        items: List<PinnedMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        capturedPinned.addAll(items)
        return delegate.restorePinnedMessagesBatch(items, resolveSmsProviderId, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreSingleMessageOverridesBatch(
        items: List<SingleMessageOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        capturedOverrides.addAll(items)
        return delegate.restoreSingleMessageOverridesBatch(items, resolveSmsProviderId)
    }

    override suspend fun restoreSavedOfferBookmarksBatch(
        offers: List<SavedOfferBookmarkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        capturedOffers.addAll(offers)
        return delegate.restoreSavedOfferBookmarksBatch(offers, resolveSmsProviderId)
    }
}

private fun buildArchive(
    passphrase: CharArray,
    writeRecords: (write: (NdjsonArchiveRecord) -> Unit) -> Unit,
): ByteArray {
    val backupId = UUID.randomUUID()
    val archiveOut = ByteArrayOutputStream()
    val artifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveOut

            override fun openInputStream(): InputStream = ByteArrayInputStream(archiveOut.toByteArray())
        }
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = artifactStore,
        passphrase = passphrase.copyOf(),
        recoveryKey = RecoveryKey.generate(),
        argon2Config = FAST_ARGON2,
        backupId = backupId,
        createdAtEpochMillis = T_DAY_3,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                backupId = backupId.toString(),
                createdAtEpochMs = T_DAY_3,
            ),
        )
        writeRecords(writer::writeRecord)
        writer.flush()
    }
    return archiveOut.toByteArray()
}

private fun buildMultiThreadMetadataArchive(passphrase: CharArray): ByteArray {
    val aliceDay1Sms =
        SmsMessageRecord(
            address = ALICE_NUMBER,
            body = "Alice day 1 promo SAVE10",
            timestampEpochMs = T_DAY_1,
            isIncoming = true,
            simSlot = 1,
        )
    val aliceDay2Sms =
        SmsMessageRecord(
            address = ALICE_NUMBER,
            body = "Alice day 2 promo SAVE20",
            timestampEpochMs = T_DAY_2,
            isIncoming = true,
            simSlot = 1,
        )
    val bobDay1Sms =
        SmsMessageRecord(address = BOB_NUMBER, body = "Bob day 1 promo BOB10", timestampEpochMs = T_DAY_1, isIncoming = true, simSlot = 1)
    val aliceDay1Fp = MessageDeduplicator.messageFingerprint(aliceDay1Sms)
    val aliceDay2Fp = MessageDeduplicator.messageFingerprint(aliceDay2Sms)
    val bobDay1Fp = MessageDeduplicator.messageFingerprint(bobDay1Sms)

    return buildArchive(passphrase) { write ->
        write(NdjsonArchiveRecord.Sms(aliceDay1Sms))
        write(NdjsonArchiveRecord.Sms(aliceDay2Sms))
        write(NdjsonArchiveRecord.Sms(bobDay1Sms))
        writeTriageAndNotifFixtures(write)
        writeCustomizationAndTimerFixtures(write)
        writeScheduledSmsFixtures(write)
        writeStarredAndPinnedFixtures(write, aliceDay1Fp, aliceDay2Fp, bobDay1Fp)
        writeOverrideFixtures(write, aliceDay2Fp, bobDay1Fp)
        writeOfferFixtures(write, aliceDay2Fp, bobDay1Fp)
    }
}

private fun writeTriageAndNotifFixtures(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.ThreadTriageState(
            ThreadTriageStateBackupRecord("thread:10", isPinned = true, updatedAtMillis = T_DAY_1, normalizedAddressKey = ALICE_KEY),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadTriageState(
            ThreadTriageStateBackupRecord("thread:20", isPinned = true, updatedAtMillis = T_DAY_2, normalizedAddressKey = BOB_KEY),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadTriageState(
            ThreadTriageStateBackupRecord(
                "thread:999",
                isPinned = false,
                isArchived = true,
                updatedAtMillis = T_DAY_2,
                normalizedAddressKey = null,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ConversationNotificationPreference(
            ConversationNotificationPreferenceBackupRecord(
                "thread:10",
                isMuted = true,
                updatedAtEpochMillis = T_DAY_2,
                normalizedAddressKey = ALICE_KEY,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ConversationNotificationPreference(
            ConversationNotificationPreferenceBackupRecord(
                "thread:20",
                isMuted = true,
                updatedAtEpochMillis = T_DAY_2,
                normalizedAddressKey = BOB_KEY,
            ),
        ),
    )
}

private fun writeCustomizationAndTimerFixtures(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.ThreadCustomization(
            ThreadCustomizationBackupRecord(
                "thread:10",
                chatThemeColor = "OCEAN",
                updatedAtEpochMillis = 0L,
                normalizedAddressKey = ALICE_KEY,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadCustomization(
            ThreadCustomizationBackupRecord(
                "thread:20",
                chatThemeColor = "FOREST",
                updatedAtEpochMillis = 0L,
                normalizedAddressKey = BOB_KEY,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadAutoDeleteTimer(
            ThreadAutoDeleteTimerBackupRecord(
                "thread:10",
                retentionDays = 7,
                updatedAtEpochMillis = T_DAY_2,
                normalizedAddressKey = ALICE_KEY,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadAutoDeleteTimer(
            ThreadAutoDeleteTimerBackupRecord(
                "thread:20",
                retentionDays = 30,
                updatedAtEpochMillis = T_DAY_2,
                normalizedAddressKey = BOB_KEY,
            ),
        ),
    )
}

private fun writeScheduledSmsFixtures(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.PendingScheduledSms(
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "sched-bob-day2",
                conversationId = 20L,
                recipientAddress = BOB_NUMBER,
                recipientDisplayName = "Bob",
                bodyText = "Bob scheduled send",
                scheduledForEpochMillis = T_DAY_2,
                createdAtEpochMillis = T_DAY_1,
                updatedAtEpochMillis = T_DAY_1,
                normalizedRecipientAddress = BOB_KEY,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.PendingScheduledSms(
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "sched-alice-day3",
                conversationId = 10L,
                recipientAddress = ALICE_NUMBER,
                recipientDisplayName = "Alice",
                bodyText = "Alice scheduled day 3",
                scheduledForEpochMillis = T_DAY_3,
                createdAtEpochMillis = T_DAY_1,
                updatedAtEpochMillis = T_DAY_1,
                normalizedRecipientAddress = ALICE_KEY,
            ),
        ),
    )
}

private fun writeStarredAndPinnedFixtures(
    write: (NdjsonArchiveRecord) -> Unit,
    aliceDay1Fp: String,
    aliceDay2Fp: String,
    bobDay1Fp: String,
) {
    val proto = CanonicalMessageIdCodec.PROTOCOL_SMS
    write(NdjsonArchiveRecord.StarredMessage(StarredMessageBackupRecord("sms:101", T_DAY_1, aliceDay1Fp, proto)))
    write(NdjsonArchiveRecord.StarredMessage(StarredMessageBackupRecord("sms:102", T_DAY_2, aliceDay2Fp, proto)))
    write(NdjsonArchiveRecord.StarredMessage(StarredMessageBackupRecord("sms:201", T_DAY_1, bobDay1Fp, proto)))
    write(NdjsonArchiveRecord.StarredMessage(StarredMessageBackupRecord("sms:999", T_DAY_2, null, proto)))
    write(
        NdjsonArchiveRecord.PinnedMessage(
            PinnedMessageBackupRecord(10L, "sms:102", "Alice day 2", T_DAY_2, T_DAY_2, aliceDay2Fp, proto, ALICE_KEY),
        ),
    )
    write(
        NdjsonArchiveRecord.PinnedMessage(
            PinnedMessageBackupRecord(20L, "sms:201", "Bob day 1", T_DAY_1, T_DAY_1, bobDay1Fp, proto, BOB_KEY),
        ),
    )
}

private fun writeOverrideFixtures(
    write: (NdjsonArchiveRecord) -> Unit,
    aliceDay2Fp: String,
    bobDay1Fp: String,
) {
    val proto = CanonicalMessageIdCodec.PROTOCOL_SMS
    write(
        NdjsonArchiveRecord.SingleMessageOverride(
            SingleMessageOverrideBackupRecord(
                messageId = "sms:102",
                targetCategory = "PERSONAL",
                updatedAtEpochMs = T_DAY_2,
                messageFingerprint = aliceDay2Fp,
                protocol = proto,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.SingleMessageOverride(
            SingleMessageOverrideBackupRecord(
                messageId = "sms:201",
                targetCategory = "PROMOTIONS",
                updatedAtEpochMs = T_DAY_1,
                messageFingerprint = bobDay1Fp,
                protocol = proto,
            ),
        ),
    )
}

private fun writeOfferFixtures(
    write: (NdjsonArchiveRecord) -> Unit,
    aliceDay2Fp: String,
    bobDay1Fp: String,
) {
    val proto = CanonicalMessageIdCodec.PROTOCOL_SMS
    write(
        NdjsonArchiveRecord.SavedOfferBookmark(
            SavedOfferBookmarkBackupRecord(
                offerId = "offer-alice-day2",
                sourceSmsId = "sms:102",
                senderAddress = ALICE_NUMBER,
                merchantNormalized = "alice-shop",
                merchantDisplayName = "Alice Shop",
                couponCode = "SAVE20",
                discountSummary = "20% off",
                confidence = 0.9f,
                status = "ACTIVE",
                sourceBodyPreview = "Alice day 2 promo SAVE20",
                receivedAtEpochMillis = T_DAY_2,
                createdAtEpochMillis = T_DAY_2,
                updatedAtEpochMillis = T_DAY_2,
                sourceMessageFingerprint = aliceDay2Fp,
                protocol = proto,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.SavedOfferBookmark(
            SavedOfferBookmarkBackupRecord(
                offerId = "offer-bob-day1",
                sourceSmsId = "sms:201",
                senderAddress = BOB_NUMBER,
                merchantNormalized = "bob-shop",
                merchantDisplayName = "Bob Shop",
                couponCode = "BOB10",
                discountSummary = "10% off",
                confidence = 0.9f,
                status = "ACTIVE",
                sourceBodyPreview = "Bob day 1 promo BOB10",
                receivedAtEpochMillis = T_DAY_1,
                createdAtEpochMillis = T_DAY_1,
                updatedAtEpochMillis = T_DAY_1,
                sourceMessageFingerprint = bobDay1Fp,
                protocol = proto,
            ),
        ),
    )
}

private fun buildAddrKeyCustomizationArchive(passphrase: CharArray): ByteArray =
    buildArchive(passphrase) { write ->
        write(
            NdjsonArchiveRecord.ThreadCustomization(
                ThreadCustomizationBackupRecord("addr:$ALICE_NUMBER", chatThemeColor = "OCEAN", updatedAtEpochMillis = T_DAY_2),
            ),
        )
        write(
            NdjsonArchiveRecord.ThreadCustomization(
                ThreadCustomizationBackupRecord("addr:$BOB_NUMBER", chatThemeColor = "FOREST", updatedAtEpochMillis = T_DAY_2),
            ),
        )
        write(
            NdjsonArchiveRecord.ThreadCustomization(
                ThreadCustomizationBackupRecord("addr:   ", chatThemeColor = "SUNSET", updatedAtEpochMillis = T_DAY_2),
            ),
        )
        write(
            NdjsonArchiveRecord.ThreadCustomization(
                ThreadCustomizationBackupRecord("opaque:99", chatThemeColor = "BERRY", updatedAtEpochMillis = T_DAY_2),
            ),
        )
    }

private suspend fun seedPreExistingBobState(database: PrivateSmsDatabase) {
    database.threadAutoDeleteDao().upsertAll(
        listOf(ThreadAutoDeleteEntity(threadKey = "thread:20", retentionDays = 90, updatedAtEpochMillis = T_DAY_1)),
    )
    database.threadTriageStateDao().upsertAll(
        listOf(
            ThreadTriageStateEntity(
                threadKey = "thread:20",
                isPinned = false,
                pinnedAtMillis = 0L,
                isStarred = false,
                isArchived = false,
                isMuted = false,
                updatedAtMillis = T_DAY_1,
            ),
        ),
    )
    database.conversationNotificationPreferenceDao().upsertAll(
        listOf(
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:20",
                alertLevel = "DEFAULT",
                isMuted = false,
                soundUri = null,
                vibrationEnabled = null,
                bypassDnd = false,
                customChannelId = null,
                updatedAtEpochMillis = T_DAY_1,
                mutedUntilEpochMillis = null,
            ),
        ),
    )
    database.appMetadataDao().upsertAll(
        listOf(
            AppMetadataEntity(
                metadataKey = "${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}thread:20",
                metadataValue = "EXISTING_BOB_THEME",
                createdAtEpochMillis = T_DAY_1,
                updatedAtEpochMillis = T_DAY_1,
            ),
        ),
    )
}

private suspend fun verifyFilteredTimersAndTriage(
    store: PersistentSmsRestoreStore,
    database: PrivateSmsDatabase,
    resolveThreadId: (String) -> Long?,
    allowOnlyAlice: (String) -> Boolean,
) {
    val timersRestored =
        store.restoreThreadAutoDeleteTimersBatch(
            timers =
                listOf(
                    ThreadAutoDeleteTimerBackupRecord("thread:10", 7, T_DAY_2, ALICE_KEY),
                    ThreadAutoDeleteTimerBackupRecord("thread:20", 1, T_DAY_2, BOB_KEY),
                    ThreadAutoDeleteTimerBackupRecord("addr:$BOB_NUMBER", 1, T_DAY_2, null),
                    ThreadAutoDeleteTimerBackupRecord("thread:30", 7, T_DAY_2, null),
                ),
            resolveThreadIdByNormalizedAddress = resolveThreadId,
            isConversationAllowed = allowOnlyAlice,
        )
    assertEquals(1, timersRestored)
    val allTimers = database.threadAutoDeleteDao().getAll().associateBy { it.threadKey }
    assertEquals(setOf("thread:10", "thread:20"), allTimers.keys)
    assertEquals(7, allTimers.getValue("thread:10").retentionDays)
    assertEquals(90, allTimers.getValue("thread:20").retentionDays)

    val triageRestored =
        store.restoreThreadTriageStatesBatch(
            states =
                listOf(
                    ThreadTriageStateBackupRecord(
                        "thread:10",
                        isPinned = true,
                        updatedAtMillis = T_DAY_2,
                        normalizedAddressKey = ALICE_KEY,
                    ),
                    ThreadTriageStateBackupRecord("thread:20", isPinned = true, updatedAtMillis = T_DAY_2, normalizedAddressKey = BOB_KEY),
                    ThreadTriageStateBackupRecord("addr:$BOB_NUMBER", isPinned = false, isStarred = true, updatedAtMillis = T_DAY_2),
                ),
            resolveThreadIdByNormalizedAddress = resolveThreadId,
            isConversationAllowed = allowOnlyAlice,
        )
    assertEquals(1, triageRestored)
    val allTriage =
        database
            .threadTriageStateDao()
            .observeAll()
            .first()
            .associateBy { it.threadKey }
    assertEquals(setOf("thread:10", "thread:20"), allTriage.keys)
    assertTrue(allTriage.getValue("thread:10").isPinned)
    assertFalse(allTriage.getValue("thread:20").isPinned)
}

private suspend fun verifyFilteredNotifPrefsAndCustomizations(
    store: PersistentSmsRestoreStore,
    database: PrivateSmsDatabase,
    resolveThreadId: (String) -> Long?,
    allowOnlyAlice: (String) -> Boolean,
) {
    val prefsRestored =
        store.restoreConversationNotificationPreferencesBatch(
            preferences =
                listOf(
                    ConversationNotificationPreferenceBackupRecord(
                        "thread:10",
                        isMuted = true,
                        updatedAtEpochMillis = T_DAY_2,
                        normalizedAddressKey = ALICE_KEY,
                    ),
                    ConversationNotificationPreferenceBackupRecord(
                        "thread:20",
                        isMuted = true,
                        updatedAtEpochMillis = T_DAY_2,
                        normalizedAddressKey = BOB_KEY,
                    ),
                    ConversationNotificationPreferenceBackupRecord("addr:$BOB_NUMBER", isMuted = true, updatedAtEpochMillis = T_DAY_2),
                ),
            resolveThreadIdByNormalizedAddress = resolveThreadId,
            isConversationAllowed = allowOnlyAlice,
        )
    assertEquals(1, prefsRestored)
    val allPrefs =
        database
            .conversationNotificationPreferenceDao()
            .observeAll()
            .first()
            .associateBy { it.threadKey }
    assertEquals(setOf("thread:10", "thread:20"), allPrefs.keys)
    assertTrue(allPrefs.getValue("thread:10").isMuted)
    assertFalse(allPrefs.getValue("thread:20").isMuted)

    val customRestored =
        store.restoreThreadCustomizationsBatch(
            customizations =
                listOf(
                    ThreadCustomizationBackupRecord("addr:$ALICE_NUMBER", chatThemeColor = "OCEAN", updatedAtEpochMillis = T_DAY_2),
                    ThreadCustomizationBackupRecord(
                        "thread:20",
                        chatThemeColor = "LEAKED",
                        updatedAtEpochMillis = T_DAY_2,
                        normalizedAddressKey = BOB_KEY,
                    ),
                    ThreadCustomizationBackupRecord("addr:$BOB_NUMBER", chatThemeColor = "LEAKED", updatedAtEpochMillis = T_DAY_2),
                ),
            resolveThreadIdByNormalizedAddress = resolveThreadId,
            isConversationAllowed = allowOnlyAlice,
        )
    assertEquals(1, customRestored)
    val metadataDao = database.appMetadataDao()
    assertEquals("OCEAN", metadataDao.getByKey("${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}addr:$ALICE_NUMBER")?.metadataValue)
    assertEquals(
        "EXISTING_BOB_THEME",
        metadataDao.getByKey("${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}thread:20")?.metadataValue,
    )
    assertNull(metadataDao.getByKey("${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}addr:$BOB_NUMBER"))
}

private suspend fun verifyFilteredScheduledSmsSkipsReconcile(
    store: PersistentSmsRestoreStore,
    database: PrivateSmsDatabase,
    resolveThreadId: (String) -> Long?,
    allowOnlyAlice: (String) -> Boolean,
) {
    val scheduledResult =
        store.restorePendingScheduledSmsBatch(
            records =
                listOf(
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = "sched-bob-future",
                        conversationId = 20L,
                        recipientAddress = BOB_NUMBER,
                        recipientDisplayName = "Bob",
                        bodyText = "Must not arm",
                        scheduledForEpochMillis = T_DAY_3,
                        createdAtEpochMillis = T_DAY_1,
                        updatedAtEpochMillis = T_DAY_1,
                        normalizedRecipientAddress = BOB_KEY,
                    ),
                ),
            resolveThreadIdByNormalizedAddress = resolveThreadId,
            blobTable = emptyMap(),
            blobSource = null,
            isConversationAllowed = allowOnlyAlice,
        )
    assertEquals(0, scheduledResult.restoredCount)
    assertTrue(database.scheduledMessageLedgerDao().getAllWithParts().isEmpty())
}
