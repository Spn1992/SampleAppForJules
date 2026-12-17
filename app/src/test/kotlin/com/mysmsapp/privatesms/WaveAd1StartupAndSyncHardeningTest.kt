package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAd1StartupAndSyncHardeningTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun observerUriBatcher_collectsBoundedSingleRowBurst_withoutNullEscalation() {
        val batcher = TelephonyObserverUriBatcher(maxBatchedUris = 32)
        val uris =
            listOf(
                "content://sms/101",
                "content://sms/inbox/102",
                "content://mms/201",
                "content://sms/101", // duplicate ignored
                "content://mms/sent/202",
            )
        uris.forEach(batcher::record)

        val drained = batcher.drain()
        assertEquals(
            ObserverReconcileBatch.TargetedUris(
                listOf(
                    "content://sms/101",
                    "content://sms/inbox/102",
                    "content://mms/201",
                    "content://mms/sent/202",
                ),
            ),
            drained,
        )
        assertEquals(ObserverReconcileBatch.Empty, batcher.drain())
    }

    @Test
    fun observerUriBatcher_escalatesToFullCollection_onNullCollectionOrOversizedBurst() {
        val nullBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 4)
        nullBatcher.record("content://sms/1")
        nullBatcher.record(null)
        nullBatcher.record("content://sms/2")
        assertEquals(ObserverReconcileBatch.FullCollection, nullBatcher.drain())

        val collectionBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 4)
        collectionBatcher.record("content://sms/1")
        collectionBatcher.record("content://sms")
        assertEquals(ObserverReconcileBatch.FullCollection, collectionBatcher.drain())

        val overflowBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 3)
        overflowBatcher.record("content://sms/1")
        overflowBatcher.record("content://sms/2")
        overflowBatcher.record("content://sms/3")
        overflowBatcher.record("content://sms/4")
        assertEquals(ObserverReconcileBatch.FullCollection, overflowBatcher.drain())
    }

    @Test
    fun moveSingleMessageToTrash_passesCanonicalSingleRowUri_forSmsAndMms() =
        runBlocking {
            val dao = database.vaultTrashDao()
            val smsId =
                dao.insertMessageMeta(
                    sampleMeta(providerId = 42L, protocol = MessageProtocol.SMS, threadId = 10L, address = "+15550001"),
                )
            val mmsId =
                dao.insertMessageMeta(
                    sampleMeta(providerId = 99L, protocol = MessageProtocol.MMS, threadId = 11L, address = "+15550002"),
                )

            val reconciledUris = mutableListOf<String>()
            val resolvedSms =
                resolveSingleMessageMetaIdForTrash(
                    messageId = "sms:42",
                    vaultTrashDao = dao,
                    reconcileSingleUri = { uri -> reconciledUris += uri },
                )
            val resolvedMms =
                resolveSingleMessageMetaIdForTrash(
                    messageId = "mms:99",
                    vaultTrashDao = dao,
                    reconcileSingleUri = { uri -> reconciledUris += uri },
                )

            assertEquals(smsId, resolvedSms)
            assertEquals(mmsId, resolvedMms)
            assertEquals(listOf("content://sms/42", "content://mms/99"), reconciledUris)
        }

    @Test
    fun resolveConversationMetaIdsBounded_isolatesThreadIdFromSharedSender_andSkipsFullReconcileWhenPresent() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val thread10Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 1L, threadId = 10L, address = "+15550100"),
                )
            val thread20Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 2L, threadId = 20L, address = "+15550100"),
                )

            val fullReconcileCalls = AtomicInteger(0)
            val selectedForThread10 =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15550100",
                    threadId = 10L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(listOf(thread10Id), selectedForThread10)
            assertEquals(0, fullReconcileCalls.get())

            val selectedByAddressFallback =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15550100",
                    threadId = -1L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(setOf(thread10Id, thread20Id), selectedByAddressFallback.toSet())
            assertEquals(0, fullReconcileCalls.get())

            // Missing thread triggers fallback reconcile once
            val missingResult =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15559999",
                    threadId = 999L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertTrue(missingResult.isEmpty())
            assertEquals(1, fullReconcileCalls.get())
        }

    @Test
    fun resolveThreadsMetaIdsBounded_usesIndexedQueries_preservesThreadIsolation_andAvoidsFullScanWhenPresent() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val thread10Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 11L, threadId = 10L, address = "+15550100"),
                )
            vaultDao.insertMessageMeta(
                sampleMeta(providerId = 12L, threadId = 20L, address = "+15550100"),
            )

            val fullReconcileCalls = AtomicInteger(0)
            val selected =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    threads = listOf(sampleThreadSummary(threadId = 10L, address = "+15550100")),
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(listOf(thread10Id), selected)
            assertEquals(0, fullReconcileCalls.get())

            val missingThread =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    threads = listOf(sampleThreadSummary(threadId = 777L, address = "+15557777")),
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertTrue(missingThread.isEmpty())
            assertEquals(1, fullReconcileCalls.get())
        }

    @Test
    fun resumeSyncCoordinator_skipsUnchangedFingerprint_andTriggersOnChangeOrError() =
        runBlocking {
            val coordinator = ResumeSyncCoordinator(minIntervalMs = 60_000L)
            val initialFp =
                TelephonyProviderFingerprint(
                    sms = TelephonyTableFingerprint(count = 10, latestId = 100L, latestDate = 1_000L),
                    mms = TelephonyTableFingerprint(count = 2, latestId = 20L, latestDate = 2_000L),
                )
            val changedFp =
                initialFp.copy(
                    sms = TelephonyTableFingerprint(count = 11, latestId = 101L, latestDate = 3_000L),
                )
            val fullSyncCount = AtomicInteger(0)

            // First resume runs full reconcile and records initial fingerprint
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 1_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { initialFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                ),
            )
            assertEquals(1, fullSyncCount.get())

            // Within cooldown window -> rejected before IO
            assertFalse(coordinator.tryClaimResumeSyncWindow(nowMs = 30_000L, roleRestored = false))

            // After cooldown elapsed with unchanged fingerprint -> skips full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 70_000L, roleRestored = false))
            assertFalse(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { initialFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                ),
            )
            assertEquals(1, fullSyncCount.get())

            // After cooldown elapsed with changed fingerprint -> runs full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 140_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { changedFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                ),
            )
            assertEquals(2, fullSyncCount.get())

            // Null fingerprint (query error) safely falls back to full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 210_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { null },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                ),
            )
            assertEquals(3, fullSyncCount.get())
        }

    @Test
    fun mainActivity_usesLazySecurityInjection_andAsyncIntegrityEvaluation() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val mainActivitySource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt",
            ).readText()

        assertTrue(
            "MainActivity must inject Lazy<AppSecurityPreferencesStore>",
            mainActivitySource.contains("lateinit var appSecurityPreferencesStore: Lazy<AppSecurityPreferencesStore>"),
        )
        assertTrue(
            "MainActivity must inject Lazy<LocalDeviceIntegrityDetector>",
            mainActivitySource.contains("lateinit var localDeviceIntegrityDetector: Lazy<LocalDeviceIntegrityDetector>"),
        )
        assertTrue(
            "MainActivity must evaluate localDeviceIntegrityDetector asynchronously inside produceState",
            mainActivitySource.contains("produceState(initialValue = DeviceIntegrityAssessment())") &&
                mainActivitySource.contains("localDeviceIntegrityDetector.get().assess()"),
        )
    }

    private fun sampleMeta(
        providerId: Long,
        protocol: MessageProtocol = MessageProtocol.SMS,
        threadId: Long,
        address: String,
    ): MessageMetaEntity =
        MessageMetaEntity(
            storageState = MessageStorageState.PROVIDER_BACKED,
            protocol = protocol,
            providerMessageId = providerId,
            threadId = threadId,
            address = address,
            timestampMillis = 1_700_000_000_000L + providerId,
            isRead = true,
            displayTitle = address,
            previewSummary = "Test message $providerId",
            createdAtMillis = 1_700_000_000_000L + providerId,
            updatedAtMillis = 1_700_000_000_000L + providerId,
        )

    private fun sampleThreadSummary(
        threadId: Long,
        address: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = address,
            displayTitle = address,
            avatarInitials = "TS",
            snippet = "Hello",
            isMms = false,
            timestampEpochMs = 1_700_000_000_000L,
            formattedTimestamp = "Now",
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PERSONAL,
        )
}
