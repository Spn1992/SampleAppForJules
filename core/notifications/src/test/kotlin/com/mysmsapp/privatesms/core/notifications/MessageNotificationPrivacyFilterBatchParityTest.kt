package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MessageNotificationPrivacyFilterBatchParityTest {
    @Test
    @Suppress("LongMethod")
    fun `evaluateIncomingNotifications matches shouldPostIncomingNotification across all privacy rules and expired snooze cleanup`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val nowMillis = 1_760_000_000_000L
            val sequentialDb = PrivateSmsDatabase.buildInMemoryForTest(context)
            val batchedDb = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                seedParityFixtures(sequentialDb, nowMillis)
                seedParityFixtures(batchedDb, nowMillis)

                val sequentialFilter = newPrivacyFilter(sequentialDb, nowMillis)
                val batchedFilter = newPrivacyFilter(batchedDb, nowMillis)

                val candidates = buildParityCandidates()
                val sequentialResults =
                    candidates.map { candidate ->
                        sequentialFilter.shouldPostIncomingNotification(
                            threadId = candidate.threadId,
                            senderAddress = candidate.senderAddress,
                            providerMessageUri = candidate.providerMessageUri,
                            messageBody = candidate.messageBody,
                        )
                    }
                val batchedResults = batchedFilter.evaluateIncomingNotifications(candidates)

                assertEquals(
                    "Batched privacy filter must match per-thread shouldPostIncomingNotification exactly",
                    sequentialResults,
                    batchedResults,
                )

                val expectedResults =
                    listOf(
                        true, // 1. Visible SMS
                        true, // 2. Visible MMS
                        false, // 3. Vaulted by threadId
                        false, // 4. Vaulted by normalized sender
                        false, // 5. Muted via triage thread key
                        false, // 6. Muted via triage sender key
                        false, // 7. Muted via conversation preference
                        false, // 8. Muted via chat_notif_mode metadata
                        true, // 9. Thread-level DEFAULT overrides sender-level MUTED metadata
                        false, // 10. Active snooze
                        true, // 11. Expired snooze cleaned up -> allowed
                        false, // 12. Blocked by sender rule
                        false, // 13. Blocked by keyword rule
                        true, // 14. Trusted sender exempts block rule
                        false, // 15. Suppressed by SMS tombstone
                        false, // 16. Suppressed by MMS tombstone
                        false, // 17. Suppressed by non-numeric URI tombstone
                        false, // 18. Suppressed by TRASH_OWNED message_meta
                        false, // 19. Suppressed by VAULT_OWNED message_meta
                        true, // 20. Allowed PROVIDER_BACKED message_meta
                    )
                assertEquals(expectedResults, batchedResults)

                // Verify expired snooze cleanup side effects match in batchedDb
                assertNull(
                    "Expired snooze metadata key must be deleted",
                    batchedDb.appMetadataDao().getByKey("chat_snooze:thread_110"),
                )
                assertFalse(
                    "Leaked triage mute must be cleared after expired snooze",
                    batchedDb.threadTriageStateDao().getByThreadKey("thread:110")?.isMuted == true,
                )
                assertFalse(
                    "Leaked preference mute must be cleared after expired snooze",
                    batchedDb.conversationNotificationPreferenceDao().getByThreadKey("thread:110")?.isEffectivelyMuted() == true,
                )
            } finally {
                sequentialDb.close()
                batchedDb.close()
            }
        }

    private fun newPrivacyFilter(
        db: PrivateSmsDatabase,
        nowMillis: Long,
    ): MessageNotificationPrivacyFilter =
        MessageNotificationPrivacyFilter(
            dao = db.vaultTrashDao(),
            threadTriageStateDao = db.threadTriageStateDao(),
            blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            appMetadataDao = db.appMetadataDao(),
            clockMillis = { nowMillis },
        )

    private fun buildParityCandidates(): List<IncomingNotificationCandidate> =
        listOf(
            IncomingNotificationCandidate(101L, "+15550000101", "content://sms/1001", "Hello friend"),
            IncomingNotificationCandidate(102L, "+15550000102", "content://mms/1002", "Photo attachment"),
            IncomingNotificationCandidate(103L, "+15550000103", "content://sms/1003", "Vaulted by id"),
            IncomingNotificationCandidate(999L, "9876543210", "content://sms/1004", "Vaulted by sender"),
            IncomingNotificationCandidate(105L, "+15550000105", "content://sms/1005", "Muted thread triage"),
            IncomingNotificationCandidate(106L, "+91 98111-00106", "content://sms/1006", "Muted sender triage"),
            IncomingNotificationCandidate(107L, "+15550000107", "content://sms/1007", "Muted preference"),
            IncomingNotificationCandidate(108L, "+15550000108", "content://sms/1008", "Muted notif mode"),
            IncomingNotificationCandidate(109L, "+15550000109", "content://sms/1009", "Thread default beats sender muted"),
            IncomingNotificationCandidate(1100L, "+15550001100", "content://sms/1010", "Active snooze"),
            IncomingNotificationCandidate(110L, "+15550000110", "content://sms/1011", "Expired snooze"),
            IncomingNotificationCandidate(112L, "SPAM-SENDER", "content://sms/1012", "Regular text"),
            IncomingNotificationCandidate(113L, "+15550000113", "content://sms/1013", "Claim your casino prize now"),
            IncomingNotificationCandidate(114L, "TRUSTED-VIP", "content://sms/1014", "Claim your casino prize now"),
            IncomingNotificationCandidate(115L, "+15550000115", "content://sms/701", "SMS tombstone"),
            IncomingNotificationCandidate(116L, "+15550000116", "content://mms/702", "MMS tombstone"),
            IncomingNotificationCandidate(117L, "+15550000117", "content://sms/custom-tombstone", "Non-numeric tombstone"),
            IncomingNotificationCandidate(118L, "+15550000118", "content://sms/704", "Trashed message"),
            IncomingNotificationCandidate(119L, "+15550000119", "content://sms/705", "Vault-owned message"),
            IncomingNotificationCandidate(120L, "+15550000120", "content://sms/706", "Provider-backed message"),
        )

    @Suppress("LongMethod")
    private suspend fun seedParityFixtures(
        db: PrivateSmsDatabase,
        nowMillis: Long,
    ) {
        val vaultDao = db.vaultTrashDao()
        vaultDao.upsertVaultedThread(VaultedThreadEntity(103L, "+15550000103", nowMillis))
        vaultDao.upsertVaultedThread(VaultedThreadEntity(404L, "+919876543210", nowMillis))

        db.threadTriageStateDao().upsertAll(
            listOf(
                ThreadTriageStateEntity(threadKey = "thread:105", isMuted = true, updatedAtMillis = nowMillis),
                ThreadTriageStateEntity(threadKey = "sender:+919811100106", isMuted = true, updatedAtMillis = nowMillis),
                ThreadTriageStateEntity(threadKey = "thread:110", isMuted = true, updatedAtMillis = nowMillis),
            ),
        )

        db.conversationNotificationPreferenceDao().upsertAll(
            listOf(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:107",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = nowMillis,
                ),
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:110",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = nowMillis,
                ),
            ),
        )

        db.appMetadataDao().upsertValue("chat_notif_mode:thread:108", "MUTED", nowMillis)
        db.appMetadataDao().upsertValue("chat_notif_mode:thread:109", "DEFAULT", nowMillis)
        db.appMetadataDao().upsertValue("chat_notif_mode:sender:+15550000109", "MUTED", nowMillis)
        db.appMetadataDao().upsertValue("chat_snooze:thread_1100", (nowMillis + 60_000L).toString(), nowMillis)
        db.appMetadataDao().upsertValue("chat_snooze:thread_110", (nowMillis - 60_000L).toString(), nowMillis)

        db.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-sender",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "SPAM-SENDER",
                normalizedPattern = "spam-sender",
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        )
        db.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-keyword",
                ruleType = BlockRuleType.KEYWORD.name,
                pattern = "casino prize",
                normalizedPattern = "casino prize",
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        )
        db.trustedSenderDao().upsert(
            TrustedSenderEntity(
                trustedId = "trusted-1",
                normalizedAddress = "trusted-vip",
                displayAddress = "TRUSTED-VIP",
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        )

        val smsTombMetaId =
            vaultDao.insertMessageMeta(
                sampleMeta(MessageProtocol.SMS, 701L, 115L, "+15550000115", MessageStorageState.PROVIDER_BACKED, nowMillis),
            )
        vaultDao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = smsTombMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 701L,
                suppressedProviderUri = "content://sms/701",
                envelopeFingerprint = "fp-701",
                ownershipState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = nowMillis,
            ),
        )

        val mmsTombMetaId =
            vaultDao.insertMessageMeta(
                sampleMeta(MessageProtocol.MMS, 702L, 116L, "+15550000116", MessageStorageState.PROVIDER_BACKED, nowMillis),
            )
        vaultDao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = mmsTombMetaId,
                protocol = MessageProtocol.MMS,
                suppressedProviderId = 702L,
                suppressedProviderUri = "content://mms/702",
                envelopeFingerprint = "fp-702",
                ownershipState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = nowMillis,
            ),
        )

        val customTombMetaId =
            vaultDao.insertMessageMeta(
                sampleMeta(MessageProtocol.SMS, 703L, 117L, "+15550000117", MessageStorageState.PROVIDER_BACKED, nowMillis),
            )
        vaultDao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = customTombMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 703L,
                suppressedProviderUri = "content://sms/custom-tombstone",
                envelopeFingerprint = "fp-703",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = nowMillis,
            ),
        )

        vaultDao.insertMessageMeta(
            sampleMeta(MessageProtocol.SMS, 704L, 118L, "+15550000118", MessageStorageState.TRASH_OWNED, nowMillis),
        )
        vaultDao.insertMessageMeta(
            sampleMeta(MessageProtocol.SMS, 705L, 119L, "+15550000119", MessageStorageState.VAULT_OWNED, nowMillis),
        )
        vaultDao.insertMessageMeta(
            sampleMeta(MessageProtocol.SMS, 706L, 120L, "+15550000120", MessageStorageState.PROVIDER_BACKED, nowMillis),
        )
    }

    @Suppress("LongParameterList")
    private fun sampleMeta(
        protocol: MessageProtocol,
        providerId: Long,
        threadId: Long,
        address: String,
        storageState: MessageStorageState,
        nowMillis: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            protocol = protocol,
            providerMessageId = providerId,
            threadId = threadId,
            address = address,
            displayTitle = address,
            previewSummary = "Preview",
            isRead = false,
            timestampMillis = nowMillis,
            storageState = storageState,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )
}
