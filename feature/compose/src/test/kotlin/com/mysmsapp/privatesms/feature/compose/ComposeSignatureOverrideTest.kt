package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeSignatureOverrideTest {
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
    fun composeViewModel_resolvesThreadAndSenderSignatureOverridesForSingleRecipientAndResetsOnMultiple() =
        runBlocking {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.resolveThreadId("+919820100088") } returns 88L
            coEvery { threadRepo.resolveThreadId("56767") } returns null
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()

            val viewModel = buildComposeViewModel(threadRepository = threadRepo)
            viewModel.onBodyChanged("STOP")

            // Default with no recipient inherits per-SIM signature
            assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)

            // Single short-code recipient with Disabled override suppresses signature completely
            viewModel.onRecipientsChanged("56767")
            assertEquals(ConversationSignatureOverride.Disabled, viewModel.uiState.value.conversationSignatureOverride)
            assertNull(viewModel.uiState.value.activeSignature)
            assertFalse(viewModel.uiState.value.hasConfiguredSignature)
            assertEquals("STOP", viewModel.uiState.value.effectiveBodyWithSignature)

            // Single known recipient mapped to thread:88 resolves Custom override
            viewModel.onRecipientsChanged("+919820100088")
            assertEquals(
                ConversationSignatureOverride.Custom("-- VIP Client"),
                viewModel.uiState.value.conversationSignatureOverride,
            )
            assertEquals("-- VIP Client", viewModel.uiState.value.activeSignature)
            assertEquals("STOP\n-- VIP Client", viewModel.uiState.value.effectiveBodyWithSignature)

            // Multiple recipients resets override back to Inherit (uses per-SIM signature)
            viewModel.onRecipientsChanged("+919820100088, +919820100099")
            assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
            assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)
        }

    private suspend fun seedSignatureOverrides() {
        val dao = db.appMetadataDao()
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(1), "-- Work SIM", 1_000L, 1_000L))
        dao.upsert(
            AppMetadataEntity(
                SmsSignatureResolver.threadSignatureKey("sender:56767"),
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                1_000L,
                1_000L,
            ),
        )
        dao.upsert(
            AppMetadataEntity(
                SmsSignatureResolver.threadSignatureKey("thread:88"),
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Custom("-- VIP Client"))!!,
                1_000L,
                1_000L,
            ),
        )
    }

    private fun buildComposeViewModel(threadRepository: TelephonyThreadRepository): ComposeViewModel {
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Work", "Carrier", isDefaultSms = true))

                override fun getDefaultSmsSubscriptionId(): Int = 1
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
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true),
            activeSimProvider = simProvider,
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = threadRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
