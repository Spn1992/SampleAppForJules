package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeExtrasFollowupTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun isSupportedMimeType_stripsParametersAndRejectsEmptyOrUnsupported() {
        assertTrue(ComposeAttachmentValidator.isSupportedMimeType("text/vcard; charset=utf-8"))
        assertTrue(ComposeAttachmentValidator.isSupportedMimeType("text/x-vcard; charset=UTF-8"))
        assertTrue(ComposeAttachmentValidator.isSupportedMimeType("application/pdf; name=\"invoice.pdf\""))
        assertTrue(ComposeAttachmentValidator.isSupportedMimeType("IMAGE/JPEG; charset=binary"))
        assertFalse(ComposeAttachmentValidator.isSupportedMimeType("; charset=utf-8"))
        assertFalse(ComposeAttachmentValidator.isSupportedMimeType("application/zip; charset=utf-8"))

        val vcard =
            DraftMmsAttachment(
                uri = "content://shared/contact.vcf",
                contentType = "text/vcard; charset=utf-8",
                displayName = "contact.vcf",
                sizeBytes = 2_048L,
            )
        assertEquals(AttachmentValidationResult.Valid, ComposeAttachmentValidator.validate(vcard))
    }

    @Test
    fun applySignatureToBody_guardsAgainstDuplicateTrailingSignature() {
        val sig = "-- Sent via PrivateSMS"
        assertEquals("Hello\n$sig", SmsSignatureResolver.applySignatureToBody("Hello", sig))
        assertEquals("Hello\n$sig", SmsSignatureResolver.applySignatureToBody("Hello\n$sig", sig))
        assertEquals("Hello\n$sig\n", SmsSignatureResolver.applySignatureToBody("Hello\n$sig\n", sig))
        assertEquals(sig, SmsSignatureResolver.applySignatureToBody(sig, sig))
    }

    @Test
    fun loadScheduledMessageForEdit_disablesSignatureAndAvoidsDoubleAppendOnSend() =
        runBlocking {
            val sig = "-- Sent via PrivateSMS"
            db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
            db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, sig, 1_000L, 1_000L))
            val scheduledUuid = "sched-edit-1"
            db.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = scheduledUuid,
                    conversationId = 10L,
                    recipientAddress = "+919876543210",
                    recipientDisplayName = "+919876543210",
                    bodyText = "See you tomorrow\n$sig",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
                    exactAlarmGranted = true,
                    state = "SCHEDULED",
                    attemptCount = 0,
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val sentBodies = mutableListOf<String>()
            val viewModel =
                buildComposeViewModel(
                    savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduledUuid)),
                    simProvider = mutableSimProvider(initialSims = listOf(simSlot(1, "Personal", true))),
                    onSendSms = { _, _, body -> sentBodies += body },
                )

            assertFalse(viewModel.uiState.value.isSignatureEnabled)
            assertEquals("See you tomorrow\n$sig", viewModel.uiState.value.effectiveBodyWithSignature)

            viewModel.onSendClicked()
            assertEquals(listOf("See you tomorrow\n$sig"), sentBodies)
        }

    @Test
    fun refreshRoleState_reloadsPersistedPerSimSignaturesWithoutClobberingOverrides() =
        runBlocking {
            db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
            db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(1), "-- Personal SIM", 1_000L, 1_000L))
            db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM", 1_000L, 1_000L))

            var sims = emptyList<ActiveSimSlot>()
            val viewModel =
                buildComposeViewModel(
                    simProvider = mutableSimProvider(simsProvider = { sims }),
                )
            assertTrue(
                viewModel.uiState.value.perSimSignatures
                    .isEmpty(),
            )

            // In-session override for SIM 1 before SIMs are discovered
            viewModel.setPerSimSignature(1, "-- Custom SIM 1")

            // Discover SIM 1 and SIM 2 later via refreshRoleState()
            sims = listOf(simSlot(1, "Personal", true), simSlot(2, "Work", false))
            viewModel.refreshRoleState()

            val state = viewModel.uiState.value
            assertEquals("-- Custom SIM 1", state.perSimSignatures[1])
            assertEquals("-- Work SIM", state.perSimSignatures[2])

            // Explicit clear on SIM 2 must not be clobbered by subsequent refreshRoleState()
            viewModel.setPerSimSignature(2, "")
            viewModel.refreshRoleState()
            assertFalse(2 in viewModel.uiState.value.perSimSignatures)
        }

    @Test
    fun launchVoiceTyping_catchesActivityNotFoundExceptionCleanly() {
        val component = ComponentName("com.example.speech", "com.example.speech.RecognizerActivity")
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addActivityIfNotPresent(component)
        val filter =
            IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
        shadowPm.addIntentFilterForActivity(component, filter)

        var launchAttempted = false
        var unavailableCount = 0
        VoiceTypingSupport.launchVoiceTyping(
            context = context,
            prompt = "Speak your message",
            launchIntent = {
                launchAttempted = true
                throw ActivityNotFoundException("No recognizer")
            },
            onUnavailable = { unavailableCount += 1 },
        )
        assertTrue(launchAttempted)
        assertEquals(1, unavailableCount)
    }

    private fun simSlot(
        subId: Int,
        label: String,
        isDefault: Boolean,
    ): ActiveSimSlot =
        ActiveSimSlot(
            subscriptionId = subId,
            simSlotIndex = subId - 1,
            carrierName = label,
            displayName = label,
            isDefaultSms = isDefault,
        )

    private fun mutableSimProvider(
        initialSims: List<ActiveSimSlot> = emptyList(),
        simsProvider: () -> List<ActiveSimSlot> = { initialSims },
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = simsProvider().isNotEmpty()

            override fun getActiveSims(): List<ActiveSimSlot> = simsProvider()

            override fun getDefaultSmsSubscriptionId(): Int = simsProvider().firstOrNull()?.subscriptionId ?: -1
        }

    private fun buildComposeViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        simProvider: ActiveSimProvider,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
    ): ComposeViewModel {
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = onSendSms(subId, destinationAddress, body)

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val notifications =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() = Unit

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) = Unit
            }
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return ComposeViewModel(
            savedStateHandle = savedStateHandle,
            smsRoleController = roleController,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, gateway, notifications, sorter),
            activeSimProvider = simProvider,
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
