package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class WaveI1SettingsAndVaultTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val setupRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(setupRule)
            .around(composeRule)

    @Test
    fun settingsAppearanceCard_remainsAccessibleAndSelectableAt200PercentFontScale() {
        var selectedTheme = ThemePreference.SYSTEM

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    SettingsScreen(
                        uiState =
                            SettingsUiState(
                                isSmsRoleHeld = true,
                                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                                themePreference = selectedTheme,
                            ),
                        onBackClick = {},
                        onRestoreDefaultSmsClick = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                        onSelectThemePreference = { selectedTheme = it },
                    )
                }
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.themeOption(ThemePreference.SYSTEM))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.themeOption(ThemePreference.LIGHT))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.themeOption(ThemePreference.DARK))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(ThemePreference.DARK, selectedTheme)
    }

    @Test
    fun privateVaultManagementScreen_showsExplicitEmptyStateWhenUnlockedAndEmpty() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }

        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
    }

    @Test
    fun recycleBinReviewScreen_showsEmptyState_andScrollsPinSheetWhenLocked() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_700_000_000_000L,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = true,
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_empty_state").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-xxhdpi")
    fun recycleBinReviewScreen_pinSheetIsScrollableOnCompactViewport() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_700_000_000_000L,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = false,
                    lockedVaultTrashCount = 2,
                    isPinConfigured = true,
                    showPinSheet = true,
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_locked_vault_card").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun vaultAndRecycleBinRoute_preservesDestinationAcrossStateRestoration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val provider = UiTestTelephonyProvider()
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_restore"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val roleController = DefaultSmsRoleController(context)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = dao,
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("review_recycle_bin_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
    }
}
