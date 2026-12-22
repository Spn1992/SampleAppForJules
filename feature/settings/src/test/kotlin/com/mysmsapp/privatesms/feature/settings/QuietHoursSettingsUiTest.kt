package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.notifications.AppMetadataQuietHoursPreferencesStore
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.notifications.QuietHoursDeliveryMode
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class QuietHoursSettingsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `SettingsQuietHoursSection toggles enable switch and inline start time editor with 48dp targets`() {
        var latestConfig = QuietHoursConfig(enabled = false)
        setQuietHoursContent(initial = latestConfig) { latestConfig = it }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SUMMARY)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SWITCH)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(latestConfig.enabled)

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_START_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR).assertIsDisplayed()
        composeRule
            .onNodeWithTag("settings_quiet_hours_hour_inc")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR_DONE)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(23 * 60, latestConfig.startMinutesOfDay)
    }

    @Test
    fun `SettingsQuietHoursSection updates weekdays delivery mode and independent OTP and VIP exceptions`() {
        var latestConfig = QuietHoursConfig(enabled = true)
        setQuietHoursContent(initial = latestConfig) { latestConfig = it }

        composeRule
            .onNodeWithTag("settings_quiet_hours_day_${DayOfWeek.SUNDAY.value}")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertFalse(DayOfWeek.SUNDAY in latestConfig.activeDays)

        composeRule
            .onNodeWithTag("settings_quiet_hours_mode_SUPPRESS")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(QuietHoursDeliveryMode.SUPPRESS, latestConfig.deliveryMode)

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_ALLOW_OTP_SWITCH)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertFalse(latestConfig.allowOtpExceptions)
        assertTrue(latestConfig.allowVipExceptions)
    }

    private fun setQuietHoursContent(
        initial: QuietHoursConfig,
        onUpdate: (QuietHoursConfig) -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                var state by remember { mutableStateOf(initial) }
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsQuietHoursSection(
                        config = state,
                        onUpdateConfig = { updated ->
                            state = updated
                            onUpdate(updated)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `SettingsViewModel persists Quiet Hours in encrypted store and full database clear resets to defaults`() =
        runBlocking {
            val store = AppMetadataQuietHoursPreferencesStore(db.appMetadataDao())
            val viewModel =
                SettingsViewModel(
                    context = context,
                    installSourceDetector = fakeInstallSourceDetector(),
                    smsRoleController = fakeSmsRoleController(),
                    backgroundInboxSorter = fakeBackgroundInboxSorter(),
                    quietHoursPreferencesStore = store,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val custom =
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 21 * 60 + 30,
                    endMinutesOfDay = 6 * 60 + 45,
                    activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                    deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                    allowOtpExceptions = false,
                    allowVipExceptions = true,
                )
            viewModel.onUpdateQuietHours(custom)

            val persisted = store.getConfig()
            assertEquals(custom, persisted)
            assertEquals(custom, viewModel.uiState.value.quietHoursConfig)

            // Full app data erasure clears app_metadata and restores defaults.
            db.clearAllTables()
            val afterErasure = store.getConfig()
            assertEquals(QuietHoursConfig(), afterErasure)
        }

    private fun fakeInstallSourceDetector(): InstallSourceDetector =
        object : InstallSourceDetector {
            override fun classifyInstallSource(): InstallSourceClassification =
                InstallSourceClassification(
                    sdkInt = 34,
                    sourceKind = PackageSourceKind.STORE,
                    rawPackageSource = PackageSourceKind.STORE.code,
                    installingPackageName = "com.android.vending",
                )

            override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
        }

    private fun fakeSmsRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun fakeBackgroundInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }
}
