package com.mysmsapp.privatesms.feature.applock

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.TrashedItemSummary
import com.mysmsapp.privatesms.core.model.VaultCandidateSummary
import com.mysmsapp.privatesms.core.model.VaultThreadSummary
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.feature.applock.ui.DualModeCustodyCopy
import com.mysmsapp.privatesms.feature.applock.ui.PrivateVaultScreen
import com.mysmsapp.privatesms.feature.applock.ui.PrivateVaultUiState
import com.mysmsapp.privatesms.feature.applock.ui.RecycleBinScreen
import com.mysmsapp.privatesms.feature.applock.ui.RecycleBinUiState
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RecycleBinAndVaultComposeScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val nowMs = 1_765_400_000_000L

    private fun sampleTrashedItems(): List<TrashedItemSummary> = listOf(
        TrashedItemSummary(
            messageId = 1L,
            conversationKey = "conv:HDFCBK",
            displayTitle = "HDFC Bank",
            relativeTimeLabel = "Yesterday",
            previewSnippet = "Acct XX4821 debited for INR 2,450.00 at Amazon",
            protocol = MessageProtocol.SMS,
            trashedAtEpochMillis = nowMs - RetentionPolicy.MILLIS_PER_DAY,
            purgeAfterEpochMillis = nowMs + 29L * RetentionPolicy.MILLIS_PER_DAY,
        ),
        TrashedItemSummary(
            messageId = 2L,
            conversationKey = "conv:AIRTEL",
            displayTitle = "Airtel Care",
            relativeTimeLabel = "4 days ago",
            previewSnippet = "Your monthly statement is ready",
            protocol = MessageProtocol.SMS,
            trashedAtEpochMillis = nowMs - 4L * RetentionPolicy.MILLIS_PER_DAY,
            purgeAfterEpochMillis = nowMs + 26L * RetentionPolicy.MILLIS_PER_DAY,
        ),
    )

    @Test
    fun recycleBinScreen_displaysTruthful30DayDisclosureAndActions_andCapturesScreenshot() {
        var permanentlyDeletedId: Long? = null
        var restoredId: Long? = null

        composeRule.setContent {
            PrivateSmsTheme {
                RecycleBinScreen(
                    state = RecycleBinUiState(
                        items = sampleTrashedItems(),
                        nowEpochMillis = nowMs,
                        isSmsRoleHeld = true,
                    ),
                    onBackClick = {},
                    onEmptyNowClick = {},
                    onDeleteAllPermanentlyClick = {},
                    onRestoreItemClick = { restoredId = it },
                    onDeletePermanentlyNowClick = { permanentlyDeletedId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Guardrail 1 & Requirement 3: Truthful disclosure banner + "Delete permanently now"
        composeRule.onNodeWithText("Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Empty now").assertIsDisplayed()
        composeRule.onNodeWithText(DualModeCustodyCopy.RECYCLE_BIN_RETENTION_DISCLOSURE).assertIsDisplayed()
        composeRule.onNodeWithText("Delete all permanently").assertIsDisplayed()
        composeRule.onNodeWithText("HDFC Bank · Yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("29 days left").assertIsDisplayed()
        composeRule.onNodeWithText("Airtel Care · 4 days ago").assertIsDisplayed()
        composeRule.onNodeWithText("26 days left").assertIsDisplayed()

        // Verify Guardrail 1 negative check: UI must never falsely claim items are hidden from READ_SMS apps
        assertFalse(
            DualModeCustodyCopy.RECYCLE_BIN_RETENTION_DISCLOSURE
                .contains("hidden from other apps", ignoreCase = true),
        )

        val recycleBinScreenshot = File("/tmp/recycle_bin_screen.png")
        saveAllRootViewsScreenshot(recycleBinScreenshot)
        assertTrue("Recycle Bin screenshot must be non-empty", recycleBinScreenshot.length() > 1024L)

        composeRule.onNodeWithTag("recycle_bin_restore_text_1").performClick()
        assertEquals(1L, restoredId)

        composeRule.onNodeWithTag("recycle_bin_delete_permanently_1").performClick()
        assertEquals(1L, permanentlyDeletedId)
    }

    @Test
    fun moveToPrivateVaultConfirmationSheet_matchesStitchMockup_andRequiresExplicitConfirmation() {
        var confirmed = false

        composeRule.setContent {
            PrivateSmsTheme {
                RecycleBinScreen(
                    state = RecycleBinUiState(
                        items = sampleTrashedItems(),
                        nowEpochMillis = nowMs,
                        isSmsRoleHeld = true,
                        pendingVaultCandidate = VaultCandidateSummary(
                            conversationKey = "conv:+919820012345",
                            displayTitle = "Dr. Mehta Clinic",
                            messageCount = 2,
                            mmsAttachmentCount = 1,
                            hasMms = true,
                        ),
                    ),
                    onBackClick = {},
                    onEmptyNowClick = {},
                    onDeleteAllPermanentlyClick = {},
                    onRestoreItemClick = {},
                    onDeletePermanentlyNowClick = {},
                    onConfirmMoveToVault = { confirmed = true },
                    onDismissMoveToVault = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Move to Private Vault?").assertIsDisplayed()
        composeRule.onNodeWithText("Dr. Mehta Clinic · 1 MMS attachment").assertIsDisplayed()
        composeRule.onNodeWithText(DualModeCustodyCopy.VAULT_BULLET_ENCRYPT).assertIsDisplayed()
        composeRule.onNodeWithText(DualModeCustodyCopy.VAULT_BULLET_REMOVE_PROVIDER).assertIsDisplayed()
        composeRule.onNodeWithText(DualModeCustodyCopy.VAULT_UNINSTALL_WARNING).assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Move to Vault").assertIsDisplayed()

        val sheetScreenshot = File("/tmp/move_to_private_vault_sheet.png")
        saveAllRootViewsScreenshot(sheetScreenshot)
        assertTrue("Move to Private Vault screenshot must be non-empty", sheetScreenshot.length() > 1024L)

        assertFalse(confirmed)
        composeRule.onNodeWithTag("vault_sheet_confirm_button").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun privateVaultScreen_enforcesFlagSecure_gatesOnPin_andCapturesUnlockedScreenshot() {
        var uiState by mutableStateOf(
            PrivateVaultUiState(
                isUnlocked = false,
                threads = listOf(
                    VaultThreadSummary(
                        conversationKey = "conv:+919820012345",
                        displayTitle = "Dr. Mehta Clinic",
                        previewSnippet = "Confidential diagnostic scan attached",
                        messageCount = 2,
                        mmsAttachmentCount = 1,
                        lastMessageAtEpochMillis = nowMs,
                    ),
                ),
                isSmsRoleHeld = true,
            ),
        )
        var unvaultedKey: String? = null

        composeRule.setContent {
            PrivateSmsTheme {
                PrivateVaultScreen(
                    state = uiState,
                    onBackClick = {},
                    onUnlockWithPin = { pin ->
                        if (pin == "2580") {
                            uiState = uiState.copy(isUnlocked = true, pinError = null)
                        }
                    },
                    onLockVaultClick = { uiState = uiState.copy(isUnlocked = false) },
                    onUnvaultConversationClick = { unvaultedKey = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Guardrail 4: Verify FLAG_SECURE is set on the host Activity window while PrivateVaultScreen is active
        val windowFlags = composeRule.activity.window.attributes.flags
        assertTrue(
            "PrivateVaultScreen must apply WindowManager.LayoutParams.FLAG_SECURE",
            (windowFlags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        // Unlock vault with PIN
        composeRule.onNodeWithText("Unlock Private Vault").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_pin_input").performTextInput("2580")
        composeRule.onNodeWithTag("private_vault_unlock_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Private Conversations").assertIsDisplayed()
        composeRule.onNodeWithText(DualModeCustodyCopy.PRIVATE_VAULT_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Dr. Mehta Clinic").assertIsDisplayed()
        composeRule.onNodeWithText("Restore to Inbox").assertIsDisplayed()

        val vaultScreenshot = File("/tmp/private_vault_screen.png")
        saveAllRootViewsScreenshot(vaultScreenshot)
        assertTrue("Private Vault screenshot must be non-empty", vaultScreenshot.length() > 1024L)

        composeRule.onNodeWithTag("unvault_button_conv:+919820012345").performClick()
        assertEquals("conv:+919820012345", unvaultedKey)
    }

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEachIndexed { index, view ->
            if (index > 0) {
                canvas.drawARGB(90, 0, 0, 0)
                val left = ((width - view.width) / 2f).coerceAtLeast(0f)
                val top = ((height - view.height) / 2f).coerceAtLeast(0f)
                canvas.save()
                canvas.translate(left, top)
                view.draw(canvas)
                canvas.restore()
            } else {
                view.draw(canvas)
            }
        }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> {
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
    }
}
