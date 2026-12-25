package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BlockRulePauseBackupRoundTripTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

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
        database.close()
    }

    @Test
    fun legacyBlockRuleBackupRecordWithoutIsEnabledDefaultsToTrue() {
        val legacyJson =
            """
            {
              "ruleId": "legacy-rule-1",
              "ruleType": "SENDER",
              "pattern": "+18005550199",
              "normalizedPattern": "+18005550199",
              "createdAtEpochMillis": 1766000000000,
              "updatedAtEpochMillis": 1766000000000
            }
            """.trimIndent()

        val decoded = Json.decodeFromString<BlockRuleBackupRecord>(legacyJson)
        assertEquals("legacy-rule-1", decoded.ruleId)
        assertTrue(decoded.isEnabled)
    }

    @Test
    fun blockRulesBackupExportAndRestorePreservesEnabledAndPausedState() =
        runTest {
            seedEnabledAndPausedRules()
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_000_500_000L,
                )
            val exported = dataSource.blockRules().toList()
            assertEquals(2, exported.size)
            assertTrue(exported.first { it.ruleId == "rule-active" }.isEnabled)
            assertFalse(exported.first { it.ruleId == "rule-paused" }.isEnabled)

            val redecoded = roundTripNdjson(exported)
            assertEquals(2, redecoded.size)
            database.clearAllTables()

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = immediateDispatchers,
                )
            assertEquals(2, restoreStore.restoreBlockRulesBatch(redecoded))
            assertTrue(database.blockRuleDao().getRuleById("rule-active")?.isEnabled == true)
            assertFalse(database.blockRuleDao().getRuleById("rule-paused")?.isEnabled ?: true)
        }

    private suspend fun seedEnabledAndPausedRules() {
        database.blockRuleDao().upsertRules(
            listOf(
                BlockRuleEntity(
                    ruleId = "rule-active",
                    ruleType = "SENDER",
                    pattern = "+18005550111",
                    normalizedPattern = "+18005550111",
                    createdAtEpochMillis = 1_766_000_000_000L,
                    updatedAtEpochMillis = 1_766_000_000_000L,
                    isEnabled = true,
                ),
                BlockRuleEntity(
                    ruleId = "rule-paused",
                    ruleType = "KEYWORD",
                    pattern = "free offer",
                    normalizedPattern = "free offer",
                    createdAtEpochMillis = 1_766_000_000_100L,
                    updatedAtEpochMillis = 1_766_000_000_200L,
                    isEnabled = false,
                ),
            ),
        )
    }

    private fun roundTripNdjson(records: List<BlockRuleBackupRecord>): List<BlockRuleBackupRecord> {
        val bytes = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(bytes)
        records.forEach { writer.writeRecord(NdjsonArchiveRecord.BlockRule(it)) }
        writer.flush()
        val redecoded = mutableListOf<BlockRuleBackupRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(bytes.toByteArray())) { record ->
            if (record is NdjsonArchiveRecord.BlockRule) {
                redecoded += record.record
            }
        }
        return redecoded
    }
}
