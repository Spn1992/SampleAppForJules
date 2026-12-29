package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupLightweightSupport
import com.mysmsapp.privatesms.feature.backup.worker.TelephonyWatermarkSummary
import io.mockk.coVerify
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LightweightBackupWatermarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: WatermarkTelephonyContentProvider
    private lateinit var mmsProvider: WatermarkTelephonyContentProvider

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = WatermarkTelephonyContentProvider()
        mmsProvider = WatermarkTelephonyContentProvider()
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun lightweightWatermark_usesScalarAggregatesWithoutFullTableScansOrThreadRescans() =
        runBlocking {
            val baseMs = 1_710_000_000_000L
            val threadCustomizationKey = "${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}thread:42"
            seedWatermarkAggregateTables(baseMs, threadCustomizationKey)

            val spiedRulesDao = spyk(database.scopedMoveRuleDao())
            val spiedTriageDao = spyk(database.threadTriageStateDao())
            val spiedMetadataDao = spyk(database.appMetadataDao())
            val spiedDb = spyk(database)
            every { spiedDb.scopedMoveRuleDao() } returns spiedRulesDao
            every { spiedDb.threadTriageStateDao() } returns spiedTriageDao
            every { spiedDb.appMetadataDao() } returns spiedMetadataDao

            val dataSource = StreamingDeviceBackupDataSource(application, spiedDb, null, null, baseMs)
            val initialWatermark = dataSource.computeLightweightChangeWatermark(BackupContentSelection())
            assertNotNull(initialWatermark)

            coVerify(exactly = 0) { spiedRulesDao.getAllRules() }
            coVerify(exactly = 0) { spiedTriageDao.getAll() }
            coVerify(exactly = 0) {
                spiedMetadataDao.getByKeyPrefixRange(BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX, any())
            }
            coVerify(atLeast = 1) {
                spiedMetadataDao.getAggregateByKeyPrefixRange(BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX, any())
            }
            assertTrue(
                "Watermark must never project THREAD_ID or ADDRESS for thread:* metadata",
                smsProvider.recordedProjections.none { proj ->
                    proj?.contains(Telephony.Sms.THREAD_ID) == true || proj?.contains(Telephony.Sms.ADDRESS) == true
                },
            )

            val noFinanceBefore = dataSource.computeLightweightChangeWatermark(BackupContentSelection(includeFinance = false))
            seedTransaction("txn_2", baseMs + 5_000L)
            val afterFinanceAll = dataSource.computeLightweightChangeWatermark(BackupContentSelection())
            val noFinanceAfter = dataSource.computeLightweightChangeWatermark(BackupContentSelection(includeFinance = false))
            assertNotEquals("Adding a finance transaction must change ALL watermark", initialWatermark, afterFinanceAll)
            assertEquals("Excluded finance category must not change watermark", noFinanceBefore, noFinanceAfter)

            database.appMetadataDao().upsert(
                AppMetadataEntity(threadCustomizationKey, """{"color":"#00FF00"}""", baseMs, baseMs + 9_000L),
            )
            val afterThreadMeta = dataSource.computeLightweightChangeWatermark(BackupContentSelection())
            assertNotEquals("Updating thread:* metadata must change watermark", afterFinanceAll, afterThreadMeta)
        }

    private suspend fun seedWatermarkAggregateTables(
        baseMs: Long,
        threadCustomizationKey: String,
    ) {
        smsProvider.rows.add(WatermarkRow(id = 10L, dateRaw = baseMs))
        mmsProvider.rows.add(WatermarkRow(id = 20L, dateRaw = baseMs / 1000L))
        database.appMetadataDao().upsert(
            AppMetadataEntity(threadCustomizationKey, """{"color":"#FF0000"}""", baseMs, baseMs),
        )
        database.scopedMoveRuleDao().upsertRule(sampleRule("rule_1", "+15550001", baseMs, baseMs))
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                "rem_1",
                10L,
                "BILL",
                "Pay Bill",
                eventEpochMillis = baseMs + 60_000L,
                status = "PENDING",
                createdAtEpochMillis = baseMs,
                updatedAtEpochMillis = baseMs,
            ),
        )
        database.reminderScheduleDao().upsertSchedule(
            ReminderScheduleEntity(
                "sched_1",
                "rem_1",
                baseMs + 60_000L,
                exactAlarmGranted = true,
                createdAtEpochMillis = baseMs,
                updatedAtEpochMillis = baseMs,
            ),
        )
        seedTransaction("txn_1", baseMs)
        database.threadTriageStateDao().upsert(ThreadTriageStateEntity("thread_10", isPinned = true, updatedAtMillis = baseMs))
    }

    @Test
    fun boundedTelephonyWatermark_usesLimit1AndFallsBackSafelyOnProviderExceptions() {
        smsProvider.rows.addAll(
            listOf(
                WatermarkRow(id = 1L, dateRaw = 1_000L),
                WatermarkRow(id = 5L, dateRaw = 5_000L),
                WatermarkRow(id = 3L, dateRaw = 9_000L),
            ),
        )

        // 1. Bundle QUERY_ARG_LIMIT=1 path
        val bundleSummary =
            StreamingDeviceBackupLightweightSupport.queryBoundedTelephonyWatermark(
                contentResolver = application.contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                idCol = Telephony.Sms._ID,
                dateCol = Telephony.Sms.DATE,
                dateSentCol = Telephony.Sms.DATE_SENT,
                normalizeMmsDate = false,
            )
        assertEquals(TelephonyWatermarkSummary(count = 3, maxId = 5L, maxDate = 9_000L), bundleSummary)
        assertTrue("Bundle query with QUERY_ARG_LIMIT=1 must be attempted", smsProvider.bundleQueryCalls.get() > 0)

        // 2. Fallback when Bundle query throws IllegalArgumentException
        smsProvider.throwOnBundleQuery = IllegalArgumentException("unsupported query args")
        val fallbackSummary =
            StreamingDeviceBackupLightweightSupport.queryBoundedTelephonyWatermark(
                contentResolver = application.contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                idCol = Telephony.Sms._ID,
                dateCol = Telephony.Sms.DATE,
                dateSentCol = Telephony.Sms.DATE_SENT,
                normalizeMmsDate = false,
            )
        assertEquals(TelephonyWatermarkSummary(count = 3, maxId = 5L, maxDate = 9_000L), fallbackSummary)

        // 3. Fail-open when provider throws SecurityException (returns null so backup is not falsely skipped)
        smsProvider.throwSecurityException = true
        val deniedSummary =
            StreamingDeviceBackupLightweightSupport.queryBoundedTelephonyWatermark(
                contentResolver = application.contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                idCol = Telephony.Sms._ID,
                dateCol = Telephony.Sms.DATE,
                dateSentCol = Telephony.Sms.DATE_SENT,
                normalizeMmsDate = false,
            )
        assertNull(deniedSummary)
    }

    @Test
    fun manualBackup_persistsWatermarkWithSingleStreamingSourceOpenAndSkipsNextUnchangedScheduledRun() =
        runBlocking {
            val baseMs = 1_720_000_000_000L
            smsProvider.rows.add(WatermarkRow(id = 1L, dateRaw = baseMs))

            val safDir = tempFolder.newFolder("saf-manual-single-pass")
            val treeUri = "content://tree/manual-single-pass"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val sourceOpens = AtomicInteger(0)
            val repo =
                createTestConfigRepo("lightweight_wm_single_pass") { nowMs ->
                    sourceOpens.incrementAndGet()
                    StreamingDeviceBackupDataSource(application, database, null, null, nowMs)
                }
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true))

            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = storage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )

            val manualOutcome = orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            assertFalse("Manual backup must not be skipped", manualOutcome.skippedUnchanged)
            assertEquals("Manual backup must open streaming source only once (no post-export scan)", 1, sourceOpens.get())
            assertNotNull("Manual backup must persist last backup watermark", repo.getLastBackupWatermark())

            val scheduledOutcome = orchestrator.runBackupNow(nowEpochMs = baseMs + 60_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue("Unchanged scheduled backup must be skipped", scheduledOutcome.skippedUnchanged)
            assertEquals("Scheduled unchanged check opens source once for lightweight watermark", 2, sourceOpens.get())
        }

    @Test
    fun benchmark_lightweightWatermarkVsFullStreamingHasherOnSeededDataset() =
        runBlocking {
            val baseMs = 1_700_000_000_000L
            seedWatermarkBenchmarkDataset(baseMs)

            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, baseMs + 10_000_000L)
            val repo = createTestConfigRepo("lightweight_wm_bench") { dataSource }
            val fullStreamingSource =
                object : StreamingBackupDataSource by dataSource {
                    override suspend fun computeLightweightChangeWatermark(contentSelection: BackupContentSelection): String? = null
                }

            val fullStartNs = System.nanoTime()
            val fullHash = repo.computeChangeWatermark(baseMs + 10_000_000L, BackupContentSelection(), fullStreamingSource)
            val fullElapsedMs = (System.nanoTime() - fullStartNs) / 1_000_000.0

            val lightStartNs = System.nanoTime()
            val lightHash1 = dataSource.computeLightweightChangeWatermark(BackupContentSelection())
            val lightElapsedMs = (System.nanoTime() - lightStartNs) / 1_000_000.0
            val lightHash2 = dataSource.computeLightweightChangeWatermark(BackupContentSelection())

            println(
                "BENCHMARK[BackupWatermark] rows=2000 " +
                    "fullStreamHashMs=${"%.2f".format(fullElapsedMs)} " +
                    "lightweightMs=${"%.2f".format(lightElapsedMs)}",
            )
            assertNotNull(fullHash)
            assertNotNull(lightHash1)
            assertEquals("Lightweight watermark must be deterministic", lightHash1, lightHash2)
        }

    private fun createTestConfigRepo(
        prefsName: String,
        sourceFactory: (Long) -> StreamingBackupDataSource,
    ): SharedPrefsBackupConfigRepository {
        val prefs = application.getSharedPreferences(prefsName, Application.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credDir = File(application.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { aesKey })
        return SharedPrefsBackupConfigRepository(
            context = application,
            prefs = prefs,
            credentialStore = credStore,
            payloadProvider = BackupPayloadProvider { BackupPayload(createdAtEpochMs = it, messages = emptyList()) },
            streamingSourceProvider = StreamingBackupSourceProvider { sourceFactory(it) },
            registerErasureHook = false,
        )
    }

    private suspend fun seedWatermarkBenchmarkDataset(baseMs: Long) {
        for (i in 1..1_500) {
            smsProvider.rows.add(WatermarkRow(i.toLong(), baseMs + i * 1_000L))
        }
        for (i in 1..200) {
            mmsProvider.rows.add(WatermarkRow(10_000L + i, (baseMs + i * 2_000L) / 1000L))
        }
        for (i in 1..150) {
            seedTransaction("txn_bench_$i", baseMs + i * 1_000L)
            database.scopedMoveRuleDao().upsertRule(sampleRule("rule_bench_$i", "+1555$i", baseMs, baseMs + i))
        }
    }

    private fun sampleRule(
        ruleId: String,
        sender: String,
        createdAt: Long,
        updatedAt: Long,
    ): ScopedMoveRuleEntity =
        ScopedMoveRuleEntity(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = "SENDER_ALL",
            targetCategory = "FINANCE",
            customFolderName = null,
            normalizedTemplateHash = "",
            scopedCompositeKey = "$sender|SENDER_ALL",
            intentLabelsCsv = "",
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = updatedAt,
        )

    private suspend fun seedTransaction(
        id: String,
        timestampMs: Long,
    ) {
        val sourceSmsId = "sms:$id"
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = sourceSmsId,
                    senderAddress = "AD-BANK-T",
                    previewBody = "Spent INR 100.00 at Merchant",
                    timestampEpochMillis = timestampMs,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = timestampMs,
                    updatedAt = timestampMs,
                ),
            ),
        )
        database.passbookDao().upsertTransactions(listOf(sampleTransaction(id, timestampMs)))
    }

    private fun sampleTransaction(
        id: String,
        timestampMs: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms:$id",
            pairedSourceSmsId = null,
            accountId = "acct_1",
            counterpartyAccountId = null,
            institution = "Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = "MERCHANT",
            merchantNormalized = "merchant",
            merchantDisplayName = "Merchant",
            amountPaise = 10_000L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = timestampMs,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = timestampMs,
            updatedAt = timestampMs,
            currencyCode = "INR",
            parsedAmountPaise = 10_000L,
        )
}

private data class WatermarkRow(
    val id: Long,
    val dateRaw: Long,
)

private class WatermarkTelephonyContentProvider : ContentProvider() {
    val rows = mutableListOf<WatermarkRow>()
    val recordedProjections = mutableListOf<Array<out String>?>()
    val bundleQueryCalls = AtomicInteger(0)
    var throwOnBundleQuery: RuntimeException? = null
    var throwSecurityException: Boolean = false

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        if (throwSecurityException) throw SecurityException("READ_SMS denied")
        if (queryArgs != null) {
            bundleQueryCalls.incrementAndGet()
            throwOnBundleQuery?.let { throw it }
            recordedProjections.add(projection)
            val limit = queryArgs.getInt(ContentResolver.QUERY_ARG_LIMIT, Int.MAX_VALUE)
            val sortCols = queryArgs.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS)
            val sortCol = sortCols?.firstOrNull()
            return buildCursor(projection, sortCol, limit)
        }
        return query(uri, projection, null, null, null)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        if (throwSecurityException) throw SecurityException("READ_SMS denied")
        recordedProjections.add(projection)
        val sortCol = sortOrder?.substringBefore(" ")?.trim()
        val limit = if (sortOrder?.contains("LIMIT 1", ignoreCase = true) == true) 1 else Int.MAX_VALUE
        return buildCursor(projection, sortCol, limit)
    }

    private fun buildCursor(
        projection: Array<out String>?,
        sortCol: String?,
        limit: Int,
    ): Cursor {
        val cols = projection?.toList() ?: DEFAULT_WATERMARK_COLUMNS
        val ordered =
            when (sortCol) {
                Telephony.Sms._ID -> rows.sortedByDescending { it.id }
                Telephony.Sms.DATE -> rows.sortedByDescending { it.dateRaw }
                else -> rows
            }.take(limit)
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in ordered) {
            cursor.addRow(cols.map { col -> WATERMARK_COLUMN_READERS[col]?.invoke(row) }.toTypedArray())
        }
        return cursor
    }

    private companion object {
        val DEFAULT_WATERMARK_COLUMNS =
            listOf(
                Telephony.Sms._ID,
                Telephony.Sms.DATE,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.TYPE,
                Telephony.Sms.THREAD_ID,
            )

        val WATERMARK_COLUMN_READERS: Map<String, (WatermarkRow) -> Any?> =
            mapOf(
                Telephony.Sms._ID to { it.id },
                Telephony.Sms.DATE to { it.dateRaw },
                Telephony.Sms.DATE_SENT to { it.dateRaw },
                Telephony.Sms.ADDRESS to { "+15550001" },
                Telephony.Sms.BODY to { "body-${it.id}" },
                Telephony.Sms.TYPE to { Telephony.Sms.MESSAGE_TYPE_INBOX },
                Telephony.Sms.THREAD_ID to { 1L },
                Telephony.Sms.READ to { 1 },
                Telephony.Sms.SEEN to { 1 },
                Telephony.Sms.STATUS to { -1 },
                Telephony.Sms.SUBSCRIPTION_ID to { 1 },
            )
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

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
