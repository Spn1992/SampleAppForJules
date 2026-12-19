package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferencesStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SwipeGestureSettingsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Suppress("LongMethod")
    fun `selecting left and right swipe gestures in Settings persists to AppMetadataDao`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val prefsStore = SwipeGesturePreferencesStore(db.appMetadataDao())
                val onboarding =
                    object : OnboardingStateStore {
                        override val completionState: StateFlow<OnboardingCompletionState> =
                            MutableStateFlow(OnboardingCompletionState.Completed)

                        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                        override suspend fun markOnboardingCompleted() = Unit

                        override suspend fun resetOnboarding() = Unit
                    }
                val roleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    }
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = onboarding,
                        smsRoleController = roleController,
                        accessGuard = TelephonyAccessGuard(onboarding, roleController),
                        inboxCounter =
                            object : com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = 0
                            },
                        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                val detector =
                    object : InstallSourceDetector {
                        override fun classifyInstallSource(): InstallSourceClassification =
                            InstallSourceClassification.fromApi33InstallSource(34, 1)

                        override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
                    }

                val viewModel =
                    SettingsViewModel(
                        context = ApplicationProvider.getApplicationContext(),
                        installSourceDetector = detector,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        swipeGesturePreferencesStore = prefsStore,
                    )

                assertEquals(InboxSwipeAction.MARK_READ_UNREAD, viewModel.uiState.value.leftSwipeAction)
                assertEquals(InboxSwipeAction.MOVE_TO, viewModel.uiState.value.rightSwipeAction)

                composeRule.setContent {
                    MySmsTheme {
                        SettingsRoute(
                            viewModel = viewModel,
                            onBackClick = {},
                        )
                    }
                }
                composeRule.waitForIdle()

                composeRule
                    .onNodeWithTag(SettingsTestTags.leftSwipeOption(InboxSwipeAction.ARCHIVE))
                    .performScrollTo()
                    .performClick()
                composeRule
                    .onNodeWithTag(SettingsTestTags.rightSwipeOption(InboxSwipeAction.STAR))
                    .performScrollTo()
                    .performClick()
                composeRule.waitForIdle()

                assertEquals(InboxSwipeAction.ARCHIVE, viewModel.uiState.value.leftSwipeAction)
                assertEquals(InboxSwipeAction.STAR, viewModel.uiState.value.rightSwipeAction)

                val persisted = prefsStore.getPreferences()
                assertEquals(InboxSwipeAction.ARCHIVE, persisted.leftSwipeAction)
                assertEquals(InboxSwipeAction.STAR, persisted.rightSwipeAction)
            } finally {
                db.close()
            }
        }
}
