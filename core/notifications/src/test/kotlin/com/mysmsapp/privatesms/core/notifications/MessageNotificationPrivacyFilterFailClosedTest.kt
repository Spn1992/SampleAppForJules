package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MessageNotificationPrivacyFilterFailClosedTest {
    @Test
    fun `shouldPostIncomingNotification canonicalizes national, trunk-zero, formatted, and legacy vaulted numbers`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val dao = db.vaultTrashDao()
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 42L,
                        normalizedAddressKey = "+919876543210",
                        lockedAtMillis = 1_730_000_000_000L,
                    ),
                )
                // Legacy un-normalized row already persisted in SQLCipher before write-time canonicalization
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 43L,
                        normalizedAddressKey = "+91 98111-22233",
                        lockedAtMillis = 1_730_000_000_000L,
                    ),
                )

                val filter = MessageNotificationPrivacyFilter(dao)

                // Newly allocated threadId 999L with national, trunk-zero, and formatted variants must be suppressed
                assertFalse(filter.shouldPostIncomingNotification(999L, "9876543210", null))
                assertFalse(filter.shouldPostIncomingNotification(999L, "09876543210", null))
                assertFalse(filter.shouldPostIncomingNotification(999L, "+91 9876543210", null))
                assertFalse(filter.shouldPostIncomingNotification(999L, "+91 98765-43210", null))
                assertFalse(filter.shouldPostIncomingNotification(999L, "0091 98765 43210", null))

                // Legacy un-normalized stored row must match canonical E.164 and national variants
                assertFalse(filter.shouldPostIncomingNotification(1000L, "+919811122233", null))
                assertFalse(filter.shouldPostIncomingNotification(1000L, "9811122233", null))

                // Non-vaulted sender continues to be permitted
                assertTrue(filter.shouldPostIncomingNotification(1001L, "+919900001111", null))
            } finally {
                db.close()
            }
        }

    @Test
    fun `dispatcher fails closed before channel registration when filter is null or DAO throws`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)!!

        val throwingDao =
            Proxy.newProxyInstance(
                VaultTrashDao::class.java.classLoader,
                arrayOf(VaultTrashDao::class.java),
            ) { _, _, _ ->
                throw IllegalStateException("SQLCipher unavailable during Direct Boot")
            } as VaultTrashDao
        val dispatcherWithThrowingFilter =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = MessageNotificationPrivacyFilter(throwingDao),
            )
        val dispatcherWithoutFilter = AndroidSmsNotificationDispatcher(context)

        dispatcherWithThrowingFilter.notifyIncomingSms(
            messageUri = null,
            sender = "+919876543210",
            body = "Canary vaulted message",
            subId = 1,
            threadId = 42L,
        )
        dispatcherWithoutFilter.notifyIncomingSms(
            messageUri = null,
            sender = "+919876543210",
            body = "Canary vaulted message",
            subId = 1,
            threadId = 42L,
        )
        dispatcherWithThrowingFilter.notifyIncomingMms(
            mmsUri = Uri.parse("content://mms/inbox/42"),
            sender = "+919876543210",
            subject = "Canary vaulted MMS",
            retryableDownloadPending = false,
            subId = 1,
            threadId = 42L,
        )
        dispatcherWithoutFilter.notifyIncomingMms(
            mmsUri = Uri.parse("content://mms/inbox/42"),
            sender = "+919876543210",
            subject = "Canary vaulted MMS",
            retryableDownloadPending = false,
            subId = 1,
            threadId = 42L,
        )

        assertEquals(
            "Fail-closed dispatcher must return early before ensureChannelsRegistered()",
            0,
            manager.notificationChannels.size,
        )
        assertEquals(
            "Fail-closed dispatcher must never post notifications when filter is null or throws",
            0,
            shadowOf(manager).allNotifications.size,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `shouldPostIncomingNotification suppresses extended block rules and exempts allowlisted trusted senders`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val now = 1_765_000_000_000L
                db.blockRuleDao().upsertRules(
                    listOf(
                        BlockRuleEntity("r-wild", "WILDCARD", "+1800*", "+1800*", now, now),
                        BlockRuleEntity(
                            "r-nonnum",
                            "NON_NUMERIC",
                            BlockRuleMatcher.NON_NUMERIC_PATTERN,
                            BlockRuleMatcher.NON_NUMERIC_PATTERN,
                            now,
                            now,
                        ),
                        BlockRuleEntity("r-intl", "INTERNATIONAL_PREFIX", "+44", "+44", now, now),
                    ),
                )
                db.trustedSenderDao().upsert(
                    TrustedSenderEntity(
                        trustedId = "ts-bank",
                        displayAddress = "AD-HDFCBK-S",
                        normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("AD-HDFCBK-S"),
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                db.trustedSenderDao().upsert(
                    TrustedSenderEntity(
                        trustedId = "ts-uk-family",
                        displayAddress = "+44 7700 900123",
                        normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+44 7700 900123"),
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )

                val matcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
                val filter =
                    MessageNotificationPrivacyFilter(
                        dao = db.vaultTrashDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        blockRuleMatcher = matcher,
                    )

                // Extended rules suppress notifications for untrusted senders
                assertFalse(filter.shouldPostIncomingNotification(201L, "+1 800 555 0199", null, "Toll-free spam"))
                assertFalse(filter.shouldPostIncomingNotification(202L, "VM-SPAMCO-P", null, "Alphanumeric spam"))
                assertFalse(filter.shouldPostIncomingNotification(203L, "+44 7700 900999", null, "UK spam"))

                // Allowlisted trusted senders still trigger notifications despite matching extended rules
                assertTrue(filter.shouldPostIncomingNotification(204L, "AD-HDFCBK-S", null, "Account alert"))
                assertTrue(filter.shouldPostIncomingNotification(205L, "+447700900123", null, "Family message"))

                // Unmatched numeric local sender continues to trigger notifications
                assertTrue(filter.shouldPostIncomingNotification(206L, "+919900001111", null, "Normal SMS"))
            } finally {
                db.close()
            }
        }

    @Test
    fun `checksBlockRules reflects whether a BlockRuleMatcher or BlockRuleDao is configured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        try {
            val vaultOnlyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
            assertFalse(vaultOnlyFilter.checksBlockRules)

            val nullBlockDaoFilter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleDao = null,
                )
            assertFalse(nullBlockDaoFilter.checksBlockRules)

            val blockDaoFilter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleDao = db.blockRuleDao(),
                )
            assertTrue(blockDaoFilter.checksBlockRules)

            val blockMatcherFilter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
                )
            assertTrue(blockMatcherFilter.checksBlockRules)
        } finally {
            db.close()
        }
    }
}
