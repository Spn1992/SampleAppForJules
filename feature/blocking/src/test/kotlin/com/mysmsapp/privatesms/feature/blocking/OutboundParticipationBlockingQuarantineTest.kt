package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class OutboundParticipationBlockingQuarantineTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    @Suppress("LongMethod")
    fun observeQuarantinedMessages_excludesOutboundParticipatedSendersFromUnknownSenderWithoutBypassingBlockRules() =
        runTest(testDispatcher) {
            val blockRuleDao = InMemoryBlockRuleDao()
            val metadataDao = InMemoryAppMetadataDao()
            val summaryDao =
                InMemoryInboxThreadSummaryDao(
                    listOf(
                        // User previously texted this number (formatted with spaces); latest is inbound
                        summary(
                            threadKey = "thread:1",
                            threadId = 1L,
                            senderAddress = "+91 98201 44101",
                            latestMessageIsOutbound = false,
                            hasOutboundMessage = true,
                        ),
                        // Pre-v36 legacy row where hasOutboundMessage is null but latestMessageIsOutbound = true
                        summary(
                            threadKey = "thread:2",
                            threadId = 2L,
                            senderAddress = "+919820144102",
                            latestMessageIsOutbound = true,
                            hasOutboundMessage = null,
                        ),
                        // Inbound-only unknown sender (must still be quarantined)
                        summary(
                            threadKey = "thread:3",
                            threadId = 3L,
                            senderAddress = "+919820144103",
                            latestMessageIsOutbound = false,
                            hasOutboundMessage = false,
                        ),
                        // Outbound-participated sender that the user explicitly blocks later
                        summary(
                            threadKey = "thread:4",
                            threadId = 4L,
                            senderAddress = "+919820144104",
                            latestMessageIsOutbound = false,
                            hasOutboundMessage = true,
                        ),
                    ),
                )

            val candidates =
                MutableStateFlow(
                    listOf(
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:1",
                            senderAddress = "+919820144101",
                            previewBody = "Reply from outbound-replied number",
                            timestampEpochMillis = 1_765_700_001_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:2",
                            senderAddress = "+919820144102",
                            previewBody = "Message from legacy outbound number",
                            timestampEpochMillis = 1_765_700_002_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:3",
                            senderAddress = "+919820144103",
                            previewBody = "Unsolicited message from unknown sender",
                            timestampEpochMillis = 1_765_700_003_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:4",
                            senderAddress = "+919820144104",
                            previewBody = "Now explicitly blocked sender",
                            timestampEpochMillis = 1_765_700_004_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                    ),
                )

            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(candidates),
                    singleMessageOverrideDao = fakeOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = UnsavedOnlyContactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                    inboxThreadSummaryDao = summaryDao,
                )

            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            repository.addRule(BlockingRuleKind.SENDER, "+919820144104")

            val quarantined = repository.observeQuarantinedMessages().first()
            val byId = quarantined.associateBy { it.smsId }

            assertEquals(setOf("sms:3", "sms:4"), byId.keys)
            assertEquals(QuarantineReason.UnknownSender, byId["sms:3"]?.reason)
            assertTrue(byId["sms:4"]?.reason is QuarantineReason.BlockedRule)
            // Trusted senders allowlist must remain untouched
            assertTrue(repository.getTrustedSenders().isEmpty())
        }

    private fun summary(
        threadKey: String,
        threadId: Long,
        senderAddress: String,
        latestMessageIsOutbound: Boolean?,
        hasOutboundMessage: Boolean?,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId * 10L,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Preview",
            timestampEpochMs = 1_765_700_000_000L + threadId,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = 1_765_700_000_000L + threadId,
            latestMessageIsOutbound = latestMessageIsOutbound,
            hasOutboundMessage = hasOutboundMessage,
        )

    private object UnsavedOnlyContactsResolver : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = true

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private class InMemoryBlockRuleDao : BlockRuleDao {
        private val rules = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rules

        override suspend fun getAllRules(): List<BlockRuleEntity> = rules.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = rules.value.filter { it.ruleType == ruleType }

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = rules.value.firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rules.value =
                rules.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rules.value =
                rules.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(
                            ruleType = ruleType,
                            pattern = pattern,
                            normalizedPattern = normalizedPattern,
                            updatedAtEpochMillis = updatedAtEpochMillis,
                        )
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            rules.value = rules.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rules.value = rules.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return rules.value.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            rules.value =
                rules.value.map { existing ->
                    if (existing.ruleId in ids) {
                        updated += 1
                        existing.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        existing
                    }
                }
            return updated
        }

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
            val ids = ruleIds.toSet()
            val before = rules.value.size
            rules.value = rules.value.filterNot { it.ruleId in ids }
            return before - rules.value.size
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            rules.value =
                rules.value.filterNot {
                    it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
                }
        }
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class InMemoryInboxThreadSummaryDao(
        initial: List<InboxThreadSummaryEntity>,
    ) : InboxThreadSummaryDao {
        private val rows = MutableStateFlow(initial)

        override suspend fun getAll(): List<InboxThreadSummaryEntity> = rows.value

        override suspend fun countAll(): Int = rows.value.size

        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) {
            val byKey = rows.value.associateBy { it.threadKey }.toMutableMap()
            for (summary in summaries) {
                byKey[summary.threadKey] = summary
            }
            rows.value = byKey.values.toList()
        }

        override suspend fun updateUnreadCount(
            threadKey: String,
            unreadCount: Int,
            updatedAtEpochMs: Long,
        ) = Unit

        override suspend fun clearAll() {
            rows.value = emptyList()
        }

        override fun observeOutboundParticipatedSenderAddresses(): Flow<List<String>> =
            rows.map { entities ->
                entities
                    .asSequence()
                    .filter {
                        (it.hasOutboundMessage == true || it.latestMessageIsOutbound == true) &&
                            it.senderAddress.isNotBlank()
                    }.map { it.senderAddress }
                    .distinct()
                    .toList()
            }
    }

    private fun fakePassbookDao(candidates: Flow<List<QuarantineCandidateMessageProjection>>): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> candidates
                else -> flowOf(emptyList<Any>())
            }
        } as PassbookDao

    private fun fakeOverrideDao(): SingleMessageOverrideDao =
        Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getByMessageIdsChunked" -> emptyList<SingleMessageOverrideEntity>()
                else -> flowOf(emptyList<Any>())
            }
        } as SingleMessageOverrideDao
}
