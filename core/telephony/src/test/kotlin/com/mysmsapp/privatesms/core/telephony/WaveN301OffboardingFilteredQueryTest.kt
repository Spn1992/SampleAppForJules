package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageIdTimestampProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN301OffboardingFilteredQueryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto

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
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun restoreHiddenThreadsForOffboarding_usesFilteredQueryAndPreservesTimestampOrder() =
        runTest {
            val realDao = database.vaultTrashDao()
            seedArchivedSms(realDao, threadId = 10L, state = MessageStorageState.VAULT_OWNED, timestampMillis = 3_000L, body = "vault-late")
            seedArchivedSms(
                realDao,
                threadId = 10L,
                state = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_000L,
                body = "vault-early",
            )
            seedArchivedSms(realDao, threadId = 20L, state = MessageStorageState.TRASH_OWNED, timestampMillis = 2_000L, body = "trash-mid")
            seedArchivedSms(
                realDao,
                threadId = 30L,
                state = MessageStorageState.VAULT_OWNED,
                timestampMillis = 500L,
                body = "unselected-vault",
            )
            seedArchivedSms(
                realDao,
                threadId = 40L,
                state = MessageStorageState.TRASH_OWNED,
                timestampMillis = 4_000L,
                body = "unselected-trash",
            )

            val countingDao = GuardedOffboardingVaultTrashDao(realDao)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = countingDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_765_000_000_000L },
                )

            val outcome =
                stateMachine.restoreHiddenThreadsForOffboarding(
                    selectedHiddenKeys =
                        setOf(
                            HiddenThreadSelectionKey(threadId = 10L, storageState = MessageStorageState.VAULT_OWNED),
                            HiddenThreadSelectionKey(threadId = 20L, storageState = MessageStorageState.TRASH_OWNED),
                        ),
                )

            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(2, countingDao.filteredCalls.size)
            assertEquals(3, outcome.restoredMessageCount)
            assertEquals(2, outcome.restoredThreadCount)
            assertEquals(2, outcome.remainingHiddenMessageCount)

            val restoredSms = provider.listAllSmsEnvelopes().sortedBy { it.originalProviderId }
            assertEquals(listOf("vault-early", "trash-mid", "vault-late"), restoredSms.map { it.body })

            // Unselected threads remain untouched in their original hidden states.
            assertEquals(1, realDao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)
            assertEquals(1, realDao.getMessagesByState(MessageStorageState.TRASH_OWNED).size)
        }

    @Test
    fun restoreHiddenThreadsForOffboarding_chunksSelectionsExceeding500Threads() =
        runTest {
            val realDao = database.vaultTrashDao()
            val selectedKeys = LinkedHashSet<HiddenThreadSelectionKey>(550)
            repeat(550) { idx ->
                val threadId = idx + 1L
                seedArchivedSms(
                    dao = realDao,
                    threadId = threadId,
                    state = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_760_000_000_000L + idx,
                    body = "vault-thread-$threadId",
                )
                selectedKeys += HiddenThreadSelectionKey(threadId = threadId, storageState = MessageStorageState.VAULT_OWNED)
            }
            seedArchivedSms(
                dao = realDao,
                threadId = 999L,
                state = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_760_000_999_000L,
                body = "unselected",
            )

            val countingDao = GuardedOffboardingVaultTrashDao(realDao)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = countingDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_765_000_000_000L },
                )

            val outcome = stateMachine.restoreHiddenThreadsForOffboarding(selectedKeys)

            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(2, countingDao.chunkCalls.get())
            assertEquals(550, outcome.restoredMessageCount)
            assertEquals(550, outcome.restoredThreadCount)
            assertEquals(1, outcome.remainingHiddenMessageCount)
        }

    @Test
    fun restoreHiddenThreadsForOffboarding_handlesEmptySelectionAndStateChangedBeforeLock() =
        runTest {
            val realDao = database.vaultTrashDao()
            val earlyMetaId =
                seedArchivedSms(
                    realDao,
                    threadId = 10L,
                    state = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_000L,
                    body = "mutated-before-lock",
                )
            seedArchivedSms(
                realDao,
                threadId = 10L,
                state = MessageStorageState.VAULT_OWNED,
                timestampMillis = 2_000L,
                body = "still-vault-owned",
            )

            val countingDao = GuardedOffboardingVaultTrashDao(realDao)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = countingDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_765_000_000_000L },
                )

            val emptyOutcome = stateMachine.restoreHiddenThreadsForOffboarding(emptySet())
            assertEquals(0, emptyOutcome.restoredMessageCount)
            assertEquals(0, emptyOutcome.restoredThreadCount)
            assertEquals(2, emptyOutcome.remainingHiddenMessageCount)
            assertEquals(0, countingDao.filteredCalls.size)

            countingDao.beforeNextGetMessageMetasByIds = {
                val row = realDao.getMessageMetaById(earlyMetaId)!!
                realDao.updateMessageMeta(row.copy(storageState = MessageStorageState.PROVIDER_BACKED))
            }

            val outcome =
                stateMachine.restoreHiddenThreadsForOffboarding(
                    setOf(HiddenThreadSelectionKey(threadId = 10L, storageState = MessageStorageState.VAULT_OWNED)),
                )
            assertEquals(1, outcome.restoredMessageCount)
            assertEquals(1, outcome.restoredThreadCount)
            assertEquals(0, outcome.remainingHiddenMessageCount)
            assertEquals(listOf("still-vault-owned"), provider.listAllSmsEnvelopes().map { it.body })
        }

    private suspend fun seedArchivedSms(
        dao: VaultTrashDao,
        threadId: Long,
        state: MessageStorageState,
        timestampMillis: Long,
        body: String,
    ): Long {
        val address = "+9198100${threadId.toString().padStart(5, '0')}"
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity(
                messageMetaId = metaId,
                originalProviderId = metaId,
                originalThreadId = threadId,
                address = address,
                body = body,
                dateMillis = timestampMillis,
                dateSentMillis = timestampMillis,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
        )
        return metaId
    }

    private class GuardedOffboardingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val getMessagesByStateCalls = AtomicInteger(0)
        val chunkCalls = AtomicInteger(0)
        val filteredCalls = CopyOnWriteArrayList<Pair<MessageStorageState, List<Long>>>()
        var beforeNextGetMessageMetasByIds: (suspend () -> Unit)? = null

        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
            getMessagesByStateCalls.incrementAndGet()
            throw AssertionError("restoreHiddenThreadsForOffboarding must not call getMessagesByState($state)")
        }

        override suspend fun getMessageIdTimestampsByStateAndThreadIdsChunk(
            state: MessageStorageState,
            threadIds: List<Long>,
        ): List<MessageIdTimestampProjection> {
            chunkCalls.incrementAndGet()
            return delegate.getMessageIdTimestampsByStateAndThreadIdsChunk(state, threadIds)
        }

        override suspend fun getMessageIdTimestampsByStateAndThreadIds(
            state: MessageStorageState,
            threadIds: List<Long>,
        ): List<MessageIdTimestampProjection> {
            filteredCalls += state to threadIds
            if (threadIds.isEmpty()) return emptyList()
            return threadIds.distinct().chunked(500).flatMap { chunk ->
                getMessageIdTimestampsByStateAndThreadIdsChunk(state, chunk)
            }
        }

        override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
            beforeNextGetMessageMetasByIds?.let { hook ->
                beforeNextGetMessageMetasByIds = null
                hook()
            }
            return delegate.getMessageMetasByIds(ids)
        }
    }
}
