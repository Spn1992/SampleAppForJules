package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersBackHandlerTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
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

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun systemBack_clearsQueryFirstThenFiltersAndTabThenExits() {
        var uiState by mutableStateOf(
            OffersUiState(
                isLoading = false,
                query = "pizza",
                selectedFilter = OfferFilterTab.SAVED,
                selectedBrand = "dominos",
                selectedCategory = OfferCategory.FOOD_AND_DINING,
            ),
        )
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                OffersScreen(
                    state = uiState,
                    onBackClick = {},
                    onQueryChange = { uiState = uiState.copy(query = it) },
                    onSelectFilter = { uiState = uiState.copy(selectedFilter = it) },
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onSelectBrand = { uiState = uiState.copy(selectedBrand = it) },
                    onSelectCategory = { uiState = uiState.copy(selectedCategory = it) },
                    onClearFilters = {
                        uiState =
                            uiState.copy(
                                query = "",
                                selectedBrand = null,
                                selectedCategory = null,
                            )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals("", uiState.query)
        assertEquals(OfferFilterTab.SAVED, uiState.selectedFilter)
        assertEquals("dominos", uiState.selectedBrand)
        assertEquals(OfferCategory.FOOD_AND_DINING, uiState.selectedCategory)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(OfferFilterTab.ALL_ACTIVE, uiState.selectedFilter)
        assertNull(uiState.selectedBrand)
        assertNull(uiState.selectedCategory)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBack_whenDefaultState_exitsImmediately() {
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                OffersScreen(
                    state = OffersUiState(isLoading = false),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }
}
