package com.mysmsapp.privatesms

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreLockVaultPinGateTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<android.content.Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun lockingWithoutPinConfigured_opensCreatePinGateAndCancelsWithoutLockingThenLocksAfterConfirm() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        var lockedCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                var showPreLockGate by remember { mutableStateOf(false) }
                Box(modifier = Modifier.fillMaxSize()) {
                    Button(
                        onClick = {
                            if (!authSession.isPinConfigured.value) {
                                showPreLockGate = true
                            } else {
                                lockedCount += 1
                            }
                        },
                        modifier = Modifier.testTag("trigger_lock_to_vault_btn"),
                    ) {
                        Text("Lock to Private Vault")
                    }

                    if (showPreLockGate) {
                        PreLockVaultPinGateOverlay(
                            errorMessage = null,
                            isBusy = false,
                            onDismiss = { showPreLockGate = false },
                            onRequestBiometricUnlock = {},
                            onConfirmNewPin = { pin ->
                                authSession.unlockVaultWithBiometricSuccess()
                                authSession.configureVaultPin(pin)
                                showPreLockGate = false
                                lockedCount += 1
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Tap Lock when no PIN is configured -> opens Create Vault PIN gate with FLAG_SECURE
        composeRule.onNodeWithTag("trigger_lock_to_vault_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pre_lock_vault_pin_gate_overlay").assertIsDisplayed()
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // 2. Cancel PIN setup -> overlay closes, 0 messages locked, PIN still unconfigured
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, lockedCount)
        assertFalse(authSession.isPinConfigured.value)
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)

        // 3. Tap Lock again and complete PIN setup (4567 -> Continue -> 4567 -> Save Vault PIN)
        composeRule.onNodeWithTag("trigger_lock_to_vault_btn").performClick()
        composeRule.waitForIdle()
        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Confirm Vault PIN").assertIsDisplayed()
        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(authSession.isPinConfigured.value)
        assertEquals(1, lockedCount)
    }

    @Test
    fun preLockGate_allowsInitialBootstrapWithoutBiometricsAndHidesDeadBiometricKey() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        var lockedCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                var showPreLockGate by remember { mutableStateOf(true) }
                Box(modifier = Modifier.fillMaxSize()) {
                    if (showPreLockGate) {
                        PreLockVaultPinGateOverlay(
                            errorMessage = null,
                            isBusy = false,
                            isBiometricAvailable = false,
                            onDismiss = { showPreLockGate = false },
                            onRequestBiometricUnlock = {},
                            onConfirmNewPin = { pin ->
                                authSession.configureVaultPin(
                                    pin = pin,
                                    hasExistingProtectedVaultItems = false,
                                )
                                showPreLockGate = false
                                lockedCount += 1
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_no_screen_lock_notice").assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Use biometrics", substring = true)
                .fetchSemanticsNodes()
                .size,
        )

        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(authSession.isPinConfigured.value)
        assertTrue(authSession.isUnlocked.value)
        assertTrue(authSession.isAppUnlocked.value)
        assertEquals(1, lockedCount)
    }

    @Test
    fun hasProtectedVaultItems_failsClosedOnNullAndDetectsVaultOriginatedTrash() {
        assertTrue(hasProtectedVaultItems(hiddenMessages = null))
        assertFalse(hasProtectedVaultItems(hiddenMessages = emptyList()))

        val inboxTrash =
            MessageMetaEntity(
                threadId = 1L,
                address = "+919800000001",
                protocol = MessageProtocol.SMS,
                providerMessageId = 10L,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = 1_000L,
                isRead = true,
                displayTitle = "Inbox Trash",
                previewSummary = "Standard deleted SMS",
                createdAtMillis = 1_000L,
                updatedAtMillis = 1_000L,
            )
        val vaultItem =
            inboxTrash.copy(
                threadId = 2L,
                address = "+919800000002",
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
            )
        val vaultOriginatedTrash =
            inboxTrash.copy(
                threadId = 3L,
                address = "+919800000003",
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )

        assertFalse(hasProtectedVaultItems(listOf(inboxTrash)))
        assertTrue(hasProtectedVaultItems(listOf(vaultItem)))
        assertTrue(hasProtectedVaultItems(listOf(inboxTrash, vaultOriginatedTrash)))

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        try {
            val dao = db.vaultTrashDao()
            runBlocking {
                assertFalse(hasProtectedVaultItems(dao))
                dao.insertMessageMeta(inboxTrash)
                assertFalse(hasProtectedVaultItems(dao))
                dao.insertMessageMeta(vaultOriginatedTrash)
                assertTrue(hasProtectedVaultItems(dao))
            }
        } finally {
            db.close()
        }
    }
}
