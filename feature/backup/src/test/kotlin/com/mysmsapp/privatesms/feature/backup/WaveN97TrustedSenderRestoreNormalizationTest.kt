package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN97TrustedSenderRestoreNormalizationTest {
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
        database.close()
    }

    @Test
    fun `restoreTrustedSendersBatch normalizes addresses with BlockRuleMatcher so existsByNormalizedAddress matches`() =
        runTest {
            val now = 1_800_000_000_000L
            val restoreStore = createRestoreStore(UnconfinedTestDispatcher(testScheduler))

            val records =
                listOf(
                    TrustedSenderBackupRecord(
                        trustedId = "ts-phone-old",
                        displayAddress = "+91 (98201) 44-120",
                        normalizedAddress = "  +91 (98201) 44-120  ",
                        note = "Older entry",
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 10_000L,
                    ),
                    TrustedSenderBackupRecord(
                        trustedId = "ts-phone-new",
                        displayAddress = "+91 9820144120",
                        normalizedAddress = "+91 98201 44120",
                        note = "Newer duplicate canonical entry",
                        createdAtEpochMillis = now - 5_000L,
                        updatedAtEpochMillis = now,
                    ),
                    TrustedSenderBackupRecord(
                        trustedId = "ts-header",
                        displayAddress = "VM-HDFCBK",
                        normalizedAddress = "  vm-hdfcbk  ",
                        note = "Bank header",
                        createdAtEpochMillis = now - 2_000L,
                        updatedAtEpochMillis = now - 2_000L,
                    ),
                )

            val restoredCount = restoreStore.restoreTrustedSendersBatch(records)
            assertEquals(3, restoredCount)

            val dao = database.trustedSenderDao()
            val expectedPhone = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201-44120")
            val expectedHeader = BlockRuleMatcher.normalizeTrustedSenderAddress("VM-HDFCBK")
            assertTrue(dao.existsByNormalizedAddress(expectedPhone))
            assertTrue(dao.existsByNormalizedAddress(expectedHeader))

            val allRows = dao.getAll()
            assertEquals(2, allRows.size)
            val phoneRow = allRows.first { it.normalizedAddress == expectedPhone }
            assertEquals("ts-phone-old", phoneRow.trustedId)
            assertEquals("Newer duplicate canonical entry", phoneRow.note)
            val headerRow = allRows.first { it.normalizedAddress == expectedHeader }
            assertEquals("ts-header", headerRow.trustedId)
        }

    private fun createRestoreStore(dispatcher: CoroutineDispatcher): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = application.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            logger = PrivacySafeLogger(),
            dispatcherProvider =
                object : DispatcherProvider {
                    override val io: CoroutineDispatcher = dispatcher
                    override val default: CoroutineDispatcher = dispatcher
                    override val main: CoroutineDispatcher = dispatcher
                },
        )
}
