package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1051ComposeRecentsVaultIsolationTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun recentContacts_excludePreRegisteredVaultContactsWhileKeepingPublicContacts() =
        runTest {
            val now = 1_767_300_000_000L
            val preRegStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550104444", displayName = "PreReg Hidden", nowMillis = now)

            seedInboxThreads(now)

            val vm = createViewModel()
            val recentAddresses =
                vm.uiState.value.recentContacts
                    .map { it.phoneNumber }
            assertEquals(listOf("+1 (555) 010-5555"), recentAddresses)
        }

    @Test
    fun recentContacts_failClosedWhenPreRegisteredVaultJsonIsCorrupted() =
        runTest {
            val now = 1_767_300_100_000L
            seedInboxThreads(now)
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val vm = createViewModel()
            assertTrue(
                "Compose recent contacts must fail closed on corrupted pre-registered Vault JSON",
                vm.uiState.value.recentContacts
                    .isEmpty(),
            )
        }

    private suspend fun seedInboxThreads(now: Long) {
        db.inboxThreadSummaryDao().upsertAll(
            listOf(
                InboxThreadSummaryEntity(
                    threadKey = "thread:401",
                    threadId = 401L,
                    latestMessageRowId = 4010L,
                    latestMessageIsMms = false,
                    senderAddress = "+1 (555) 010-4444",
                    snippet = "Secret chat",
                    timestampEpochMs = now,
                    latestMessageIsRead = true,
                    subId = 1,
                    mmsDownloadState = "",
                    unreadCount = 0,
                    isOtp = false,
                    hasAutoPayNotice = false,
                    category = "PERSONAL",
                    updatedAtEpochMs = now,
                ),
                InboxThreadSummaryEntity(
                    threadKey = "thread:402",
                    threadId = 402L,
                    latestMessageRowId = 4020L,
                    latestMessageIsMms = false,
                    senderAddress = "+1 (555) 010-5555",
                    snippet = "Public chat",
                    timestampEpochMs = now - 1_000L,
                    latestMessageIsRead = true,
                    subId = 1,
                    mmsDownloadState = "",
                    unreadCount = 0,
                    isOtp = false,
                    hasAutoPayNotice = false,
                    category = "PERSONAL",
                    updatedAtEpochMs = now - 1_000L,
                ),
            ),
        )
    }

    private fun createViewModel(): ComposeViewModel {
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
        val transport =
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
            }
        val noOpNotifications =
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
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val contactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary =
                    ContactSummary(
                        displayName = "Contact $address",
                        phoneNumber = address,
                    )

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transport,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            appMetadataDao = db.appMetadataDao(),
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            vaultMembershipResolver =
                VaultMembershipResolver(
                    vaultTrashDao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                ),
        )
    }
}
