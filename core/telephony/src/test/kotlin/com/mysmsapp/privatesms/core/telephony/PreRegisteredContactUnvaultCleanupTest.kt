package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreRegisteredContactUnvaultCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var preRegisteredStore: VaultPreRegisteredContactsStore
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private var clockMillis: Long = 1_735_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        preRegisteredStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_files"),
                EphemeralAesGcmKeyWrapper(),
            )
        stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
                preRegisteredContactsStore = preRegisteredStore,
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { clockMillis },
                preRegisteredVaultContactsStore = preRegisteredStore,
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun fullThreadUnvault_removesPreRegisteredRuleAndKeepsFutureRepliesInPublicInbox() =
        runTest {
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+91 98765-43210",
                        displayName = "Private Contact",
                        nowMillis = clockMillis,
                    ).isSuccess,
            )

            provider.seedSms(address = "09876543210", body = "First secret message")
            provider.seedSms(address = "+919876543210", body = "Second secret message")
            val initialReport = reconciler.reconcileWithProvider()
            assertEquals(2, initialReport.autoVaultedIncomingMessages)

            val vaultedIds = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.messageMetaId }
            assertEquals(2, vaultedIds.size)

            clockMillis += 5_000L
            stateMachine.unvaultToInbox(vaultedIds)

            assertFalse("+919876543210" in preRegisteredStore.getNormalizedAddressesStrict())
            assertTrue(dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())

            val futureReplyId = provider.seedSms(address = "+919876543210", body = "Future reply stays public")
            val followUpReport = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$futureReplyId")
            assertEquals(0, followUpReport.autoVaultedIncomingMessages)
            assertNotNull(provider.readSmsEnvelope(futureReplyId))
        }

    @Test
    fun partialThreadUnvault_keepsPreRegisteredRuleActiveWhileVaultedMessagesRemain() =
        runTest {
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+91 98765-43210",
                        displayName = "Private Contact",
                        nowMillis = clockMillis,
                    ).isSuccess,
            )

            provider.seedSms(address = "+919876543210", body = "Message 1")
            provider.seedSms(address = "+919876543210", body = "Message 2")
            reconciler.reconcileWithProvider()

            val vaultedIds = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.messageMetaId }
            assertEquals(2, vaultedIds.size)

            clockMillis += 1_000L
            stateMachine.unvaultToInbox(listOf(vaultedIds.first()))

            assertTrue("+919876543210" in preRegisteredStore.getNormalizedAddressesStrict())
            assertEquals(1, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)

            clockMillis += 1_000L
            stateMachine.unvaultToInbox(listOf(vaultedIds.last()))

            assertFalse("+919876543210" in preRegisteredStore.getNormalizedAddressesStrict())
            assertTrue(dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
        }

    @Test
    fun fullUnvaultOfOneContact_doesNotRemovePreRegisteredRuleOfAnotherContact() =
        runTest {
            assertTrue(preRegisteredStore.registerContact("+919876543210", "Alice", clockMillis).isSuccess)
            assertTrue(preRegisteredStore.registerContact("+919000011111", "Bob", clockMillis).isSuccess)

            provider.seedSms(address = "+919876543210", body = "Alice secret")
            reconciler.reconcileWithProvider()

            val aliceVaultedIds = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.messageMetaId }
            assertEquals(1, aliceVaultedIds.size)

            stateMachine.unvaultToInbox(aliceVaultedIds)

            val remaining = preRegisteredStore.getNormalizedAddressesStrict()
            assertFalse("+919876543210" in remaining)
            assertTrue("+919000011111" in remaining)
        }

    @Test
    fun restoreHiddenThreadsForOffboarding_removesPreRegisteredRuleBeforeSyncHookAndPreventsRevaulting() =
        runTest {
            val addressesSeenBySyncHook = mutableListOf<Set<String>>()
            val (hookedStateMachine, hookedReconciler) =
                createHookedHarness("vault_files_offboard", addressesSeenBySyncHook)

            assertTrue(preRegisteredStore.registerContact("+91 98765-43210", "Offboard Contact", clockMillis).isSuccess)
            assertTrue(preRegisteredStore.registerContact("+91 90000-11111", "Other Contact", clockMillis).isSuccess)
            provider.seedSms(address = "+919876543210", body = "Offboard secret")
            assertEquals(1, hookedReconciler.reconcileWithProvider().autoVaultedIncomingMessages)

            val vaultedMeta = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).single()
            clockMillis += 5_000L
            val outcome =
                hookedStateMachine.restoreHiddenThreadsForOffboarding(
                    setOf(HiddenThreadSelectionKey(vaultedMeta.threadId, MessageStorageState.VAULT_OWNED)),
                )
            assertEquals(1, outcome.restoredMessageCount)
            assertEquals(1, addressesSeenBySyncHook.size)
            assertFalse("+919876543210" in addressesSeenBySyncHook.single())
            assertTrue("+919000011111" in preRegisteredStore.getNormalizedAddressesStrict())

            val restoredMeta = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).single()
            val restoredProviderId = requireNotNull(restoredMeta.providerMessageId)
            val singleRowReport = hookedReconciler.reconcileWithProvider(triggeredUri = "content://sms/$restoredProviderId")
            val collectionReport = hookedReconciler.reconcileWithProvider()
            assertEquals(0, singleRowReport.autoVaultedIncomingMessages)
            assertEquals(0, collectionReport.autoVaultedIncomingMessages)
            assertTrue(dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
            assertNotNull(provider.readSmsEnvelope(restoredProviderId))
        }

    @Test
    fun unvaultToInbox_removesPreRegisteredRuleBeforeSyncHookAndSurvivesSingleRowAndCollectionSync() =
        runTest {
            val addressesSeenBySyncHook = mutableListOf<Set<String>>()
            val (hookedStateMachine, hookedReconciler) =
                createHookedHarness("vault_files_unvault", addressesSeenBySyncHook)

            assertTrue(preRegisteredStore.registerContact("+91 98765-43210", "Direct Vault Contact", clockMillis).isSuccess)
            provider.seedSms(address = "+919876543210", body = "Direct vault secret")
            assertEquals(1, hookedReconciler.reconcileWithProvider().autoVaultedIncomingMessages)

            val vaultedMeta = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).single()
            clockMillis += 5_000L
            hookedStateMachine.unvaultToInbox(listOf(vaultedMeta.messageMetaId))

            assertEquals(1, addressesSeenBySyncHook.size)
            assertFalse("+919876543210" in addressesSeenBySyncHook.single())

            val restoredMeta = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).single()
            val restoredProviderId = requireNotNull(restoredMeta.providerMessageId)
            assertEquals(
                0,
                hookedReconciler.reconcileWithProvider(triggeredUri = "content://sms/$restoredProviderId").autoVaultedIncomingMessages,
            )
            assertEquals(0, hookedReconciler.reconcileWithProvider().autoVaultedIncomingMessages)
            assertTrue(dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
            assertNotNull(provider.readSmsEnvelope(restoredProviderId))
        }

    private fun createHookedHarness(
        cryptoDirName: String,
        addressesSeenBySyncHook: MutableList<Set<String>>,
    ): Pair<VaultTrashStateMachine, TelephonySyncReconciler> {
        lateinit var hookedReconciler: TelephonySyncReconciler
        val hookedStateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto =
                    TinkStreamingAttachmentCrypto(
                        tempFolder.newFolder(cryptoDirName),
                        EphemeralAesGcmKeyWrapper(),
                    ),
                clockMillis = { clockMillis },
                providerRestoreSyncHook =
                    ProviderRestoreSyncHook { restoredRecords ->
                        addressesSeenBySyncHook += runBlocking { preRegisteredStore.getNormalizedAddressesStrict() }
                        hookedReconciler.registerRestoredProviderMessages(restoredRecords)
                    },
                preRegisteredContactsStore = preRegisteredStore,
            )
        hookedReconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = hookedStateMachine,
                clockMillis = { clockMillis },
                preRegisteredVaultContactsStore = preRegisteredStore,
            )
        return hookedStateMachine to hookedReconciler
    }
}
