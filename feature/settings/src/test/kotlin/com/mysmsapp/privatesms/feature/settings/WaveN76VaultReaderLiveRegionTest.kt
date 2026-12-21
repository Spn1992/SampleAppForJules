package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN76VaultReaderLiveRegionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateVaultMessageReaderSheet_loadingBannerExposesPoliteLiveRegion() {
        val item =
            MessageMetaRecord(
                messageMetaId = 761L,
                threadId = 76L,
                address = "+15550007676",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = 1_730_000_000_000L,
                isRead = true,
                displayTitle = "Private Contact",
                previewSummary = "Encrypted preview",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = item,
                    content = null,
                    isLoading = true,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_reader_loading")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
