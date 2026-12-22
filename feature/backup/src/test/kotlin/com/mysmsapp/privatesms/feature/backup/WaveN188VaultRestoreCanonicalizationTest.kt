package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentMmsAndVaultRestoreHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN188VaultRestoreCanonicalizationTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var helper: PersistentMmsAndVaultRestoreHelper

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        helper =
            PersistentMmsAndVaultRestoreHelper(
                databaseProvider = Provider { db },
                providerGateway = null,
                attachmentCrypto = null,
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
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `restoreVaultedThread and batch restore canonicalize normalized_address_key for indexed lookup`() =
        runTest {
            val resolvedKeys = mutableListOf<String>()
            val singleRestored =
                helper.restoreVaultedThread(
                    record =
                        VaultedThreadRecord(
                            threadId = 10L,
                            normalizedAddressKey = " +91 98765-43210 ",
                            lockedAtMillis = 1_765_000_000_000L,
                        ),
                    resolveThreadIdByNormalizedAddress = { key ->
                        resolvedKeys += key
                        101L
                    },
                )
            assertTrue(singleRestored)
            assertEquals(listOf("+919876543210"), resolvedKeys)
            assertEquals("+919876543210", db.vaultTrashDao().getVaultedThread(101L)?.normalizedAddressKey)
            assertTrue(db.vaultTrashDao().existsVaultedThreadByNormalizedAddress("+919876543210"))

            val (batchRestoredCount, _) =
                helper.restoreVaultedThreadsAndTombstonesBatch(
                    vaultedThreads =
                        listOf(
                            VaultedThreadRecord(
                                threadId = 11L,
                                normalizedAddressKey = "09811122233",
                                lockedAtMillis = 1_765_000_000_001L,
                            ),
                            VaultedThreadRecord(
                                threadId = 12L,
                                normalizedAddressKey = "0091 98222 33344",
                                lockedAtMillis = 1_765_000_000_002L,
                            ),
                            VaultedThreadRecord(
                                threadId = 13L,
                                normalizedAddressKey = "   ",
                                lockedAtMillis = 1_765_000_000_003L,
                            ),
                        ),
                    tombstones = emptyList(),
                )
            assertEquals(2, batchRestoredCount)
            assertTrue(db.vaultTrashDao().existsVaultedThreadByNormalizedAddress("+919811122233"))
            assertTrue(db.vaultTrashDao().existsVaultedThreadByNormalizedAddress("+919822233344"))
            assertFalse(db.vaultTrashDao().existsVaultedThreadByNormalizedAddress("09811122233"))
        }
}
