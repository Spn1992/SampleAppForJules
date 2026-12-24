package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.HiddenMessageInventoryProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN492VaultTrashFlowDeduplicationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto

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
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun unrelatedProviderBackedWrites_produceZeroExtraEmissionsAcrossAllObservedFlows() =
        runTest {
            seedInitialHiddenMessages()
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = provider, attachmentCrypto = crypto)
            val buildCount = AtomicInteger(0)
            stateMachine.onInventoryProjectionBuild = { buildCount.incrementAndGet() }

            val sessionMode = MutableStateFlow(VaultSessionMode.LOCKED)
            val recorder = FlowEmissionRecorder()
            val jobs = startRecordingStateMachineFlows(stateMachine, sessionMode, recorder, UnconfinedTestDispatcher(testScheduler))

            assertEquals(1, recorder.metrics.size)
            assertEquals(1, recorder.trashLead.size)
            assertEquals(1, recorder.nonVaultLead.size)
            assertEquals(1, recorder.vaultList.size)
            assertEquals(1, recorder.trashList.size)
            assertEquals(1, recorder.nonVaultTrashList.size)
            assertEquals(1, recorder.inventory.size)
            assertEquals(1, buildCount.get())

            writeUnrelatedProviderBackedBurst(count = 8)

            assertEquals(1, recorder.metrics.size)
            assertEquals(1, recorder.trashLead.size)
            assertEquals(1, recorder.nonVaultLead.size)
            assertEquals(1, recorder.vaultList.size)
            assertEquals(1, recorder.trashList.size)
            assertEquals(1, recorder.nonVaultTrashList.size)
            assertEquals(1, recorder.inventory.size)
            assertEquals("Expected zero extra buildInventoryFromProjections runs", 1, buildCount.get())

            // Real hidden write and session transition still emit promptly.
            dao.insertMessageMeta(
                meta(
                    threadId = 40L,
                    address = "+15550004000",
                    displayTitle = "Second Vault Item",
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_765_000_050_000L,
                ),
            )
            sessionMode.value = VaultSessionMode.UNLOCKED_REAL

            assertEquals(2, recorder.metrics.size)
            assertEquals(2, recorder.vaultList.size)
            assertEquals(listOf("Second Vault Item", "Vault Secret"), recorder.vaultList.last().map { it.displayTitle })
            assertTrue(recorder.inventory.last().vaultMessageCount == 2)
            assertEquals(1, recorder.trashLead.size)
            assertEquals(1, recorder.nonVaultLead.size)
            jobs.forEach { it.cancel() }
        }

    @Test
    fun emissionCountingRegression_rawDaoReEmitsWhileStateMachineDeduplicates() =
        runTest {
            seedInitialHiddenMessages()
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = provider, attachmentCrypto = crypto)
            val buildCount = AtomicInteger(0)
            stateMachine.onInventoryProjectionBuild = { buildCount.incrementAndGet() }

            val rawMetrics = mutableListOf<VaultTrashInventoryMetrics>()
            val rawVault = mutableListOf<List<MessageMetaEntity>>()
            val rawTrash = mutableListOf<List<MessageMetaEntity>>()
            val rawHidden = mutableListOf<List<HiddenMessageInventoryProjection>>()
            val smMetrics = mutableListOf<VaultTrashInventoryMetrics>()
            val smVault = mutableListOf<List<MessageMetaEntity>>()
            val smTrash = mutableListOf<List<MessageMetaEntity>>()
            val smInventory = mutableListOf<VaultTrashInventory>()

            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val jobs =
                listOf(
                    backgroundScope.launch(dispatcher) { dao.observeVaultTrashInventoryMetrics().toList(rawMetrics) },
                    backgroundScope.launch(dispatcher) { dao.observeMessagesByState(MessageStorageState.VAULT_OWNED).toList(rawVault) },
                    backgroundScope.launch(dispatcher) { dao.observeNonVaultTrashedMessages().toList(rawTrash) },
                    backgroundScope.launch(dispatcher) { dao.observeAllHiddenMessageInventoryProjections().toList(rawHidden) },
                    backgroundScope.launch(dispatcher) { stateMachine.observeVaultTrashInventoryMetrics().toList(smMetrics) },
                    backgroundScope.launch(dispatcher) {
                        stateMachine.observeMessagesByState(MessageStorageState.VAULT_OWNED).toList(smVault)
                    },
                    backgroundScope.launch(dispatcher) { stateMachine.observeNonVaultTrashedMessages().toList(smTrash) },
                    backgroundScope.launch(dispatcher) {
                        stateMachine.observeInventory(MutableStateFlow(VaultSessionMode.LOCKED)).toList(smInventory)
                    },
                )

            writeUnrelatedProviderBackedBurst(count = 5)

            assertTrue("Before fix: raw metrics flow re-emits on unrelated writes", rawMetrics.size > 1)
            assertTrue("Before fix: raw vault flow re-emits on unrelated writes", rawVault.size > 1)
            assertTrue("Before fix: raw trash flow re-emits on unrelated writes", rawTrash.size > 1)
            assertTrue("Before fix: raw hidden projections flow re-emits on unrelated writes", rawHidden.size > 1)

            assertEquals("After fix: stateMachine metrics emits once", 1, smMetrics.size)
            assertEquals("After fix: stateMachine vault emits once", 1, smVault.size)
            assertEquals("After fix: stateMachine non-vault trash emits once", 1, smTrash.size)
            assertEquals("After fix: stateMachine inventory emits once", 1, smInventory.size)
            assertEquals("After fix: buildInventoryFromProjections runs once", 1, buildCount.get())
            jobs.forEach { it.cancel() }
        }

    @Test
    fun observeInventory_skipsBuildInventoryFromProjectionsOnEqualUpstreamEmissions() =
        runTest {
            val projectionsFlow = MutableSharedFlow<List<HiddenMessageInventoryProjection>>(replay = 1)
            val sessionModeFlow = MutableSharedFlow<VaultSessionMode>(replay = 1)
            val fakeDao =
                object : VaultTrashDao by dao {
                    override fun observeAllHiddenMessageInventoryProjections(): Flow<List<HiddenMessageInventoryProjection>> =
                        projectionsFlow
                }
            val stateMachine = VaultTrashStateMachine(dao = fakeDao, providerGateway = provider, attachmentCrypto = crypto)
            val buildCount = AtomicInteger(0)
            stateMachine.onInventoryProjectionBuild = { buildCount.incrementAndGet() }

            val emissions = mutableListOf<VaultTrashInventory>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    stateMachine.observeInventory(sessionModeFlow).toList(emissions)
                }

            val sampleProjection =
                listOf(
                    HiddenMessageInventoryProjection(
                        messageMetaId = 1L,
                        threadId = 10L,
                        address = "+15551234567",
                        protocol = MessageProtocol.SMS,
                        storageState = MessageStorageState.VAULT_OWNED,
                        originBeforeTrash = null,
                        timestampMillis = 1_765_000_000_000L,
                        displayTitle = "Vault Contact",
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        trashedAtMillis = null,
                    ),
                )
            projectionsFlow.emit(sampleProjection)
            sessionModeFlow.emit(VaultSessionMode.LOCKED)
            assertEquals(1, emissions.size)
            assertEquals(1, buildCount.get())

            // Re-emit identical projection list and session mode multiple times.
            repeat(4) {
                projectionsFlow.emit(sampleProjection.toList())
                sessionModeFlow.emit(VaultSessionMode.LOCKED)
            }
            assertEquals("Duplicate upstream emissions must not rebuild inventory", 1, buildCount.get())
            assertEquals(1, emissions.size)

            sessionModeFlow.emit(VaultSessionMode.UNLOCKED_REAL)
            assertEquals(2, buildCount.get())
            assertEquals(2, emissions.size)
            job.cancel()
        }

    @Test
    fun configuredIoDispatcher_offloadsAllObserverFlowsToIoThread() =
        runBlocking {
            seedInitialHiddenMessages()
            val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "wave-n492-io") }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            try {
                val lastThread = AtomicReference<String>()
                val threadRecordingDao =
                    object : VaultTrashDao by dao {
                        override fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics> =
                            dao.observeVaultTrashInventoryMetrics().onEach { lastThread.set(Thread.currentThread().name) }

                        override fun observeLatestTrashLead(): Flow<TrashLeadItemProjection?> =
                            dao.observeLatestTrashLead().onEach { lastThread.set(Thread.currentThread().name) }

                        override fun observeLatestNonVaultTrashLead(): Flow<TrashLeadItemProjection?> =
                            dao.observeLatestNonVaultTrashLead().onEach { lastThread.set(Thread.currentThread().name) }

                        override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> =
                            dao.observeMessagesByState(state).onEach { lastThread.set(Thread.currentThread().name) }

                        override fun observeNonVaultTrashedMessages(): Flow<List<MessageMetaEntity>> =
                            dao.observeNonVaultTrashedMessages().onEach { lastThread.set(Thread.currentThread().name) }
                    }
                val stateMachine =
                    VaultTrashStateMachine(
                        dao = threadRecordingDao,
                        providerGateway = provider,
                        attachmentCrypto = crypto,
                        ioDispatcher = ioDispatcher,
                    )
                val inventoryThread = AtomicReference<String>()
                stateMachine.onInventoryProjectionBuild = { inventoryThread.set(Thread.currentThread().name) }

                stateMachine.observeVaultTrashInventoryMetrics().first()
                assertTrue(lastThread.get().startsWith("wave-n492-io"))

                stateMachine.observeLatestTrashLead().first()
                assertTrue(lastThread.get().startsWith("wave-n492-io"))

                stateMachine.observeLatestNonVaultTrashLead().first()
                assertTrue(lastThread.get().startsWith("wave-n492-io"))

                stateMachine.observeMessagesByState(MessageStorageState.VAULT_OWNED).first()
                assertTrue(lastThread.get().startsWith("wave-n492-io"))

                stateMachine.observeNonVaultTrashedMessages().first()
                assertTrue(lastThread.get().startsWith("wave-n492-io"))

                stateMachine.observeInventory(MutableStateFlow(VaultSessionMode.LOCKED)).first()
                assertTrue(inventoryThread.get().startsWith("wave-n492-io"))
            } finally {
                ioDispatcher.close()
                ioExecutor.shutdownNow()
            }
        }

    private fun kotlinx.coroutines.test.TestScope.startRecordingStateMachineFlows(
        stateMachine: VaultTrashStateMachine,
        sessionMode: MutableStateFlow<VaultSessionMode>,
        recorder: FlowEmissionRecorder,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ) = listOf(
        backgroundScope.launch(dispatcher) { stateMachine.observeVaultTrashInventoryMetrics().toList(recorder.metrics) },
        backgroundScope.launch(dispatcher) { stateMachine.observeLatestTrashLead().toList(recorder.trashLead) },
        backgroundScope.launch(dispatcher) { stateMachine.observeLatestNonVaultTrashLead().toList(recorder.nonVaultLead) },
        backgroundScope.launch(dispatcher) {
            stateMachine.observeMessagesByState(MessageStorageState.VAULT_OWNED).toList(recorder.vaultList)
        },
        backgroundScope.launch(dispatcher) {
            stateMachine.observeMessagesByState(MessageStorageState.TRASH_OWNED).toList(recorder.trashList)
        },
        backgroundScope.launch(dispatcher) { stateMachine.observeNonVaultTrashedMessages().toList(recorder.nonVaultTrashList) },
        backgroundScope.launch(dispatcher) { stateMachine.observeInventory(sessionMode).toList(recorder.inventory) },
    )

    private suspend fun seedInitialHiddenMessages() {
        dao.insertMessageMeta(
            meta(
                threadId = 10L,
                address = "+15550001000",
                displayTitle = "Vault Secret",
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_765_000_001_000L,
            ),
        )
        dao.insertMessageMeta(
            meta(
                threadId = 20L,
                address = "+15550002000",
                displayTitle = "Standard Trash",
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = 1_765_000_002_000L,
                trashedAtMillis = 1_765_000_003_000L,
            ),
        )
        dao.insertMessageMeta(
            meta(
                threadId = 30L,
                address = "+15550003000",
                displayTitle = "Vault Origin Trash",
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_765_000_004_000L,
                trashedAtMillis = 1_765_000_005_000L,
            ),
        )
    }

    private suspend fun writeUnrelatedProviderBackedBurst(count: Int) {
        for (idx in 1..count) {
            val ts = 1_765_000_100_000L + idx * 1_000L
            val id =
                dao.insertMessageMeta(
                    meta(
                        threadId = 500L + idx,
                        address = "+15550099$idx",
                        displayTitle = "Inbox Contact $idx",
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        providerMessageId = 900L + idx,
                        timestampMillis = ts,
                    ),
                )
            val row = dao.getMessageMetaById(id)!!
            dao.updateMessageMeta(row.copy(isRead = true, updatedAtMillis = ts + 250L))
        }
    }

    @Suppress("LongParameterList")
    private fun meta(
        threadId: Long,
        address: String,
        displayTitle: String,
        storageState: MessageStorageState,
        timestampMillis: Long,
        providerMessageId: Long? = null,
        originBeforeTrash: MessageStorageState? = null,
        trashedAtMillis: Long? = null,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = providerMessageId,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = false,
            displayTitle = displayTitle,
            previewSummary = "Preview for $displayTitle",
            trashedAtMillis = trashedAtMillis,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    private class FlowEmissionRecorder {
        val metrics = mutableListOf<VaultTrashInventoryMetrics>()
        val trashLead = mutableListOf<TrashLeadItemProjection?>()
        val nonVaultLead = mutableListOf<TrashLeadItemProjection?>()
        val vaultList = mutableListOf<List<MessageMetaEntity>>()
        val trashList = mutableListOf<List<MessageMetaEntity>>()
        val nonVaultTrashList = mutableListOf<List<MessageMetaEntity>>()
        val inventory = mutableListOf<VaultTrashInventory>()
    }
}
