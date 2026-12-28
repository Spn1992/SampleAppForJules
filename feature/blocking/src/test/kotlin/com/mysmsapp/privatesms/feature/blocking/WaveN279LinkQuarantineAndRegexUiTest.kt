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
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN279LinkQuarantineAndRegexUiTest {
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

    @Test
    fun repository_linksOnlyModeQuarantinesOnlyUnknownSendersWithUrls() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val ruleDao = InMemoryBlockRuleDao()
            val messages =
                listOf(
                    QuarantineCandidateMessageProjection(
                        smsId = "sms:link",
                        senderAddress = "+919999000111",
                        previewBody = "Claim your prize at https://scam.example/win",
                        timestampEpochMillis = 2_000L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                    QuarantineCandidateMessageProjection(
                        smsId = "sms:nolink",
                        senderAddress = "+919999000222",
                        previewBody = "Hello, I am waiting outside",
                        timestampEpochMillis = 1_500L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                    QuarantineCandidateMessageProjection(
                        smsId = "sms:saved",
                        senderAddress = "+919876500001",
                        previewBody = "Photos at https://photos.example/123",
                        timestampEpochMillis = 1_000L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(messages),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver =
                        FakeContactsResolver(
                            savedNumbers = setOf("+919876500001"),
                            permissionGranted = true,
                        ),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )

            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.LINKS_ONLY)
            assertEquals(
                UnknownSenderQuarantineMode.LINKS_ONLY,
                repository.observeUnknownSenderQuarantineMode().first(),
            )
            assertEquals("links_only", metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue)

            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:link"), quarantined.map { it.smsId })
            assertEquals(QuarantineReason.UnknownSender, quarantined.first().reason)
        }

    @Test
    fun viewModel_persistsLinksOnlyModeAndHonorsPendingModeAfterPermissionGrant() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val ruleDao = InMemoryBlockRuleDao()
            val contactsResolver = FakeContactsResolver(savedNumbers = emptySet(), permissionGranted = false)
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(emptyList()),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = contactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    previewDebounceMillis = 0L,
                    computeDispatcher = testDispatcher,
                    quarantineSearchDebounceMillis = 0L,
                )
            advanceUntilIdle()

            // Request LINKS_ONLY before permission is granted
            viewModel.requestEnableUnknownSenderQuarantineAfterPermission(UnknownSenderQuarantineMode.LINKS_ONLY)
            contactsResolver.permissionGranted = true
            viewModel.onContactsPermissionResult(granted = true)
            advanceUntilIdle()

            assertEquals(UnknownSenderQuarantineMode.LINKS_ONLY, viewModel.uiState.value.unknownSenderQuarantineMode)
            assertTrue(viewModel.uiState.value.quarantineUnknownSenders)
            assertEquals("links_only", metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_status_quarantine_unknown_links_only),
                viewModel.uiState.value.statusBannerRes,
            )

            // Switch to OFF
            viewModel.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.OFF)
            advanceUntilIdle()
            assertEquals(UnknownSenderQuarantineMode.OFF, viewModel.uiState.value.unknownSenderQuarantineMode)
            assertFalse(viewModel.uiState.value.quarantineUnknownSenders)

            viewModel.viewModelScope.cancel()
        }

    @Test
    fun viewModel_validatesAndSavesRegexRuleWithLivePreview() =
        runTest(testDispatcher) {
            val ruleDao = InMemoryBlockRuleDao()
            val messages =
                listOf(
                    candidateProjection("sms:1", "+919999000111", "Win a FREE prize https://scam.example/claim", 2_000L),
                    candidateProjection("sms:2", "+919999000222", "See you tomorrow", 1_000L),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(messages),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    appMetadataDao = InMemoryAppMetadataDao(),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    previewDebounceMillis = 0L,
                    computeDispatcher = testDispatcher,
                    quarantineSearchDebounceMillis = 0L,
                )
            advanceUntilIdle()

            viewModel.openAddRuleOverlay(BlockingRuleKind.REGEX)
            // Unsafe ReDoS regex rejected inline
            viewModel.onDraftPatternChanged("(a+)+")
            advanceUntilIdle()
            val unsafeOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            assertTrue(unsafeOverlay.previewState is DraftRulePreviewState.InvalidPattern)
            viewModel.saveDraftRule()
            advanceUntilIdle()
            val afterUnsafeSave = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            assertNotNull(afterUnsafeSave.draftErrorRes)
            assertEquals(0, ruleDao.getAllRules().size)

            // Valid regex previews 1 match and saves
            viewModel.onDraftPatternChanged("""prize\s+https?://\S+""")
            advanceUntilIdle()
            val validOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            val matches = validOverlay.previewState as DraftRulePreviewState.Matches
            assertEquals(1, matches.totalMatchCount)

            viewModel.saveDraftRule()
            advanceUntilIdle()
            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            val savedRules = ruleDao.getAllRules()
            assertEquals(1, savedRules.size)
            assertEquals("REGEX", savedRules.first().ruleType)

            viewModel.viewModelScope.cancel()
        }

    private fun candidateProjection(
        smsId: String,
        senderAddress: String,
        previewBody: String,
        timestampEpochMillis: Long,
    ): QuarantineCandidateMessageProjection =
        QuarantineCandidateMessageProjection(
            smsId = smsId,
            senderAddress = senderAddress,
            previewBody = previewBody,
            timestampEpochMillis = timestampEpochMillis,
            category = SmsCategory.PERSONAL.name,
        )

    @Test
    fun blocklistTransferCodec_roundTripsRegexAndSkipsUnsafeRegex() {
        val rules =
            listOf(
                BlockRuleItem(
                    ruleId = "r-1",
                    type = com.mysmsapp.privatesms.core.database.BlockRuleType.KEYWORD,
                    pattern = """(loan|prize)\s+\d+""",
                    createdAtEpochMillis = 1_000L,
                    kind = BlockingRuleKind.REGEX,
                ),
            )
        val json = BlocklistTransferCodec.encodeToJson(rules = rules, trustedSenders = emptyList(), exportedAtEpochMillis = 5_000L)
        val parsed = BlocklistTransferCodec.parseText(json, fileNameHint = "blocklist.json") as BlocklistParseResult.Success
        assertEquals(1, parsed.parsed.rules.size)
        assertEquals(
            BlockingRuleKind.REGEX,
            parsed.parsed.rules
                .first()
                .kind,
        )
        assertEquals(
            """(loan|prize)\s+\d+""",
            parsed.parsed.rules
                .first()
                .displayPattern,
        )

        // CSV with one valid regex and one ReDoS regex
        val csv =
            """
            type,pattern
            regex,promo\s+\d+
            regex,(a+)+
            """.trimIndent()
        val csvParsed = BlocklistTransferCodec.parseText(csv, fileNameHint = "rules.csv") as BlocklistParseResult.Success
        assertEquals(1, csvParsed.parsed.rules.size)
        assertEquals(
            BlockingRuleKind.REGEX,
            csvParsed.parsed.rules
                .first()
                .kind,
        )
        assertEquals(1, csvParsed.parsed.skippedInvalidCount)
    }

    @Test
    fun blockingScreen_displaysRegexRuleOptionAndInlineError() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            unknownSenderQuarantineMode = UnknownSenderQuarantineMode.OFF,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleKind = BlockingRuleKind.REGEX,
                                    draftPattern = "(a+)+",
                                    draftError = "Nested quantifiers like (a+)+ are not allowed.",
                                ),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("draft_rule_type_REGEX").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_error", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun unknownSenderQuarantineCard_selectsLinksOnlyMode() {
        var selectedMode: UnknownSenderQuarantineMode? = null
        composeRule.setContent {
            MySmsTheme {
                UnknownSenderQuarantineCard(
                    mode = UnknownSenderQuarantineMode.OFF,
                    onSelectMode = { selectedMode = it },
                )
            }
        }
        composeRule.onNodeWithTag("blocking_unknown_sender_mode_OFF").assertIsSelected()
        composeRule.onNodeWithTag("blocking_unknown_sender_mode_LINKS_ONLY").assertIsNotSelected().performClick()
        assertEquals(UnknownSenderQuarantineMode.LINKS_ONLY, selectedMode)
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
            entries.value = entries.value + entities.associateBy { it.metadataKey }
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class InMemoryBlockRuleDao : BlockRuleDao {
        private val rules = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

        override suspend fun upsertRule(rule: BlockRuleEntity) {
            rules.value = rules.value.filterNot { it.ruleId == rule.ruleId } + rule
        }

        override suspend fun upsertRules(rules: List<BlockRuleEntity>) {
            val ids = rules.map { it.ruleId }.toSet()
            this.rules.value = this.rules.value.filterNot { it.ruleId in ids } + rules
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
    }

    private class FakeContactsResolver(
        private val savedNumbers: Set<String>,
        var permissionGranted: Boolean,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? =
            if (address in savedNumbers) {
                ContactSummary(
                    displayName = "Saved Contact",
                    phoneNumber = address,
                )
            } else {
                null
            }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private fun fakePassbookDao(messages: List<QuarantineCandidateMessageProjection>): PassbookDao =
        java.lang.reflect.Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> flowOf(messages)
                else -> flowOf(emptyList<Any>())
            }
        } as PassbookDao

    private fun dummyOverrideDao(): SingleMessageOverrideDao =
        java.lang.reflect.Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getByMessageIdsChunked" -> emptyList<Any>()
                else -> flowOf(emptyList<Any>())
            }
        } as SingleMessageOverrideDao
}
