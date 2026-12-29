package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1040ExcludeFromSpendOverrideBackupTest {
    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    @Test
    fun backupExportAndRestore_roundTripsExcludeFromSpendOverrideIncludingOptOutOnlyRecord() =
        runBlocking {
            val now = 1_798_000_000_000L
            val optOutOnly =
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "manual_cash_optout_1",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = now,
                    excludedFromSpend = false,
                    excludeFromSpendOverride = false,
                )
            val withBilledAndOverride =
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "manual_cash_fx_2",
                    note = "Hotel",
                    tags = listOf("travel"),
                    updatedAtEpochMillis = now,
                    excludedFromSpend = false,
                    billedInrOverridePaise = 420_000L,
                    excludeFromSpendOverride = true,
                )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    metadataValue =
                        PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                            listOf(optOutOnly, withBilledAndOverride),
                        ),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val exported = mutableListOf<PassbookTransactionAnnotationBackupRecord>()
            dataSource.passbookTransactionAnnotations().collect { exported += it }
            assertEquals(2, exported.size)
            assertEquals(false, exported.first { it.transactionId == optOutOnly.transactionId }.excludeFromSpendOverride)
            assertEquals(true, exported.first { it.transactionId == withBilledAndOverride.transactionId }.excludeFromSpendOverride)

            val restoredCount = createRestoreStore().restorePassbookTransactionAnnotationsBatch(exported) { null }
            assertEquals(2, restoredCount)

            val restoredRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restored = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredRaw).associateBy { it.transactionId }
            assertEquals(false, restored[optOutOnly.transactionId]?.excludeFromSpendOverride)
            assertEquals(true, restored[withBilledAndOverride.transactionId]?.excludeFromSpendOverride)
            assertEquals(420_000L, restored[withBilledAndOverride.transactionId]?.billedInrOverridePaise)
        }

    private fun createRestoreStore(): PersistentSmsRestoreStore {
        val dispatcher = UnconfinedTestDispatcher()
        val dispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = dispatcher
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
            }
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { targetDb },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = dispatcherProvider,
        )
    }

    @Test
    fun legacyBackupJsonWithoutExcludeFromSpendOverride_decodesCleanlyAsNull() {
        val legacyJson = """{"transactionId":"manual_cash_1","note":"Lunch","tags":["food"],"updatedAtEpochMillis":1700000000000}"""
        val decoded = Json.decodeFromString<PassbookTransactionAnnotationBackupRecord>(legacyJson)
        assertEquals("manual_cash_1", decoded.transactionId)
        assertEquals("Lunch", decoded.note)
        assertNull(decoded.excludeFromSpendOverride)
    }
}
