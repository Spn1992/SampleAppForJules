package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsWaveU2Test {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `formatSettingsDiagnosticsReport includes redacted runtime logs with zero PII or OTP leakage`() {
        val diagnosticLogger = PrivacySafeLogger()
        diagnosticLogger.info("SettingsDiagTest", "User +919876543210 OTP 482913 synced cleanly")
        diagnosticLogger.info("BackupEngine", "Verified backup for +14155551234 with code 991204")

        val report =
            formatSettingsDiagnosticsReport(
                state =
                    SettingsUiState(
                        installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                        distributionFlavor = DistributionFlavor.OFFLINE,
                        wholeAppFlagSecureEnabled = true,
                        rootTamperStatus = RootTamperStatus(isRiskDetected = false),
                    ),
                diagnosticLogger = diagnosticLogger,
            )

        assertTrue(report.contains("Redacted Runtime Logs"))
        assertTrue(report.contains("Whole-app FLAG_SECURE enabled: true"))
        assertFalse("Phone number must never leak into diagnostics", report.contains("9876543210"))
        assertFalse("US phone number must never leak into diagnostics", report.contains("4155551234"))
        assertFalse("OTP must never leak into diagnostics", report.contains("482913"))
        assertFalse("OTP must never leak into diagnostics", report.contains("991204"))
    }

    @Test
    fun `local root tamper checker detects su paths, test-keys, and debuggable release flags locally`() {
        val clean =
            AndroidLocalRootTamperChecker.evaluateSignals(
                suBinaryExists = { false },
                buildTags = "release-keys",
                isDebugBuild = false,
                isAppFlagDebuggable = false,
            )
        assertFalse(clean.isRiskDetected)
        assertTrue(clean.indicators.isEmpty())

        val rooted =
            AndroidLocalRootTamperChecker.evaluateSignals(
                suBinaryExists = { it == "/system/xbin/su" },
                buildTags = "test-keys",
                isDebugBuild = false,
                isAppFlagDebuggable = true,
            )
        assertTrue(rooted.isRiskDetected)
        assertEquals(3, rooted.indicators.size)
        assertTrue(rooted.indicators.any { it.contains("su", ignoreCase = true) })
        assertTrue(rooted.indicators.any { it.contains("test_keys", ignoreCase = true) })
        assertTrue(rooted.indicators.any { it.contains("debuggable", ignoreCase = true) })
    }

    @Test
    fun `privacy policy explicitly documents standard phone message storage and offline operation`() {
        val fullText =
            SettingsLegalContent
                .privacyPolicySections(
                    ApplicationProvider.getApplicationContext(),
                ).joinToString("\n") { "${it.first}\n${it.second}" }
        assertTrue(
            "Privacy policy must state app does not encrypt standard SMS/MMS storage",
            fullText.contains("does NOT encrypt", ignoreCase = true) &&
                fullText.contains("standard SMS/MMS storage", ignoreCase = true),
        )
        assertFalse(
            "Privacy policy must not expose internal TelephonyProvider API name",
            fullText.contains("TelephonyProvider", ignoreCase = true),
        )
        assertTrue(
            "Privacy policy must state 100% offline operation for both offline and standard flavors",
            fullText.contains("100% offline", ignoreCase = true) &&
                fullText.contains("offline", ignoreCase = true) &&
                fullText.contains("standard", ignoreCase = true),
        )
    }

    @Test
    fun `parseLicenseeArtifactsJson parses generated entries and falls back gracefully when invalid`() {
        val json =
            """
            [
              {
                "groupId": "androidx.compose.ui",
                "artifactId": "ui",
                "version": "1.7.0",
                "name": "Compose UI",
                "spdxLicenses": [{"identifier": "Apache-2.0", "name": "Apache License 2.0"}]
              }
            ]
            """.trimIndent()
        val parsed = SettingsLegalContent.parseLicenseeArtifactsJson(json)
        assertEquals(1, parsed.size)
        assertEquals("Compose UI", parsed[0].name)
        assertEquals("Apache License 2.0", parsed[0].license)

        val invalid = SettingsLegalContent.parseLicenseeArtifactsJson("not-json")
        assertTrue(invalid.isEmpty())
        assertTrue(SettingsLegalContent.fallbackOpenSourceLicenses().isNotEmpty())
    }

    @Test
    @Suppress("LongMethod")
    fun `settings viewModel handles maintenance, data erasure, flag secure, and root banner dismissal`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val flagPrefs = WholeAppFlagSecurePreferencesStore(metadataDao)
            val fakeMaintenance = FakeDataMaintenanceGateway()
            val rootChecker =
                object : LocalRootTamperChecker {
                    override fun evaluate(): RootTamperStatus =
                        RootTamperStatus(
                            isRiskDetected = true,
                            indicators = listOf("su binary detected in system paths"),
                        )
                }

            val roleController = FakeWaveU2RoleController()
            val onboardingStore = FakeWaveU2OnboardingStore()
            val guard = TelephonyAccessGuard(onboardingStore, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = 12
                        },
                    ioDispatcher = testDispatcher,
                )
            val detector =
                object : InstallSourceDetector {
                    override fun classifyInstallSource(): InstallSourceClassification =
                        InstallSourceClassification.fromApi33InstallSource(34, 2)

                    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                }

            val viewModel =
                SettingsViewModel(
                    context = ApplicationProvider.getApplicationContext(),
                    installSourceDetector = detector,
                    smsRoleController = roleController,
                    backgroundInboxSorter = sorter,
                    distributionFlavor = DistributionFlavor.OFFLINE,
                    wholeAppFlagSecurePreferencesStore = flagPrefs,
                    localRootTamperChecker = rootChecker,
                    dataMaintenanceGateway = fakeMaintenance,
                )

            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.rootTamperStatus.isRiskDetected)
            assertFalse(viewModel.uiState.value.isRootWarningDismissed)
            assertEquals(1024L * 200L, viewModel.uiState.value.storageBreakdown.databaseBytes)

            viewModel.onToggleWholeAppFlagSecure(true)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.wholeAppFlagSecureEnabled)
            assertTrue(flagPrefs.observeWholeAppFlagSecureEnabled().first())

            viewModel.onDismissRootWarning()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isRootWarningDismissed)
            assertTrue(flagPrefs.observeRootWarningDismissed().first())

            viewModel.onRunDatabaseIntegrityCheck()
            advanceUntilIdle()
            assertEquals(DbMaintenanceStatus.PASS, viewModel.uiState.value.dbMaintenanceResult.status)

            viewModel.onRunDatabaseVacuum()
            advanceUntilIdle()
            assertEquals(DbMaintenanceStatus.PASS, viewModel.uiState.value.dbMaintenanceResult.status)

            viewModel.onClearCachesClicked()
            advanceUntilIdle()
            assertTrue(fakeMaintenance.clearCachesCalled)

            viewModel.onClearSelectiveDataConfirmed(setOf(SelectiveClearTarget.SAVED_MOVE_RULES))
            advanceUntilIdle()
            assertTrue(fakeMaintenance.selectiveClearCalled)

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
            advanceUntilIdle()
            assertTrue(fakeMaintenance.fullErasureCalled)
            assertNotNull(viewModel.uiState.value.snackbarEvent)
            assertTrue(
                viewModel.uiState.value.snackbarEvent!!
                    .message
                    .contains("TelephonyProvider", ignoreCase = true),
            )
        }
}

private class InMemoryAppMetadataDao : AppMetadataDao {
    private val map = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun getByKey(key: String): AppMetadataEntity? = map.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = map.map { it[key] }

    override suspend fun upsert(entity: AppMetadataEntity) {
        map.value = map.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        map.value = map.value - key
    }
}

private class FakeDataMaintenanceGateway : SettingsDataMaintenanceGateway {
    var clearCachesCalled = false
    var selectiveClearCalled = false
    var fullErasureCalled = false

    override suspend fun computeStorageBreakdown(): LocalStorageBreakdown =
        LocalStorageBreakdown(
            databaseBytes = 1024L * 200L,
            vaultAttachmentsBytes = 1024L * 50L,
            cacheBytes = 1024L * 10L,
        )

    override suspend fun runIntegrityCheck(): DbMaintenanceResult =
        DbMaintenanceResult(
            status = DbMaintenanceStatus.PASS,
            message = "Database integrity check passed (ok).",
        )

    override suspend fun runVacuum(): DbMaintenanceResult =
        DbMaintenanceResult(
            status = DbMaintenanceStatus.PASS,
            message = "Database vacuum completed.",
        )

    override suspend fun clearCaches(): String {
        clearCachesCalled = true
        return "Cleared app caches."
    }

    override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String {
        selectiveClearCalled = true
        return "Cleared selected app-managed data."
    }

    override suspend fun eraseAllAppManagedData(): String {
        fullErasureCalled = true
        return "Erased all app-managed local data. Android system SMS/MMS messages in TelephonyProvider remain intact."
    }
}

private class FakeWaveU2OnboardingStore : OnboardingStateStore {
    private val flow = MutableStateFlow(OnboardingCompletionState.Completed)
    override val completionState: StateFlow<OnboardingCompletionState> = flow

    override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

    override suspend fun markOnboardingCompleted() = Unit

    override suspend fun resetOnboarding() = Unit
}

private class FakeWaveU2RoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

    override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
}
