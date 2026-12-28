package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.labelRes
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN74SettingsEnumLocalizationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun settingsOptionEnums_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val swipeLabels =
            SwipeActionUiOption.entries.map { option ->
                val resId = option.labelRes()
                assertNotEquals("Expected non-zero string resource for $option", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $option", text.isNotBlank())
                text
            }
        assertEquals(SwipeActionUiOption.entries.size, swipeLabels.toSet().size)

        val fontLabels =
            ChatFontSizeOption.entries.map { option ->
                val resId = option.labelRes()
                assertNotEquals("Expected non-zero string resource for $option", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $option", text.isNotBlank())
                text
            }
        assertEquals(ChatFontSizeOption.entries.size, fontLabels.toSet().size)

        val densityLabels =
            InboxPreviewLineDensityOption.entries.map { option ->
                val resId = option.labelRes()
                assertNotEquals("Expected non-zero string resource for $option", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $option", text.isNotBlank())
                text
            }
        assertEquals(InboxPreviewLineDensityOption.entries.size, densityLabels.toSet().size)
    }

    @Test
    fun settingsViewModel_swipeAndDisplayConfirmationSnackbarsResolveEnumLabelsFromResources() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertSnackbar(
                viewModel,
                R.string.settings_status_left_swipe_set_format,
                InboxSwipeAction.ARCHIVE.labelRes(),
            ) {
                onSelectLeftSwipeAction(InboxSwipeAction.ARCHIVE)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_right_swipe_set_format,
                InboxSwipeAction.MOVE_TO_TRASH.labelRes(),
            ) {
                onSelectRightSwipeAction(InboxSwipeAction.MOVE_TO_TRASH)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_left_swipe_set_format,
                SwipeActionUiOption.PIN.labelRes(),
            ) {
                onSelectLeftSwipeOption(SwipeActionUiOption.PIN)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_right_swipe_set_format,
                SwipeActionUiOption.OFF.labelRes(),
            ) {
                onSelectRightSwipeOption(SwipeActionUiOption.OFF)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_chat_text_size_set_format,
                ChatFontSizeOption.EXTRA_LARGE.labelRes(),
            ) {
                onSelectChatFontSize(ChatFontSizeOption.EXTRA_LARGE)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_inbox_preview_density_set_format,
                InboxPreviewLineDensityOption.COMPACT.labelRes(),
            ) {
                onSelectInboxPreviewLineDensity(InboxPreviewLineDensityOption.COMPACT)
            }
        }

    @Test
    fun settingsViewModel_muteAndSnoozeSwipeConfirmationSnackbarsResolveEnumLabelsFromResources() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertSnackbar(
                viewModel,
                R.string.settings_status_left_swipe_set_format,
                SwipeActionUiOption.MUTE.labelRes(),
            ) {
                onSelectLeftSwipeOption(SwipeActionUiOption.MUTE)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_right_swipe_set_format,
                SwipeActionUiOption.SNOOZE.labelRes(),
            ) {
                onSelectRightSwipeOption(SwipeActionUiOption.SNOOZE)
            }
        }

    @Test
    fun settingsViewModel_tabAndRetentionConfirmationSnackbarsResolveEnumLabelsFromResources() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertSnackbar(
                viewModel,
                R.string.settings_status_default_tab_set_format,
                InboxFilterTab.TRANSACTIONS.labelRes(),
            ) {
                onSelectDefaultInboxTab(InboxFilterTab.TRANSACTIONS)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_otp_auto_delete_set_format,
                OtpRetentionWindow.DAYS_3.labelRes(),
            ) {
                onSelectOtpRetention(OtpRetentionWindow.DAYS_3)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_promotions_auto_delete_set_format,
                FolderRetentionWindow.DAYS_30.labelRes(),
            ) {
                onSelectPromotionsRetention(FolderRetentionWindow.DAYS_30)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_blocked_auto_delete_set_format,
                FolderRetentionWindow.DAYS_7.labelRes(),
            ) {
                onSelectBlockedRetention(FolderRetentionWindow.DAYS_7)
            }
            assertSnackbar(
                viewModel,
                R.string.settings_status_spam_auto_delete_set_format,
                FolderRetentionWindow.DAYS_365.labelRes(),
            ) {
                onSelectSpamRetention(FolderRetentionWindow.DAYS_365)
            }
        }

    private fun assertSnackbar(
        viewModel: SettingsViewModel,
        formatRes: Int,
        labelRes: Int,
        action: SettingsViewModel.() -> Unit,
    ) {
        viewModel.action()
        assertEquals(
            context.getString(formatRes, context.getString(labelRes)),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )
    }

    private fun createViewModel(): SettingsViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("android.app.role.action.REQUEST_ROLE")

                override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            }
        val onboardingStore =
            object : OnboardingStateStore {
                private val flow = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = flow

                override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                override suspend fun markOnboardingCompleted() = Unit
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 4
                    },
                ioDispatcher = UnconfinedTestDispatcher(),
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = context,
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
        )
    }
}
