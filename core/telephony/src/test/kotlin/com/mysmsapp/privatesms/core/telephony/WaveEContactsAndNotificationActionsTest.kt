package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveEContactsAndNotificationActionsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempAttachmentDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        tempAttachmentDir = File(context.cacheDir, "wave_e_test_attachments_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempAttachmentDir.deleteRecursively()
    }

    private class FakeContactsResolver(
        var permissionGranted: Boolean,
        private val names: Map<String, String>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            if (!permissionGranted) return null
            val display = names[address] ?: return null
            return ContactSummary(
                displayName = display,
                phoneNumber = address,
            )
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private class StubProviderGateway(
        private val smsEnvelopes: Map<Long, SmsEnvelope> = emptyMap(),
    ) : TelephonyProviderGateway {
        val deletedSmsIds = mutableListOf<Long>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsEnvelopes[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsEnvelopes.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean {
            deletedSmsIds += providerSmsId
            return true
        }

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage =
            InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                providerUri = "content://sms/${envelope.originalProviderId}",
                threadId = envelope.originalThreadId,
            )

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage =
            InsertedProviderMessage(
                providerId = 1L,
                providerUri = "content://mms/1",
                threadId = 1L,
            )

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = "content://sms/$providerId"
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())
        var refreshCount = 0

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() {
            refreshCount++
        }

        override fun refreshInboxIfAuthorized() {
            refreshCount++
        }
    }

    private fun unlockedAuthManager(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    @Test
    @Suppress("LongMethod")
    fun `refreshContactDisplayTitlesIfNeeded updates only PROVIDER_BACKED rows and scrubs on permission revoke`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val providerId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "+15551112222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 100L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_000L,
                        isRead = true,
                        displayTitle = "+15551112222",
                        previewSummary = "Dinner at 7?",
                        createdAtMillis = 1_000L,
                        updatedAtMillis = 1_000L,
                    ),
                )
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = providerId,
                    senderAddress = "+15551112222",
                    displayTitle = "+15551112222",
                    searchableBody = "Dinner at 7?",
                ),
            )
            val vaultId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 11L,
                        address = "+15551112222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 101L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 2_000L,
                        isRead = true,
                        displayTitle = "+15551112222",
                        previewSummary = "Secret vault item",
                        createdAtMillis = 2_000L,
                        updatedAtMillis = 2_000L,
                    ),
                )
            val trashId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 12L,
                        address = "+15551112222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 102L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 3_000L,
                        isRead = true,
                        displayTitle = "+15551112222",
                        previewSummary = "Trashed item",
                        createdAtMillis = 3_000L,
                        updatedAtMillis = 3_000L,
                    ),
                )

            val gateway = StubProviderGateway()
            val crypto = TinkStreamingAttachmentCrypto(tempAttachmentDir, EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = gateway, attachmentCrypto = crypto)
            val fakeContacts =
                FakeContactsResolver(
                    permissionGranted = true,
                    names = mapOf("+15551112222" to "Aanya Sharma"),
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                    contactsResolver = fakeContacts,
                    isUserUnlocked = { true },
                )

            val updatedOnGrant = reconciler.refreshContactDisplayTitlesIfNeeded(force = true)
            assertEquals(1, updatedOnGrant)
            assertEquals("Aanya Sharma", dao.getMessageMetaById(providerId)?.displayTitle)
            assertEquals("+15551112222", dao.getMessageMetaById(vaultId)?.displayTitle)
            assertEquals("+15551112222", dao.getMessageMetaById(trashId)?.displayTitle)

            // FTS matches contact name only for PROVIDER_BACKED row
            val ftsMatches = dao.searchProviderBackedMessages("Aanya*")
            assertEquals(listOf(providerId), ftsMatches.map { it.messageMetaId })

            // Revoke permission -> scrubs back to raw address
            fakeContacts.permissionGranted = false
            val updatedOnRevoke = reconciler.refreshContactDisplayTitlesIfNeeded(force = true)
            assertEquals(1, updatedOnRevoke)
            assertEquals("+15551112222", dao.getMessageMetaById(providerId)?.displayTitle)
            assertTrue(dao.searchProviderBackedMessages("Aanya*").isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `ACTION_COPY_AND_DELETE_OTP copies OTP as sensitive and moves message to TRASH_OWNED`() =
        runTest {
            val dao = db.vaultTrashDao()
            val metaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 55L,
                        address = "AD-HDFCBK-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 909L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 5_000L,
                        isRead = false,
                        displayTitle = "AD-HDFCBK-S",
                        previewSummary = "Your OTP is 614829",
                        createdAtMillis = 5_000L,
                        updatedAtMillis = 5_000L,
                    ),
                )
            val gateway =
                StubProviderGateway(
                    smsEnvelopes =
                        mapOf(
                            909L to
                                SmsEnvelope(
                                    originalProviderId = 909L,
                                    originalThreadId = 55L,
                                    address = "AD-HDFCBK-S",
                                    body = "Your OTP is 614829",
                                    dateMillis = 5_000L,
                                    dateSentMillis = 5_000L,
                                    smsType = 1,
                                    read = false,
                                    seen = true,
                                    status = -1,
                                    subId = 1,
                                    serviceCenter = null,
                                    subject = null,
                                    locked = false,
                                ),
                        ),
                )
            val crypto = TinkStreamingAttachmentCrypto(tempAttachmentDir, EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = gateway, attachmentCrypto = crypto)
            val sorter = RecordingInboxSorter()
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(dao)),
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    vaultTrashDaoOverride = dao,
                    vaultTrashStateMachineOverride = stateMachine,
                    backgroundInboxSorterOverride = sorter,
                    userUnlockedOverride = { true },
                )

            val intent =
                Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "614829")
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, "content://sms/inbox/909")
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 55L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 1234)
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals(
                "614829",
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString(),
            )
            assertTrue(clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(metaId)?.storageState)
            assertTrue(sorter.refreshCount > 0)
        }

    @Test
    fun `ACTION_BLOCK_SENDER persists SENDER BlockRuleEntity`() =
        runTest {
            val dao = db.vaultTrashDao()
            val blockDao = db.blockRuleDao()
            val sorter = RecordingInboxSorter()
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(dao)),
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    blockRuleDaoOverride = blockDao,
                    backgroundInboxSorterOverride = sorter,
                    userUnlockedOverride = { true },
                )

            val intent =
                Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550009999")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 444)
                }
            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            val rules = blockDao.getRulesByType(BlockRuleType.SENDER.name)
            assertEquals(1, rules.size)
            assertEquals("+15550009999", rules.first().pattern)
            assertTrue(sorter.refreshCount > 0)
        }

    @Test
    fun `ACTION_BLOCK_SENDER mirrors numeric sender to system blocklist when sync is enabled and skips when disabled`() =
        runTest {
            val dao = db.vaultTrashDao()
            val blockDao = db.blockRuleDao()
            val metadataDao = db.appMetadataDao()
            val blockedInSystem = mutableListOf<String>()
            val fakeProvider =
                object : SystemBlockedNumbersProvider {
                    override fun isAvailable(): Boolean = true

                    override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

                    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult = SystemBlocklistReadResult.Success(emptyList())

                    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
                        blockedInSystem.add(number)
                        return SystemBlocklistWriteResult.Applied
                    }

                    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult = SystemBlocklistWriteResult.Applied
                }
            val syncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = fakeProvider,
                    appMetadataDao = metadataDao,
                    blockRuleDao = blockDao,
                )
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(dao)),
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    blockRuleDaoOverride = blockDao,
                    userUnlockedOverride = { true },
                    systemBlocklistSyncCoordinatorOverride = syncCoordinator,
                )

            // Sync disabled -> local rule persisted, Android system blocklist untouched
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550001111")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 445)
                },
            )
            receiver.lastAsyncJob?.join()
            assertTrue(blockedInSystem.isEmpty())

            // Sync enabled -> numeric sender mirrored, alphanumeric sender stays local only
            syncCoordinator.setSyncEnabled(true)
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550002222")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 446)
                },
            )
            receiver.lastAsyncJob?.join()
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "VM-PROMO-P")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 447)
                },
            )
            receiver.lastAsyncJob?.join()

            assertEquals(listOf("+15550002222"), blockedInSystem)
            assertEquals(3, blockDao.getRulesByType(BlockRuleType.SENDER.name).size)
        }
}
