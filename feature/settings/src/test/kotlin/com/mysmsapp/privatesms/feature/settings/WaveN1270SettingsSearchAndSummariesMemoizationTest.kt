package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1270SettingsSearchAndSummariesMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val distinctSearchResIds: List<Int> =
        SettingsItemRegistry.entries
            .flatMap { it.localizedSearchResIds }
            .distinct()

    private fun healthyUiState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            distributionFlavor = DistributionFlavor.OFFLINE,
            appVersionLabel = "2.0.0 (20)",
        )

    @Test
    @Suppress("LongMethod")
    fun settingsScreen_idleRecompositionsAndSubScreen_skipSearchStringLookups() {
        val baseResources = ApplicationProvider.getApplicationContext<Context>().resources
        val countingResources = CountingResources(baseResources)
        val searchOnlyProbeResIds =
            listOf(
                R.string.settings_appearance_subtitle,
                R.string.settings_chat_font_size_subtitle,
                R.string.settings_dynamic_color_subtitle,
            )

        var recomposeTick by mutableIntStateOf(0)
        val state = healthyUiState()

        composeRule.setContent {
            // Read tick so parent recomposes SettingsScreen while inputs stay unchanged.
            val currentTick = recomposeTick
            CompositionLocalProvider(LocalResources provides countingResources) {
                MySmsTheme {
                    SettingsScreen(
                        uiState = state,
                        onBackClick = { check(currentTick >= 0) },
                        onRestoreDefaultSmsClick = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Search is closed on Hub -> none of the search-only strings should have been resolved.
        searchOnlyProbeResIds.forEach { resId ->
            assertEquals(
                "Expected zero lookups for search-only string $resId while search is closed",
                0,
                countingResources.countFor(resId),
            )
        }

        // Idle recompositions on Hub must not trigger search string lookups.
        composeRule.runOnIdle { recomposeTick = 1 }
        composeRule.waitForIdle()
        composeRule.runOnIdle { recomposeTick = 2 }
        composeRule.waitForIdle()

        searchOnlyProbeResIds.forEach { resId ->
            assertEquals(
                "Expected zero lookups for search-only string $resId across idle Hub recompositions",
                0,
                countingResources.countFor(resId),
            )
        }

        // Navigating to a sub-screen and recomposing must also skip search evaluation.
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.runOnIdle { recomposeTick = 3 }
        composeRule.waitForIdle()

        searchOnlyProbeResIds.forEach { resId ->
            assertEquals(
                "Expected zero lookups for search-only string $resId on sub-screen",
                0,
                countingResources.countFor(resId),
            )
        }

        // Returning to Hub and typing in search triggers search string resolution once.
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("appearance")
        composeRule.waitForIdle()

        searchOnlyProbeResIds.forEach { resId ->
            assertEquals(
                "Expected exactly one lookup for search string $resId once search activates",
                1,
                countingResources.countFor(resId),
            )
        }
    }

    @Test
    fun evaluateSettingsSearchVisibility_memoizesStringsAcrossQueryEditsAndRefreshesOnConfigChange() {
        val baseResources = ApplicationProvider.getApplicationContext<Context>().resources
        val countingResources = CountingResources(baseResources)
        val initialConfig = Configuration(baseResources.configuration)
        val state = healthyUiState()

        var config by mutableStateOf(initialConfig)
        var query by mutableStateOf("auto-reply")
        var recomposeTick by mutableIntStateOf(0)
        var latestVisibility: SettingsSearchVisibility? = null

        composeRule.setContent {
            val tick = recomposeTick
            check(tick >= 0)
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalResources provides countingResources,
            ) {
                latestVisibility =
                    evaluateSettingsSearchVisibility(
                        searchQuery = query,
                        uiState = state,
                        hasAppLockCallback = false,
                        hasVaultAndBinCallback = false,
                        hasSpamAndBlockedCallback = false,
                        hasBackupCallback = false,
                    )
            }
        }
        composeRule.waitForIdle()

        val firstVisibility = requireNotNull(latestVisibility)
        assertTrue(firstVisibility.isMatched(SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY))
        assertEquals(distinctSearchResIds.size, countingResources.totalGetStringCalls.get())

        // Idle recomposition with identical inputs reuses both string map and matched visibility.
        composeRule.runOnIdle { recomposeTick = 1 }
        composeRule.waitForIdle()
        assertSame(firstVisibility, latestVisibility)
        assertEquals(distinctSearchResIds.size, countingResources.totalGetStringCalls.get())

        // Changing query re-runs matching against the memoized string map with zero extra lookups.
        composeRule.runOnIdle { query = "quiet hours" }
        composeRule.waitForIdle()
        val secondVisibility = requireNotNull(latestVisibility)
        assertTrue(secondVisibility.isMatched(SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS))
        assertEquals(distinctSearchResIds.size, countingResources.totalGetStringCalls.get())

        // Configuration / locale change invalidates remembered strings and refreshes search matches.
        countingResources.overrides[R.string.settings_appearance_title] = "Apparence Personnalisee"
        composeRule.runOnIdle {
            val frenchConfig = Configuration(initialConfig).apply { setLocale(Locale.FRANCE) }
            config = frenchConfig
            query = "Personnalisee"
        }
        composeRule.waitForIdle()

        val localizedVisibility = requireNotNull(latestVisibility)
        assertTrue(localizedVisibility.isMatched(SettingsItemKeys.MSG_APPEARANCE))
        assertEquals(distinctSearchResIds.size * 2, countingResources.totalGetStringCalls.get())
    }

    @Test
    fun buildSettingsSearchResults_memoizesAcrossIdleRecompositionsAndRefreshesOnConfigChange() {
        val baseResources = ApplicationProvider.getApplicationContext<Context>().resources
        val countingResources = CountingResources(baseResources)
        val initialConfig = Configuration(baseResources.configuration)
        val visibility = SettingsSearchVisibility(setOf(SettingsItemKeys.MSG_APPEARANCE))

        var config by mutableStateOf(initialConfig)
        var recomposeTick by mutableIntStateOf(0)
        var latestResults: List<SettingsSearchResultItem>? = null

        composeRule.setContent {
            val tick = recomposeTick
            check(tick >= 0)
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalResources provides countingResources,
            ) {
                latestResults =
                    buildSettingsSearchResults(
                        visibility = visibility,
                        onOpenAppLockClick = null,
                        onOpenVaultAndRecycleBinClick = null,
                        onOpenSpamAndBlockedClick = null,
                        onOpenBackupClick = null,
                    )
            }
        }
        composeRule.waitForIdle()

        val firstResults = requireNotNull(latestResults)
        assertEquals(1, firstResults.size)
        val lookupsAfterFirstPass = countingResources.totalGetStringCalls.get()
        assertTrue(lookupsAfterFirstPass > 0)

        // Idle recomposition must return the memoized list with zero extra string lookups.
        composeRule.runOnIdle { recomposeTick = 1 }
        composeRule.waitForIdle()
        assertSame(firstResults, latestResults)
        assertEquals(lookupsAfterFirstPass, countingResources.totalGetStringCalls.get())

        // Configuration change refreshes localized titles.
        countingResources.overrides[R.string.settings_appearance_title] = "Apparence"
        composeRule.runOnIdle {
            config = Configuration(initialConfig).apply { setLocale(Locale.FRANCE) }
        }
        composeRule.waitForIdle()

        val refreshedResults = requireNotNull(latestResults)
        assertEquals("Apparence", refreshedResults.single().title)
        assertTrue(countingResources.totalGetStringCalls.get() > lookupsAfterFirstPass)
    }

    @Test
    @Suppress("LongMethod")
    fun settingsHubSummaries_memoizesAcrossIdleRecompositions_andUpdatesOnTimestampAndConfigChange() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val baseResources = ApplicationProvider.getApplicationContext<Context>().resources
            val countingResources = CountingResources(baseResources)
            val initialConfig = Configuration(baseResources.configuration)
            val utc = ZoneId.of("UTC")
            val mondayAt0830 = ZonedDateTime.of(2026, 5, 18, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt1100 = ZonedDateTime.of(2026, 5, 18, 11, 0, 0, 0, utc).toInstant().toEpochMilli()
            val commuteRule =
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Drive",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60 + 45,
                    preset = AwayModePreset.DRIVING,
                )
            val state =
                healthyUiState().copy(
                    awayModeSettings =
                        AwayModeSettings(
                            isEnabled = false,
                            scheduleRules = listOf(commuteRule),
                        ),
                )

            var config by mutableStateOf(initialConfig)
            var nowEpochMillis by mutableLongStateOf(mondayAt0830)
            var recomposeTick by mutableIntStateOf(0)
            var latestSummaries: SettingsHubSummaryTexts? = null

            composeRule.setContent {
                val tick = recomposeTick
                check(tick >= 0)
                CompositionLocalProvider(
                    LocalConfiguration provides config,
                    LocalResources provides countingResources,
                ) {
                    latestSummaries =
                        SettingsHubSummaries(
                            uiState = state,
                            nowEpochMillis = nowEpochMillis,
                            zoneId = utc,
                        )
                }
            }
            composeRule.waitForIdle()

            val firstSummaries = requireNotNull(latestSummaries)
            assertEquals("Active (scheduled) · Morning Drive", firstSummaries.autoReply)
            val totalLookupsAfterFirstPass = countingResources.totalLookups()
            assertTrue(totalLookupsAfterFirstPass > 0)

            // Idle recomposition with unchanged inputs reuses cached SettingsHubSummaryTexts.
            composeRule.runOnIdle { recomposeTick = 1 }
            composeRule.waitForIdle()
            assertSame(firstSummaries, latestSummaries)
            assertEquals(totalLookupsAfterFirstPass, countingResources.totalLookups())

            // Changing explicit nowEpochMillis recomputes summaries and updates away-mode status.
            composeRule.runOnIdle { nowEpochMillis = mondayAt1100 }
            composeRule.waitForIdle()
            val afterTimeChange = requireNotNull(latestSummaries)
            assertEquals("1 schedule armed", afterTimeChange.autoReply)

            // Changing configuration refreshes localized summary strings.
            val lookupsBeforeConfigChange = countingResources.totalLookups()
            countingResources.overrides[R.string.settings_hub_advanced_summary] = "Chiffrement et outils"
            composeRule.runOnIdle {
                config = Configuration(initialConfig).apply { setLocale(Locale.FRANCE) }
            }
            composeRule.waitForIdle()
            val afterConfigChange = requireNotNull(latestSummaries)
            assertEquals("Chiffrement et outils", afterConfigChange.advanced)
            assertNotEquals(firstSummaries.advanced, afterConfigChange.advanced)
            assertTrue(countingResources.totalLookups() > lookupsBeforeConfigChange)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Suppress("DEPRECATION")
    private class CountingResources(
        private val delegate: Resources,
    ) : Resources(delegate.assets, delegate.displayMetrics, delegate.configuration) {
        val totalGetStringCalls = AtomicInteger(0)
        val totalGetQuantityStringCalls = AtomicInteger(0)
        val countsByResId = ConcurrentHashMap<Int, AtomicInteger>()
        val overrides = ConcurrentHashMap<Int, String>()

        fun countFor(resId: Int): Int = countsByResId[resId]?.get() ?: 0

        fun totalLookups(): Int = totalGetStringCalls.get() + totalGetQuantityStringCalls.get()

        private fun record(resId: Int) {
            countsByResId.computeIfAbsent(resId) { AtomicInteger(0) }.incrementAndGet()
        }

        override fun getString(id: Int): String {
            totalGetStringCalls.incrementAndGet()
            record(id)
            return overrides[id] ?: delegate.getString(id)
        }

        override fun getString(
            id: Int,
            vararg formatArgs: Any?,
        ): String {
            totalGetStringCalls.incrementAndGet()
            record(id)
            val override = overrides[id]
            return if (override != null) {
                String.format(Locale.getDefault(), override, *formatArgs)
            } else {
                delegate.getString(id, *formatArgs)
            }
        }

        override fun getQuantityString(
            id: Int,
            quantity: Int,
            vararg formatArgs: Any?,
        ): String {
            totalGetQuantityStringCalls.incrementAndGet()
            record(id)
            return delegate.getQuantityString(id, quantity, *formatArgs)
        }

        override fun getQuantityString(
            id: Int,
            quantity: Int,
        ): String {
            totalGetQuantityStringCalls.incrementAndGet()
            record(id)
            return delegate.getQuantityString(id, quantity)
        }
    }
}
