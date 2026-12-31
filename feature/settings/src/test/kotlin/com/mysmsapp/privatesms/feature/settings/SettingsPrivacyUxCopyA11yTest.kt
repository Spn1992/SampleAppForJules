package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseRecoveryController
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyCoordinator
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyExecutor
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsPrivacyUxCopyA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `notification preview privacy switch reads and writes canonical notification_preview_privacy_mode key`() =
        runTest {
            val dao = FakePrivacyAuditMetadataDao()
            val store = SettingsExperiencePreferencesStore(dao)

            assertFalse(store.observePreferences().first().hideNotificationPreviews)

            store.setHideNotificationPreviews(enabled = true, nowMillis = 1_000L)
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                dao.getByKey(SettingsExperiencePreferencesStore.KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)?.metadataValue,
            )
            assertTrue(store.observePreferences().first().hideNotificationPreviews)

            store.setHideNotificationPreviews(enabled = false, nowMillis = 2_000L)
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_OTP_CODES.name,
                dao.getByKey(SettingsExperiencePreferencesStore.KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)?.metadataValue,
            )
            assertFalse(store.observePreferences().first().hideNotificationPreviews)

            // External write to canonical key is immediately reflected
            dao.upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = "HIDE_SENDER_AND_CONTENT",
                nowMillis = 3_000L,
            )
            assertTrue(store.observePreferences().first().hideNotificationPreviews)
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                store.observePreferences().first().notificationPreviewPrivacyMode,
            )

            // Multi-option persistence supports SHOW_SENDER_ONLY and clears legacy hide flag
            dao.upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_HIDE_NOTIFICATION_PREVIEWS,
                value = "true",
                nowMillis = 3_500L,
            )
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                store.observePreferences().first().notificationPreviewPrivacyMode,
            )

            store.setNotificationPreviewPrivacyMode(
                mode = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY,
                nowMillis = 4_000L,
            )
            assertEquals(
                NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
                dao.getByKey(SettingsExperiencePreferencesStore.KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)?.metadataValue,
            )
            assertNull(dao.getByKey(SettingsExperiencePreferencesStore.KEY_HIDE_NOTIFICATION_PREVIEWS))
            val senderOnlyPrefs = store.observePreferences().first()
            assertEquals(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY, senderOnlyPrefs.notificationPreviewPrivacyMode)
            assertFalse(senderOnlyPrefs.hideNotificationPreviews)
        }

    @Test
    fun `SettingsNotificationsCard renders accessible 4-option notification preview selector with RadioButton semantics`() {
        var selectedMode = NotificationPreviewPrivacyMode.HIDE_OTP_CODES
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationsCard(
                        isNotificationsGranted = true,
                        channels = emptyList(),
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = {},
                        notificationPreviewPrivacyMode = selectedMode,
                        onSelectNotificationPreviewPrivacyMode = { selectedMode = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Notification previews")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_GROUP)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val isRadioButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        NotificationPreviewPrivacyMode.entries.forEach { mode ->
            val node = composeRule.onNodeWithTag(SettingsTestTags.notificationPreviewPrivacyModeOption(mode))
            node
                .assertIsDisplayed()
                .assert(isRadioButton)
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.Selected,
                        mode == NotificationPreviewPrivacyMode.HIDE_OTP_CODES,
                    ),
                )
        }

        // Plain user-facing copy without raw enum names
        composeRule.onNodeWithText("Sender name only").assertIsDisplayed()
        composeRule.onNodeWithText("SHOW_SENDER_ONLY", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("HIDE_OTP_CODES", substring = true).assertDoesNotExist()

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationPreviewPrivacyModeOption(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
            ).performClick()
        composeRule.waitForIdle()
        assertEquals(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY, selectedMode)
    }

    @Test
    fun `chat font size persists both chat_font_size_option and chat_font_scale and reflects external scale updates`() =
        runTest {
            val dao = FakePrivacyAuditMetadataDao()
            val store = SettingsExperiencePreferencesStore(dao)

            store.setChatFontSize(ChatFontSizeOption.LARGE, nowMillis = 1_000L)
            assertEquals(
                "LARGE",
                dao.getByKey(SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE)?.metadataValue,
            )
            assertEquals(
                "1.25",
                dao.getByKey(SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SCALE)?.metadataValue,
            )
            assertEquals(ChatFontSizeOption.LARGE, store.observePreferences().first().chatFontSize)

            // Pinch-to-zoom update from conversation screen updates chat_font_scale later
            dao.upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SCALE,
                value = "1.5",
                nowMillis = 5_000L,
            )
            assertEquals(ChatFontSizeOption.EXTRA_LARGE, store.observePreferences().first().chatFontSize)
        }

    @Test
    fun `SettingsScreen renders section headings, search filters cards, and Advanced collapses by default`() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
            )
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        // Clickable hub category cards expose Role.Button and do NOT merge conflicting Heading semantics
        assertHubCategoryCardsExposeButtonWithoutHeading()

        // Default SMS role card exposes polite live region on its isolated status body (not outer card wrapping the action button)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                androidx.compose.ui.test.hasParent(
                    androidx.compose.ui.test
                        .hasTestTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD),
                ) and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        // Advanced cards are not rendered on the Hub until opened
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD).assertDoesNotExist()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED)
        composeRule.scrollToSettingsTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD).assertIsDisplayed()

        // Return to Hub and verify search finds and navigates to Advanced encryption card
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_CARD).assertDoesNotExist()

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("encryption")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("db_encryption")).performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertDoesNotExist()

        // Return to Hub and verify empty state for non-matching query
        composeRule.navigateBackSettingsSubScreen()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("zzzz_no_match")
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun assertHubCategoryCardsExposeButtonWithoutHeading() {
        val noHeading = SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)
        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        listOf(
            SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX to SettingsTestTags.SETTINGS_SECTION_APPEARANCE_INBOX,
            SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING to SettingsTestTags.SETTINGS_SECTION_MESSAGING,
            SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS to SettingsTestTags.SETTINGS_SECTION_NOTIFICATIONS,
            SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY to SettingsTestTags.SETTINGS_SECTION_PRIVACY_SECURITY,
            SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE to SettingsTestTags.SETTINGS_SECTION_BACKUP_STORAGE,
            SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED to SettingsTestTags.SETTINGS_SECTION_ADVANCED,
            SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT to SettingsTestTags.SETTINGS_SECTION_ABOUT_SUPPORT,
        ).forEach { (cardTag, sectionTag) ->
            composeRule
                .scrollToSettingsTag(cardTag)
                .assertIsDisplayed()
                .assert(isButton)
                .assert(noHeading)
            composeRule
                .onNodeWithTag(sectionTag, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(noHeading)
        }
    }

    @Test
    fun `SettingsSubScreenDrillDownCard exposes Role Button with onClickLabel and no Heading semantics`() {
        var clicked = false
        composeRule.setContent {
            MySmsTheme {
                SettingsSubScreenDrillDownCard(
                    title = "Quick replies",
                    summary = "3 templates",
                    testTag = "drilldown_quick_replies",
                    onClick = { clicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        val noHeading = SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)
        val cardNode = composeRule.onNodeWithTag("drilldown_quick_replies")
        cardNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(noHeading)
        val semanticsNode = cardNode.fetchSemanticsNode()
        assertFalse(
            "Drill-down card must expose a non-blank onClickLabel",
            semanticsNode.config[SemanticsActions.OnClick].label.isNullOrBlank(),
        )

        fun assertNoHeadingDescendant(node: SemanticsNode) {
            assertFalse(
                "Drill-down card descendants must not define Heading semantics",
                SemanticsProperties.Heading in node.config,
            )
            node.children.forEach { child -> assertNoHeadingDescendant(child) }
        }
        assertNoHeadingDescendant(
            composeRule.onNodeWithTag("drilldown_quick_replies", useUnmergedTree = true).fetchSemanticsNode(),
        )

        cardNode.performClick()
        composeRule.waitForIdle()
        assertTrue(clicked)
    }

    @Test
    fun `SMS signature editor collapses when disabled and exposes Role Switch semantics`() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmsSignatureCard(
                        isSignatureEnabled = false,
                        globalSignature = "-- Sent privately",
                        activeSims = emptyList(),
                        perSimSignatures = emptyMap(),
                        onToggleSignatureEnabled = {},
                        onSaveGlobalSignature = {},
                        onSavePerSimSignature = { _, _ -> },
                    )
                }
            }
        }

        val signatureSwitch = composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_ENABLED_SWITCH)
        signatureSwitch
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        val switchNode = signatureSwitch.fetchSemanticsNode()
        switchNode.assertVoiceLabelAndToggleSemantics()
        assertNull(
            "SMS_SIGNATURE_ENABLED_SWITCH must not override merged title/subtitle with contentDescription",
            switchNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(switchNode.config.getOrNull(SemanticsProperties.Selected))
        val mergedLabels = switchNode.config[SemanticsProperties.Text].map { it.text }
        assertTrue(
            "Expected merged text to include 'Enable SMS signatures', got $mergedLabels",
            mergedLabels.any { it.contains("Enable SMS signatures") },
        )
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON).assertDoesNotExist()
    }

    @Test
    fun `encryption controller and root warning banner use plain user-facing copy without raw enum or internal codes`() =
        runTest(StandardTestDispatcher()) {
            val recoveryController = FakeAuditRecoveryController()
            val keyProvider = FailingAuditDatabaseKeyProvider()
            val rekeyCoordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor =
                        SqlCipherRekeyExecutor {
                            throw IllegalStateException("net.zetetic.database.sqlcipher.SQLiteException: PRAGMA rekey failed")
                        },
                    recoveryController = recoveryController,
                )

            val context = ApplicationProvider.getApplicationContext<Context>()
            val controller =
                SettingsDatabaseEncryptionController(
                    context = context,
                    keyProvider = keyProvider,
                    rekeyCoordinator = rekeyCoordinator,
                    recoveryController = recoveryController,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            val corrupted = controller.inspectStatus()
            assertFalse(corrupted.statusLabel.contains("ENVELOPE_CORRUPTED"))
            assertFalse(corrupted.operationMessage.contains("JSON"))

            val rotateFailed = controller.rotateWrappingKey()
            assertFalse(rotateFailed.success)
            assertFalse(rotateFailed.message.contains("KEYSTORE_ERROR"))
            assertFalse(rotateFailed.message.contains("KeyStoreException"))
            assertFalse(rotateFailed.message.contains("Wrapping key", ignoreCase = true))

            val rekeyFailed = controller.rekeyDatabase()
            assertFalse(rekeyFailed.success)
            assertFalse(rekeyFailed.message.contains("SQLiteException"))
            assertFalse(rekeyFailed.message.contains("PRAGMA"))

            composeRule.setContent {
                MySmsTheme {
                    SettingsRootTamperWarningBanner(
                        indicators = listOf("su_binary_present", "test_keys_build", "debuggable_release_flag"),
                        onDismiss = {},
                    )
                }
            }
            composeRule
                .onNodeWithText("root access tools detected", substring = true)
                .assertIsDisplayed()
            composeRule
                .onNodeWithText("unofficial system build", substring = true)
                .assertIsDisplayed()
            composeRule
                .onNodeWithText("debug mode enabled", substring = true)
                .assertIsDisplayed()
            composeRule.onNodeWithText("su_binary_present", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("test_keys_build", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("debuggable_release_flag", substring = true).assertDoesNotExist()
        }

    @Test
    fun `database integrity plurals resource formats singular and plural issue counts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(
            "Integrity check reported 1 issue. Consider creating an encrypted backup.",
            context.resources.getQuantityString(R.plurals.settings_db_integrity_issues_reported, 1, 1),
        )
        assertEquals(
            "Integrity check reported 3 issues. Consider creating an encrypted backup.",
            context.resources.getQuantityString(R.plurals.settings_db_integrity_issues_reported, 3, 3),
        )
    }

    @Test
    fun `switch cards expose unified Role Switch semantics and encryption status exposes live region`() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsWholeAppFlagSecureCard(
                        enabled = true,
                        onToggle = {},
                    )
                    SettingsMmsAutoDownloadCard(
                        autoDownloadMms = false,
                        autoDownloadMmsWhenRoaming = false,
                        onToggleAutoDownloadMms = {},
                        onToggleAutoDownloadMmsWhenRoaming = {},
                    )
                    SettingsDatabaseEncryptionCard(
                        encryptionState =
                            DatabaseEncryptionUiState(
                                statusLabel = "AES-256 encryption active (Key v1)",
                                isRecoveryMode = false,
                            ),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = {},
                        onRekeyDatabaseClick = {},
                    )
                }
            }
        }

        val isSwitch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_SWITCH).assert(isSwitch)
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_SWITCH)
            .assert(isSwitch)
            .assertIsEnabled()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_ROAMING_SWITCH)
            .assert(isSwitch)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_STATUS)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON)
            .assertTextContains("Refresh encryption key")
        composeRule.onNodeWithText("Re-key encrypted database", substring = true).assertDoesNotExist()
    }

    private class FakePrivacyAuditMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class FailingAuditDatabaseKeyProvider : DatabaseKeyProvider {
        override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()

        override fun getOrCreateDatabaseKey(): ByteArray = ByteArray(32) { 1 }

        override fun inspectKeyHealth(): DatabaseKeyHealth =
            DatabaseKeyHealth.Corrupted(
                reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
                wrappingKeyVersion = 1,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(1),
                message = "raw JSON parse exception at byte 42",
            )

        override fun rotateWrappingKey(): WrappingKeyRotationResult =
            WrappingKeyRotationResult.Failed(
                reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
                message = "android.security.KeyStoreException: -1000",
            )

        override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult =
            DatabaseKeyResult.Success(
                keyBytes = newRawKey.copyOf(),
                wrappingKeyVersion = 1,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(1),
            )

        override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult =
            DatabaseKeyResult.Success(
                keyBytes = expectedRawKey.copyOf(),
                wrappingKeyVersion = 1,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(1),
            )

        override fun hasStagedDatabaseKey(): Boolean = false

        override fun discardStagedDatabaseKey(): Boolean = true
    }

    private class FakeAuditRecoveryController : DatabaseRecoveryController {
        private val state = MutableStateFlow<DatabaseKeyRecoveryState>(DatabaseKeyRecoveryState.Healthy)
        override val recoveryState: StateFlow<DatabaseKeyRecoveryState> = state
        override val isResetInProgress: StateFlow<Boolean> = MutableStateFlow(false)

        override fun recordHealthyOpen() {
            state.value = DatabaseKeyRecoveryState.Healthy
        }

        override fun recordKeyUnwrapFailure(
            reason: DatabaseKeyFailureReason,
            existingDatabasePreserved: Boolean,
            preservedDatabasePath: String?,
            message: String,
        ) {
            state.value =
                DatabaseKeyRecoveryState.KeyUnwrapFailed(
                    reason = reason,
                    existingDatabasePreserved = existingDatabasePreserved,
                    preservedDatabasePath = preservedDatabasePath,
                    message = message,
                )
        }

        override suspend fun resetCorruptedAppDatabase(): DatabaseResetResult =
            DatabaseResetResult.Success(
                removedDatabaseFiles = listOf("privatesms_encrypted.db"),
                newWrappingKeyVersion = 2,
            )
    }
}
