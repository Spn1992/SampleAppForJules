package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class DeliveryAndEventRemindersUiTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun deliveriesAndEventsFilterTabs_filterNewAndLegacyCardsAndExcludeFromCustom() {
        val activeCards =
            listOf(
                createDeliveryCard("del-new", ReminderType.DELIVERY, "Amazon Package Delivery", "Amazon", "Track AWB99887766"),
                createDeliveryCard("del-legacy", ReminderType.CUSTOM, "Delhivery Package Delivery", "Delhivery", "Track DLH445566"),
                createEventCard("evt-new", ReminderType.EVENT, "BookMyShow Movie Tickets", "BookMyShow", "Booking BMS77889 · Seats F12"),
                createEventCard("evt-legacy", ReminderType.APPOINTMENT, "PVR INOX Movie Tickets", "PVR INOX", "Booking PVR11223"),
                ReminderCardUiModel(
                    reminderId = "cust-1",
                    reminderType = ReminderType.CUSTOM,
                    title = "Water plants",
                    subtitle = "Private local reminder",
                    scheduleSummary = "Tomorrow, 9:00 AM",
                    eventEpochMillis = 1_765_942_200_000L,
                ),
            )
        setRemindersContent(activeCards)

        selectFilterTab(ReminderFilterCategory.DELIVERIES)
        composeRule.onNodeWithTag("reminder_card_del-new").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_del-legacy").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_evt-new").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_card_cust-1").assertDoesNotExist()

        selectFilterTab(ReminderFilterCategory.EVENTS)
        composeRule.onNodeWithTag("reminder_card_evt-new").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_evt-legacy").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_del-new").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_card_cust-1").assertDoesNotExist()

        selectFilterTab(ReminderFilterCategory.CUSTOM)
        composeRule.onNodeWithTag("reminder_card_cust-1").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_del-legacy").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_card_evt-legacy").assertDoesNotExist()
    }

    @Test
    fun deliveryCard_copiesTrackingCodeAndLaunchesVerifiedCourierPortal() {
        val clickedActions = mutableListOf<SmartAssistAction>()
        val deliveryId = "del-copy-1"
        setRemindersContent(
            activeReminders =
                listOf(
                    createDeliveryCard(
                        id = deliveryId,
                        type = ReminderType.DELIVERY,
                        title = "Amazon Package Delivery",
                        provider = "Amazon",
                        ref = "Track AWB99887766",
                    ),
                ),
            onSmartAssistClick = { clickedActions.add(it) },
        )

        selectFilterTab(ReminderFilterCategory.DELIVERIES)
        composeRule
            .onNodeWithTag(RemindersTestTags.copyCodeButton(deliveryId))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Copy tracking AWB99887766 to clipboard")
            .performClick()
        composeRule.waitForIdle()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "AWB99887766",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        composeRule.onNodeWithText("Copied tracking code AWB99887766").assertIsDisplayed()

        composeRule
            .onNodeWithTag("smart_assist_track_package_$deliveryId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("track_package"), clickedActions.map { it.id })
        assertEquals(listOf(ReminderCategoryAssistSupport.URL_AMAZON_TRACKING), clickedActions.map { it.url })
    }

    @Test
    fun eventCard_copiesBookingCodeAndLaunchesCinemaPortalAndBookCab() {
        val clickedActions = mutableListOf<SmartAssistAction>()
        val eventId = "evt-copy-1"
        setRemindersContent(
            activeReminders =
                listOf(
                    createEventCard(
                        id = eventId,
                        type = ReminderType.EVENT,
                        title = "BookMyShow Movie Tickets",
                        provider = "BookMyShow",
                        ref = "Booking BMS77889 · Seats F12, F13",
                    ),
                ),
            onSmartAssistClick = { clickedActions.add(it) },
        )

        selectFilterTab(ReminderFilterCategory.EVENTS)
        composeRule
            .onNodeWithTag(RemindersTestTags.copyCodeButton(eventId))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Copy booking BMS77889 to clipboard")
            .performClick()
        composeRule.waitForIdle()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "BMS77889",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        composeRule.onNodeWithText("Copied booking code BMS77889").assertIsDisplayed()

        composeRule
            .onNodeWithTag("smart_assist_view_tickets_$eventId")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("reminder_more_$eventId")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("smart_assist_book_cab_$eventId")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("view_tickets", "book_cab"), clickedActions.map { it.id })
        assertEquals(
            listOf(ReminderCategoryAssistSupport.URL_BOOKMYSHOW, SmartAssistActionHelper.URL_BOOK_CAB),
            clickedActions.map { it.url },
        )
    }

    private fun setRemindersContent(
        activeReminders: List<ReminderCardUiModel>,
        onSmartAssistClick: (SmartAssistAction) -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(activeReminders = activeReminders),
                    onSmartAssistActionClick = onSmartAssistClick,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun selectFilterTab(category: ReminderFilterCategory) {
        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_${category.name}"))
        composeRule.onNodeWithTag("reminders_filter_${category.name}").performClick()
        composeRule.waitForIdle()
    }

    private fun createDeliveryCard(
        id: String,
        type: ReminderType,
        title: String,
        provider: String,
        ref: String,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = type,
            title = title,
            subtitle = "$provider · $ref",
            scheduleSummary = "Today, 10:00 AM",
            providerName = provider,
            referenceCode = ref,
            eventEpochMillis = 1_765_942_200_000L,
            smartAssistActions = SmartAssistActionHelper.deriveActions(type, title, provider, ref),
        )

    private fun createEventCard(
        id: String,
        type: ReminderType,
        title: String,
        provider: String,
        ref: String,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = type,
            title = title,
            subtitle = "$provider · $ref",
            scheduleSummary = "Tonight, 7:30 PM",
            providerName = provider,
            referenceCode = ref,
            eventEpochMillis = 1_765_942_200_000L,
            smartAssistActions = SmartAssistActionHelper.deriveActions(type, title, provider, ref),
        )
}
