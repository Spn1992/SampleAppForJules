package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN417SettingsSelectionIsolationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        onPrivateVaultRowComposedForTest = null
        onRecycleBinRowComposedForTest = null
        onOffboardingHiddenThreadRowComposedForTest = null
    }

    @Test
    fun privateVaultManagement_togglingOneRowRecomposesOnlyToggledRow() {
        val messages = sampleVaultMessages()
        val rowCompositions = ConcurrentHashMap<Long, AtomicInteger>()
        onPrivateVaultRowComposedForTest = { id ->
            rowCompositions.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    isPinConfigured = true,
                    hasPinStorageReadError = false,
                    isDecoyPinConfigured = false,
                    hideVaultEntryPoints = false,
                    isBiometricAvailable = false,
                    remainingThrottleSeconds = 0,
                    authFeedbackMessage = null,
                    isVerifyingPin = false,
                    showPinSheet = false,
                    showDecoyPinSheet = false,
                    vaultMessages = messages,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onOpenPinSheet = {},
                    onClosePinSheet = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                    onToggleHideVaultEntryPoints = {},
                    onOpenDecoyPinSheet = {},
                    onCloseDecoyPinSheet = {},
                    onConfigureDecoyPin = {},
                    onRemoveDecoyPin = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Enter selection mode by long-pressing item 101
        composeRule.onNodeWithTag("vault_item_101").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val before101 = rowCompositions[101L]?.get() ?: 0
        val before102 = rowCompositions[102L]?.get() ?: 0
        val before103 = rowCompositions[103L]?.get() ?: 0

        // Select item 102
        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected vault row 101 must skip", before101, rowCompositions[101L]?.get() ?: 0)
        assertEquals("Toggled vault row 102 must recompose once", before102 + 1, rowCompositions[102L]?.get() ?: 0)
        assertEquals("Unselected vault row 103 must skip", before103, rowCompositions[103L]?.get() ?: 0)

        // Deselect item 102
        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()

        assertEquals("Vault row 101 must skip on deselect", before101, rowCompositions[101L]?.get() ?: 0)
        assertEquals("Deselected vault row 102 must recompose once", before102 + 2, rowCompositions[102L]?.get() ?: 0)
        assertEquals("Unselected vault row 103 must skip on deselect", before103, rowCompositions[103L]?.get() ?: 0)
    }

    @Test
    fun recycleBinReview_togglingOneRowRecomposesOnlyToggledRow() {
        val messages =
            listOf(
                sampleRecord(201L, "Trash One", MessageStorageState.TRASH_OWNED),
                sampleRecord(202L, "Trash Two", MessageStorageState.TRASH_OWNED),
                sampleRecord(203L, "Trash Three", MessageStorageState.TRASH_OWNED),
            )
        val rowCompositions = ConcurrentHashMap<Long, AtomicInteger>()
        onRecycleBinRowComposedForTest = { id ->
            rowCompositions.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = messages,
                    nowMillis = 1_730_000_100_000L,
                    isVaultUnlocked = true,
                    isPinConfigured = true,
                    isBiometricAvailable = false,
                    remainingThrottleSeconds = 0,
                    authFeedbackMessage = null,
                    isVerifyingPin = false,
                    showPinSheet = false,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onClosePinSheet = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Enter selection mode by long-pressing item 201
        composeRule.onNodeWithTag("trash_item_201").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val before201 = rowCompositions[201L]?.get() ?: 0
        val before202 = rowCompositions[202L]?.get() ?: 0
        val before203 = rowCompositions[203L]?.get() ?: 0

        // Select item 202
        composeRule.onNodeWithTag("trash_item_202").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected recycle bin row 201 must skip", before201, rowCompositions[201L]?.get() ?: 0)
        assertEquals("Toggled recycle bin row 202 must recompose once", before202 + 1, rowCompositions[202L]?.get() ?: 0)
        assertEquals("Unselected recycle bin row 203 must skip", before203, rowCompositions[203L]?.get() ?: 0)

        // Deselect item 202
        composeRule.onNodeWithTag("trash_item_202").performClick()
        composeRule.waitForIdle()

        assertEquals("Recycle bin row 201 must skip on deselect", before201, rowCompositions[201L]?.get() ?: 0)
        assertEquals("Deselected recycle bin row 202 must recompose once", before202 + 2, rowCompositions[202L]?.get() ?: 0)
        assertEquals("Unselected recycle bin row 203 must skip on deselect", before203, rowCompositions[203L]?.get() ?: 0)
    }

    @Test
    fun offboardingHiddenThreads_togglingOneRowRecomposesOnlyToggledRowAndPreservesVaultAuth() {
        val inventory = sampleOffboardingInventory()
        val rowCompositions = ConcurrentHashMap<Int, AtomicInteger>()
        onOffboardingHiddenThreadRowComposedForTest = { idx ->
            rowCompositions.computeIfAbsent(idx) { AtomicInteger(0) }.incrementAndGet()
        }
        var biometricRequests = 0

        composeRule.setContent {
            MySmsTheme {
                DefaultSmsOffboardingScreen(
                    inventory = inventory,
                    isLoading = false,
                    vaultSessionMode = VaultSessionMode.LOCKED,
                    isPinConfigured = true,
                    hasPinStorageReadError = false,
                    isBiometricAvailable = true,
                    remainingThrottleSeconds = 0,
                    authFeedbackMessage = null,
                    isVerifyingPin = false,
                    showPinSheet = false,
                    statusMessage = null,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = { biometricRequests += 1 },
                    onRequestDeviceLockRecovery = {},
                    onOpenPinSheet = {},
                    onClosePinSheet = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                    onSaveEncryptedBackupClick = {},
                    onRestoreSelectedAndLaunchSystemPicker = {},
                )
            }
        }
        composeRule.waitForIdle()

        val before0 = rowCompositions[0]?.get() ?: 0
        val before1 = rowCompositions[1]?.get() ?: 0
        val before2 = rowCompositions[2]?.get() ?: 0

        // Uncheck row 1 (Trash Thread B)
        composeRule.onNodeWithTag("offboarding_thread_row_TRASH_OWNED_2").performClick()
        composeRule.waitForIdle()

        assertEquals("Unrelated row 0 must skip recomposition", before0, rowCompositions[0]?.get() ?: 0)
        assertEquals("Toggled row 1 must recompose once", before1 + 1, rowCompositions[1]?.get() ?: 0)
        assertEquals("Locked vault row 2 must skip recomposition", before2, rowCompositions[2]?.get() ?: 0)

        // Tapping locked vault row still triggers biometric unlock via OffboardingSelectionRules.requiresVaultAuth
        composeRule.onNodeWithTag("offboarding_thread_row_VAULT_OWNED_3").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected locked vault row click to request biometric unlock", biometricRequests == 1)
    }

    private fun sampleVaultMessages(): List<MessageMetaRecord> =
        listOf(
            sampleRecord(101L, "Vault One", MessageStorageState.VAULT_OWNED),
            sampleRecord(102L, "Vault Two", MessageStorageState.VAULT_OWNED),
            sampleRecord(103L, "Vault Three", MessageStorageState.VAULT_OWNED),
        )

    private fun sampleOffboardingInventory(): VaultTrashInventory =
        VaultTrashInventory(
            vaultConversationCount = 1,
            vaultMessageCount = 2,
            vaultMmsPhotoCount = 0,
            isVaultBiometricLocked = true,
            recycleBinMessageCount = 4,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = "Trash Thread A",
            hiddenThreads =
                listOf(
                    HiddenThreadSummary(
                        threadId = 1L,
                        displayTitle = "Trash Thread A",
                        addressSummary = "+15550001",
                        storageState = MessageStorageState.TRASH_OWNED,
                        messageIds = listOf(11L, 12L),
                        messageCount = 2,
                        mmsAttachmentCount = 0,
                        latestTimestampMillis = 1_730_000_001_000L,
                        hasVaultOrigin = false,
                    ),
                    HiddenThreadSummary(
                        threadId = 2L,
                        displayTitle = "Trash Thread B",
                        addressSummary = "+15550002",
                        storageState = MessageStorageState.TRASH_OWNED,
                        messageIds = listOf(21L, 22L),
                        messageCount = 2,
                        mmsAttachmentCount = 0,
                        latestTimestampMillis = 1_730_000_002_000L,
                        hasVaultOrigin = false,
                    ),
                    HiddenThreadSummary(
                        threadId = 3L,
                        displayTitle = "Locked Vault Thread",
                        addressSummary = "+15550003",
                        storageState = MessageStorageState.VAULT_OWNED,
                        messageIds = listOf(31L, 32L),
                        messageCount = 2,
                        mmsAttachmentCount = 0,
                        latestTimestampMillis = 1_730_000_003_000L,
                        hasVaultOrigin = true,
                    ),
                ),
        )

    private fun sampleRecord(
        id: Long,
        title: String,
        storageState: MessageStorageState,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = id,
            address = "+1555000$id",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = storageState,
            originBeforeTrash = if (storageState == MessageStorageState.TRASH_OWNED) MessageStorageState.PROVIDER_BACKED else null,
            timestampMillis = 1_730_000_000_000L + id,
            isRead = true,
            displayTitle = title,
            previewSummary = "Preview for $title",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = if (storageState == MessageStorageState.TRASH_OWNED) 1_730_000_000_000L else null,
            purgeEligibleAtMillis = if (storageState == MessageStorageState.TRASH_OWNED) 1_732_592_000_000L else null,
        )
}
