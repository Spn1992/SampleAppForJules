package com.mysmsapp.privatesms.feature.blocking

import android.Manifest
import android.app.Application
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BlockingMatcherRulesAndQuarantineFixesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // --- Issue 1: Precompiled & cached TrustedSenderMatcher ---

    @Test
    fun compiledTrustedSenders_preNormalizesOnceAndMatchesPhonesAndHeadersInO1() {
        val allowlist = listOf("+91 98765-43210", "  hdfc bk  ", "HDFCBK")
        val compiled = TrustedSenderMatcher.compile(allowlist)

        assertFalse(compiled.isEmpty)
        assertEquals(setOf("9876543210", "HDFCBK"), compiled.normalizedKeys)
        assertTrue(compiled.isTrusted("9876543210"))
        assertTrue(compiled.isTrusted("+919876543210"))
        assertTrue(compiled.isTrusted("VM-HDFCBK"))
        assertTrue(compiled.isTrusted("  hdfc   bk "))
        assertFalse(compiled.isTrusted("+919999999999"))
        assertFalse(compiled.isTrusted("VM-SPAMCO"))
        assertFalse(compiled.isTrusted(""))
        assertFalse(compiled.isTrusted(null))
    }

    @Test
    fun trustedSenderMatcher_reusesCachedCompiledSnapshotAcrossRepeatedLookups() {
        val largeAllowlist = (1..200).map { "+91987650${it.toString().padStart(4, '0')}" } + "HDFCBK"
        assertTrue(TrustedSenderMatcher.isTrusted("9876500150", largeAllowlist))
        assertTrue(TrustedSenderMatcher.isTrusted("VM-HDFCBK", largeAllowlist))
        assertFalse(TrustedSenderMatcher.isTrusted("+919111111111", largeAllowlist))

        // Mutating to a different snapshot invalidates cache accurately
        val updatedAllowlist = listOf("+919111111111")
        assertTrue(TrustedSenderMatcher.isTrusted("9111111111", updatedAllowlist))
        assertFalse(TrustedSenderMatcher.isTrusted("VM-HDFCBK", updatedAllowlist))
    }

    @Test
    fun repository_observeQuarantinedMessages_filtersTrustedSendersWithCompiledIndex() =
        runTest(testDispatcher) {
            val blockRuleDao = InMemoryBlockRuleDao()
            val metadataDao = InMemoryAppMetadataDao()
            val messages =
                MutableStateFlow(
                    listOf(
                        candidate("sms:1", "VM-HDFCBK", "Bank alert", SmsCategory.SPAM.name),
                        candidate("sms:2", "+919876543210", "Trusted friend", SmsCategory.SPAM.name),
                        candidate("sms:3", "VM-SPAMCO", "Untrusted spam", SmsCategory.SPAM.name),
                    ),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(messages),
                    singleMessageOverrideDao = fakeOverrideDao(emptyList()),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )

            repository.addTrustedSender("HDFCBK")
            repository.addTrustedSender("+91 98765-43210")

            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(listOf("sms:3"), quarantined.map { it.smsId })
        }

    // --- Issue 2: Wildcard, non-numeric/alphanumeric, and international prefix rules ---

    @Test
    fun extendedMatcher_evaluatesWildcardNonNumericAndInternationalPrefixRules() {
        val wildcardEntity =
            BlockRuleEntity(
                ruleId = "r-wild",
                ruleType = BlockingRuleKind.WILDCARD.storageType,
                pattern = "98765????0",
                normalizedPattern = "98765????0",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val nonNumericEntity =
            BlockRuleEntity(
                ruleId = "r-nonnum",
                ruleType = BlockingRuleKind.NON_NUMERIC.storageType,
                pattern = ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                normalizedPattern = ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                createdAtEpochMillis = 2L,
                updatedAtEpochMillis = 2L,
            )
        val specificIntlEntity =
            BlockRuleEntity(
                ruleId = "r-intl-uk",
                ruleType = BlockingRuleKind.INTERNATIONAL_PREFIX.storageType,
                pattern = "+44",
                normalizedPattern = "+44",
                createdAtEpochMillis = 3L,
                updatedAtEpochMillis = 3L,
            )

        val compiled =
            ExtendedBlockRuleMatcher.compile(
                listOf(wildcardEntity, nonNumericEntity, specificIntlEntity),
            )

        assertEquals("r-wild", compiled.findMatchingRule("+91 98765-43210")?.ruleId)
        assertEquals("r-wild", compiled.findMatchingRule("9876500000")?.ruleId)
        assertNull(compiled.findMatchingRule("+919876543219"))

        assertEquals("r-nonnum", compiled.findMatchingRule("VM-LOANAD-P")?.ruleId)
        assertEquals("r-nonnum", compiled.findMatchingRule("PROMO")?.ruleId)
        assertNull(compiled.findMatchingRule("+919111122222"))

        assertEquals("r-intl-uk", compiled.findMatchingRule("+44 7700 900123")?.ruleId)
        assertEquals("r-intl-uk", compiled.findMatchingRule("00447700900123")?.ruleId)
        assertNull(compiled.findMatchingRule("447700900123"))
        assertNull(compiled.findMatchingRule("+914412345678"))
    }

    @Test
    fun extendedMatcher_wildcardGlobEvaluatesRedosProbesQuicklyWithoutBacktracking() {
        val sender = "A".repeat(28) + "X"
        val probePatterns =
            listOf(
                "A" + "*".repeat(16) + "B",
                "*A".repeat(14) + "B",
            )

        for ((index, pattern) in probePatterns.withIndex()) {
            val entity =
                BlockRuleEntity(
                    ruleId = "r-redos-$index",
                    ruleType = BlockingRuleKind.WILDCARD.storageType,
                    pattern = pattern,
                    normalizedPattern = pattern,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                )
            val compiled = ExtendedBlockRuleMatcher.compile(listOf(entity), "+91")
            assertFalse("Probe pattern should compile after normalization: $pattern", compiled.isEmpty)

            val startNanos = System.nanoTime()
            val match = compiled.findMatchingRule(sender)
            val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

            assertNull("Non-matching sender should return null for pattern: $pattern", match)
            assertTrue(
                "Wildcard evaluation exceeded 250ms ($elapsedMillis ms) for pattern: $pattern",
                elapsedMillis < 250L,
            )
            assertEquals("r-redos-$index", compiled.findMatchingRule("A".repeat(28) + "B")?.ruleId)
        }
    }

    @Test
    fun extendedMatcher_wildcardPreservesCombinedStarQuestionSemanticsAndCollapsesStars() {
        val collapsedValidation =
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.WILDCARD, "+1800***")
        assertTrue(collapsedValidation is ExtendedRuleValidationResult.Valid)
        assertEquals("+1800*", (collapsedValidation as ExtendedRuleValidationResult.Valid).rule.normalizedPattern)

        val starQuestionRule =
            BlockRuleEntity(
                ruleId = "r-star-q",
                ruleType = BlockingRuleKind.WILDCARD.storageType,
                pattern = "AD*?B",
                normalizedPattern = "AD*?B",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val questionStarRule =
            BlockRuleEntity(
                ruleId = "r-q-star",
                ruleType = BlockingRuleKind.WILDCARD.storageType,
                pattern = "VM?*9",
                normalizedPattern = "VM?*9",
                createdAtEpochMillis = 2L,
                updatedAtEpochMillis = 2L,
            )
        val compiledCombined = ExtendedBlockRuleMatcher.compile(listOf(starQuestionRule, questionStarRule))

        assertNull(compiledCombined.findMatchingRule("ADB"))
        assertEquals("r-star-q", compiledCombined.findMatchingRule("ADXB")?.ruleId)
        assertEquals("r-star-q", compiledCombined.findMatchingRule("AD123B")?.ruleId)
        assertNull(compiledCombined.findMatchingRule("VM9"))
        assertEquals("r-q-star", compiledCombined.findMatchingRule("VMX9")?.ruleId)
        assertEquals("r-q-star", compiledCombined.findMatchingRule("VMXYZ9")?.ruleId)
    }

    @Test
    fun extendedMatcher_wildcardEnforcesPatternLengthAndWildcardCountBounds() {
        val oversizedPattern = "A".repeat(64) + "*"
        assertTrue(
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.WILDCARD, oversizedPattern)
                is ExtendedRuleValidationResult.Invalid,
        )
        val tooManyWildcardsPattern = "*A".repeat(17) + "B"
        assertTrue(
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.WILDCARD, tooManyWildcardsPattern)
                is ExtendedRuleValidationResult.Invalid,
        )

        val compiledBounded =
            ExtendedBlockRuleMatcher.compile(
                listOf(
                    BlockRuleEntity(
                        ruleId = "r-oversized",
                        ruleType = BlockingRuleKind.WILDCARD.storageType,
                        pattern = oversizedPattern,
                        normalizedPattern = oversizedPattern,
                        createdAtEpochMillis = 1L,
                        updatedAtEpochMillis = 1L,
                    ),
                    BlockRuleEntity(
                        ruleId = "r-too-many-wildcards",
                        ruleType = BlockingRuleKind.WILDCARD.storageType,
                        pattern = tooManyWildcardsPattern,
                        normalizedPattern = tooManyWildcardsPattern,
                        createdAtEpochMillis = 2L,
                        updatedAtEpochMillis = 2L,
                    ),
                ),
            )
        assertTrue(compiledBounded.isEmpty)
    }

    @Test
    fun extendedMatcher_nonLocalInternationalRuleBlocksForeignAndAllowsLocal() {
        val nonLocalEntity =
            BlockRuleEntity(
                ruleId = "r-intl-nonlocal",
                ruleType = BlockingRuleKind.INTERNATIONAL_PREFIX.storageType,
                pattern = "*",
                normalizedPattern = "NON_LOCAL:+91",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val compiled = ExtendedBlockRuleMatcher.compile(listOf(nonLocalEntity))

        assertEquals("r-intl-nonlocal", compiled.findMatchingRule("+447700900123")?.ruleId)
        assertEquals("r-intl-nonlocal", compiled.findMatchingRule("0018005550199")?.ruleId)
        assertNull(compiled.findMatchingRule("+919876543210"))
        assertNull(compiled.findMatchingRule("00919876543210"))
        assertNull(compiled.findMatchingRule("9876543210"))
    }

    @Test
    fun quarantinedRuleMatchCache_delegatesExtendedRulesDirectlyToBlockRuleMatcher() {
        val blockRuleDao = InMemoryBlockRuleDao()
        val matcher = BlockRuleMatcher(blockRuleDao)
        val cache = QuarantinedRuleMatchCache()
        val rules =
            listOf(
                BlockRuleEntity("r-wild", BlockingRuleKind.WILDCARD.storageType, "+1800*", "+1800*", 1L, 1L),
                BlockRuleEntity(
                    "r-nonnum",
                    BlockingRuleKind.NON_NUMERIC.storageType,
                    ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                    ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                    2L,
                    2L,
                ),
                BlockRuleEntity("r-intl", BlockingRuleKind.INTERNATIONAL_PREFIX.storageType, "+44", "+44", 3L, 3L),
            )
        val candidates =
            listOf(
                candidate("sms:1", "+1 800-555-0199", "Toll-free spam", SmsCategory.PERSONAL.name),
                candidate("sms:2", "VM-SPAMCO-P", "Alphanumeric spam", SmsCategory.PERSONAL.name),
                candidate("sms:3", "+44 7700 900123", "Foreign spam", SmsCategory.PERSONAL.name),
                candidate("sms:4", "+919876543210", "Local friend", SmsCategory.PERSONAL.name),
            )

        val quarantined = cache.evaluateCandidates(candidates, rules, matcher)
        assertEquals(setOf("sms:1", "sms:2", "sms:3"), quarantined.map { it.smsId }.toSet())
        assertEquals(
            mapOf(
                "sms:1" to BlockingRuleKind.WILDCARD,
                "sms:2" to BlockingRuleKind.NON_NUMERIC,
                "sms:3" to BlockingRuleKind.INTERNATIONAL_PREFIX,
            ),
            quarantined.associate { item ->
                item.smsId to (item.reason as QuarantineReason.BlockedRule).ruleKind
            },
        )
    }

    @Test
    fun repository_persistsEvaluatesAndPreservesBroadExtendedRulesOnRestore() =
        runTest(testDispatcher) {
            val blockRuleDao = InMemoryBlockRuleDao()
            val metadataDao = InMemoryAppMetadataDao()
            val messages =
                MutableStateFlow(
                    listOf(
                        candidate("sms:1", "+1 800-555-0199", "Rotating spam", SmsCategory.PERSONAL.name),
                        candidate("sms:2", "PROMO-ALERT", "Promo offer", SmsCategory.PERSONAL.name),
                        candidate("sms:3", "+44 7700 900123", "Foreign scam", SmsCategory.PERSONAL.name),
                        candidate("sms:4", "+919876543210", "Local friend", SmsCategory.PERSONAL.name),
                        candidate("sms:5", "VM-HDFCBK", "Trusted bank", SmsCategory.PERSONAL.name),
                    ),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(messages),
                    singleMessageOverrideDao = fakeOverrideDao(emptyList()),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )

            val wildcardRule = repository.addRule(BlockingRuleKind.WILDCARD, "+1800*")
            val nonNumericRule = repository.addRule(BlockingRuleKind.NON_NUMERIC, "")
            val intlRule = repository.addRule(BlockingRuleKind.INTERNATIONAL_PREFIX, "0044")
            repository.addTrustedSender("HDFCBK")

            assertEquals(BlockingRuleKind.WILDCARD, wildcardRule.kind)
            assertEquals(BlockingRuleKind.NON_NUMERIC, nonNumericRule.kind)
            assertEquals(BlockingRuleKind.INTERNATIONAL_PREFIX, intlRule.kind)
            assertEquals("+44", intlRule.pattern)

            val observedRules = repository.observeRules().first()
            assertEquals(
                setOf(
                    BlockingRuleKind.WILDCARD,
                    BlockingRuleKind.NON_NUMERIC,
                    BlockingRuleKind.INTERNATIONAL_PREFIX,
                ),
                observedRules.map { it.kind }.toSet(),
            )

            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(setOf("sms:1", "sms:2", "sms:3"), quarantined.map { it.smsId }.toSet())
            val reasonById = quarantined.associate { it.smsId to it.reason }
            assertEquals(
                BlockingRuleKind.WILDCARD,
                (reasonById["sms:1"] as QuarantineReason.BlockedRule).ruleKind,
            )
            assertEquals(
                BlockingRuleKind.NON_NUMERIC,
                (reasonById["sms:2"] as QuarantineReason.BlockedRule).ruleKind,
            )
            assertEquals(
                BlockingRuleKind.INTERNATIONAL_PREFIX,
                (reasonById["sms:3"] as QuarantineReason.BlockedRule).ruleKind,
            )

            // Restoring a message matched by a broad extended rule must NOT delete the rule
            repository.restoreQuarantinedMessage(quarantined.first { it.smsId == "sms:1" })
            assertEquals(3, blockRuleDao.getAllRules().size)
        }

    @Test
    fun viewModel_validatesCreatesAndFiltersExtendedRuleKinds() =
        runTest(testDispatcher) {
            val blockRuleDao = InMemoryBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = null,
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    computeDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            // Invalid wildcard (too broad) is rejected
            viewModel.openAddRuleOverlay(BlockingRuleKind.WILDCARD, "*")
            viewModel.saveDraftRule()
            advanceUntilIdle()
            val invalidOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            assertNotNull(invalidOverlay.draftError)

            // Valid wildcard saves
            viewModel.onDraftPatternChanged("+1800*")
            viewModel.saveDraftRule()
            advanceUntilIdle()
            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)

            // Non-numeric saves without requiring text input
            viewModel.openAddRuleOverlay(BlockingRuleKind.NON_NUMERIC)
            viewModel.saveDraftRule()
            advanceUntilIdle()

            // International prefix saves
            viewModel.openAddRuleOverlay(BlockingRuleKind.INTERNATIONAL_PREFIX, "+44")
            viewModel.saveDraftRule()
            advanceUntilIdle()

            viewModel.selectRuleKindFilter(BlockingRuleKind.WILDCARD)
            advanceUntilIdle()
            val filtered = viewModel.uiState.value.contentState as BlockingContentState.Populated
            assertEquals(1, filtered.rules.size)
            assertEquals(BlockingRuleKind.WILDCARD, filtered.rules.single().kind)
        }

    @Test
    fun blockingScreen_addRuleSheetSupportsExtendedKindsAndNonNumericHint() {
        var savedCount = 0
        var selectedKind = BlockingRuleKind.WILDCARD
        var pattern = ""

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleKind = selectedKind,
                                    draftPattern = pattern,
                                ),
                        ),
                    onDraftRuleKindSelected = { selectedKind = it },
                    onDraftPatternChanged = { pattern = it },
                    onSaveDraftRule = { savedCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("draft_rule_type_WILDCARD").assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_input").performTextInput("+1800*")
        assertEquals("+1800*", pattern)
        composeRule.onNodeWithTag("add_block_rule_save").performClick()
        assertEquals(1, savedCount)
    }

    // --- Issue 3: Unknown-sender quarantine permission action, ON_RESUME refresh, accurate toggle state ---

    @Test
    fun viewModel_refusesToPersistUnknownSenderToggleWithoutContactsPermissionAndEnablesAfterGrant() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val blockRuleDao = InMemoryBlockRuleDao()
            val contactsResolver = ToggleableContactsResolver(permissionGranted = false)
            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = null,
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = contactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    computeDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isContactsPermissionGranted)
            assertFalse(viewModel.uiState.value.quarantineUnknownSenders)

            // Direct attempt without permission must NOT persist true
            viewModel.setQuarantineUnknownSenders(true)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.quarantineUnknownSenders)
            assertNull(metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS))
            assertTrue(viewModel.uiState.value.statusBannerIsError)

            // Simulating switch tap -> permission request -> grant in settings -> ON_RESUME refresh
            viewModel.requestEnableUnknownSenderQuarantineAfterPermission()
            contactsResolver.permissionGranted = true
            viewModel.refreshContactsPermission()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isContactsPermissionGranted)
            assertTrue(viewModel.uiState.value.quarantineUnknownSenders)
            assertEquals(
                "true",
                metadataDao.getByKey(BlockingRepository.KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue,
            )
            assertFalse(viewModel.uiState.value.statusBannerIsError)
        }

    @Test
    fun unknownSenderQuarantineCard_neverShowsSwitchOnWhenPermissionDeniedAndExposesActionButton() {
        var actionClicks = 0
        composeRule.setContent {
            MySmsTheme {
                UnknownSenderQuarantineCard(
                    mode = UnknownSenderQuarantineMode.ALL,
                    onSelectMode = {},
                    isContactsPermissionGranted = false,
                    onRequestContactsPermission = { actionClicks++ },
                )
            }
        }

        // Mode chips must reflect effective (OFF) state even if persisted mode=ALL
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_OFF")
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_ALL")
            .assertIsDisplayed()
            .assertIsNotSelected()
        composeRule.onNodeWithTag("blocking_unknown_sender_contacts_warning").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_grant_contacts_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, actionClicks)
    }

    @Test
    fun blockingRoute_requestsReadContactsOnWarningActionRefreshesOnResumeAndFallsBackToSettings() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        try {
            val contactsResolver = ToggleableContactsResolver(permissionGranted = false)
            val viewModel = createTestBlockingViewModel(contactsResolver, unconfined)
            val requestedPermissions = mutableListOf<String>()
            val fakeRegistryOwner = createPermissionRegistryOwner(requestedPermissions, grantResult = false)
            val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
            val fakeLifecycleOwner =
                object : androidx.lifecycle.LifecycleOwner {
                    override val lifecycle: Lifecycle
                        get() = lifecycleRegistry
                }

            composeRule.setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides fakeRegistryOwner,
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    MySmsTheme {
                        BlockingRoute(onBackClick = {}, viewModel = viewModel)
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
            composeRule.waitForIdle()

            // Tapping warning button requests READ_CONTACTS directly; denial keeps mode OFF
            composeRule.onNodeWithTag("blocking_unknown_sender_grant_contacts_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(Manifest.permission.READ_CONTACTS), requestedPermissions)
            assertFalse(viewModel.uiState.value.quarantineUnknownSenders)
            composeRule.onNodeWithTag("blocking_unknown_sender_mode_OFF").performScrollTo().assertIsSelected()

            // Permanent denial fallback: next tap opens App Settings
            composeRule.onNodeWithText("Open App Settings").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("blocking_unknown_sender_grant_contacts_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            val startedIntent = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent?.action)

            // User grants permission in system settings and returns -> ON_RESUME clears warning
            contactsResolver.permissionGranted = true
            composeRule.runOnUiThread {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.isContactsPermissionGranted)
            composeRule.onNodeWithTag("blocking_unknown_sender_contacts_warning").assertDoesNotExist()

            // Now selecting ALL enables and persists quarantine
            composeRule.onNodeWithTag("blocking_unknown_sender_mode_ALL").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("blocking_unknown_sender_mode_ALL").performScrollTo().assertIsSelected()
            assertTrue(viewModel.uiState.value.quarantineUnknownSenders)
            assertEquals(UnknownSenderQuarantineMode.ALL, viewModel.uiState.value.unknownSenderQuarantineMode)
        } finally {
            Dispatchers.setMain(testDispatcher)
        }
    }

    private fun createTestBlockingViewModel(
        contactsResolver: ContactsResolver,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): BlockingViewModel {
        val blockRuleDao = InMemoryBlockRuleDao()
        val repository =
            BlockingRepository(
                blockRuleDao = blockRuleDao,
                passbookDao = null,
                singleMessageOverrideDao = null,
                blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                appMetadataDao = InMemoryAppMetadataDao(),
                contactsResolver = contactsResolver,
                scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
        )
    }

    private fun createPermissionRegistryOwner(
        requestedPermissions: MutableList<String>,
        grantResult: Boolean,
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        if (input is String) {
                            requestedPermissions.add(input)
                        }
                        dispatchResult(requestCode, grantResult)
                    }
                }
        }

    private fun candidate(
        smsId: String,
        sender: String,
        body: String,
        category: String,
    ): QuarantineCandidateMessageProjection =
        QuarantineCandidateMessageProjection(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = 1_740_000_000_000L,
            category = category,
        )

    private class ToggleableContactsResolver(
        var permissionGranted: Boolean,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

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

    private fun fakePassbookDao(messagesFlow: Flow<List<QuarantineCandidateMessageProjection>>): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> messagesFlow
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
