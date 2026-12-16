package com.mysmsapp.privatesms.core.telephony.mms

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsVersion
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsProviderInboundGroupThreadDedupTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: RecordingMmsContentProvider
    private lateinit var threadsProvider: RecordingThreadsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mmsProvider = Robolectric.setupContentProvider(RecordingMmsContentProvider::class.java, "mms")
        threadsProvider = Robolectric.setupContentProvider(RecordingThreadsContentProvider::class.java, "mms-sms")
    }

    @Test
    fun `persistRetrievedMms strips local SIM number before thread resolution`() {
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getDefaultSmsSubscriptionId(): Int = 1

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Jio",
                            displayName = "Jio",
                            isDefaultSms = true,
                            phoneNumber = "+919820100001",
                        ),
                    )
            }
        val adapter =
            AndroidMmsProviderPersistenceAdapter(
                context = context,
                accessGuard = allowAllGuard(),
                activeSimProvider = simProvider,
            )

        val pdu =
            RetrieveConfPdu(
                transactionId = "tx-group-1",
                mmsVersion = MmsVersion.V1_2,
                dateEpochSeconds = 1_700_000_000L,
                from = MmsAddress("+919820111111"),
                to = listOf(MmsAddress("+919820100001"), MmsAddress("+919820222222")),
                cc = emptyList(),
                subject = null,
                contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED),
                parts =
                    listOf(
                        MmsPart(
                            contentType = "text/plain",
                            payload = "Dinner tonight?".toByteArray(Charsets.UTF_8),
                        ),
                    ),
            )

        val mmsId =
            adapter.persistRetrievedMms(
                pdu = pdu,
                subscriptionId = 1,
                receivedAt = EpochMillis(1_700_000_000_000L),
                supersededNotificationMmsId = null,
            )

        assertTrue(mmsId > 0L)
        assertEquals(listOf("+919820111111", "+919820222222"), threadsProvider.lastQueriedRecipients)
    }

    @Test
    fun `persistRetrievedMms degrades gracefully when local SIM number is unavailable`() {
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = false

                override fun getDefaultSmsSubscriptionId(): Int = 1

                override fun getActiveSims(): List<ActiveSimSlot> = emptyList()
            }
        val adapter =
            AndroidMmsProviderPersistenceAdapter(
                context = context,
                accessGuard = allowAllGuard(),
                activeSimProvider = simProvider,
            )

        val pdu =
            RetrieveConfPdu(
                transactionId = "tx-group-2",
                mmsVersion = MmsVersion.V1_2,
                dateEpochSeconds = 1_700_000_100L,
                from = MmsAddress("+919820111111"),
                to = listOf(MmsAddress("+919820222222")),
                cc = emptyList(),
                subject = null,
                contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED),
                parts =
                    listOf(
                        MmsPart(
                            contentType = "text/plain",
                            payload = "See you at 8".toByteArray(Charsets.UTF_8),
                        ),
                    ),
            )

        val mmsId =
            adapter.persistRetrievedMms(
                pdu = pdu,
                subscriptionId = 1,
                receivedAt = EpochMillis(1_700_000_100_000L),
                supersededNotificationMmsId = null,
            )

        assertTrue(mmsId > 0L)
        assertEquals(listOf("+919820111111", "+919820222222"), threadsProvider.lastQueriedRecipients)
    }

    private fun allowAllGuard(): TelephonyAccessGuard {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    class RecordingMmsContentProvider : ContentProvider() {
        private var nextId = 100L

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = Uri.withAppendedPath(uri, (nextId++).toString())

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun getType(uri: Uri): String? = null
    }

    class RecordingThreadsContentProvider : ContentProvider() {
        var lastQueriedRecipients: List<String> = emptyList()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            lastQueriedRecipients = uri.getQueryParameters("recipient")
            return MatrixCursor(arrayOf("_id")).apply {
                addRow(arrayOf(77L))
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}
