package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN39ReminderTimestampsBackupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: FakeSmsContentProvider
    private lateinit var database: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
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

    @Test
    fun ndjsonCodec_roundTripsReminderLifecycleAndUserModifiedTimestamps_andDecodesLegacyArchives() {
        val editedRecord =
            NdjsonArchiveRecord.Reminder(
                record =
                    ReminderRecord(
                        id = "rem-edited",
                        title = "Pay rent (edited)",
                        dueEpochMs = 1_767_000_000_000L,
                        reminderType = "BILL",
                        status = "ACTIVE",
                    ),
                sourceMessageId = 10L,
                userModifiedAtEpochMillis = 1_766_500_000_000L,
                createdAtEpochMillis = 1_766_100_000_000L,
                updatedAtEpochMillis = 1_766_500_000_000L,
            )
        val baos = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(baos)
        writer.writeRecord(editedRecord)
        writer.flush()
        val decodedRecords = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(baos.toByteArray())) { decodedRecords.add(it) }
        val decoded = decodedRecords.single() as NdjsonArchiveRecord.Reminder
        assertEquals(1_766_500_000_000L, decoded.userModifiedAtEpochMillis)
        assertEquals(1_766_100_000_000L, decoded.createdAtEpochMillis)
        assertEquals(1_766_500_000_000L, decoded.updatedAtEpochMillis)

        // Legacy archive JSON without timestamp fields decodes cleanly with nulls
        val legacyJson =
            """{"type":"reminder","record":{"id":"rem-legacy","title":"Legacy bill",""" +
                """"dueEpochMs":1767000000000,"reminderType":"BILL","status":"ACTIVE"}}""" +
                "\n"
        val legacyDecoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyJson.toByteArray(StandardCharsets.UTF_8)),
        ) { legacyDecoded.add(it) }
        val reminder = legacyDecoded.single() as NdjsonArchiveRecord.Reminder
        assertEquals("rem-legacy", reminder.record.id)
        assertNull(reminder.userModifiedAtEpochMillis)
        assertNull(reminder.createdAtEpochMillis)
        assertNull(reminder.updatedAtEpochMillis)
    }

    @Suppress("LongMethod")
    @Test
    fun fullRoundTrip_preservesEditedAndUneditedReminderTimestampsAcrossRestore() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_n39_rem_full")
            val cryptoRoot = tempFolder.newFolder("crypto_n39_rem_full")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN39RemFull"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "n39-rem-roundtrip-pass!".toCharArray()

            smsProvider.insertRow(
                address = "HDFCBK",
                body = "Your electricity bill is due",
                date = 1_766_000_000_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            val smsId = smsProvider.rows.single().id

            // Seed one user-edited reminder and one unedited auto-extracted reminder
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-edited-1",
                    sourceMessageId = smsId,
                    reminderType = "BILL",
                    title = "Custom Edited Electricity Bill",
                    eventEpochMillis = 1_767_100_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_766_100_000_000L,
                    updatedAtEpochMillis = 1_766_400_000_000L,
                    userModifiedAtEpochMillis = 1_766_400_000_000L,
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-unedited-2",
                    sourceMessageId = smsId,
                    reminderType = "BILL",
                    title = "Auto Extracted Bill",
                    eventEpochMillis = 1_767_200_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_766_150_000_000L,
                    updatedAtEpochMillis = 1_766_200_000_000L,
                    userModifiedAtEpochMillis = null,
                ),
            )

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = 1_766_500_000_000L)
            assertNotNull(report.safResult)

            // Wipe device DB and restore into empty database
            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
            ) as RestoreOutcome.Completed

            val restoredById =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.reminder }
                    .associateBy { it.reminderId }
            assertEquals(2, restoredById.size)

            val restoredEdited = restoredById["rem-edited-1"]
            assertNotNull(restoredEdited)
            assertEquals("Custom Edited Electricity Bill", restoredEdited?.title)
            assertEquals(1_766_400_000_000L, restoredEdited?.userModifiedAtEpochMillis)
            assertEquals(1_766_100_000_000L, restoredEdited?.createdAtEpochMillis)
            assertEquals(1_766_400_000_000L, restoredEdited?.updatedAtEpochMillis)

            val restoredUnedited = restoredById["rem-unedited-2"]
            assertNotNull(restoredUnedited)
            assertNull(restoredUnedited?.userModifiedAtEpochMillis)
            assertEquals(1_766_150_000_000L, restoredUnedited?.createdAtEpochMillis)
            assertEquals(1_766_200_000_000L, restoredUnedited?.updatedAtEpochMillis)
        }

    @Suppress("LongMethod")
    @Test
    fun mergeRestore_respectsUserModifiedPrecedenceOverUneditedAndOlderEdits() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_n39_rem_merge")
            val cryptoRoot = tempFolder.newFolder("crypto_n39_rem_merge")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN39RemMerge"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "n39-rem-merge-pass!".toCharArray()

            // Source backup has 3 reminders:
            // 1) rem-A: user-edited in backup (t=5000) -> local will be unedited -> backup MUST win
            // 2) rem-B: user-edited in backup (t=8000) -> local will be edited earlier (t=6000) -> backup MUST win
            // 3) rem-C: user-edited in backup (t=4000) -> local will be edited later (t=9000) -> local MUST win
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-A",
                    reminderType = "BILL",
                    title = "Backup Edited Title A",
                    eventEpochMillis = 1_767_100_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 5_000L,
                    userModifiedAtEpochMillis = 5_000L,
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-B",
                    reminderType = "BILL",
                    title = "Backup Newer Edit B",
                    eventEpochMillis = 1_767_200_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 8_000L,
                    userModifiedAtEpochMillis = 8_000L,
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-C",
                    reminderType = "BILL",
                    title = "Backup Older Edit C",
                    eventEpochMillis = 1_767_300_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 4_000L,
                    userModifiedAtEpochMillis = 4_000L,
                ),
            )

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            orchestrator.runBackupNow(nowEpochMs = 1_766_500_000_000L)

            // Replace local DB with conflicting target device state
            database.clearAllTables()
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-A",
                    reminderType = "BILL",
                    title = "Local Auto Extracted A",
                    eventEpochMillis = 1_767_100_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 2_000L,
                    updatedAtEpochMillis = 2_000L,
                    userModifiedAtEpochMillis = null,
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-B",
                    reminderType = "BILL",
                    title = "Local Older Edit B",
                    eventEpochMillis = 1_767_200_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 6_000L,
                    userModifiedAtEpochMillis = 6_000L,
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-C",
                    reminderType = "BILL",
                    title = "Local Newer Edit C",
                    eventEpochMillis = 1_767_300_000_000L,
                    status = "UPCOMING",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 9_000L,
                    userModifiedAtEpochMillis = 9_000L,
                ),
            )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
            ) as RestoreOutcome.Completed

            val restoredById =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.reminder }
                    .associateBy { it.reminderId }
            val remA = restoredById.getValue("rem-A")
            assertEquals("Backup Edited Title A", remA.title)
            assertEquals(5_000L, remA.userModifiedAtEpochMillis)

            val remB = restoredById.getValue("rem-B")
            assertEquals("Backup Newer Edit B", remB.title)
            assertEquals(8_000L, remB.userModifiedAtEpochMillis)

            val remC = restoredById.getValue("rem-C")
            assertEquals("Local Newer Edit C", remC.title)
            assertEquals(9_000L, remC.userModifiedAtEpochMillis)
        }

    @Test
    fun ndjsonCodec_roundTripsReminderWatermarkFields_andDecodesLegacyArchivesWithNullWatermarks() {
        val watermarkedRecord =
            NdjsonArchiveRecord.Reminder(
                record =
                    ReminderRecord(
                        id = "rem-recurring-wm",
                        title = "Airtel Broadband Bill",
                        dueEpochMs = 1_769_000_000_000L,
                        amountMinorUnits = 99_900L,
                        reminderType = "BILL",
                        status = "ACTIVE",
                        providerName = "Airtel",
                        recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                        lastReconciledPaymentEpochMillis = 1_766_500_000_000L,
                        lastReconciledTransactionId = "txn-airtel-dec",
                    ),
                sourceMessageId = 15L,
                createdAtEpochMillis = 1_766_000_000_000L,
                updatedAtEpochMillis = 1_766_500_000_000L,
            )
        val baos = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(baos)
        writer.writeRecord(watermarkedRecord)
        writer.flush()

        val decodedRecords = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(baos.toByteArray())) { decodedRecords.add(it) }
        val decoded = decodedRecords.single() as NdjsonArchiveRecord.Reminder
        assertEquals(1_766_500_000_000L, decoded.record.lastReconciledPaymentEpochMillis)
        assertEquals("txn-airtel-dec", decoded.record.lastReconciledTransactionId)

        // Legacy JSON lacking watermark fields decodes with null watermark values
        val legacyJson =
            """{"type":"reminder","record":{"id":"rem-legacy-wm","title":"Legacy Recurring Bill",""" +
                """"dueEpochMs":1769000000000,"reminderType":"BILL","status":"ACTIVE",""" +
                """"recurrenceRule":"FREQ=MONTHLY;INTERVAL=1"}}""" +
                "\n"
        val legacyDecoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyJson.toByteArray(StandardCharsets.UTF_8)),
        ) { legacyDecoded.add(it) }
        val legacyReminder = legacyDecoded.single() as NdjsonArchiveRecord.Reminder
        assertEquals("rem-legacy-wm", legacyReminder.record.id)
        assertNull(legacyReminder.record.lastReconciledPaymentEpochMillis)
        assertNull(legacyReminder.record.lastReconciledTransactionId)
    }

    @Suppress("LongMethod")
    @Test
    fun fullRoundTrip_preservesRecurringBillWatermarkAcrossBackupAndRestore() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_n530_wm_full")
            val cryptoRoot = tempFolder.newFolder("crypto_n530_wm_full")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN530WmFull"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "n530-wm-roundtrip-pass!".toCharArray()

            smsProvider.insertRow(
                address = "AD-AIRTEL-S",
                body = "Airtel Broadband Bill Rs. 999 due",
                date = 1_766_000_000_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            val smsId = smsProvider.rows.single().id

            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-recurring-wm-1",
                    sourceMessageId = smsId,
                    reminderType = "BILL",
                    title = "Airtel Broadband Bill",
                    providerName = "Airtel",
                    eventEpochMillis = 1_769_000_000_000L,
                    amountPaise = 99_900L,
                    status = "ACTIVE",
                    recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    lastReconciledPaymentEpochMillis = 1_766_500_000_000L,
                    lastReconciledTransactionId = "txn-airtel-dec",
                ),
            )

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = 1_766_600_000_000L)
            assertNotNull(report.safResult)

            // Restore onto a fresh empty database
            database.close()
            database =
                Room
                    .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor { it.run() }
                    .setTransactionExecutor { it.run() }
                    .build()

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
            ) as RestoreOutcome.Completed

            val restored = database.reminderScheduleDao().getReminderWithSchedules("rem-recurring-wm-1")?.reminder
            assertNotNull(restored)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", restored?.recurrenceRule)
            assertEquals(1_766_500_000_000L, restored?.lastReconciledPaymentEpochMillis)
            assertEquals("txn-airtel-dec", restored?.lastReconciledTransactionId)
        }

    @Test
    fun ndjsonCodec_roundTripsMatchedTransactionId_andDecodesLegacyArchivesWithNullMatch() {
        val matchedRecord =
            NdjsonArchiveRecord.Reminder(
                record =
                    ReminderRecord(
                        id = "rem-passbook-matched",
                        title = "BESCOM Electricity Bill",
                        dueEpochMs = 1_769_000_000_000L,
                        amountMinorUnits = 245_000L,
                        reminderType = "BILL",
                        status = "COMPLETED",
                        providerName = "BESCOM",
                        matchedTransactionId = "txn-passbook-bescom-dec",
                    ),
                sourceMessageId = 21L,
                createdAtEpochMillis = 1_766_000_000_000L,
                updatedAtEpochMillis = 1_766_500_000_000L,
            )
        val baos = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(baos)
        writer.writeRecord(matchedRecord)
        writer.flush()

        val decodedRecords = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(baos.toByteArray())) { decodedRecords.add(it) }
        val decoded = decodedRecords.single() as NdjsonArchiveRecord.Reminder
        assertEquals("txn-passbook-bescom-dec", decoded.record.matchedTransactionId)

        // Legacy JSON lacking matchedTransactionId decodes with null
        val legacyJson =
            """{"type":"reminder","record":{"id":"rem-legacy-match","title":"Legacy Completed Bill",""" +
                """"dueEpochMs":1769000000000,"reminderType":"BILL","status":"COMPLETED"}}""" +
                "\n"
        val legacyDecoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyJson.toByteArray(StandardCharsets.UTF_8)),
        ) { legacyDecoded.add(it) }
        val legacyReminder = legacyDecoded.single() as NdjsonArchiveRecord.Reminder
        assertEquals("rem-legacy-match", legacyReminder.record.id)
        assertNull(legacyReminder.record.matchedTransactionId)
    }

    @Suppress("LongMethod")
    @Test
    fun fullRoundTrip_preservesMatchedTransactionIdOnCompletedBillReminders() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_n567_match_full")
            val cryptoRoot = tempFolder.newFolder("crypto_n567_match_full")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN567MatchFull"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "n567-match-roundtrip-pass!".toCharArray()

            smsProvider.insertRow(
                address = "AD-BESCOM-S",
                body = "BESCOM Bill Rs. 2450 due",
                date = 1_766_000_000_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            val smsId = smsProvider.rows.single().id

            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-completed-passbook-1",
                    sourceMessageId = smsId,
                    reminderType = "BILL",
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = 1_769_000_000_000L,
                    amountPaise = 245_000L,
                    status = "COMPLETED",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    matchedTransactionId = "txn-passbook-bescom-dec",
                ),
            )

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = 1_766_600_000_000L)
            assertNotNull(report.safResult)

            // Restore onto a fresh empty database
            database.close()
            database =
                Room
                    .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor { it.run() }
                    .setTransactionExecutor { it.run() }
                    .build()

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
            ) as RestoreOutcome.Completed

            val restored = database.reminderScheduleDao().getReminderWithSchedules("rem-completed-passbook-1")?.reminder
            assertNotNull(restored)
            assertEquals("COMPLETED", restored?.status)
            assertEquals("txn-passbook-bescom-dec", restored?.matchedTransactionId)
        }

    @Suppress("LongMethod")
    @Test
    fun restoreReminders_handlesMatchedTransactionIdBlankLegacyMergeAndReopenClearing() =
        runBlocking {
            val cryptoRoot = tempFolder.newFolder("crypto_n567_match_merge")
            val logger = PrivacySafeLogger()
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())

            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-legacy-merge",
                    reminderType = "BILL",
                    title = "Water Bill",
                    eventEpochMillis = 1_769_000_000_000L,
                    status = "COMPLETED",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    matchedTransactionId = "txn-existing-water",
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-legacy-blank-merge",
                    reminderType = "BILL",
                    title = "Gas Bill",
                    eventEpochMillis = 1_769_000_000_000L,
                    status = "COMPLETED",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    matchedTransactionId = "txn-existing-gas",
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-reopened-active",
                    reminderType = "BILL",
                    title = "Broadband Bill",
                    eventEpochMillis = 1_769_000_000_000L,
                    status = "COMPLETED",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    matchedTransactionId = "txn-stale-broadband",
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-dismissed-over-completed",
                    reminderType = "BILL",
                    title = "Cable Bill",
                    eventEpochMillis = 1_769_000_000_000L,
                    status = "COMPLETED",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_500_000_000L,
                    matchedTransactionId = "txn-stale-cable",
                ),
            )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )

            restoreStore.replaceRemindersWithSourceLinks(
                reminders =
                    listOf(
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-blank-insert",
                                    title = "Blank Match Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "COMPLETED",
                                    matchedTransactionId = "   ",
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-trimmed-insert",
                                    title = "Trimmed Match Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "COMPLETED",
                                    matchedTransactionId = "  txn-trimmed-1  ",
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-active-insert",
                                    title = "Active With Stale Match",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "ACTIVE",
                                    matchedTransactionId = "txn-should-not-persist",
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-legacy-merge",
                                    title = "Water Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "COMPLETED",
                                    matchedTransactionId = null,
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-legacy-blank-merge",
                                    title = "Gas Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "COMPLETED",
                                    matchedTransactionId = "   ",
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-reopened-active",
                                    title = "Broadband Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "ACTIVE",
                                    matchedTransactionId = "txn-stale-broadband",
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-dismissed-over-completed",
                                    title = "Cable Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    status = "DISMISSED",
                                    matchedTransactionId = null,
                                ),
                        ),
                    ),
                resolveSmsProviderId = { null },
            )

            val restoredById =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.reminder }
                    .associateBy { it.reminderId }

            assertNull(restoredById.getValue("rem-blank-insert").matchedTransactionId)
            assertEquals("txn-trimmed-1", restoredById.getValue("rem-trimmed-insert").matchedTransactionId)
            assertNull(restoredById.getValue("rem-active-insert").matchedTransactionId)
            assertEquals("txn-existing-water", restoredById.getValue("rem-legacy-merge").matchedTransactionId)
            assertEquals("txn-existing-gas", restoredById.getValue("rem-legacy-blank-merge").matchedTransactionId)
            assertEquals("ACTIVE", restoredById.getValue("rem-reopened-active").status)
            assertNull(restoredById.getValue("rem-reopened-active").matchedTransactionId)
            assertEquals("DISMISSED", restoredById.getValue("rem-dismissed-over-completed").status)
            assertNull(restoredById.getValue("rem-dismissed-over-completed").matchedTransactionId)
        }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
            )
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri,
                "N39Reminders",
                SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }
}
