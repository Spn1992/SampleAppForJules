package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchNavigationAndTabPersistenceTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun conversationRoute_encodesCanonicalHighlightSmsId() {
        val smsRoute =
            AppRoutes.conversationRoute(
                senderAddress = "AX-HDFCBK-T",
                threadId = 42L,
                highlightSmsId = "sms:701",
            )
        assertEquals("AX-HDFCBK-T", smsRoute.senderAddress)
        assertEquals(42L, smsRoute.threadId)
        assertEquals("sms:701", smsRoute.highlightSmsId)

        val mmsRoute =
            AppRoutes.conversationRoute(
                senderAddress = "ICICIB-T",
                threadId = 99L,
                highlightSmsId = "mms:802",
            )
        assertEquals("mms:802", mmsRoute.highlightSmsId)
    }

    @Test
    fun primarySectionTab_rememberSaveablePreservesSearchAcrossConfigurationChange() {
        val restorationTester = StateRestorationTester(composeRule)
        var observedSection: PrimarySectionTab? = null
        var setSection: ((PrimarySectionTab) -> Unit)? = null

        restorationTester.setContent {
            var activeSection by rememberSaveable { mutableStateOf(PrimarySectionTab.MESSAGES) }
            observedSection = activeSection
            setSection = { activeSection = it }
        }

        assertEquals(PrimarySectionTab.MESSAGES, observedSection)
        composeRule.runOnIdle { setSection?.invoke(PrimarySectionTab.SEARCH) }
        composeRule.waitForIdle()
        assertEquals(PrimarySectionTab.SEARCH, observedSection)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertEquals(PrimarySectionTab.SEARCH, observedSection)
    }
}
