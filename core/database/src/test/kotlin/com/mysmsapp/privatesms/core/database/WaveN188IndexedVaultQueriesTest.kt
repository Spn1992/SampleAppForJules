package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN188IndexedVaultQueriesTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN verifies indexed primary key and normalized_address_key lookups with zero full scans`() =
        runTest {
            val now = 1_765_000_000_000L
            val vaultDao = db.vaultTrashDao()
            vaultDao.upsertVaultedThreads(
                (1L..120L).map { id ->
                    VaultedThreadEntity(
                        threadId = id,
                        normalizedAddressKey = "+9198000${id.toString().padStart(5, '0')}",
                        lockedAtMillis = now + id,
                    )
                },
            )
            db.threadTriageStateDao().upsertAll(
                (1L..120L).map { id ->
                    ThreadTriageStateEntity(
                        threadKey = "thread:$id",
                        isMuted = id <= 5L,
                        updatedAtMillis = now + id,
                    )
                },
            )

            val byIdPlan =
                explainQueryPlan(
                    "SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE thread_id = 42)",
                )
            assertFalse("Must not SCAN vaulted_thread_rule: $byIdPlan", byIdPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true))
            assertTrue(
                "Expected INTEGER PRIMARY KEY lookup for thread_id, got: $byIdPlan",
                byIdPlan.contains("INTEGER PRIMARY KEY", ignoreCase = true),
            )

            val bySingleAddressPlan =
                explainQueryPlan(
                    "SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key = '+919800000042')",
                )
            assertFalse(
                "Must not SCAN vaulted_thread_rule: $bySingleAddressPlan",
                bySingleAddressPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
            )
            assertTrue(
                "Expected index_vaulted_thread_rule_normalized_address_key, got: $bySingleAddressPlan",
                bySingleAddressPlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
            )

            val byBatchAddressPlan =
                explainQueryPlan(
                    "SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key IN ('+919800000042', '+919800000099'))",
                )
            assertFalse(
                "Must not SCAN vaulted_thread_rule: $byBatchAddressPlan",
                byBatchAddressPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
            )
            assertTrue(
                "Expected index_vaulted_thread_rule_normalized_address_key for batch IN, got: $byBatchAddressPlan",
                byBatchAddressPlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
            )

            val combinedSinglePlan =
                explainQueryPlan(
                    """
                    SELECT EXISTS(
                        SELECT 1 FROM vaulted_thread_rule WHERE thread_id = 42
                        UNION ALL
                        SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key = '+919800000042'
                    )
                    """.trimIndent(),
                )
            assertFalse(
                "Must not SCAN vaulted_thread_rule: $combinedSinglePlan",
                combinedSinglePlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
            )
            assertTrue(
                "Expected INTEGER PRIMARY KEY in combined single plan: $combinedSinglePlan",
                combinedSinglePlan.contains("INTEGER PRIMARY KEY", ignoreCase = true),
            )
            assertTrue(
                "Expected index_vaulted_thread_rule_normalized_address_key in combined single plan: $combinedSinglePlan",
                combinedSinglePlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
            )

            val combinedBatchPlan =
                explainQueryPlan(
                    """
                    SELECT EXISTS(
                        SELECT 1 FROM vaulted_thread_rule WHERE thread_id = 42
                        UNION ALL
                        SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key IN ('+919800000042', '+919800000099')
                    )
                    """.trimIndent(),
                )
            assertFalse(
                "Must not SCAN vaulted_thread_rule: $combinedBatchPlan",
                combinedBatchPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
            )
            assertTrue(
                "Expected INTEGER PRIMARY KEY in combined batch plan: $combinedBatchPlan",
                combinedBatchPlan.contains("INTEGER PRIMARY KEY", ignoreCase = true),
            )
            assertTrue(
                "Expected index_vaulted_thread_rule_normalized_address_key in combined batch plan: $combinedBatchPlan",
                combinedBatchPlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
            )

            val triageMutedPlan =
                explainQueryPlan(
                    """
                    SELECT * FROM thread_triage_state
                    WHERE is_muted = 1
                      AND (
                        thread_key IN ('thread:42', 'sender:+919800000042')
                        OR thread_key NOT LIKE 'thread:%'
                      )
                    """.trimIndent(),
                )
            assertFalse(
                "Must not SCAN thread_triage_state: $triageMutedPlan",
                triageMutedPlan.contains("SCAN thread_triage_state", ignoreCase = true),
            )
            assertTrue(
                "Expected index_thread_triage_state_is_muted, got: $triageMutedPlan",
                triageMutedPlan.contains("index_thread_triage_state_is_muted", ignoreCase = true),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `upsertVaultedThread and upsertVaultedThreads canonicalize normalized_address_key for indexed equality`() =
        runTest {
            val now = 1_765_000_000_000L
            val vaultDao = db.vaultTrashDao()
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 10L,
                    normalizedAddressKey = "+91 98765-43210",
                    lockedAtMillis = now,
                ),
            )
            vaultDao.upsertVaultedThreads(
                listOf(
                    VaultedThreadEntity(
                        threadId = 11L,
                        normalizedAddressKey = "09811122233",
                        lockedAtMillis = now,
                    ),
                    VaultedThreadEntity(
                        threadId = 12L,
                        normalizedAddressKey = "0091 98222 33344",
                        lockedAtMillis = now,
                    ),
                ),
            )

            assertEquals("+919876543210", vaultDao.getVaultedThread(10L)?.normalizedAddressKey)
            assertEquals("+919811122233", vaultDao.getVaultedThread(11L)?.normalizedAddressKey)
            assertEquals("+919822233344", vaultDao.getVaultedThread(12L)?.normalizedAddressKey)

            assertTrue(vaultDao.isThreadOrNormalizedAddressVaulted(threadId = null, normalizedAddressKey = "+919876543210"))
            assertTrue(vaultDao.isThreadOrNormalizedAddressVaulted(threadId = 999L, normalizedAddressKey = "+919811122233"))
            assertTrue(
                vaultDao.isThreadOrNormalizedAddressesVaulted(
                    threadId = null,
                    normalizedAddressKeys = listOf("+919999999999", "+919822233344"),
                ),
            )
            assertFalse(
                vaultDao.isThreadOrNormalizedAddressesVaulted(
                    threadId = 999L,
                    normalizedAddressKeys = listOf("+919999999999", "+919888888888"),
                ),
            )

            val ledgerDao = db.scheduledMessageLedgerDao()
            assertTrue(
                ledgerDao.isThreadOrNormalizedAddressesVaultedForDispatch(
                    threadId = 10L,
                    normalizedAddressKeys = emptyList(),
                ),
            )
            assertTrue(
                ledgerDao.isThreadOrNormalizedAddressesVaultedForDispatch(
                    threadId = null,
                    normalizedAddressKeys = listOf("+919999999999", "+919811122233"),
                ),
            )
            assertFalse(
                ledgerDao.isThreadOrNormalizedAddressesVaultedForDispatch(
                    threadId = 999L,
                    normalizedAddressKeys = listOf("+919999999999"),
                ),
            )
        }

    private fun explainQueryPlan(sql: String): String {
        val lines = mutableListOf<String>()
        db.openHelper.readableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailIdx)
            }
        }
        return lines.joinToString(separator = "\n")
    }
}
