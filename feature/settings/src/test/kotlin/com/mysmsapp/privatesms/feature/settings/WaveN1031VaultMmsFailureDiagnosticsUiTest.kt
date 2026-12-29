package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.mysmsapp.privatesms.core.telephony.R as TelephonyR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1031VaultMmsFailureDiagnosticsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun mmsMeta(
        id: Long,
        timestampMillis: Long,
        preview: String = "Photo",
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 20L,
            address = "+15551112222",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = preview,
            attachmentCount = 1,
            mmsPhotoCount = 1,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = true,
        )

    private fun failedMmsPdu(
        id: Long,
        responseStatus: Int? = null,
    ): ArchivedMmsPduEntity =
        ArchivedMmsPduEntity(
            messageMetaId = id,
            originalPduId = 0L,
            originalThreadId = 20L,
            msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
            dateSeconds = 1_750_000_000L,
            dateSentSeconds = 1_750_000_000L,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = null,
            subjectCharset = null,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = "personal",
            pduMessageType = 128,
            mmsVersion = 18,
            messageSize = 128L,
            priority = 129,
            readReport = 129,
            reportAllowed = null,
            responseStatus = responseStatus,
            status = null,
            transactionId = "tx-ui-$id",
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = 129,
            locked = false,
            subId = 1,
            textOnly = false,
            creator = "com.mysmsapp.privatesms",
        )

    @Test
    fun failedVaultMms_fromTrackerStore_rendersLocalizedReasonWithPoliteLiveRegionAndHonorsCanRetry() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val errorsById =
            mapOf(
                201L to MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED),
                202L to MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT),
                203L to MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_IO_ERROR),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages =
                        listOf(
                            mmsMeta(201L, 1_750_000_000_000L, "Retryable MMS"),
                            mmsMeta(202L, 1_750_000_060_000L, "Oversized MMS"),
                            mmsMeta(203L, 1_750_000_120_000L, "Interrupted MMS"),
                        ),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(emptyList()) },
                    onObserveThreadMmsPdus = { flowOf(listOf(failedMmsPdu(201L), failedMmsPdu(202L), failedMmsPdu(203L))) },
                    onLoadMmsSendFailureDetails = { id -> errorsById[id] },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_203").performClick()
        composeRule.waitForIdle()

        assertPoliteFailureReason(201L, context.getString(TelephonyR.string.mms_error_mobile_data_disabled_message))
        composeRule
            .onNodeWithTag("vault_retry_btn_201")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        assertPoliteFailureReason(202L, context.getString(TelephonyR.string.mms_error_payload_too_large_message))
        composeRule.onNodeWithTag("vault_retry_btn_202").assertDoesNotExist()

        assertPoliteFailureReason(203L, context.getString(TelephonyR.string.mms_error_transient_retry_message))
        composeRule.onNodeWithTag("vault_retry_btn_203").assertIsDisplayed()
    }

    @Test
    fun failedVaultMms_withoutTrackerEntry_fallsBackToResponseStatusAndLegacyGenericMessage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inactiveSimSms = SmsSendFailureMapper.inactiveSimFailure()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages =
                        listOf(
                            mmsMeta(301L, 1_750_000_000_000L, "Carrier rejected MMS"),
                            mmsMeta(302L, 1_750_000_060_000L, "Transient carrier MMS"),
                            mmsMeta(303L, 1_750_000_120_000L, "Legacy failed MMS"),
                            smsMeta(304L, 1_750_000_180_000L, "Failed SMS"),
                        ),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(listOf(failedSmsEnvelope(304L, inactiveSimSms.resultCode))) },
                    onObserveThreadMmsPdus = {
                        flowOf(
                            listOf(
                                failedMmsPdu(301L, responseStatus = MmsResponseStatus.ERR_PERMANENT_CONTENT_NOT_ACCEPTED.wireOctet),
                                failedMmsPdu(302L, responseStatus = MmsResponseStatus.ERR_TRANSIENT_NETWORK_PROBLEM.wireOctet),
                                failedMmsPdu(303L, responseStatus = null),
                            ),
                        )
                    },
                    onLoadSendFailureDetails = { id -> if (id == 304L) inactiveSimSms else null },
                    onLoadMmsSendFailureDetails = { null },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_304").performClick()
        composeRule.waitForIdle()

        assertPoliteFailureReason(301L, context.getString(TelephonyR.string.mms_error_send_rejected_message))
        composeRule.onNodeWithTag("vault_retry_btn_301").assertDoesNotExist()

        assertPoliteFailureReason(302L, context.getString(TelephonyR.string.mms_error_send_transient_message))
        composeRule.onNodeWithTag("vault_retry_btn_302").assertIsDisplayed()

        assertPoliteFailureReason(303L, context.getString(TelephonyR.string.mms_error_unspecified_message))
        composeRule.onNodeWithTag("vault_retry_btn_303").assertIsDisplayed()

        assertPoliteFailureReason(304L, inactiveSimSms.resolveMessage(context))
        composeRule.onNodeWithTag("vault_retry_btn_304").assertIsDisplayed()
    }

    private fun assertPoliteFailureReason(
        messageMetaId: Long,
        expectedText: String,
    ) {
        composeRule
            .onNodeWithTag("vault_msg_failure_reason_$messageMetaId")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText(expectedText).assertIsDisplayed()
    }

    private fun smsMeta(
        id: Long,
        timestampMillis: Long,
        preview: String,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 20L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = preview,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = true,
        )

    private fun failedSmsEnvelope(
        id: Long,
        errorCode: Int,
    ): ArchivedSmsEnvelopeEntity =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = id,
            originalProviderId = 0L,
            originalThreadId = 10L,
            address = "+15551112222",
            body = "Failed SMS",
            dateMillis = 1_750_000_180_000L,
            dateSentMillis = 1_750_000_180_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            read = true,
            seen = true,
            status = Telephony.Sms.STATUS_FAILED,
            subject = null,
            serviceCenter = null,
            protocolId = null,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = errorCode,
            creator = null,
            person = null,
        )
}
