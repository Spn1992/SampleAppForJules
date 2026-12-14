package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultStatusBannerSemanticsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun vaultAndRecycleBinScreen_statusBannerExposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory =
                            VaultTrashInventory(
                                vaultConversationCount = 0,
                                vaultMessageCount = 0,
                                vaultMmsPhotoCount = 0,
                                isVaultBiometricLocked = true,
                                recycleBinMessageCount = 0,
                                recycleBinMmsCount = 0,
                                recycleBinLeadItemTitle = null,
                                hiddenThreads = emptyList(),
                            ),
                        statusMessage = "Recycle Bin permanently emptied.",
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_status_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
