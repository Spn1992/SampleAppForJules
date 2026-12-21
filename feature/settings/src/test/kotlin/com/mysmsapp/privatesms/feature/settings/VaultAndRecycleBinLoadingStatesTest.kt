package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class VaultAndRecycleBinLoadingStatesTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val setupRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(setupRule)
            .around(composeRule)

    @Test
    fun vaultAndRecycleBinScreen_loadingState_showsPlaceholdersDisablesEmptyBinAndEnforcesFlagSecure() {
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = null,
                    isLoading = true,
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Top bar, zero-cleartext assurance banner, and offboarding card remain visible
        composeRule.onNodeWithText("Vault & Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Zero cleartext in system SMS storage").assertIsDisplayed()
        composeRule.onNodeWithTag("default_sms_offboarding_card").performScrollTo().assertIsDisplayed()

        // In-place loading placeholders and polite live regions are shown
        composeRule.onNodeWithTag("private_vault_loading_placeholder").assertIsDisplayed()
        composeRule
            .onNodeWithTag("private_vault_loading_badge")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("recycle_bin_loading_placeholder").assertIsDisplayed()
        composeRule
            .onNodeWithTag("recycle_bin_loading_description_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Zero-count and empty-state copy are suppressed while loading
        composeRule.onNodeWithText("0 messages", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Recycle bin is empty.", substring = true).assertDoesNotExist()

        // Destructive Empty bin action is disabled while loading
        composeRule.onNodeWithTag("empty_recycle_bin_button").assertIsNotEnabled()

        // FLAG_SECURE is enforced during loading
        composeRule.runOnIdle {
            val flags = composeRule.activity.window.attributes.flags
            assertTrue(
                "Expected FLAG_SECURE to be active while loading Vault & Recycle Bin",
                (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
            )
        }
    }

    @Test
    fun privateVaultManagementScreen_lockedWhileLoading_keepsAuthGateAndHidesLoadingPlaceholder() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = false,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isPinConfigured = true,
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_loading_state").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_empty_state").assertDoesNotExist()
    }

    @Test
    fun privateVaultManagementScreen_unlockedWhileLoading_showsLoadingPlaceholderAndSuppressesEmptyState() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isPinConfigured = true,
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_empty_state").assertDoesNotExist()
        composeRule.runOnIdle {
            val flags = composeRule.activity.window.attributes.flags
            assertTrue(
                "Expected FLAG_SECURE to be active while loading Private Vault",
                (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
            )
        }
    }

    @Test
    fun recycleBinReviewScreen_loadingState_showsPlaceholderAndSuppressesEmptyCardAndEmptyAllAction() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_730_000_000_000L,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = false,
                    lockedVaultTrashCount = 0,
                    isPinConfigured = true,
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("bin_review_empty_all_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_standard_section_header").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_locked_vault_card").assertDoesNotExist()
    }

    @Test
    fun defaultSmsOffboardingScreen_loadingState_showsPlaceholdersAndDisablesRestoreAction() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsOffboardingScreen(
                    inventory = null,
                    onNavigateBack = {},
                    onSaveEncryptedBackupClick = {},
                    onRestoreSelectedAndLaunchSystemPicker = {},
                    isVaultUnlocked = false,
                    isPinConfigured = true,
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offboarding_summary_loading_placeholder").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_threads_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").assertIsNotEnabled()
        composeRule.runOnIdle {
            val flags = composeRule.activity.window.attributes.flags
            assertTrue(
                "Expected FLAG_SECURE to be active while loading Offboarding screen",
                (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
            )
        }
    }

    @Test
    fun vaultAndRecycleBinRoute_transitionsFromLoadingToReady_withoutZeroedFallbackFlash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val provider = UiTestTelephonyProvider()
        val controlledDao = ControlledVaultTrashDao(delegate = db.vaultTrashDao())
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_loading_route"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(controlledDao, provider, crypto)
        val roleController = DefaultSmsRoleController(context)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = controlledDao,
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_loading_placeholder").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_loading_placeholder").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").assertIsNotEnabled()

        val now = 1_730_000_000_000L
        val trashItem = sampleTrashedSmsEntity(now)
        composeRule.runOnIdle { controlledDao.emitSingleTrashItem(trashItem) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_loading_placeholder").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_loading_placeholder").assertDoesNotExist()
        composeRule.onNodeWithText("1 message", substring = true).assertIsDisplayed()
    }

    private fun sampleTrashedSmsEntity(now: Long): MessageMetaEntity =
        MessageMetaEntity(
            messageMetaId = 101L,
            threadId = 10L,
            address = "+15550001234",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now,
            isRead = true,
            displayTitle = "+15550001234",
            previewSummary = "Lab report",
            createdAtMillis = now,
            updatedAtMillis = now,
        )

    @Test
    fun recycleBinReviewScreen_at320dpAnd200PercentFontScale_reflowsActionRowCleanly() {
        val now = 1_730_000_000_000L
        val sampleMessage =
            MessageMetaRecord(
                messageMetaId = 42L,
                threadId = 7L,
                address = "+15551234567",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = now,
                isRead = true,
                displayTitle = "+15551234567",
                previewSummary = "Appointment confirmation",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = now,
                purgeEligibleAtMillis = now + 30L * 86_400_000L,
            )
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 1f, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        RecycleBinReviewScreen(
                            trashedMessages = listOf(sampleMessage),
                            nowMillis = now,
                            onNavigateBack = {},
                            onRestoreToInbox = {},
                            onRestoreToVault = {},
                            onEmptyBinClick = {},
                            isVaultUnlocked = true,
                            lockedVaultTrashCount = 0,
                            isPinConfigured = true,
                            isLoading = false,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("trash_item_42"))
        composeRule.onNodeWithTag("trash_item_42").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("restore_inbox_btn_42"))
        composeRule.onNodeWithTag("restore_inbox_btn_42").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("restore_vault_btn_42"))
        composeRule.onNodeWithTag("restore_vault_btn_42").assertIsDisplayed()
    }
}

private class ControlledVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    private val vaultFlow = MutableSharedFlow<List<MessageMetaEntity>>(replay = 1)
    private val trashFlow = MutableSharedFlow<List<MessageMetaEntity>>(replay = 1)
    private val hiddenFlow = MutableSharedFlow<List<MessageMetaEntity>>(replay = 1)
    private val metricsFlow = MutableSharedFlow<VaultTrashInventoryMetrics>(replay = 1)
    private val leadFlow = MutableSharedFlow<TrashLeadItemProjection?>(replay = 1)

    fun emitSingleTrashItem(trashItem: MessageMetaEntity) {
        vaultFlow.tryEmit(emptyList())
        trashFlow.tryEmit(listOf(trashItem))
        hiddenFlow.tryEmit(listOf(trashItem))
        metricsFlow.tryEmit(
            VaultTrashInventoryMetrics(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                recycleBinMessageCount = 1,
                recycleBinMmsCount = 0,
                vaultOriginatedTrashCount = 0,
            ),
        )
        leadFlow.tryEmit(
            TrashLeadItemProjection(
                displayTitle = trashItem.displayTitle,
                protocol = trashItem.protocol,
            ),
        )
    }

    override fun observeAllHiddenMessages(): Flow<List<MessageMetaEntity>> = hiddenFlow

    override fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics> = metricsFlow

    override fun observeLatestNonVaultTrashLead(): Flow<TrashLeadItemProjection?> = leadFlow

    override fun observeLatestTrashLead(): Flow<TrashLeadItemProjection?> = leadFlow

    override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> =
        when (state) {
            MessageStorageState.VAULT_OWNED -> vaultFlow
            MessageStorageState.TRASH_OWNED -> trashFlow
            else -> delegate.observeMessagesByState(state)
        }
}
