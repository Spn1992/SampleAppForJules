package com.mysmsapp.privatesms.feature.offers

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD4OffersRadioGroupA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun brandFilterSheet_exposesSelectableGroupForBrandRadioOptions() {
        composeRule.setContent {
            MySmsTheme {
                OffersBrandFilterSheet(
                    brands =
                        listOf(
                            OfferBrandOption(normalizedKey = "swiggy", displayName = "Swiggy"),
                            OfferBrandOption(normalizedKey = "zomato", displayName = "Zomato"),
                        ),
                    selectedBrand = "swiggy",
                    onSelectBrand = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("offers_brand_filter_options_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    }
}
