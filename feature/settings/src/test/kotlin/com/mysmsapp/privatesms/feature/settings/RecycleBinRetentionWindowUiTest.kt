package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecycleBinRetentionWindowUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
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
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun recycleBinInventoryCard_displaysDynamicRetentionDaysAndHandlesSelection() {
        var selectedWindow: RecycleBinRetentionWindow? = null
        val nonEmptyInventory =
            VaultTrashInventory(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 3,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = "Delivery Alert",
                hiddenThreads = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = nonEmptyInventory,
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_7,
                    onSelectRecycleBinRetention = { selectedWindow = it },
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                )
            }
        }

        composeRule.onNodeWithText("3 messages · Auto-purges in 7 days").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_retention_selector").assertDoesNotExist()
        composeRule
            .onNodeWithTag("recycle_bin_retention_trigger")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_retention_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_retention_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_retention_option_7_days").assertIsSelected()
        composeRule.onNodeWithTag("recycle_bin_retention_option_60_days").performClick()
        composeRule.waitForIdle()

        assertEquals(RecycleBinRetentionWindow.DAYS_60, selectedWindow)
        composeRule.onNodeWithTag("recycle_bin_retention_sheet").assertDoesNotExist()
    }

    @Test
    fun recycleBinRetentionTrigger_controlBorderMeetsContrastAcrossThemes() {
        val themePreferences = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val measuredSamples = mutableListOf<Triple<ThemePreference, Color, Pair<Color, Color>>>()

        composeRule.setContent {
            themePreferences.forEach { preference ->
                MySmsTheme(themePreference = preference) {
                    val extended = LocalPrivateSmsExtendedColors.current
                    val borderColor = PrivateSmsInteractiveSurfaceDefaults.resolveBorderColor(extended)
                    val containerColor = PrivateSmsInteractiveSurfaceDefaults.containerColor()
                    measuredSamples.add(Triple(preference, borderColor, containerColor to extended.surfaceLowest))
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(themePreferences.size, measuredSamples.size)
        measuredSamples.forEach { (preference, borderColor, surfaces) ->
            val (surfaceContainerLow, surfaceLowest) = surfaces
            val containerRatio = contrastRatio(borderColor, surfaceContainerLow)
            val cardSurfaceRatio = contrastRatio(borderColor, surfaceLowest)
            assertTrue(
                "$preference controlBorder on surfaceContainerLow expected >= 3.0:1, got ${"%.2f".format(containerRatio)}:1",
                containerRatio >= 3.0,
            )
            assertTrue(
                "$preference controlBorder on extended.surfaceLowest expected >= 3.0:1, got ${"%.2f".format(cardSurfaceRatio)}:1",
                cardSurfaceRatio >= 3.0,
            )
        }
    }

    @Test
    fun recycleBinInventoryCard_emptyState_displaysDynamicRetentionDays() {
        val emptyInventory =
            VaultTrashInventory(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 0,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = null,
                hiddenThreads = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = emptyInventory,
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_60,
                    onSelectRecycleBinRetention = {},
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                )
            }
        }

        composeRule.onNodeWithText("0 messages · Auto-purges in 60 days").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Deleted chats stay encrypted here for 60 days before permanent purge")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun vaultAndRecycleBinStatefulRoute_observesAndPersistsRetentionWindowSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val retentionStore = RetentionPreferencesStore(db.appMetadataDao())
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("route_vault_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, NoOpTelephonyProviderGateway(), crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val roleController = DefaultSmsRoleController(context)
        val fakeBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NO_HARDWARE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) = onResult(VaultBiometricAuthResult.Cancelled)
            }

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = dao,
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    retentionPreferencesStore = retentionStore,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("0 messages · Auto-purges in 30 days").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_retention_trigger").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_retention_option_90_days").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { retentionStore.getPreferences().recycleBin == RecycleBinRetentionWindow.DAYS_90 }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("0 messages · Auto-purges in 90 days").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Deleted chats stay encrypted here for 90 days before permanent purge")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun recycleBinReviewScreen_emptyState_displaysDynamicRetentionDays() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_730_000_000_000L,
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_14,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }

        composeRule
            .onNodeWithText(
                "Deleted messages stay in the Recycle Bin for 14 days so you can restore them before permanent removal.",
            ).assertIsDisplayed()
    }

    @Test
    fun settingsVaultCard_rendersTitleWithoutHardcodedThirtyDayLabel() {
        var vaultRecoveryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            isSmsRoleHeld = true,
                            isNotificationsGranted = true,
                            isContactsGranted = true,
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            retentionPreferences =
                                RetentionPreferences(
                                    recycleBin = RecycleBinRetentionWindow.DAYS_7,
                                ),
                        ),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenVaultAndRecycleBinClick = { vaultRecoveryClicks++ },
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.scrollToSettingsTag("settings_open_vault_recycle_bin_button").assertIsDisplayed()
        composeRule.onNodeWithText("Private Vault & Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Private Vault & 30-Day Recycle Bin").assertDoesNotExist()
        composeRule.onNodeWithText("7-day Recycle Bin", substring = true).assertIsDisplayed()

        // Auto-Delete & Cleanup cross-links to Recycle Bin recovery with live retention days
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RECYCLE_BIN_LINK)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, vaultRecoveryClicks)
    }

    private class NoOpTelephonyProviderGateway : TelephonyProviderGateway {
        override fun listAllSmsEnvelopes() = emptyList<com.mysmsapp.privatesms.core.model.SmsEnvelope>()

        override fun listAllMmsRecords() = emptyList<ProviderMmsRecord>()

        override fun readSmsEnvelope(providerSmsId: Long) = null

        override fun readMmsRecord(providerPduId: Long) = null

        override fun openMmsPartInputStream(partId: Long): InputStream = throw UnsupportedOperationException("Unused in test")

        override fun deleteSms(providerSmsId: Long): Boolean = true

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: com.mysmsapp.privatesms.core.model.SmsEnvelope): InsertedProviderMessage =
            throw UnsupportedOperationException("Unused in test")

        override fun insertMms(
            envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
            writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw UnsupportedOperationException("Unused in test")

        override fun canonicalUri(
            protocol: com.mysmsapp.privatesms.core.model.MessageProtocol,
            providerId: Long,
        ): String = "content://sms/$providerId"
    }
}

private fun contrastRatio(
    foreground: Color,
    background: Color,
): Double {
    val l1 = foreground.luminance().toDouble()
    val l2 = background.luminance().toDouble()
    return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
}
