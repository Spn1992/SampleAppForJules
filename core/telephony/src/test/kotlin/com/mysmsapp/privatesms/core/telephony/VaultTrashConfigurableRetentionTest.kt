package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultTrashConfigurableRetentionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var retentionStore: RetentionPreferencesStore
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private var currentClockMillis: Long = 1_730_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        retentionStore = RetentionPreferencesStore(database.appMetadataDao())
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
                recycleBinRetentionMillisProvider = {
                    retentionStore.getPreferences().recycleBin.retentionMillis
                },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `TRASH_FROM_INBOX and TRASH_FROM_VAULT stamp custom purgeEligibleAtMillis from configured retention window`() =
        runTest {
            val inboxSmsId = provider.seedSms(address = "+919800001001", body = "Inbox message to trash")
            val vaultSmsId = provider.seedSms(address = "+919800001002", body = "Vault message to trash")
            reconciler.reconcileWithProvider()

            val inboxMetaId = dao.findByProviderMessage(MessageProtocol.SMS, inboxSmsId)!!.messageMetaId
            val vaultMetaId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId

            // Lock second message into Private Vault before trashing
            stateMachine.lockToVault(listOf(vaultMetaId))

            // Configure 7-day retention and trash inbox message (TRASH_FROM_INBOX)
            retentionStore.setRecycleBinRetention(RecycleBinRetentionWindow.DAYS_7)
            val inboxTrashTime = currentClockMillis
            stateMachine.moveToTrash(listOf(inboxMetaId))

            val trashedInbox = dao.getMessageMetaById(inboxMetaId)!!
            assertEquals(MessageStorageState.TRASH_OWNED, trashedInbox.storageState)
            assertEquals(
                inboxTrashTime + RecycleBinRetentionWindow.DAYS_7.retentionMillis,
                trashedInbox.purgeEligibleAtMillis,
            )

            // Switch to 60-day retention and trash vaulted message (TRASH_FROM_VAULT)
            currentClockMillis += 60_000L
            retentionStore.setRecycleBinRetention(RecycleBinRetentionWindow.DAYS_60)
            val vaultTrashTime = currentClockMillis
            stateMachine.moveToTrash(listOf(vaultMetaId))

            val trashedVault = dao.getMessageMetaById(vaultMetaId)!!
            assertEquals(MessageStorageState.TRASH_OWNED, trashedVault.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, trashedVault.originBeforeTrash)
            assertEquals(
                vaultTrashTime + RecycleBinRetentionWindow.DAYS_60.retentionMillis,
                trashedVault.purgeEligibleAtMillis,
            )
        }

    @Test
    fun `changing retention window only applies to newly trashed messages and preserves existing TRASH_OWNED rows`() =
        runTest {
            val oldSmsId = provider.seedSms(address = "+919800002001", body = "Older trashed message")
            val newSmsId = provider.seedSms(address = "+919800002002", body = "Newer trashed message")
            reconciler.reconcileWithProvider()

            val oldMetaId = dao.findByProviderMessage(MessageProtocol.SMS, oldSmsId)!!.messageMetaId
            val newMetaId = dao.findByProviderMessage(MessageProtocol.SMS, newSmsId)!!.messageMetaId

            // Trash first message under 90-day retention
            retentionStore.setRecycleBinRetention(RecycleBinRetentionWindow.DAYS_90)
            val firstTrashTime = currentClockMillis
            stateMachine.moveToTrash(listOf(oldMetaId))

            // Shorten retention window to 7 days and trash second message
            retentionStore.setRecycleBinRetention(RecycleBinRetentionWindow.DAYS_7)
            stateMachine.moveToTrash(listOf(newMetaId))

            // Advance 10 days: only the newly trashed 7-day message is eligible for purge
            currentClockMillis = firstTrashTime + (10L * 24L * 60L * 60L * 1_000L)
            val purgedCount = stateMachine.purgeExpiredTrash(nowMillis = currentClockMillis)

            assertEquals(1, purgedCount)
            assertNull(dao.getMessageMetaById(newMetaId))
            val preservedOld = dao.getMessageMetaById(oldMetaId)
            assertNotNull(preservedOld)
            assertEquals(
                firstTrashTime + RecycleBinRetentionWindow.DAYS_90.retentionMillis,
                preservedOld!!.purgeEligibleAtMillis,
            )
        }

    @Test
    fun `non-positive retention provider safely falls back to 30 days`() =
        runTest {
            val smsId = provider.seedSms(address = "+919800003001", body = "Fallback retention test")
            reconciler.reconcileWithProvider()
            val metaId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId

            val fallbackStateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    recycleBinRetentionMillisProvider = { 0L },
                )

            fallbackStateMachine.moveToTrash(listOf(metaId))
            val trashed = dao.getMessageMetaById(metaId)!!
            assertEquals(
                currentClockMillis + VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS,
                trashed.purgeEligibleAtMillis,
            )
        }
}
