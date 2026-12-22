package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ComposeDefaultSmsRoleFailureTest {
    private class MutableSmsRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
    }

    @Test
    fun onDefaultSmsRoleRequestUnavailable_refreshesRoleStateAndSetsErrorStatus() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = MutableSmsRoleController(roleHeld = true)
        val sorter = mockk<BackgroundInboxSorter>(relaxed = true)
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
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

                        override fun cancelAllActiveNotifications() = Unit
                    },
                backgroundInboxSorter = sorter,
            )
        val viewModel =
            ComposeViewModel(
                savedStateHandle = SavedStateHandle(),
                smsRoleController = roleController,
                outboundSmsCustodyHandler = custody,
                mmsCarrierConfigResolver =
                    object : MmsCarrierConfigResolver {
                        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                            MmsCarrierConfig(subscriptionId = subscriptionId, groupMmsEnabled = false)
                    },
                ioDispatcher = Dispatchers.Unconfined,
            )

        assertTrue(viewModel.uiState.value.isSmsRoleHeld)

        roleController.roleHeld = false
        viewModel.onDefaultSmsRoleRequestUnavailable()

        val state = viewModel.uiState.value
        assertFalse(state.isSmsRoleHeld)
        assertTrue(state.isStatusError)
        assertEquals(
            ComposeUiText.Resource(R.string.compose_default_sms_role_unavailable),
            state.statusText,
        )
    }
}
