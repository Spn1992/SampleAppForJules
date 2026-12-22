package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN17VaultAndRepeatAlertsSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `SettingsExperiencePreferencesStore persists repeating unread interval and max count in encrypted metadata`() =
        runBlocking {
            val store = SettingsExperiencePreferencesStore(db.appMetadataDao())

            val defaults = store.observePreferences().first()
            assertEquals(NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES, defaults.repeatUnreadIntervalMinutes)
            assertEquals(NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT, defaults.repeatUnreadMaxCount)

            store.setRepeatUnreadIntervalMinutes(5)
            store.setRepeatUnreadMaxCount(2)
            val updated = store.observePreferences().first()
            assertEquals(5, updated.repeatUnreadIntervalMinutes)
            assertEquals(2, updated.repeatUnreadMaxCount)

            // Out-of-range values are normalized safely.
            store.setRepeatUnreadIntervalMinutes(-10)
            store.setRepeatUnreadMaxCount(99)
            val normalized = store.observePreferences().first()
            assertEquals(0, normalized.repeatUnreadIntervalMinutes)
            assertEquals(NotificationActionContract.REPEAT_UNREAD_MAX_COUNT_PRESETS.max(), normalized.repeatUnreadMaxCount)
        }

    @Test
    fun `SettingsNotificationsCard hides max repeats when Off and shows them when interval is selected`() {
        var selectedInterval = 0
        var selectedMaxCount = 3

        composeRule.setContent {
            MySmsTheme {
                SettingsNotificationsCard(
                    isNotificationsGranted = true,
                    channels = NotificationChannelStatusReader.defaultChannels(),
                    onOpenAppNotificationSettings = {},
                    onOpenChannelSettings = {},
                    repeatUnreadIntervalMinutes = selectedInterval,
                    repeatUnreadMaxCount = selectedMaxCount,
                    onSelectRepeatUnreadIntervalMinutes = { selectedInterval = it },
                    onSelectRepeatUnreadMaxCount = { selectedMaxCount = it },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(0)).assertIsSelected()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(5)).assertIsNotSelected()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadMaxCountOption(3)).assertDoesNotExist()

        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(5)).performClick()
        assertEquals(5, selectedInterval)
    }

    @Test
    fun `SettingsNotificationsCard invokes max repeat callback when repeat interval is active`() {
        var selectedMaxCount = 3

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationsCard(
                        isNotificationsGranted = true,
                        channels = NotificationChannelStatusReader.defaultChannels(),
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = {},
                        repeatUnreadIntervalMinutes = 5,
                        repeatUnreadMaxCount = selectedMaxCount,
                        onSelectRepeatUnreadIntervalMinutes = {},
                        onSelectRepeatUnreadMaxCount = { selectedMaxCount = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(5)).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadMaxCountOption(3)).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadMaxCountOption(2)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, selectedMaxCount)
    }

    @Test
    fun `VaultAndRecycleBinScreen renders discreet Vault toggle, non-revealing guidance, and custom label save`() {
        var toggledTo: Boolean? = null
        var savedLabel: String? = null
        val sampleInventory =
            VaultTrashInventory(
                vaultConversationCount = 2,
                vaultMessageCount = 3,
                vaultMmsPhotoCount = 1,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 0,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = null,
                hiddenThreads = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = sampleInventory,
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                    discreetVaultNotificationsEnabled = true,
                    discreetVaultNotificationLabel = "Sync complete",
                    onToggleDiscreetVaultNotifications = { toggledTo = it },
                    onSaveDiscreetVaultNotificationLabel = { savedLabel = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("vault_discreet_alerts_switch")
            .performScrollTo()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        val switchNode = composeRule.onNodeWithTag("vault_discreet_alerts_switch").fetchSemanticsNode()
        val switchText = switchNode.config[SemanticsProperties.Text].joinToString(" ") { it.text }
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(switchText.contains(context.getString(R.string.vault_discreet_alerts_toggle_title)))
        assertTrue(switchText.contains(context.getString(R.string.vault_discreet_alerts_toggle_subtitle)))
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Choose generic wording", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("System check")
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").performScrollTo().performClick()
        assertEquals("System check", savedLabel)

        composeRule.onNodeWithTag("vault_discreet_alerts_switch").performScrollTo().performClick()
        assertTrue(toggledTo == false)
    }

    @Test
    fun `VaultAndRecycleBinScreen hides custom label editor when discreet Vault toggle is off`() {
        val sampleInventory =
            VaultTrashInventory(
                vaultConversationCount = 1,
                vaultMessageCount = 1,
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
                    inventory = sampleInventory,
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                    discreetVaultNotificationsEnabled = false,
                )
            }
        }

        composeRule.onNodeWithTag("vault_discreet_alerts_switch").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `HubVaultPinDialog captures initial focus and dismisses on Escape`() {
        var closedCount = 0
        composeRule.setContent {
            MySmsTheme {
                HubVaultPinDialog(
                    authUi =
                        VaultAuthUiSnapshot(
                            isVaultUnlocked = false,
                            isAuthStateHydrated = true,
                            isAppLockEnabled = true,
                            isPinConfigured = true,
                            hasPinStorageReadError = false,
                            isBiometricAvailable = false,
                            remainingThrottleSeconds = 0L,
                            showPinSheet = true,
                            isVerifyingPin = false,
                        ),
                    authFeedbackMessage = null,
                    onClose = { closedCount += 1 },
                    onRequestBiometricUnlock = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hub_vault_pin_dialog").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithTag("hub_vault_pin_dialog").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(1, closedCount)
    }
}
