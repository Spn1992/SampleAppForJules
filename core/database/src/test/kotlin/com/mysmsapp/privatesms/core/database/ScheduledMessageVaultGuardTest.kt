package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ScheduledMessageVaultGuardTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var ledgerDao: ScheduledMessageLedgerDao
    private lateinit var vaultTrashDao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        ledgerDao = db.scheduledMessageLedgerDao()
        vaultTrashDao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun isVaultLockedFlowAndCheck_failClosedWhenSessionManagerIsNull() =
        runTest {
            val guard =
                ScheduledMessageVaultGuard(
                    ledgerDao = ledgerDao,
                    vaultAuthSessionManager = null,
                    vaultTrashDao = vaultTrashDao,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertTrue(guard.isVaultLocked())
            assertTrue(guard.isVaultLockedFlow.first())
        }

    @Test
    fun isVaultLockedFlowAndCheck_reflectSessionManagerTransitions() =
        runTest {
            val sessionManager = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val guard =
                ScheduledMessageVaultGuard(
                    ledgerDao = ledgerDao,
                    vaultAuthSessionManager = sessionManager,
                    vaultTrashDao = vaultTrashDao,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertTrue(guard.isVaultLocked())
            assertTrue(guard.isVaultLockedFlow.first())

            sessionManager.unlockVaultWithBiometricSuccess()
            assertFalse(guard.isVaultLocked())
            assertFalse(guard.isVaultLockedFlow.first())

            sessionManager.lockVaultSession()
            assertTrue(guard.isVaultLocked())
            assertTrue(guard.isVaultLockedFlow.first())
        }

    @Test
    fun vaultedThreadsFlow_prefersVaultTrashDaoAndFallsBackToLedgerOnFailureOrNull() =
        runTest {
            val ledgerRule = VaultedThreadEntity(threadId = 10L, normalizedAddressKey = "+15550100010", lockedAtMillis = 1L)
            val trashRule = VaultedThreadEntity(threadId = 20L, normalizedAddressKey = "+15550100020", lockedAtMillis = 2L)
            val stubLedger = proxyLedgerDao(observeOverride = { flowOf(listOf(ledgerRule)) })
            val preferredTrash = proxyVaultTrashDao(getAllOverride = { listOf(trashRule) })
            val failingTrash = proxyVaultTrashDao(getAllOverride = { error("VaultTrashDao unavailable") })
            val dispatcher = UnconfinedTestDispatcher(testScheduler)

            val preferredGuard = ScheduledMessageVaultGuard(stubLedger, null, preferredTrash, dispatcher)
            assertEquals(listOf(trashRule), preferredGuard.vaultedThreadsFlow.first())

            val fallbackOnErrorGuard = ScheduledMessageVaultGuard(stubLedger, null, failingTrash, dispatcher)
            assertEquals(listOf(ledgerRule), fallbackOnErrorGuard.vaultedThreadsFlow.first())

            val fallbackOnNullGuard = ScheduledMessageVaultGuard(stubLedger, null, null, dispatcher)
            assertEquals(listOf(ledgerRule), fallbackOnNullGuard.vaultedThreadsFlow.first())
        }

    @Test
    fun vaultedThreadsFlow_emitsNullOnStreamErrorAndRethrowsCancellationException() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val failingStreamLedger =
                proxyLedgerDao(
                    observeOverride = { flow { error("SQLite failure") } },
                )
            val failClosedGuard = ScheduledMessageVaultGuard(failingStreamLedger, null, null, dispatcher)
            assertNull(failClosedGuard.vaultedThreadsFlow.first())

            val cancelledStreamLedger =
                proxyLedgerDao(
                    observeOverride = { flow { throw CancellationException("stream cancelled") } },
                )
            val cancelledStreamGuard = ScheduledMessageVaultGuard(cancelledStreamLedger, null, null, dispatcher)
            val streamCancelled = runCatching { cancelledStreamGuard.vaultedThreadsFlow.first() }.exceptionOrNull()
            assertTrue("Expected CancellationException to propagate", streamCancelled is CancellationException)

            val okLedger = proxyLedgerDao(observeOverride = { flowOf(emptyList()) })
            val cancelledTrashDao = proxyVaultTrashDao(getAllOverride = { throw CancellationException("dao cancelled") })
            val cancelledTrashGuard = ScheduledMessageVaultGuard(okLedger, null, cancelledTrashDao, dispatcher)
            val trashCancelled = runCatching { cancelledTrashGuard.vaultedThreadsFlow.first() }.exceptionOrNull()
            assertTrue("Expected CancellationException from VaultTrashDao to propagate", trashCancelled is CancellationException)
        }

    @Test
    fun loadVaultedThreads_prefersVaultTrashDaoAndFallsBackToLedgerDao() =
        runTest {
            val now = 1_765_000_000_000L
            val rule = VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now)
            vaultTrashDao.upsertVaultedThread(rule)
            val dispatcher = UnconfinedTestDispatcher(testScheduler)

            val withTrashDao = ScheduledMessageVaultGuard(ledgerDao, null, vaultTrashDao, dispatcher)
            assertEquals(listOf(rule), withTrashDao.loadVaultedThreads())

            val withoutTrashDao = ScheduledMessageVaultGuard(ledgerDao, null, null, dispatcher)
            assertEquals(listOf(rule), withoutTrashDao.loadVaultedThreads())
        }

    @Test
    fun isScheduleUuidVaulted_canonicalizesUuidUsesIoDispatcherAndMatchesVaultedRules() =
        runTest {
            val now = 1_765_000_000_000L
            vaultTrashDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )
            val canonicalVaultedUuid = "11111111-1111-4111-8111-111111111111"
            val publicUuid = "22222222-2222-4222-8222-222222222222"
            seedMessage(canonicalVaultedUuid, conversationId = 0L, recipientAddress = "+1 (555) 010-0123", now = now)
            seedMessage(publicUuid, conversationId = 99L, recipientAddress = "+15550199999", now = now)
            seedMessage("non-uuid-key", conversationId = 42L, recipientAddress = "+15550100123", now = now)

            val guard =
                ScheduledMessageVaultGuard(
                    ledgerDao = ledgerDao,
                    vaultAuthSessionManager = null,
                    vaultTrashDao = vaultTrashDao,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertTrue(guard.isScheduleUuidVaulted(canonicalVaultedUuid.uppercase()))
            assertTrue(guard.isScheduleUuidVaulted("non-uuid-key"))
            assertFalse(guard.isScheduleUuidVaulted(publicUuid.uppercase()))
            assertFalse(guard.isScheduleUuidVaulted("33333333-3333-4333-8333-333333333333"))
        }

    @Test
    fun vaultMembershipSnapshotFlowAndScheduleCheck_matchPreRegisteredContactsAndFailClosedOnCorruptedJson() =
        runTest {
            val now = 1_765_000_000_000L
            val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
            preRegisteredStore.registerContact(rawAddress = "+15550107777", nowMillis = now)

            val preRegUuid = "44444444-4444-4444-8444-444444444444"
            val publicUuid = "55555555-5555-4555-8555-555555555555"
            seedMessage(preRegUuid, conversationId = 88L, recipientAddress = "+1 (555) 010-7777", now = now)
            seedMessage(publicUuid, conversationId = 89L, recipientAddress = "+15550199999", now = now)

            val resolver = VaultMembershipResolver(vaultTrashDao, preRegisteredStore)
            val guard =
                ScheduledMessageVaultGuard(
                    ledgerDao = ledgerDao,
                    vaultAuthSessionManager = null,
                    vaultTrashDao = vaultTrashDao,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    vaultMembershipResolver = resolver,
                )

            val snapshot = guard.vaultMembershipSnapshotFlow.first()
            assertTrue(snapshot != null && "+15550107777" in snapshot.vaultedNormalizedAddresses)
            assertTrue(guard.isScheduleUuidVaulted(preRegUuid))
            assertFalse(guard.isScheduleUuidVaulted(publicUuid))

            // Corrupt pre-registered JSON -> snapshot flow must fail closed (emit null) and point check must throw
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            assertNull(guard.vaultMembershipSnapshotFlow.first())
            val error = runCatching { guard.isScheduleUuidVaulted(publicUuid) }.exceptionOrNull()
            assertTrue("Expected corrupted pre-registered JSON to throw fail-closed", error != null)
        }

    private suspend fun seedMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        now: Long,
    ) {
        val message =
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = conversationId,
                recipientAddress = recipientAddress,
                recipientDisplayName = recipientAddress,
                groupRecipientsJson = null,
                isMms = false,
                bodyText = "Body for $scheduleUuid",
                scheduledForEpochMillis = now + 60_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        ledgerDao.insertScheduledMessageWithParts(
            message = message,
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = message.bodyText.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

    private fun proxyLedgerDao(observeOverride: () -> kotlinx.coroutines.flow.Flow<List<VaultedThreadEntity>>): ScheduledMessageLedgerDao =
        Proxy.newProxyInstance(
            ScheduledMessageLedgerDao::class.java.classLoader,
            arrayOf(ScheduledMessageLedgerDao::class.java),
        ) { _, method, args ->
            if (method.name == "observeAllVaultedThreads") {
                observeOverride()
            } else {
                method.invoke(ledgerDao, *(args ?: emptyArray()))
            }
        } as ScheduledMessageLedgerDao

    private fun proxyVaultTrashDao(getAllOverride: () -> List<VaultedThreadEntity>): VaultTrashDao =
        Proxy.newProxyInstance(
            VaultTrashDao::class.java.classLoader,
            arrayOf(VaultTrashDao::class.java),
        ) { _, method, args ->
            if (method.name == "getAllVaultedThreads") {
                getAllOverride()
            } else {
                method.invoke(vaultTrashDao, *(args ?: emptyArray()))
            }
        } as VaultTrashDao
}
