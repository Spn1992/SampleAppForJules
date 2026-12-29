package com.mysmsapp.privatesms.feature.offers

import android.os.Build
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h915dp-xhdpi")
class OffersExternalSnackbarHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `OffersScreen renders snackbars triggered on externally provided SnackbarHostState`() {
        val externalSnackbarHostState = SnackbarHostState()
        var snackbarResult: SnackbarResult? = null

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state = OffersUiState(),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    snackbarHostState = externalSnackbarHostState,
                )
            }
        }
        composeRule.waitForIdle()

        CoroutineScope(Dispatchers.Main.immediate).launch {
            snackbarResult =
                externalSnackbarHostState.showSnackbar(
                    message = "1 conversation archived.",
                    actionLabel = "Undo",
                )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 conversation archived.").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(SnackbarResult.ActionPerformed, snackbarResult)
    }
}
