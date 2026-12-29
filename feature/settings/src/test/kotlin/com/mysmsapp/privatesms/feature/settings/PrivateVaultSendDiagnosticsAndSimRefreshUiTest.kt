package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultSendDiagnosticsAndSimRefreshUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val inboundAlice =
        MessageMetaRecord(
            messageMetaId = 101L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = "Are we still meeting?",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    private val failedOutboundAlice =
        MessageMetaRecord(
            messageMetaId = 102L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_060_000L,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = "Secret follow-up",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = true,
        )

    @Test
    fun failedBubble_hydratesAndDisplaysLocalizedFailureReasonWithLiveRegionAnd48dpRetryTarget() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inactiveSimDetails = SmsSendFailureMapper.inactiveSimFailure()
        val expectedReasonText = inactiveSimDetails.resolveMessage(context)
        val transientMessages = mutableListOf<String>()
        val envelopes = listOf(createFailedEnvelope(subId = 2, errorCode = inactiveSimDetails.resultCode))

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, failedOutboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(envelopes) },
                    onLoadSendFailureDetails = { id -> if (id == 102L) inactiveSimDetails else null },
                    onRetryVaultReply = { id, _ ->
                        OutboundSmsResult.Failed(
                            failedUris = listOf(Uri.parse("privatevault://sms/$id")),
                            reason = "Selected SIM is inactive",
                            failureDetails = inactiveSimDetails,
                        )
                    },
                    onShowTransientMessage = { transientMessages += it },
                    snackbarHostState = SnackbarHostState(),
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_msg_failure_reason_102")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText(expectedReasonText).assertIsDisplayed()

        composeRule
            .onNodeWithTag("vault_retry_btn_102")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(expectedReasonText), transientMessages)
    }

    @Test
    fun sendAndRetryExceptions_preserveDraftResetBusyIndicatorsAndShowLocalizedFallbackMessages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val transientMessages = mutableListOf<String>()
        var sendAttempt = 0
        val genericMsg =
            SmsSendFailureDetails(reason = SmsSendFailureReason.GENERIC_FAILURE, resultCode = 1)
                .resolveMessage(context)
        val failedEnvelope = createFailedEnvelope(subId = 1, errorCode = 1)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, failedOutboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(listOf(failedEnvelope)) },
                    onSendVaultReply = { _, _, _ ->
                        sendAttempt++
                        when (sendAttempt) {
                            1 -> throw IOException("SQLCipher write failure")
                            2 -> OutboundSmsResult.Failed(emptyList(), reason = "Custom storage reason", failureDetails = null)
                            else -> OutboundSmsResult.Failed(emptyList(), reason = "", failureDetails = null)
                        }
                    },
                    onRetryVaultReply = { _, _ -> throw IOException("SQLCipher retry failure") },
                    onShowTransientMessage = { transientMessages += it },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Keep this draft safe")
        composeRule.waitForIdle()

        repeat(3) {
            composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Keep this draft safe").assertIsDisplayed()
            composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled()
        }

        composeRule.onNodeWithTag("vault_retry_btn_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_retry_btn_102").assertIsEnabled()

        val defaultFailedMsg = context.getString(R.string.private_vault_reply_send_failed)
        assertEquals(
            listOf(genericMsg, "Custom storage reason", defaultFailedMsg, genericMsg),
            transientMessages,
        )
    }

    @Test
    fun failedWithUris_clearsDraftForSmsReply_preservesDraftForRetry_andRefreshesFailureDetails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inactiveSimDetails = SmsSendFailureMapper.inactiveSimFailure()
        val expectedReasonText = inactiveSimDetails.resolveMessage(context)
        val transientMessages = mutableListOf<String>()
        var failureDetailsLoads = 0
        val failedEnvelope = createFailedEnvelope(subId = 2, errorCode = inactiveSimDetails.resultCode)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, failedOutboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(listOf(failedEnvelope)) },
                    onLoadSendFailureDetails = { id ->
                        if (id == 102L) inactiveSimDetails.also { failureDetailsLoads += 1 } else null
                    },
                    onSendVaultReply = { _, _, _ ->
                        OutboundSmsResult.Failed(listOf(Uri.parse("privatevault://sms/502")), "Persisted failed SMS", inactiveSimDetails)
                    },
                    onRetryVaultReply = { id, _ ->
                        OutboundSmsResult.Failed(listOf(Uri.parse("privatevault://sms/$id")), "Persisted failed retry", inactiveSimDetails)
                    },
                    onShowTransientMessage = { transientMessages += it },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()
        val initialLoads = failureDetailsLoads
        assertTrue(initialLoads >= 1)

        // Retry with non-empty failedUris preserves active draft while refreshing diagnostics
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Draft kept during retry")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_retry_btn_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Draft kept during retry").assertIsDisplayed()
        assertEquals(initialLoads + 1, failureDetailsLoads)

        // SMS reply with non-empty failedUris clears draft and refreshes diagnostics
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Draft kept during retry").assertDoesNotExist()
        assertEquals(initialLoads + 2, failureDetailsLoads)
        assertEquals(listOf(expectedReasonText, expectedReasonText), transientMessages)
    }

    @Test
    fun onResume_refreshesActiveSimsAndDefaultSmsSubId_andReconcilesSelectedSimWhenInactive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempDir = File(context.cacheDir, "vault_sim_refresh_${System.nanoTime()}").apply { mkdirs() }
        try {
            val dao = db.vaultTrashDao()
            runBlocking { dao.insertMessageMeta(createVaultMetaEntity(id = 301L)) }
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = UiTestTelephonyProvider(),
                    attachmentCrypto = TinkStreamingAttachmentCrypto(tempDir, EphemeralAesGcmKeyWrapper()),
                )
            val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply { unlockVaultWithBiometricSuccess() }
            val mutableSimProvider =
                MutableActiveSimProvider(
                    sims = listOf(simSlot(1, 0, "Alpha", "SIM 1", true), simSlot(2, 1, "Beta", "SIM 2", false)),
                    defaultSubId = 1,
                )
            val testLifecycleOwner = TestLifecycleOwner()
            setVaultRouteContent(
                stateMachine = stateMachine,
                dao = dao,
                authSession = authSession,
                activeSimProvider = mutableSimProvider,
                lifecycleOwner = testLifecycleOwner,
            )

            openVaultThreadFromHub(itemTag = "vault_item_301")
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag("vault_sim_chip_2").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("vault_sim_chip_1").assertIsDisplayed().assertIsSelected()
            composeRule.onNodeWithTag("vault_sim_chip_2").assertIsDisplayed()

            mutableSimProvider.sims = listOf(simSlot(1, 0, "Alpha", "SIM 1", false), simSlot(3, 1, "Gamma", "SIM 3", true))
            mutableSimProvider.defaultSubId = 3
            composeRule.runOnIdle {
                testLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                testLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("vault_sim_chip_2").fetchSemanticsNodes().isEmpty() &&
                    composeRule.onAllNodesWithTag("vault_sim_chip_3").fetchSemanticsNodes().isNotEmpty()
            }

            assertTrue(composeRule.onAllNodesWithTag("vault_sim_chip_2").fetchSemanticsNodes().isEmpty())
            composeRule.onNodeWithTag("vault_sim_chip_3").assertIsDisplayed()
        } finally {
            db.close()
            tempDir.deleteRecursively()
        }
    }

    private fun setVaultRouteContent(
        stateMachine: VaultTrashStateMachine,
        dao: VaultTrashDao,
        authSession: VaultAuthSessionManager,
        activeSimProvider: ActiveSimProvider,
        lifecycleOwner: LifecycleOwner,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MySmsTheme {
                    Box(modifier = Modifier.size(width = 411.dp, height = 891.dp)) {
                        VaultAndRecycleBinStatefulRoute(
                            stateMachine = stateMachine,
                            dao = dao,
                            authSessionManager = authSession,
                            roleController = DefaultSmsRoleController(context),
                            biometricAuthenticator = FakeVaultBiometricAuthenticator(),
                            onNavigateUpFromHub = {},
                            onLaunchSystemDefaultSmsPicker = { true },
                            onRequestEncryptedSafBackup = {},
                            activeSimProvider = activeSimProvider,
                        )
                    }
                }
            }
        }
    }

    private fun openVaultThreadFromHub(itemTag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("manage_vault_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(itemTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(itemTag).performClick()
    }

    private fun createFailedEnvelope(
        subId: Int,
        errorCode: Int,
    ): ArchivedSmsEnvelopeEntity =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = 102L,
            originalProviderId = 0L,
            originalThreadId = 10L,
            address = "+15551112222",
            body = "Secret follow-up",
            dateMillis = 1_750_000_060_000L,
            dateSentMillis = 0L,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            read = true,
            seen = true,
            status = Telephony.Sms.STATUS_NONE,
            subject = null,
            serviceCenter = null,
            protocolId = null,
            replyPathPresent = false,
            locked = false,
            subId = subId,
            errorCode = errorCode,
            creator = null,
            person = null,
        )

    private fun createVaultMetaEntity(id: Long): MessageMetaEntity =
        MessageMetaEntity(
            messageMetaId = id,
            threadId = 30L,
            address = "+15557778888",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Dana Secure",
            previewSummary = "Ping from vault",
            createdAtMillis = 1_750_000_000_000L,
            updatedAtMillis = 1_750_000_000_000L,
            isOutbound = false,
        )

    private fun simSlot(
        subId: Int,
        slotIndex: Int,
        carrier: String,
        displayName: String,
        isDefault: Boolean,
    ): ActiveSimSlot =
        ActiveSimSlot(
            subscriptionId = subId,
            simSlotIndex = slotIndex,
            carrierName = carrier,
            displayName = displayName,
            isDefaultSms = isDefault,
        )

    @Test
    fun selectedSimSubId_updatesToActiveDefaultSimWhenPreviouslySelectedSimBecomesInactive() {
        val sentSubIds = mutableListOf<Int>()
        var activeSims by mutableStateOf(
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Alpha", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Beta", displayName = "SIM 2", isDefaultSms = false),
            ),
        )
        var defaultSubId by mutableIntStateOf(1)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    activeSims = activeSims,
                    defaultSmsSubId = defaultSubId,
                    onSendVaultReply = { _, _, subId ->
                        sentSubIds += subId
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/501")), resolvedSubId = subId)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_101").performClick()
        composeRule.waitForIdle()

        // User explicitly selects SIM 2
        composeRule.onNodeWithTag("vault_sim_chip_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_sim_chip_2").assertIsSelected()

        // SIM 2 becomes inactive; SIM 3 becomes the new default SIM
        activeSims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Alpha", displayName = "SIM 1", isDefaultSms = false),
                ActiveSimSlot(subscriptionId = 3, simSlotIndex = 1, carrierName = "Gamma", displayName = "SIM 3", isDefaultSms = true),
            )
        defaultSubId = 3
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_sim_chip_3").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Send on refreshed SIM")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(3), sentSubIds)
    }

    private class MutableActiveSimProvider(
        var sims: List<ActiveSimSlot>,
        var defaultSubId: Int,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> = sims

        override fun getDefaultSmsSubscriptionId(): Int = defaultSubId
    }

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)

        init {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }
}
