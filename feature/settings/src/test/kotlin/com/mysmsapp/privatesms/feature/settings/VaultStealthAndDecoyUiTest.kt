package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultStealthAndDecoyUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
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

    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(registerActivityRule)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun settingsScreen_hidesPrivacyVaultEntryAndSearchResultWhenStealthEnabled() {
        val healthyState =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
                appVersionLabel = "2.0.0 (20)",
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = healthyState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenVaultAndRecycleBinClick = {},
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        // Search for "Vault" on the Settings hub -> vault_and_bin result must be hidden.
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("Vault")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_search_result_vault_and_bin").assertDoesNotExist()

        // Clear search and open Privacy & Security category -> Vault & Recycle Bin card must not exist.
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextClearance()
        composeRule.waitForIdle()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_open_vault_recycle_bin_button").assertDoesNotExist()

        // Open Backup & Storage -> Auto-Delete & Cleanup -> Recycle Bin recovery link must also be hidden.
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RECYCLE_BIN_LINK).assertDoesNotExist()
    }

    @Test
    fun vaultRoute_decoyPinOpensEmptyVaultWithoutQueryingVaultRows_andResetsOnStop() {
        val fixture = createDecoyVaultFixture()

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.recordingDao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = fixture.fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        waitForHubHydrated()

        // Hub masks exact counts while locked.
        composeRule.onNodeWithText("Protected · Authenticate to view items").assertIsDisplayed()
        composeRule.onNodeWithText("1 conversation · 0 MMS photos").assertDoesNotExist()

        // Navigate to Private Vault and unlock with Decoy PIN ("9999").
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        submitVaultPin("9999")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY
        }
        composeRule.waitForIdle()

        // Decoy mode shows empty Private Vault, never queries VAULT_OWNED rows, and hides stealth/decoy controls & settings trigger.
        assertEquals(0, fixture.recordingDao.observeVaultCalls.get())
        assertFalse(fixture.authSession.isUnlocked.value)
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("Secret Contact").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_AND_DECOY_CARD).assertDoesNotExist()

        // Backgrounding (ON_STOP) resets decoy session to LOCKED.
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.LOCKED
        }
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Authenticate to open Private Vault").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()

        // Real PIN ("1234") unlocks UNLOCKED_REAL and reveals both real message and top-bar Vault Settings trigger.
        submitVaultPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL &&
                composeRule.onAllNodesWithTag("private_vault_settings_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(fixture.authSession.isUnlocked.value)
        assertTrue(fixture.recordingDao.observeVaultCalls.get() > 0)
        composeRule.onNodeWithText("Secret Contact").assertIsDisplayed()
        composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_AND_DECOY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_ENTRY_SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(fixture.authSession.isHideVaultEntryPointsEnabled.value)
    }

    @Test
    fun vaultStealthControlsCard_exposesNamedRoleSwitchAndTogglesState() {
        composeRule.setContent {
            var hideEntryPoints by remember { mutableStateOf(false) }
            MySmsTheme {
                VaultStealthAndDecoyControlsCard(
                    hideVaultEntryPoints = hideEntryPoints,
                    isPinConfigured = true,
                    isDecoyPinConfigured = false,
                    onToggleHideVaultEntryPoints = { hideEntryPoints = it },
                    onConfigureDecoyPinClick = {},
                    onRemoveDecoyPinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val stealthSwitch = composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_ENTRY_SWITCH)
        stealthSwitch
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()

        val texts =
            stealthSwitch
                .fetchSemanticsNode()
                .config
                .getOrElse(SemanticsProperties.Text) { emptyList() }
                .map { it.text }
        assertTrue(
            "Stealth toggle row must merge visible title and subtitle as its accessible name, got $texts",
            texts.size >= 2 && texts.all { it.isNotBlank() },
        )

        val toggleableNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals("Expected a single merged toggleable switch node", 1, toggleableNodes.size)

        stealthSwitch.performClick()
        composeRule.waitForIdle()
        stealthSwitch.assertIsOn()
    }

    @Test
    @Suppress("LongMethod")
    fun vaultRoute_guidedOffboardingMasksLockedAndDecoyAndUnmasksReal() {
        val fixture = createDecoyVaultFixture(includeStandardTrash = true)

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.recordingDao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = fixture.fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        waitForHubHydrated()

        // Open Guided Offboarding while LOCKED.
        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        waitForTextNode("Standard Trash Contact")
        composeRule
            .onNodeWithText("Hidden inventory: 0 Private Vault threads (0 MMS photos) · 1 Recycle Bin message")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertIsDisplayed()
        composeRule.onNodeWithText("Standard Trash Contact").assertIsDisplayed()
        composeRule.onNodeWithText("Secret Contact").assertDoesNotExist()

        // Unlock with Decoy PIN ("9999") -> hides auth gate completely, keeps Vault counts 0, shows only non-Vault trash.
        composeRule.onNodeWithTag("offboarding_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        "9999".forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Hidden inventory: 0 Private Vault threads (0 MMS photos) · 1 Recycle Bin message")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertDoesNotExist()
        composeRule.onNodeWithText("Standard Trash Contact").assertIsDisplayed()
        composeRule.onNodeWithText("Secret Contact").assertDoesNotExist()

        // Lock and unlock with Real PIN ("1234") -> immediately reflects real Vault counts and Vault thread.
        fixture.authSession.lockVaultSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        "1234".forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL
        }
        waitForTextNode("Secret Contact")
        composeRule
            .onNodeWithText("Hidden inventory: 1 Private Vault thread (0 MMS photos) · 1 Recycle Bin message")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertDoesNotExist()
        composeRule.onNodeWithText("Secret Contact").assertIsDisplayed()
    }

    @Test
    fun buildHubInventory_andLockedPurgeMessage_maskVaultOriginatedTrashWhenLocked() {
        val lockedOnlyVaultTrash =
            VaultTrashInventoryMetrics(
                vaultConversationCount = 1,
                vaultMessageCount = 2,
                vaultMmsPhotoCount = 1,
                recycleBinMessageCount = 3,
                recycleBinMmsCount = 1,
                vaultOriginatedTrashCount = 3,
                vaultOriginatedTrashMmsCount = 1,
            )
        val invLockedOnly = buildHubInventory(lockedOnlyVaultTrash, leadItem = null, isBiometricLocked = true)
        assertEquals(0, invLockedOnly.vaultConversationCount)
        assertEquals(0, invLockedOnly.vaultMessageCount)
        assertEquals(0, invLockedOnly.vaultMmsPhotoCount)
        assertEquals(0, invLockedOnly.recycleBinMessageCount)
        assertEquals(0, invLockedOnly.recycleBinMmsCount)

        val mixedTrash =
            VaultTrashInventoryMetrics(
                vaultConversationCount = 1,
                vaultMessageCount = 2,
                vaultMmsPhotoCount = 1,
                recycleBinMessageCount = 4,
                recycleBinMmsCount = 2,
                vaultOriginatedTrashCount = 3,
                vaultOriginatedTrashMmsCount = 1,
            )
        val invMixedLocked = buildHubInventory(mixedTrash, leadItem = null, isBiometricLocked = true)
        assertEquals(1, invMixedLocked.recycleBinMessageCount)
        assertEquals(1, invMixedLocked.recycleBinMmsCount)

        val invMixedUnlocked = buildHubInventory(mixedTrash, leadItem = null, isBiometricLocked = false)
        assertEquals(4, invMixedUnlocked.recycleBinMessageCount)
        assertEquals(2, invMixedUnlocked.recycleBinMmsCount)

        val outOfOrderMetrics =
            VaultTrashInventoryMetrics(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                recycleBinMessageCount = 1,
                recycleBinMmsCount = 0,
                vaultOriginatedTrashCount = 3,
                vaultOriginatedTrashMmsCount = 2,
            )
        val invClamped = buildHubInventory(outOfOrderMetrics, leadItem = null, isBiometricLocked = true)
        assertEquals(0, invClamped.recycleBinMessageCount)
        assertEquals(0, invClamped.recycleBinMmsCount)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val purgeMessage = formatLockedPurgeResultMessage(context, purged = 2)
        assertEquals("Permanently deleted 2 Recycle Bin items.", purgeMessage)
        assertFalse(purgeMessage.contains("Private Vault", ignoreCase = true))
        assertFalse(purgeMessage.contains("3"))
    }

    @Test
    @Suppress("LongMethod")
    fun recycleBin_lockedAndDecoyPin_maskVaultOriginatedTrashCountsAndRevealOnRealUnlock() {
        val fixture = createDecoyVaultFixture(includeStandardTrash = true, includeVaultTrash = true)

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.recordingDao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = fixture.fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        waitForHubHydrated()

        // Locked Hub shows only the 1 standard trash message, never the vault-originated trashed item.
        composeRule.onNodeWithText("1 message · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithText("2 messages · Auto-purges in 30 days").assertDoesNotExist()

        // Unlock with Decoy PIN ("9999") -> Recycle Bin still masks vault-originated trash completely.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        submitVaultPin("9999")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY
        }
        composeRule.onNodeWithTag("nav_back_button").performClick()
        waitForHubHydrated()
        composeRule.onNodeWithText("1 message · Auto-purges in 30 days").assertIsDisplayed()

        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        waitForTextNode("Standard Trash Contact")
        composeRule.onNodeWithTag("recycle_bin_locked_vault_card").assertDoesNotExist()
        composeRule.onNodeWithText("Standard Trash Contact").assertIsDisplayed()
        composeRule.onNodeWithText("Vault Trash Contact").assertDoesNotExist()

        // Emptying Recycle Bin in Decoy mode shows only 1 message, purges only standard trash, and leaves vault trash intact.
        composeRule.onNodeWithTag("bin_review_empty_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Permanently delete 1 trashed message? This action cannot be undone.")
            .assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Private Vault", substring = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { db.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED).size == 1 }
        }
        waitForTextNode("0 messages · Auto-purges in 30 days")
        composeRule.onNodeWithText("0 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").assertIsNotEnabled()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Unlock Private Vault to delete", substring = true).fetchSemanticsNodes().size,
        )

        // Real PIN ("1234") unlocks UNLOCKED_REAL and reveals the preserved vault-originated trash item.
        fixture.authSession.lockVaultSession()
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        submitVaultPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL
        }
        composeRule.onNodeWithTag("nav_back_button").performClick()
        waitForHubHydrated()
        waitForTextNode("1 message · Auto-purges in 30 days")
        composeRule.onNodeWithText("1 message · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        waitForTextNode("Vault Trash Contact")
        composeRule.onNodeWithText("Vault Trash Contact").assertIsDisplayed()
    }

    @Test
    fun vaultRoute_removeDecoyPin_opensConfirmationDialogAndRespectsCancelAndConfirm() {
        val fixture = createDecoyVaultFixture()

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.recordingDao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = fixture.fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        waitForHubHydrated()

        // Open Private Vault and unlock with real primary PIN ("1234").
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        submitVaultPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL &&
                composeRule.onAllNodesWithTag("private_vault_settings_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(fixture.authSession.isDecoyPinConfigured.value)
        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()

        // Tapping Remove Decoy PIN opens DestructiveActionConfirmDialog without clearing the Decoy PIN.
        composeRule.onNodeWithTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Remove Decoy PIN?").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Removing your Decoy PIN turns off decoy access immediately. " +
                    "Entering a decoy code will no longer open an empty Private Vault until you set a new Decoy PIN.",
            ).assertIsDisplayed()
        assertTrue(fixture.authSession.isDecoyPinConfigured.value)

        // Tapping Cancel dismisses the dialog and keeps the Decoy PIN intact.
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        assertTrue(fixture.authSession.isDecoyPinConfigured.value)

        // Re-open dialog and confirm -> clears Decoy PIN and shows removed status feedback.
        composeRule.onNodeWithTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        assertFalse(fixture.authSession.isDecoyPinConfigured.value)
        composeRule.onNodeWithTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithText("Decoy PIN removed.").assertIsDisplayed()
    }

    @Test
    fun vaultRoute_removeDecoyPin_dialogDismissesOnVaultLockAndDestinationChange() {
        val fixture = createDecoyVaultFixture()

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.recordingDao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = fixture.fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        waitForHubHydrated()

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        submitVaultPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL &&
                composeRule.onAllNodesWithTag("private_vault_settings_btn").fetchSemanticsNodes().isNotEmpty()
        }

        // Open Vault Settings sheet and confirmation dialog, then lock the vault -> both dismiss and Decoy PIN stays configured.
        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()

        fixture.authSession.lockVaultSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
        assertTrue(fixture.authSession.isDecoyPinConfigured.value)

        // Unlock again -> dialog and sheet must NOT reappear automatically until requested again.
        submitVaultPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fixture.authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL &&
                composeRule.onAllNodesWithTag("private_vault_settings_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()

        // Open confirmation dialog, navigate back to Hub -> dialog dismisses and Decoy PIN stays configured.
        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()

        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        assertTrue(fixture.authSession.isDecoyPinConfigured.value)
    }

    private fun createDecoyVaultFixture(
        includeStandardTrash: Boolean = false,
        includeVaultTrash: Boolean = false,
    ): DecoyVaultFixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSms = provider.seedSms("Secret Contact", "Confidential real vault message")
        val vaultTrashSms =
            if (includeVaultTrash) {
                provider.seedSms("Vault Trash Contact", "Confidential deleted vault message")
            } else {
                null
            }
        val trashSms =
            if (includeStandardTrash) {
                provider.seedSms("Standard Trash Contact", "Standard deleted message")
            } else {
                null
            }
        val baseDao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("decoy_ui"), EphemeralAesGcmKeyWrapper())
        val setupStateMachine = VaultTrashStateMachine(baseDao, provider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, provider, setupStateMachine)
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                lockVaultSession()
            }
        runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = baseDao.findByProviderMessage(MessageProtocol.SMS, vaultSms)!!.messageMetaId
            setupStateMachine.lockToVault(listOf(v1))
            if (vaultTrashSms != null) {
                val vt1 = baseDao.findByProviderMessage(MessageProtocol.SMS, vaultTrashSms)!!.messageMetaId
                setupStateMachine.lockToVault(listOf(vt1))
                setupStateMachine.moveToTrash(listOf(vt1))
            }
            if (trashSms != null) {
                val t1 = baseDao.findByProviderMessage(MessageProtocol.SMS, trashSms)!!.messageMetaId
                setupStateMachine.moveToTrash(listOf(t1))
            }
        }
        val recordingDao = DecoyRecordingVaultTrashDao(baseDao)
        return DecoyVaultFixture(
            context = context,
            recordingDao = recordingDao,
            stateMachine = VaultTrashStateMachine(recordingDao, provider, crypto),
            authSession = authSession,
            fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled),
        )
    }

    private fun waitForHubHydrated() {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("private_vault_card")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithTag("private_vault_loading_badge")
                    .fetchSemanticsNodes()
                    .isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitForTextNode(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText(text)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun submitVaultPin(digits: String) {
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
    }

    private class DecoyVaultFixture(
        val context: Context,
        val recordingDao: DecoyRecordingVaultTrashDao,
        val stateMachine: VaultTrashStateMachine,
        val authSession: VaultAuthSessionManager,
        val fakeBiometric: FakeVaultBiometricAuthenticator,
    )

    private class DecoyRecordingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val observeVaultCalls = AtomicInteger(0)

        override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> {
            if (state == MessageStorageState.VAULT_OWNED) {
                observeVaultCalls.incrementAndGet()
            }
            return delegate.observeMessagesByState(state)
        }
    }
}
