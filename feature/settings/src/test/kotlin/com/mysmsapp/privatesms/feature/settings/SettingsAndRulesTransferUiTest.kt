package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesImportPreview
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesPreparedImport
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferCounts
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsAndRulesTransferUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupStorageSubScreen_showsExportAndImportActionsAndInvokesCallbacks() {
        var exportClicked = false
        var importClicked = false

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = transferBaseUiState(),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenBackupClick = {},
                    onExportSettingsAndRulesClick = { exportClicked = true },
                    onImportSettingsAndRulesClick = { importClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_EXPORT_SETTINGS_RULES_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_SETTINGS_RULES_BUTTON).assertIsDisplayed().performClick()

        assertTrue(exportClicked)
        assertTrue(importClicked)
    }

    @Test
    fun backupStorageSubScreen_disablesExportImportAndShowsProgressWhileTransferInProgress() {
        var exportClicked = false
        var importClicked = false

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = transferBaseUiState(isTransferInProgress = true),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenBackupClick = {},
                    onExportSettingsAndRulesClick = { exportClicked = true },
                    onImportSettingsAndRulesClick = { importClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_EXPORT_SETTINGS_RULES_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_SETTINGS_RULES_BUTTON).assertIsNotEnabled()
        composeRule.onAllNodesWithTag(SettingsTestTags.SETTINGS_TRANSFER_PROGRESS_INDICATOR).assertCountEquals(2)
        assertFalse(exportClicked)
        assertFalse(importClicked)
    }

    @Test
    fun importPreviewSheet_displaysCountsAndInvokesConfirmAndCancel() {
        var confirmed = false
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = transferBaseUiState(pendingImport = samplePreparedImport()),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onConfirmSettingsAndRulesImport = { confirmed = true },
                    onDismissSettingsAndRulesImport = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_COUNTS)
            .assertTextContains("Preferences: 4", substring = true)
            .assertTextContains("Custom folders: 2", substring = true)
            .assertTextContains("Block rules: 5", substring = true)

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON).performClick()

        assertTrue(confirmed)
        assertTrue(dismissed)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
    fun importPreviewSheet_stacksButtonsAtNarrowFontScaleAndHandlesEscapeAndStatus() {
        var dismissCount = 0
        val isApplying = MutableStateFlow(false)
        val applyError = MutableStateFlow<String?>("Couldn't read or apply settings & rules. Please try again.")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2f)) {
                MySmsTheme {
                    SettingsAndRulesImportPreviewSheet(
                        preview = samplePreparedImport().preview,
                        isApplying = isApplying.value,
                        onConfirm = {},
                        onDismiss = { dismissCount++ },
                        applyError = applyError.value,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_APPLY_ERROR).performScrollTo().assertIsDisplayed()
        val confirmBounds =
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON).performScrollTo().getUnclippedBoundsInRoot()
        val cancelBounds =
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON).performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Expected confirm button stacked above cancel button", confirmBounds.bottom <= cancelBounds.top)

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_SHEET).performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun importPreviewSheet_whileApplying_showsPoliteLiveRegionAndBlocksEscapeDismiss() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                SettingsAndRulesImportPreviewSheet(
                    preview = samplePreparedImport().preview,
                    isApplying = true,
                    onConfirm = {},
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_APPLYING_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON).assertIsNotEnabled()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_SHEET).performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
    }

    @Test
    fun viewModel_exportImportPreviewConfirmAndErrorMapping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val metadataDao = FakeTransferAppMetadataDao()
        val gateway = FakeTransferGateway(metadataDao = metadataDao)
        val viewModel = buildTransferViewModel(context = context, gateway = gateway, metadataDao = metadataDao)

        // Export success
        viewModel.onExportSettingsAndRulesToStream { ByteArrayOutputStream() }
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Exported 3 settings") == true,
        )

        // Import parse preview -> apply failure preserves preview & sets inline error -> retry succeeds & refreshes signature
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertNotNull(viewModel.uiState.value.pendingSettingsRulesImport)
        gateway.applyFailure = SettingsAndRulesTransferError.IO_ERROR
        viewModel.onConfirmSettingsAndRulesImport()
        assertNotNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertEquals(
            context.getString(R.string.settings_import_settings_rules_io_failed),
            viewModel.uiState.value.settingsRulesImportApplyError,
        )
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)

        gateway.applyFailure = null
        viewModel.onConfirmSettingsAndRulesImport()
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertNull(viewModel.uiState.value.settingsRulesImportApplyError)
        assertTrue(viewModel.uiState.value.isSmsSignatureEnabled)
        assertEquals("-- Imported Sig", viewModel.uiState.value.globalSmsSignature)
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Applied 3 settings") == true,
        )

        // Parse error mapping
        gateway.parseFailure = SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertEquals(
            context.getString(R.string.settings_import_settings_rules_unsupported_version),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )
    }

    @Test
    fun viewModel_catchesSafExceptionsAndGuardsConcurrentTransfers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val exportGate = CompletableDeferred<Unit>()
        val gateway = FakeTransferGateway(exportGate = exportGate)
        val viewModel = buildTransferViewModel(context = context, gateway = gateway)

        viewModel.onExportSettingsAndRulesToStream { throw SecurityException("SAF denied") }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertEquals(
            context.getString(R.string.settings_export_settings_rules_failed),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )

        viewModel.onPrepareSettingsAndRulesImport { throw IOException("SAF read failed") }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertEquals(
            context.getString(R.string.settings_import_settings_rules_io_failed),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )

        // Re-entrant call ignored while export is in-flight
        viewModel.onExportSettingsAndRulesToStream { ByteArrayOutputStream() }
        assertTrue(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertEquals(0, gateway.parseCalls)
        exportGate.complete(Unit)
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertEquals(1, gateway.exportCalls)
    }

    @Test
    fun viewModel_catchesStreamCloseExceptionsAndClearsTransferState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeTransferGateway()
        val viewModel = buildTransferViewModel(context = context, gateway = gateway)

        val failingCloseOutputStream =
            object : ByteArrayOutputStream() {
                override fun close(): Unit = throw IOException("OutputStream close failed")
            }
        viewModel.onExportSettingsAndRulesToStream { failingCloseOutputStream }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertEquals(
            context.getString(R.string.settings_export_settings_rules_failed),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )

        // Seed a pending import preview first to verify close failure clears it
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertNotNull(viewModel.uiState.value.pendingSettingsRulesImport)

        val failingCloseInputStream =
            object : ByteArrayInputStream("{}".toByteArray()) {
                override fun close(): Unit = throw IOException("InputStream close failed")
            }
        viewModel.onPrepareSettingsAndRulesImport { failingCloseInputStream }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertEquals(
            context.getString(R.string.settings_import_settings_rules_io_failed),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )

        // Subsequent transfer succeeds because in-flight lock was released
        viewModel.onExportSettingsAndRulesToStream { ByteArrayOutputStream() }
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Exported 3 settings") == true,
        )
    }

    @Test
    fun viewModel_resetsTransferProgressAndLockOnCancellationException() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeTransferGateway()
        val viewModel = buildTransferViewModel(context = context, gateway = gateway)

        viewModel.onExportSettingsAndRulesToStream { throw CancellationException("export cancelled") }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertNull(viewModel.uiState.value.snackbarEvent)

        viewModel.onPrepareSettingsAndRulesImport { throw CancellationException("import cancelled") }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertNull(viewModel.uiState.value.snackbarEvent)

        // Lock was released in finally so a subsequent transfer runs normally
        viewModel.onExportSettingsAndRulesToStream { ByteArrayOutputStream() }
        assertFalse(viewModel.uiState.value.isSettingsRulesTransferInProgress)
        assertEquals(1, gateway.exportCalls)
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Exported 3 settings") == true,
        )
    }
}

private fun transferBaseUiState(
    pendingImport: SettingsAndRulesPreparedImport? = null,
    isTransferInProgress: Boolean = false,
): SettingsUiState =
    SettingsUiState(
        isSmsRoleHeld = true,
        isNotificationsGranted = true,
        isContactsGranted = true,
        rootTamperStatus = RootTamperStatus(indicators = emptyList()),
        installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
        distributionFlavor = DistributionFlavor.OFFLINE,
        appVersionLabel = "2.0.0 (20)",
        pendingSettingsRulesImport = pendingImport,
        isSettingsRulesTransferInProgress = isTransferInProgress,
    )

private fun samplePreparedImport(): SettingsAndRulesPreparedImport =
    SettingsAndRulesPreparedImport(
        preview =
            SettingsAndRulesImportPreview(
                schemaVersion = 1,
                exportedAtEpochMillis = 1_700_000_000_000L,
                counts =
                    SettingsAndRulesTransferCounts(
                        settingsCount = 4,
                        customFoldersCount = 2,
                        senderRulesCount = 3,
                        keywordRulesCount = 1,
                        blockRulesCount = 5,
                        trustedSendersCount = 2,
                    ),
                skippedEntriesCount = 1,
            ),
        internalPayload = Any(),
    )

private fun buildTransferViewModel(
    context: Context,
    gateway: SettingsAndRulesTransferGateway,
    metadataDao: AppMetadataDao? = null,
): SettingsViewModel =
    SettingsViewModel(
        context = context,
        installSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            },
        smsRoleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            },
        backgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            },
        smsSignaturePreferencesStore = metadataDao?.let { SmsSignaturePreferencesStore(it) },
        settingsAndRulesTransferGateway = gateway,
        ioDispatcher = Dispatchers.Unconfined,
    )

private class FakeTransferAppMetadataDao : AppMetadataDao {
    private val store = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun getByKey(key: String): AppMetadataEntity? = store.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = store.map { it[key] }

    override suspend fun upsert(entity: AppMetadataEntity) {
        store.value = store.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        store.value = store.value - key
    }
}

private class FakeTransferGateway(
    private val metadataDao: FakeTransferAppMetadataDao? = null,
    private val exportGate: CompletableDeferred<Unit>? = null,
) : SettingsAndRulesTransferGateway {
    private val fakeCounts =
        SettingsAndRulesTransferCounts(
            settingsCount = 3,
            customFoldersCount = 1,
            senderRulesCount = 2,
        )
    var parseFailure: SettingsAndRulesTransferError? = null
    var applyFailure: SettingsAndRulesTransferError? = null
    var exportCalls: Int = 0
    var parseCalls: Int = 0

    override suspend fun exportToStream(outputStream: OutputStream): SettingsAndRulesExportResult {
        exportCalls++
        exportGate?.await()
        outputStream.write("{}".toByteArray())
        return SettingsAndRulesExportResult.Success(fakeCounts)
    }

    override suspend fun parseImportPreview(inputStream: InputStream): SettingsAndRulesParseResult {
        parseCalls++
        parseFailure?.let { return SettingsAndRulesParseResult.Failure(it) }
        return SettingsAndRulesParseResult.Success(
            SettingsAndRulesPreparedImport(
                preview =
                    SettingsAndRulesImportPreview(
                        schemaVersion = 1,
                        exportedAtEpochMillis = 1_700_000_000_000L,
                        counts = fakeCounts,
                    ),
                internalPayload = Any(),
            ),
        )
    }

    override suspend fun applyPreparedImport(prepared: SettingsAndRulesPreparedImport): SettingsAndRulesApplyResult {
        applyFailure?.let { return SettingsAndRulesApplyResult.Failure(it) }
        metadataDao?.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1L, 1L))
        metadataDao?.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Imported Sig", 1L, 1L))
        return SettingsAndRulesApplyResult.Success(fakeCounts)
    }
}
