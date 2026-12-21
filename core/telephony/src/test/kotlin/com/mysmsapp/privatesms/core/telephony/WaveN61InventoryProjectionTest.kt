package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.HiddenMessageInventoryProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN61InventoryProjectionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var countingDao: InventoryCountingDao
    private lateinit var stateMachine: VaultTrashStateMachine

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
        countingDao = InventoryCountingDao(database.vaultTrashDao())
        val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("n61_mms_parts"))
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n61_crypto"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = countingDao,
                providerGateway = provider,
                attachmentCrypto = crypto,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun observeInventory_usesNarrowProjectionAndProducesExactLockedAndUnlockedInventory() =
        runTest {
            val baseDao = database.vaultTrashDao()
            // Provider-backed message must be ignored
            baseDao.insertMessageMeta(
                meta(
                    threadId = 1L,
                    address = "+15550000001",
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_000L,
                    displayTitle = "Visible Inbox",
                    providerMessageId = 1L,
                ),
            )
            // Vault thread 10 with 2 messages (SMS + MMS with 2 attachments, 1 photo)
            val vaultSmsId =
                baseDao.insertMessageMeta(
                    meta(
                        threadId = 10L,
                        address = "+15550000010",
                        protocol = MessageProtocol.SMS,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 2_000L,
                        displayTitle = "Alice Old",
                    ),
                )
            val vaultMmsId =
                baseDao.insertMessageMeta(
                    meta(
                        threadId = 10L,
                        address = "+15550000010",
                        protocol = MessageProtocol.MMS,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 3_000L,
                        displayTitle = "Alice Latest",
                        attachmentCount = 2,
                        mmsPhotoCount = 1,
                    ),
                )
            // Trash thread 20 from Inbox (MMS)
            val inboxTrashMmsId =
                baseDao.insertMessageMeta(
                    meta(
                        threadId = 20L,
                        address = "+15550000020",
                        protocol = MessageProtocol.MMS,
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 4_000L,
                        trashedAtMillis = 4_500L,
                        displayTitle = "Parcel Photo",
                        attachmentCount = 1,
                        mmsPhotoCount = 1,
                    ),
                )
            // Trash thread 30 from Vault (more recently trashed than inboxTrashMmsId)
            val vaultTrashSmsId =
                baseDao.insertMessageMeta(
                    meta(
                        threadId = 30L,
                        address = "+15550000030",
                        protocol = MessageProtocol.SMS,
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 5_000L,
                        trashedAtMillis = 5_500L,
                        displayTitle = "Secret Lawyer",
                    ),
                )

            val lockedFlow = MutableStateFlow(true)
            val lockedInventory = stateMachine.observeInventory(lockedFlow).first()
            assertEquals(1, countingDao.projectionQueryCalls.get())
            assertEquals(0, countingDao.fullRowQueryCalls.get())

            val expectedHiddenThreads =
                listOf(
                    HiddenThreadSummary(
                        threadId = 30L,
                        displayTitle = "Secret Lawyer",
                        addressSummary = "+15550000030",
                        storageState = MessageStorageState.TRASH_OWNED,
                        messageIds = listOf(vaultTrashSmsId),
                        messageCount = 1,
                        mmsAttachmentCount = 0,
                        latestTimestampMillis = 5_000L,
                        hasVaultOrigin = true,
                    ),
                    HiddenThreadSummary(
                        threadId = 20L,
                        displayTitle = "Parcel Photo",
                        addressSummary = "+15550000020",
                        storageState = MessageStorageState.TRASH_OWNED,
                        messageIds = listOf(inboxTrashMmsId),
                        messageCount = 1,
                        mmsAttachmentCount = 1,
                        latestTimestampMillis = 4_000L,
                        hasVaultOrigin = false,
                    ),
                    HiddenThreadSummary(
                        threadId = 10L,
                        displayTitle = "Alice Latest",
                        addressSummary = "+15550000010",
                        storageState = MessageStorageState.VAULT_OWNED,
                        messageIds = listOf(vaultMmsId, vaultSmsId),
                        messageCount = 2,
                        mmsAttachmentCount = 2,
                        latestTimestampMillis = 3_000L,
                        hasVaultOrigin = true,
                    ),
                )

            assertEquals(
                VaultTrashInventory(
                    vaultConversationCount = 1,
                    vaultMessageCount = 2,
                    vaultMmsPhotoCount = 1,
                    isVaultBiometricLocked = true,
                    recycleBinMessageCount = 2,
                    recycleBinMmsCount = 1,
                    recycleBinLeadItemTitle = "Parcel Photo (MMS)",
                    hiddenThreads = expectedHiddenThreads,
                ),
                lockedInventory,
            )

            lockedFlow.value = false
            val unlockedInventory = stateMachine.observeInventory(lockedFlow).first()
            assertEquals(
                lockedInventory.copy(
                    isVaultBiometricLocked = false,
                    recycleBinLeadItemTitle = "Secret Lawyer",
                ),
                unlockedInventory,
            )
            assertEquals(0, countingDao.fullRowQueryCalls.get())
        }

    @Suppress("LongParameterList")
    private fun meta(
        threadId: Long,
        address: String,
        protocol: MessageProtocol,
        storageState: MessageStorageState,
        timestampMillis: Long,
        displayTitle: String,
        providerMessageId: Long? = null,
        originBeforeTrash: MessageStorageState? = null,
        trashedAtMillis: Long? = null,
        attachmentCount: Int = 0,
        mmsPhotoCount: Int = 0,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerMessageId,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = displayTitle,
            previewSummary = "Preview for $displayTitle",
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            trashedAtMillis = trashedAtMillis,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    private class InventoryCountingDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val projectionQueryCalls = AtomicInteger(0)
        val fullRowQueryCalls = AtomicInteger(0)

        override fun observeAllHiddenMessageInventoryProjections(): Flow<List<HiddenMessageInventoryProjection>> {
            projectionQueryCalls.incrementAndGet()
            return delegate.observeAllHiddenMessageInventoryProjections()
        }

        override fun observeAllHiddenMessages(): Flow<List<MessageMetaEntity>> {
            fullRowQueryCalls.incrementAndGet()
            return delegate.observeAllHiddenMessages()
        }
    }
}
