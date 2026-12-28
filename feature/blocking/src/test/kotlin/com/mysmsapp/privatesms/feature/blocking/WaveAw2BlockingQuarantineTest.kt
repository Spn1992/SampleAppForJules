package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAw2BlockingQuarantineTest {
    @get:Rule
    val composeRule = createComposeRule()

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

    private class RecordingBatchContactsResolver(
        private val savedNumbers: Set<String>,
        private val permissionGranted: Boolean = true,
    ) : ContactsResolver {
        val batchCalls = mutableListOf<List<String>>()

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? =
            if (permissionGranted && address in savedNumbers) {
                ContactSummary(displayName = "Saved", phoneNumber = address)
            } else {
                null
            }

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
            batchCalls += addresses.toList()
            if (!permissionGranted) return addresses.associateWith { null }
            return addresses.associateWith { lookupByPhoneNumber(it) }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    @Test
    fun unknownSenderQuarantineCard_showsPermissionNoticeWhenDeniedEvenWhileToggleOff() {
        composeRule.setContent {
            MySmsTheme {
                UnknownSenderQuarantineCard(
                    mode = UnknownSenderQuarantineMode.OFF,
                    onSelectMode = {},
                    isContactsPermissionGranted = false,
                )
            }
        }

        composeRule.onNodeWithTag("blocking_unknown_sender_contacts_warning").assertIsDisplayed()
    }

    @Test
    fun repository_deduplicatesUnknownSendersInBatchLookupAndRespectsRestoreOverride() =
        runTest {
            val metadataDao = InMemoryAppMetadataDao()
            val blockRuleDao = InMemoryBlockRuleDao()
            val contactsResolver =
                RecordingBatchContactsResolver(
                    savedNumbers = setOf("+919876500001"),
                    permissionGranted = true,
                )
            val messages =
                listOf(
                    smsEntity("sms:1", "+919999000111", "Unknown 1"),
                    smsEntity("sms:2", "+919999000111", "Unknown 1 repeat"),
                    smsEntity("sms:3", "+919999000222", "Restored unknown"),
                    smsEntity("sms:4", "+919876500001", "Saved contact"),
                    smsEntity("sms:5", "VM-HDFCBK", "DLT bank alert"),
                )
            val overrides =
                listOf(
                    SingleMessageOverrideEntity(
                        messageId = "sms:3",
                        targetCategory = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        updatedAtEpochMs = 1_000L,
                    ),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(messages),
                    singleMessageOverrideDao = fakeOverrideDao(overrides),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = contactsResolver,
                )

            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            val quarantined = repository.observeQuarantinedMessages().first()

            assertEquals(listOf("sms:1", "sms:2"), quarantined.map { it.smsId })
            assertTrue(quarantined.all { it.reason == QuarantineReason.UnknownSender })
            assertEquals(1, contactsResolver.batchCalls.size)
            assertEquals(
                listOf("+919999000111", "+919999000222", "+919876500001"),
                contactsResolver.batchCalls.single(),
            )
        }

    private fun smsEntity(
        id: String,
        sender: String,
        body: String,
    ): QuarantineCandidateMessageProjection =
        QuarantineCandidateMessageProjection(
            smsId = id,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = 1_700_000_000_000L,
            category = SmsCategory.PERSONAL.name,
        )

    private fun fakePassbookDao(messages: List<QuarantineCandidateMessageProjection>): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> MutableStateFlow(messages)
                else -> null
            }
        } as PassbookDao

    private fun fakeOverrideDao(overrides: List<SingleMessageOverrideEntity>): SingleMessageOverrideDao =
        Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAllOverrides" -> overrides
                "getByMessageIds", "getByMessageIdsChunked" -> {
                    val requestedIds = (args?.firstOrNull() as? Collection<*>)?.toSet().orEmpty()
                    overrides.filter { it.messageId in requestedIds }
                }
                else -> null
            }
        } as SingleMessageOverrideDao
}
