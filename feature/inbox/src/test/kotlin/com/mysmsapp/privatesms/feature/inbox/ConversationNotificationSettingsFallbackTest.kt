package com.mysmsapp.privatesms.feature.inbox

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationNotificationSettingsFallbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun systemNotificationSettingsFallbackFailure_dismissesSheetAndReportsFeedback() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val failingContext =
            object : ContextWrapper(baseContext) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No settings activity")
            }
        var dismissed = false
        val feedbackMessages = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalContext provides failingContext) {
                    ChatNotificationSettingsSheet(
                        isMuted = false,
                        isSnoozed = false,
                        notificationMode = ChatNotificationMode.DEFAULT,
                        onToggleMute = {},
                        onSelectNotificationMode = {},
                        onOpenSnoozeSheet = {},
                        onOpenSystemNotificationSettings = null,
                        onDismiss = { dismissed = true },
                        onShowActionFeedback = { feedbackMessages += it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("chat_notif_system_channel_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
        assertEquals(
            listOf(baseContext.getString(R.string.inbox_notif_system_settings_unavailable)),
            feedbackMessages,
        )
    }
}
