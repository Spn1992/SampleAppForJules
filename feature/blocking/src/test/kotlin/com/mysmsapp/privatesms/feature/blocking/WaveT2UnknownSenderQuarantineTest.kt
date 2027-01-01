package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveT2UnknownSenderQuarantineTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        testDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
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
        val upsertValueCalls = mutableListOf<Triple<String, String, Long>>()

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            upsertValueCalls += Triple(key, value, nowMillis)
            super.upsertValue(key, value, nowMillis)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    @Test
    fun repository_persistsUnknownSenderQuarantineToggleInAppMetadata() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val blockRuleDao = InMemoryBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = dummyPassbookDao(),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )

            assertEquals(UnknownSenderQuarantineMode.OFF, repository.observeUnknownSenderQuarantineMode().first())

            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            assertEquals(UnknownSenderQuarantineMode.ALL, repository.observeUnknownSenderQuarantineMode().first())
            assertEquals(
                "true",
                metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue,
            )

            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.OFF)
            assertEquals(UnknownSenderQuarantineMode.OFF, repository.observeUnknownSenderQuarantineMode().first())
            assertEquals(
                "false",
                metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue,
            )
        }

    @Test
    fun repository_setUnknownSenderQuarantineMode_usesUpsertValueAndPreservesCreatedAt() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val blockRuleDao = InMemoryBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = dummyPassbookDao(),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )

            repository.setUnknownSenderQuarantineMode(mode = UnknownSenderQuarantineMode.ALL, nowEpochMillis = 1_000L)
            repository.setUnknownSenderQuarantineMode(mode = UnknownSenderQuarantineMode.OFF, nowEpochMillis = 5_000L)

            assertEquals(
                listOf(
                    Triple(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS, "true", 1_000L),
                    Triple(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS, "false", 5_000L),
                ),
                metadataDao.upsertValueCalls,
            )
            val persisted = metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)
            assertEquals("false", persisted?.metadataValue)
            assertEquals(1_000L, persisted?.createdAtEpochMillis)
            assertEquals(5_000L, persisted?.updatedAtEpochMillis)
        }

    @Test
    fun viewModel_updatesQuarantineUnknownSendersStateAndStatusBanner() =
        runTest(testDispatcher) {
            val blockRuleDao = InMemoryBlockRuleDao()
            val grantedContactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = null,
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    contactsResolver = grantedContactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                )
            try {
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.quarantineUnknownSenders)

                viewModel.setQuarantineUnknownSenders(true)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.quarantineUnknownSenders)
                assertTrue(
                    viewModel.uiState.value.statusBannerMessage
                        .orEmpty()
                        .contains("quarantined", ignoreCase = true),
                )

                viewModel.setQuarantineUnknownSenders(false)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.quarantineUnknownSenders)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
            }
        }

    @Test
    fun blockingScreen_rendersUnknownSenderQuarantineSwitchAndInvokesToggleCallback() {
        var toggledValue: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            quarantineUnknownSenders = false,
                        ),
                    onToggleQuarantineUnknownSenders = { toggledValue = it },
                )
            }
        }

        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_unknown_sender_quarantine_card").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_OFF")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_ALL")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotSelected()
            .performClick()

        assertEquals(true, toggledValue)
    }

    @Test
    fun blockingScreen_reflectsEnabledUnknownSenderQuarantineSwitch() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            quarantineUnknownSenders = true,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_ALL")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
    }

    private fun dummyPassbookDao(): PassbookDao =
        java.lang.reflect.Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, _, _ -> kotlinx.coroutines.flow.flowOf(emptyList<Any>()) } as PassbookDao

    private fun dummyOverrideDao(): SingleMessageOverrideDao =
        java.lang.reflect.Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, _, _ -> kotlinx.coroutines.flow.flowOf(emptyList<Any>()) } as SingleMessageOverrideDao
}
