package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.component.DateTimePickerMath
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveG4bInboxCleanupTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ConversationAttachPickerMenu delegates to shared AttachmentPickerMenu with preserved test tags`() {
        var mediaClicks = 0
        var contactClicks = 0
        var fileClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationAttachPickerMenu(
                    expanded = true,
                    onDismissRequest = { dismissClicks++ },
                    onFallbackAttachClick = {},
                    onAttachVisualMediaClick = { mediaClicks++ },
                    onAttachContactClick = { contactClicks++ },
                    onAttachDocumentClick = { fileClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_attach_menu_media").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_files").assertIsDisplayed().performClick()

        assertEquals(1, mediaClicks)
        assertEquals(1, contactClicks)
        assertEquals(1, fileClicks)
        assertEquals(3, dismissClicks)
    }

    @Test
    fun `DateTimePickerMath preserves time and UTC date round trip`() {
        val zone = ZoneId.of("UTC")
        val baseMillis = Instant.parse("2026-12-20T14:30:00Z").toEpochMilli()
        val utcDateMillis = Instant.parse("2026-12-25T00:00:00Z").toEpochMilli()

        assertEquals(
            Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(),
            DateTimePickerMath.toUtcDatePickerInitialMillis(baseMillis, zone),
        )
        assertEquals(
            Instant.parse("2026-12-25T14:30:00Z").toEpochMilli(),
            DateTimePickerMath.combinePickedDateUtcMillisWithTime(utcDateMillis, baseMillis, zone),
        )
        assertEquals(
            Instant.parse("2026-12-20T09:45:00Z").toEpochMilli(),
            DateTimePickerMath.combineDateWithPickedTime(baseMillis, 9, 45, zone),
        )
    }

    @Test
    fun `EditScheduledMessageDialog opens shared date and time picker modals at 200 percent font scale on 320dp`() {
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "sched-g4b-1",
                bodyText = "Reminder message",
                scheduledForEpochMillis = System.currentTimeMillis() + 7_200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2f)) {
                    EditScheduledMessageDialog(
                        scheduled = scheduled,
                        onConfirmEdit = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_date_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("inline_scheduled_edit_time_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inbox_schedule_time_picker_dialog").assertIsDisplayed()
    }

    @Test
    fun `InboxScheduleSendModalSheet delegates to shared ScheduleSendModalBottomSheet with inbox tags`() {
        val futureMillis = System.currentTimeMillis() + 3_600_000L
        var presetSelected: ScheduleSendPreset? = null

        composeRule.setContent {
            MySmsTheme {
                InboxScheduleSendModalSheet(
                    selectedPreset = ScheduleSendPreset.CUSTOM,
                    customScheduledEpochMillis = futureMillis,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    validationError = null,
                    onSelectPreset = { presetSelected = it },
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = {},
                    onConfirmClick = {},
                    onCancelClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inbox_schedule_pick_date_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_schedule_pick_time_btn").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxScheduleSendTestTags.presetTomorrowMorning).performClick()
        assertEquals(ScheduleSendPreset.TOMORROW_MORNING, presetSelected)
    }

    @Test
    fun `copyTextToClipboard routes sensitive text through SensitiveClipboardCopier`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertNotNull(clipboard)

        val copied =
            copyTextToClipboard(
                context = context,
                label = SensitiveClipboardCopier.OTP_CLIP_LABEL,
                text = "654321",
                isSensitive = true,
            )

        assertTrue(copied)
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("654321", clip?.getItemAt(0)?.text?.toString())
        assertTrue(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true)

        val contextWithoutClipboard =
            object : ContextWrapper(context) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
            }
        assertFalse(
            copyTextToClipboard(
                context = contextWithoutClipboard,
                label = SensitiveClipboardCopier.OTP_CLIP_LABEL,
                text = "654321",
                isSensitive = true,
            ),
        )
    }

    @Test
    fun `buildSystemNotificationSettingsIntent uses channel settings action directly on API 26 plus`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent =
            buildSystemNotificationSettingsIntent(
                context = context,
                channelId = PERSONAL_NOTIFICATION_CHANNEL_ID,
            )

        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(context.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(PERSONAL_NOTIFICATION_CHANNEL_ID, intent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    private companion object {
        const val PERSONAL_NOTIFICATION_CHANNEL_ID = "messages_personal"
    }
}
