package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultIntrusionAuditUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun sampleInventory(locked: Boolean): VaultTrashInventory =
        VaultTrashInventory(
            vaultConversationCount = 2,
            vaultMessageCount = 5,
            vaultMmsPhotoCount = 1,
            isVaultBiometricLocked = locked,
            recycleBinMessageCount = 1,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = "Deleted chat",
            hiddenThreads = emptyList(),
        )

    private val sampleEntries =
        listOf(
            PinIntrusionAuditEntry(1_700_000_001_000L, PinIntrusionSurface.VAULT),
            PinIntrusionAuditEntry(1_700_000_002_000L, PinIntrusionSurface.APP_LOCK),
            PinIntrusionAuditEntry(1_700_000_003_000L, PinIntrusionSurface.ACTION_ONLY),
            PinIntrusionAuditEntry(1_700_000_004_000L, PinIntrusionSurface.FINANCE),
        )

    @Test
    fun intrusionBannerAndHistoryCard_hiddenWhenLockedOrLoading() {
        var locked by mutableStateOf(true)
        var loading by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = if (loading) null else sampleInventory(locked = locked),
                        isLoading = loading,
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                        unacknowledgedIntrusionCount = 2,
                        intrusionAuditEntries = sampleEntries,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()

        loading = true
        locked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()
    }

    private fun formatSampleTimestamp(ts: Long): String =
        when (ts) {
            1_700_000_001_000L -> "Nov 14, 2023 10:13 AM"
            1_700_000_002_000L -> "Nov 14, 2023 10:14 AM"
            1_700_000_003_000L -> "Nov 14, 2023 10:15 AM"
            else -> "Nov 14, 2023 10:16 AM"
        }

    @Test
    fun unlockedScreen_showsAssertiveBannerAndNewestFirstHistoryWithDismiss() {
        var unacknowledgedCount by mutableIntStateOf(4)
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = sampleInventory(locked = false),
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                        unacknowledgedIntrusionCount = unacknowledgedCount,
                        intrusionAuditEntries = sampleEntries,
                        onDismissIntrusionAlert = {
                            dismissClicks += 1
                            unacknowledgedCount = 0
                        },
                        formatIntrusionTimestamp = ::formatSampleTimestamp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertPinIntrusionAlertBannerScopedAssertive()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Local PIN intrusion log")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}0")
            .assertContentDescriptionContains("Finance Passbook", substring = true)
            .assertContentDescriptionContains("Nov 14, 2023 10:16 AM", substring = true)
        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}1")
            .assertContentDescriptionContains("Protected Action", substring = true)
        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}2")
            .assertContentDescriptionContains("App Lock", substring = true)
        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}3")
            .assertContentDescriptionContains("Private Vault", substring = true)

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_DISMISS_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissClicks)
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertIsDisplayed()
    }

    @Test
    fun unlockedScreen_clearHistoryConfirmationDialogCancelsAndConfirms() {
        var unacknowledgedCount by mutableIntStateOf(4)
        var entries by mutableStateOf(sampleEntries)
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = sampleInventory(locked = false),
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                        unacknowledgedIntrusionCount = unacknowledgedCount,
                        intrusionAuditEntries = entries,
                        onClearIntrusionHistory = {
                            clearClicks += 1
                            unacknowledgedCount = 0
                            entries = emptyList()
                        },
                        formatIntrusionTimestamp = ::formatSampleTimestamp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, clearClicks)
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertIsDisplayed()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clearClicks)
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
    }

    private fun assertPinIntrusionAlertBannerScopedAssertive() {
        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Failed PIN attempts detected", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }
}
