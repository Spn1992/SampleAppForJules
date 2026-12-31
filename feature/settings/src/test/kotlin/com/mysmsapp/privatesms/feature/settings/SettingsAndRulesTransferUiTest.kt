package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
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
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsAndRulesTransferUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun baseUiState(pendingImport: SettingsAndRulesPreparedImport? = null): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            distributionFlavor = DistributionFlavor.OFFLINE,
            appVersionLabel = "2.0.0 (20)",
            pendingSettingsRulesImport = pendingImport,
        )

    @Test
    fun backupStorageSubScreen_showsExportAndImportActionsAndInvokesCallbacks() {
        var exportClicked = false
        var importClicked = false

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseUiState(),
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

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_EXPORT_SETTINGS_RULES_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_IMPORT_SETTINGS_RULES_BUTTON)
            .assertIsDisplayed()
            .performClick()

        assertTrue(exportClicked)
        assertTrue(importClicked)
    }

    @Test
    fun importPreviewSheet_displaysCountsAndInvokesConfirmAndCancel() {
        var confirmed = false
        var dismissed = false
        val prepared =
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

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseUiState(pendingImport = prepared),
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

    @Test
    fun viewModel_exportImportPreviewConfirmAndErrorMapping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeCounts =
            SettingsAndRulesTransferCounts(
                settingsCount = 3,
                customFoldersCount = 1,
                senderRulesCount = 2,
            )
        var parseFailure: SettingsAndRulesTransferError? = null
        val gateway =
            object : SettingsAndRulesTransferGateway {
                override suspend fun exportToStream(outputStream: OutputStream): SettingsAndRulesExportResult {
                    outputStream.write("{}".toByteArray())
                    return SettingsAndRulesExportResult.Success(fakeCounts)
                }

                override suspend fun parseImportPreview(inputStream: InputStream): SettingsAndRulesParseResult {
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

                override suspend fun applyPreparedImport(prepared: SettingsAndRulesPreparedImport): SettingsAndRulesApplyResult =
                    SettingsAndRulesApplyResult.Success(fakeCounts)
            }

        val viewModel =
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
                settingsAndRulesTransferGateway = gateway,
                ioDispatcher = Dispatchers.Unconfined,
            )

        // Export success
        val out = ByteArrayOutputStream()
        viewModel.onExportSettingsAndRulesToStream { out }
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Exported 3 settings") == true,
        )

        // Import parse preview -> confirm -> snackbar
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertNotNull(viewModel.uiState.value.pendingSettingsRulesImport)
        viewModel.onConfirmSettingsAndRulesImport()
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertTrue(
            viewModel.uiState.value.snackbarEvent
                ?.message
                ?.contains("Applied 3 settings") == true,
        )

        // Parse error mapping
        parseFailure = SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION
        viewModel.onPrepareSettingsAndRulesImport { ByteArrayInputStream("{}".toByteArray()) }
        assertNull(viewModel.uiState.value.pendingSettingsRulesImport)
        assertEquals(
            context.getString(R.string.settings_import_settings_rules_unsupported_version),
            viewModel.uiState.value.snackbarEvent
                ?.message,
        )
    }
}
