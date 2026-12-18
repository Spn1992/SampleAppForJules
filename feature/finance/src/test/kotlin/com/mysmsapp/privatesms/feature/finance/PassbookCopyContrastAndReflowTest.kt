package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookCopyContrastAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportCsvToStream_doesNotExposeRawExceptionMessages() {
        val authManager =
            com.mysmsapp.privatesms.core.security
                .FinanceAuthSessionManager()
        authManager.setFinanceLockEnabled(false)
        authManager.unlockWithBiometricSuccess()
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            )
        viewModel.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) {
            throw IOException("SQLITE_CANTOPEN: /data/user/0/internal.db")
        }
        org.robolectric.shadows.ShadowLooper
            .idleMainLooper()

        val state = viewModel.uiState.value
        assertEquals(PassbookCsvExportFeedback.Failed, state.csvExportFeedback)
        assertEquals("CSV export failed", state.csvExportFeedbackMessage)
        assertFalse(state.csvExportFeedbackMessage.orEmpty().contains("SQLITE"))
    }

    @Test
    fun passbookErrorBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        var retryClicks = 0
        val errorState =
            PassbookUiState
                .empty(
                    loadErrorMessage = "Could not load passbook transactions. Tap Retry to try again.",
                ).copy(loadErrorMessageRes = R.string.passbook_error_load)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        PassbookScreen(
                            state = errorState,
                            onToggleHideBalances = {},
                            onHeaderLockClick = {},
                            onUnlockWithBiometrics = {},
                            onUnlockWithPin = {},
                            onSelectTransaction = {},
                            onApplyOverride = { _, _, _ -> },
                            onOpenSourceSms = {},
                            onRetryLoad = { retryClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("passbook_error_state").assertIsDisplayed()
        composeRule
            .onNodeWithText("Could not load passbook transactions. Tap Retry to try again.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun passbookCardBordersDividersAndBudgetTracks_meetWcag3To1AcrossAllThemes() {
        val pairs = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    pairs[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in pairs) {
            val (resolvedScheme, resolvedExtended) = pair
            val borderRatio = contrastRatio(resolvedExtended.controlBorder, resolvedScheme.surfaceContainerLowest)
            val trackRatio = contrastRatio(resolvedScheme.outline, resolvedScheme.surfaceContainerLowest)
            assertTrue(
                "Expected controlBorder vs surfaceContainerLowest >= 3.0:1 in $preference, got $borderRatio",
                borderRatio >= 3.0,
            )
            assertTrue(
                "Expected outline budget track vs surfaceContainerLowest >= 3.0:1 in $preference, got $trackRatio",
                trackRatio >= 3.0,
            )
        }
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
