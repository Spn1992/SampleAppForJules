package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class PrivateVaultUnvaultConfirmAndTrashUndoTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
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
            .around(databaseRule)
            .around(composeRule)

    @Test
    @Suppress("LongMethod")
    fun threadUnvault_requiresConfirmationDialog_cancelsSafely_andExecutesOnConfirm() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("+919811100101", "Confidential update 1")
        val sms2 = provider.seedSms("+919811100101", "Confidential update 2")
        val sharedThreadId = provider.smsRows[sms1]!!.originalThreadId
        provider.smsRows[sms2] = provider.smsRows[sms2]!!.copy(originalThreadId = sharedThreadId)
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("unvault_confirm_route"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val latestId =
            runBlocking {
                reconciler.reconcileWithProvider()
                val v1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val v2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.lockToVault(listOf(v1, v2))
                maxOf(v1, v2)
            }

        assertEquals(0, provider.smsRows.size)

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("unvault_btn_$latestId").fetchSemanticsNodes().isNotEmpty()
        }

        // Tapping unvault opens the cleartext confirmation dialog and does NOT unvault yet.
        composeRule.onNodeWithTag("unvault_btn_$latestId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()
        composeRule
            .onNode(
                hasText("+919811100101", substring = true) and
                    hasAnyAncestor(hasTestTag("private_vault_cleartext_unvault_dialog")),
            ).assertIsDisplayed()
        composeRule
            .onNode(
                hasText("2 messages", substring = true) and
                    hasAnyAncestor(hasTestTag("private_vault_cleartext_unvault_dialog")),
            ).assertIsDisplayed()
        composeRule
            .onNode(
                hasText("unencrypted", substring = true) and
                    hasAnyAncestor(hasTestTag("private_vault_cleartext_unvault_dialog")),
            ).assertIsDisplayed()
        assertEquals(0, provider.smsRows.size)
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })

        // Dismissing leaves all messages in VAULT_OWNED and TelephonyProvider empty.
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dismiss_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertDoesNotExist()
        assertEquals(0, provider.smsRows.size)
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })

        // Re-open and confirm -> unvaults all thread messages and shows restored feedback.
        composeRule.onNodeWithTag("unvault_btn_$latestId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Restored 2 messages to Inbox.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(2, provider.smsRows.size)
        assertEquals(0, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultScreen_lockClearsPendingUnvaultDialog_andReaderUnvaultRequiresConfirmation() {
        var unlocked by mutableStateOf(true)
        val unvaultedSingle = mutableListOf<Long>()
        val msg =
            MessageMetaRecord(
                messageMetaId = 501L,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                threadId = 50L,
                address = "+15550001111",
                displayTitle = "Legal Counsel",
                timestampMillis = 1_750_000_000_000L,
                isRead = true,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                previewSummary = "NDA draft",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    vaultMessages = listOf(msg),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = { unvaultedSingle.add(it) },
                    onMoveVaultMessageToTrash = {},
                    onLoadReaderContent = { item ->
                        VaultArchivedMessageContent(
                            meta = item,
                            senderAddress = item.address,
                            bodyText = item.previewSummary,
                            subject = null,
                            timestampMillis = item.timestampMillis,
                            attachments = emptyList(),
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Open dialog from thread row, then lock -> pending confirmation is cleared and never reappears on unlock.
        composeRule.onNodeWithTag("unvault_btn_501").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()

        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertDoesNotExist()
        assertTrue(unvaultedSingle.isEmpty())

        unlocked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertDoesNotExist()

        // Reader sheet unvault also gates behind confirmation dialog.
        composeRule.onNodeWithTag("vault_item_501").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_msg_details_btn_501").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_unvault_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()
        assertTrue(unvaultedSingle.isEmpty())

        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(501L), unvaultedSingle)
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun trashVaultThread_showsUndoSnackbar_andUndoRestoresToVaultWithoutProviderWrites() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("+919822200101", "Private thread msg 1")
        val sms2 = provider.seedSms("+919822200101", "Private thread msg 2")
        val sharedThreadId = provider.smsRows[sms1]!!.originalThreadId
        provider.smsRows[sms2] = provider.smsRows[sms2]!!.copy(originalThreadId = sharedThreadId)
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("trash_undo_unlocked"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val latestId =
            runBlocking {
                reconciler.reconcileWithProvider()
                val v1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val v2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.lockToVault(listOf(v1, v2))
                maxOf(v1, v2)
            }

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("trash_vault_btn_$latestId").fetchSemanticsNodes().isNotEmpty()
        }

        // Trash the 2-message thread -> moves to TRASH_OWNED and shows Undo snackbar.
        composeRule.onNodeWithTag("trash_vault_btn_$latestId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Moved 2 messages to Recycle Bin.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size })
        assertEquals(0, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })
        assertEquals(0, provider.smsRows.size)

        // Tap Undo while unlocked -> restores all moved messages back to VAULT_OWNED with zero provider writes.
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Restored 2 messages to Private Vault.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })
        assertEquals(0, runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size })
        assertEquals(0, provider.smsRows.size)
    }

    @Test
    fun trashVaultMessage_undoIsIgnoredWhenVaultAutoLocks() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("+919833300101", "Single secret note")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("trash_undo_locked"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val messageId =
            runBlocking {
                reconciler.reconcileWithProvider()
                val id = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                stateMachine.lockToVault(listOf(id))
                id
            }

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("trash_vault_btn_$messageId").fetchSemanticsNodes().isNotEmpty()
        }

        // Move single message to Recycle Bin -> Undo snackbar appears.
        composeRule.onNodeWithTag("trash_vault_btn_$messageId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Moved private message to encrypted Recycle Bin.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        // Auto-lock the vault before tapping Undo -> Undo must be ignored.
        authSession.lockVaultSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(1, runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size })
        assertEquals(0, runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size })
        assertEquals(0, provider.smsRows.size)
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Message restored to Private Vault.")
                .fetchSemanticsNodes()
                .size,
        )
    }

    private fun setRouteContent(
        stateMachine: VaultTrashStateMachine,
        dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
