package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1076SettingsPromoOptOutsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun baseUiState(
        records: List<PromoOptOutRecord> = emptyList(),
        errorMessage: String? = null,
    ): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            distributionFlavor = DistributionFlavor.OFFLINE,
            appVersionLabel = "2.0.0 (20)",
            promoOptOutRecords = records,
            promoOptOutErrorMessage = errorMessage,
        )

    @Test
    fun promoOptOutsSubScreen_navigationParentAndSearchRegistry() {
        assertEquals(SettingsSubScreen.NOTIFICATIONS, SettingsSubScreen.PROMO_OPT_OUTS.defaultParent())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val matches =
            SettingsItemRegistry.matchingEntries(
                query = "unsubscribe",
                uiState = baseUiState(),
                callbacks = SettingsCallbackAvailability(),
                resolveString = context::getString,
            )
        assertTrue(
            "Expected search for 'unsubscribe' to match promo opt-outs entry",
            matches.any {
                it.itemKey == SettingsItemKeys.NP_DRILLDOWN_PROMO_OPT_OUTS &&
                    it.searchTargetSubScreen == SettingsSubScreen.PROMO_OPT_OUTS
            },
        )
    }

    private fun samplePromoOptOutRecords(): List<PromoOptOutRecord> =
        listOf(
            PromoOptOutRecord(
                normalizedSenderKey = "56161",
                rawSender = "56161",
                mode = PromoOptOutMode.STOP_SMS_SENT,
                optedOutAtEpochMillis = 1_766_100_000_000L,
            ),
            PromoOptOutRecord(
                normalizedSenderKey = "SWIGGY",
                rawSender = "VM-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                optedOutAtEpochMillis = 1_766_000_000_000L,
            ),
        )

    @Test
    fun notificationsDrilldown_opensPromoOptOutsSubScreen_rendersRecordsAndReenableAction() {
        val reenabledSenders = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseUiState(records = samplePromoOptOutRecords()),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onClearPromoOptOut = { reenabledSenders.add(it) },
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PROMO_OPT_OUTS)
            .assertIsDisplayed()
            .assertTextContains("2 muted senders", substring = true)
            .performClick()
        composeRule.waitForIdle()

        val sectionNode = composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.SECTION).assertIsDisplayed()
        sectionNode.fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.EXPLANATION)
            .assertTextContains("arrive silently", substring = true)
        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.senderRow("56161")).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.modeBadge("56161"))
            .assertTextContains("STOP sent", substring = true)
        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.senderRow("SWIGGY")).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.modeBadge("SWIGGY"))
            .assertTextContains("Muted locally", substring = true)
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.reenableButton("SWIGGY"))
            .assertContentDescriptionEquals("Re-enable alerts for VM-SWIGGY-P")
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.reenableButton("56161"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Re-enable alerts for 56161")
            .performClick()
        assertEquals(listOf("56161"), reenabledSenders)
    }

    @Test
    fun promoOptOutsSection_blankSender_omitsContentDescriptionOverrideForVoiceLabel() {
        val records =
            listOf(
                PromoOptOutRecord(
                    normalizedSenderKey = "",
                    rawSender = "",
                    mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                    optedOutAtEpochMillis = 1_766_000_000_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsPromoOptOutsSection(
                    records = records,
                    errorMessage = null,
                    onReenableSender = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.SECTION)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.reenableButton(""))
            .assertIsDisplayed()
            .assertTextContains("Re-enable alerts")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    @Test
    fun promoOptOutsSubScreen_emptyState_isDisplayedWhenNoMutedSenders() {
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseUiState(records = emptyList()),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PROMO_OPT_OUTS)
            .assertIsDisplayed()
            .assertTextContains("No muted promotional senders", substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithText("No opted-out promotional senders").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "fr-rFR-w411dp-h891dp-xxhdpi")
    fun promoOptOutsSection_formatsDateUsingLocalLocaleAndRecomposesOnLocaleChange() {
        val sampleMillis = Instant.parse("2026-05-15T12:00:00Z").toEpochMilli()
        val expectedFr =
            Instant
                .ofEpochMilli(sampleMillis)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.FRANCE))
        val expectedUs =
            Instant
                .ofEpochMilli(sampleMillis)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.US))
        assertNotEquals(expectedFr, expectedUs)

        val records =
            listOf(
                PromoOptOutRecord(
                    normalizedSenderKey = "56161",
                    rawSender = "56161",
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    optedOutAtEpochMillis = sampleMillis,
                ),
            )
        var overrideLocaleTag by mutableStateOf<String?>(null)

        composeRule.setContent {
            val activeLocaleList = overrideLocaleTag?.let(::ComposeLocaleList) ?: LocalProvidableLocaleList.current
            CompositionLocalProvider(LocalProvidableLocaleList provides activeLocaleList) {
                MySmsTheme {
                    SettingsPromoOptOutsSection(
                        records = records,
                        errorMessage = null,
                        onReenableSender = {},
                        zoneId = ZoneOffset.UTC,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedFr, substring = true).assertIsDisplayed()

        composeRule.runOnIdle { overrideLocaleTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true).assertDoesNotExist()
    }

    @Test
    fun settingsViewModel_observesSortedOptOuts_clearsWithUndoAndHandlesStorageError() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val failingDao = FailingAppMetadataDao(db.appMetadataDao())
                val store = PromoOptOutStore(failingDao)
                store.recordOptOut("VM-SWIGGY-P", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 1_000L)
                store.recordOptOut("56161", PromoOptOutMode.STOP_SMS_SENT, nowMillis = 5_000L)

                val viewModel =
                    SettingsViewModel(
                        context = context,
                        installSourceDetector = FakeInstallSourceDetector(),
                        smsRoleController = FakeSmsRoleController(context.packageName),
                        backgroundInboxSorter = FakeBackgroundInboxSorter(),
                        promoOptOutStore = store,
                        ioDispatcher = Dispatchers.Unconfined,
                    )

                // Sorted descending by optedOutAtEpochMillis
                assertEquals(
                    listOf("56161", "VM-SWIGGY-P"),
                    viewModel.uiState.value.promoOptOutRecords
                        .map { it.rawSender },
                )

                // Clear removes record and emits undo snackbar
                viewModel.clearPromoOptOut("56161")
                assertEquals(
                    listOf("VM-SWIGGY-P"),
                    viewModel.uiState.value.promoOptOutRecords
                        .map { it.rawSender },
                )
                val undoEvent = viewModel.uiState.value.snackbarEvent
                assertNotNull(undoEvent)
                assertEquals("Undo", undoEvent?.actionLabel)
                assertNotNull(undoEvent?.onAction)

                // Undo restores original record with mode & timestamp
                undoEvent!!.onAction!!.invoke()
                assertEquals(
                    listOf("56161", "VM-SWIGGY-P"),
                    viewModel.uiState.value.promoOptOutRecords
                        .map { it.rawSender },
                )
                assertEquals(
                    PromoOptOutMode.STOP_SMS_SENT,
                    viewModel.uiState.value.promoOptOutRecords
                        .first()
                        .mode,
                )
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // Storage error on clear surfaces error message and keeps record intact
                failingDao.failDelete = true
                viewModel.clearPromoOptOut("56161")
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertEquals(2, viewModel.uiState.value.promoOptOutRecords.size)
            } finally {
                db.close()
            }
        }

    private class FailingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        var failDelete: Boolean = false

        override suspend fun deleteByKey(key: String) {
            if (failDelete) throw IllegalStateException("Simulated SQLCipher delete failure")
            delegate.deleteByKey(key)
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
}
