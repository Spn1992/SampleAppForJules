package com.mysmsapp.privatesms.feature.compose

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
@Config(sdk = [34])
class WaveN16ComposeSimNoMainThreadIpcTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun rememberComposeSimChipColors_doesNotQuerySubscriptionManagerAndRespectsPrecedence() {
        val subscriptionQueries = AtomicInteger(0)
        val trackingContext = createTrackingContext(subscriptionQueries)
        val sims = sampleDualSims()
        val sim1 = sims.first()
        val fallbackState =
            ComposeUiState(
                availableSims = sims,
                selectedSubscriptionId = sim1.subscriptionId,
                hasReadPhoneStatePermission = true,
                simHighlightColors = emptyMap(),
            )
        val overrideColorArgb = 0xFFC62828.toInt()
        val overrideState = fallbackState.copy(simHighlightColors = mapOf(sim1.subscriptionId to overrideColorArgb))

        var resolvedFallback: ComposeSimChipColors? = null
        var resolvedOverride: ComposeSimChipColors? = null
        var containerColor: Color = Color.White
        var surfaceColor: Color = Color.White

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides trackingContext) {
                MySmsTheme {
                    containerColor = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer
                    surfaceColor = androidx.compose.material3.MaterialTheme.colorScheme.surface
                    resolvedFallback = rememberComposeSimChipColors(fallbackState)
                    resolvedOverride = rememberComposeSimChipColors(overrideState)
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, subscriptionQueries.get())
        assertNotNull(resolvedFallback)
        assertNotNull(resolvedOverride)

        val expectedFallback = resolveExpected(sim1.iconTintArgb, containerColor, surfaceColor)
        val expectedOverride = resolveExpected(overrideColorArgb, containerColor, surfaceColor)
        assertEquals(expectedFallback.contentColor, resolvedFallback!!.contentColor)
        assertEquals(expectedOverride.contentColor, resolvedOverride!!.contentColor)
        assertTrue(
            ComposeSimHighlightColors.contrastRatio(resolvedFallback!!.contentColor, containerColor) >=
                SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
        assertTrue(
            ComposeSimHighlightColors.contrastRatio(resolvedOverride!!.contentColor, containerColor) >=
                SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
    }

    private fun createTrackingContext(counter: AtomicInteger): Context {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        return object : ContextWrapper(baseContext) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) counter.incrementAndGet()
                return super.getSystemService(name)
            }
        }
    }

    private fun sampleDualSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(101, 0, "Airtel", "Airtel", isDefaultSms = true, iconTintArgb = 0xFF00796B.toInt()),
            ActiveSimSlot(202, 1, "Jio", "Jio", isDefaultSms = false, iconTintArgb = 0xFF3949AB.toInt()),
        )

    private fun resolveExpected(
        tintArgb: Int?,
        containerColor: Color,
        surfaceColor: Color,
    ): ComposeSimChipColors =
        ComposeSimHighlightColors.resolveChipColors(
            simTintArgb = tintArgb,
            containerColor = containerColor,
            surfaceColor = surfaceColor,
            defaultBorderColor = Color.Gray,
            defaultContentColor = Color.Black,
        )
}
