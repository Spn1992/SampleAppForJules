package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.DefaultInboxTabPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveBSettingsUiAndViewModelTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Suppress("LongMethod")
    fun `Wave B Settings cards persist default tab, retention windows, trigger cleanup, and manage rules and folders`() =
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
                val defaultTabStore = DefaultInboxTabPreferencesStore(db.appMetadataDao())
                val retentionStore = RetentionPreferencesStore(db.appMetadataDao())
                val scopedRepo = ScopedInboxRepository(database = db, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
                val cleanupTriggers = AtomicInteger(0)

                val folder =
                    CustomFolderEntity(
                        folderId = "fld-1",
                        displayName = "Receipts",
                        normalizedName = "receipts",
                        createdAtEpochMillis = 100L,
                        updatedAtEpochMillis = 100L,
                    )
                db.customFolderDao().upsertFolder(folder)
                val rule =
                    scopedRepo.applyMoveDecision(
                        anchorSms =
                            IncomingSms(
                                messageId = "sms:100",
                                sender = "VM-SWIGGY-S",
                                body = "Order receipt Rs 350",
                                timestampEpochMs = 1000L,
                            ),
                        targetCategory = SmsCategory.TRANSACTIONS,
                        scope = RuleScope.SIMILAR_MESSAGES,
                        customFolderName = "Receipts",
                        nowEpochMs = 1000L,
                    )!!

                val onboarding =
                    object : OnboardingStateStore {
                        override val completionState: StateFlow<OnboardingCompletionState> =
                            MutableStateFlow(OnboardingCompletionState.Completed)

                        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                        override suspend fun markOnboardingCompleted() = Unit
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
                            object : TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = 0
                            },
                        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                val detector =
                    object : InstallSourceDetector {
                        override fun classifyInstallSource(): InstallSourceClassification =
                            InstallSourceClassification.fromApi33InstallSource(34, 1)

                        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                    }

                val viewModel =
                    SettingsViewModel(
                        context = ApplicationProvider.getApplicationContext(),
                        installSourceDetector = detector,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        defaultInboxTabPreferencesStore = defaultTabStore,
                        retentionPreferencesStore = retentionStore,
                        scopedMoveRuleDao = db.scopedMoveRuleDao(),
                        customFolderDao = db.customFolderDao(),
                        scopedInboxRepository = scopedRepo,
                        retentionCleanupTrigger = RetentionCleanupTrigger { cleanupTriggers.incrementAndGet() },
                    )

                composeRule.setContent {
                    MySmsTheme {
                        SettingsRoute(
                            viewModel = viewModel,
                            onBackClick = null,
                        )
                    }
                }
                composeRule.waitForIdle()

                // 1. Default Inbox Tab selection & persistence
                composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.defaultInboxTabOption(InboxFilterTab.TRANSACTIONS))
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule.waitForIdle()
                assertEquals(InboxFilterTab.TRANSACTIONS, defaultTabStore.observeDefaultTab().first())

                // 2. Notifications card rendered with 4 category channels and >=48dp touch targets
                composeRule.navigateBackSettingsSubScreen()
                composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD)
                    .assertIsDisplayed()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.notificationChannelRow(NotificationChannelStatusReader.CHANNEL_OTP))
                    .assertHeightIsAtLeast(48.dp)
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_SYSTEM_BUTTON)
                    .assertHeightIsAtLeast(48.dp)
                composeRule
                    .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_ALL_CHANNELS_BUTTON)
                    .assertDoesNotExist()

                // 3. Auto-Delete & Cleanup retention persistence + Run cleanup now trigger
                composeRule.navigateBackSettingsSubScreen()
                composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
                composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE).performClick()
                composeRule.waitForIdle()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_AUTO_DELETE_CARD)
                    .assertIsDisplayed()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_AUTO_DELETE_KEEP_UNREAD_SWITCH)
                    .assertIsDisplayed()
                    .assertIsOn()
                    .performClick()
                composeRule.waitForIdle()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_AUTO_DELETE_KEEP_UNREAD_SWITCH)
                    .assertIsOff()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.otpRetentionOption(OtpRetentionWindow.DAYS_7))
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.folderRetentionOption("promotions", FolderRetentionWindow.DAYS_30))
                    .performClick()
                composeRule
                    .scrollToSettingsTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON)
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule
                    .onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_BUTTON)
                    .performClick()
                composeRule.waitForIdle()

                val persistedRetention = retentionStore.getPreferences()
                assertEquals(OtpRetentionWindow.DAYS_7, persistedRetention.otp)
                assertEquals(FolderRetentionWindow.DAYS_30, persistedRetention.promotions)
                assertFalse(persistedRetention.keepUnread)
                assertEquals(1, cleanupTriggers.get())

                // 4. Smart Sorting & Rules sub-screen under Appearance & Inbox expands by default and deletes saved rule + custom folder
                composeRule.navigateBackSettingsSubScreen()
                composeRule.navigateBackSettingsSubScreen()
                composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
                composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).performClick()
                composeRule.waitForIdle()

                composeRule
                    .scrollToSettingsTag(SettingsTestTags.deleteMoveRuleButton(rule.ruleId))
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule
                    .onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON)
                    .performClick()
                composeRule.waitForIdle()
                assertTrue(db.scopedMoveRuleDao().getAllRules().isEmpty())

                composeRule
                    .scrollToSettingsTag(SettingsTestTags.deleteFolderButton(folder.folderId))
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule
                    .onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_BUTTON)
                    .performClick()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    viewModel.uiState.value.customFolders
                        .isEmpty()
                }
                composeRule.waitForIdle()
                assertTrue(db.customFolderDao().getAllFolders().isEmpty())
            } finally {
                db.close()
            }
        }
}
