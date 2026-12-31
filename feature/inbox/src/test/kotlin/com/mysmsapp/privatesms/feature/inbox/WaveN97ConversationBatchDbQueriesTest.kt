package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN97ConversationBatchDbQueriesTest {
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
    @Suppress("LongMethod")
    fun `opening conversation with 2 SIM slots and 500 trusted senders uses batched getByKeys and indexed trusted lookup`() =
        runBlocking {
            val threadId = 42L
            val untrustedSender = "+919820199999"
            val now = System.currentTimeMillis()
            val futureSnooze = now + 3_600_000L
            val canonicalKey = PerThreadNotificationChannelManager.canonicalThreadKey(threadId, untrustedSender) ?: "thread:$threadId"
            val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadId, untrustedSender)

            val metadataValues =
                mapOf(
                    SmsSignatureResolver.KEY_SIGNATURE_ENABLED to "true",
                    SmsSignatureResolver.KEY_GLOBAL_SIGNATURE to "Sent privately",
                    SmsSignatureResolver.simSignatureKey(1) to "SIM 1 Sig",
                    SmsSignatureResolver.simSignatureKey(2) to "SIM 2 Sig",
                    TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                    KEY_CHAT_FONT_SCALE to "1.25",
                    snoozeKeys.first() to futureSnooze.toString(),
                    "chat_notif_mode:thread:$threadId" to "PRIORITY",
                    "chat_theme_color:$canonicalKey" to ChatThemeColor.OCEAN.name,
                    PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI to "false",
                    buildGroupCustomNameMetadataKey(canonicalKey) to "Family Thread",
                )
            val metadataDao = CountingAppMetadataDao(metadataValues, now)
            val trustedRows =
                (1..500).map { index ->
                    val rawAddress = "+9198000${index.toString().padStart(5, '0')}"
                    TrustedSenderEntity(
                        trustedId = "trusted-$index",
                        displayAddress = rawAddress,
                        normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(rawAddress),
                        createdAtEpochMillis = now - index,
                        updatedAtEpochMillis = now - index,
                    )
                }
            val trustedSenderDao = CountingTrustedSenderDao(trustedRows)
            val twoSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = 1

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "Carrier A",
                                isDefaultSms = true,
                            ),
                            ActiveSimSlot(
                                subscriptionId = 2,
                                simSlotIndex = 1,
                                displayName = "SIM 2",
                                carrierName = "Carrier B",
                                isDefaultSms = false,
                            ),
                        )
                }

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    activeSimProvider = twoSimProvider,
                    appMetadataDao = metadataDao,
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    trustedSenderDao = trustedSenderDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = untrustedSender, threadId = threadId)
            waitUntil {
                vm.uiState.value.chatThemeColor == ChatThemeColor.OCEAN &&
                    vm.uiState.value.customGroupName == "Family Thread" &&
                    vm.uiState.value.snoozedUntilEpochMillis == futureSnooze &&
                    vm.uiState.value.perSimSignatures.size == 2 &&
                    trustedSenderDao.existsCalls.get() >= 1
            }

            assertEquals("appMetadataDao.getByKey must not be called on conversation open", 0, metadataDao.getByKeyCalls.get())
            assertTrue(
                "Expected KEY_KEEP_ARCHIVED_CHATS_ARCHIVED to be queried via batched getByKeys",
                metadataDao.getByKeysBatches.any { it.contains(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED) },
            )
            val coreBatchCalls =
                metadataDao.getByKeysBatches.count { batch ->
                    batch.contains(SmsSignatureResolver.KEY_SIGNATURE_ENABLED) ||
                        batch.any { it.startsWith("chat_snooze:") } ||
                        batch.any { it.startsWith("chat_notif_mode:") } ||
                        batch.contains(PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI)
                }
            assertTrue(
                "Expected at most 4 core metadata getByKeys calls (actual=$coreBatchCalls)",
                coreBatchCalls in 1..4,
            )
            assertEquals("trustedSenderDao.getAll() must never be called for untrusted senders", 0, trustedSenderDao.getAllCalls.get())
            assertEquals(1, trustedSenderDao.existsCalls.get())

            val state = vm.uiState.value
            assertTrue(state.isSignatureEnabled)
            assertEquals("Sent privately", state.globalSignature)
            assertEquals(mapOf(1 to "SIM 1 Sig", 2 to "SIM 2 Sig"), state.perSimSignatures)
            assertTrue(state.simpleCharactersEnabled)
            assertEquals(1.25f, state.chatFontScale, 0.001f)
            assertEquals(futureSnooze, state.snoozedUntilEpochMillis)
            assertEquals(ChatNotificationMode.PRIORITY, state.chatNotificationMode)
            assertEquals(ChatThemeColor.OCEAN, state.chatThemeColor)
            assertFalse(state.showIphoneReactionsAsEmoji)
            assertEquals("Family Thread", state.customGroupName)
            assertFalse(state.isMarkedNotSpam)
        }

    @Test
    fun `opening conversation for trusted sender matches via indexed existsByNormalizedAddress without getAll scan`() =
        runBlocking {
            val threadId = 43L
            val now = System.currentTimeMillis()
            val canonicalTrusted = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201-44120")
            val trustedSenderDao =
                CountingTrustedSenderDao(
                    listOf(
                        TrustedSenderEntity(
                            trustedId = "trusted-match",
                            displayAddress = "+91 98201-44120",
                            normalizedAddress = canonicalTrusted,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                )
            val metadataDao = CountingAppMetadataDao(emptyMap(), now)

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    appMetadataDao = metadataDao,
                    trustedSenderDao = trustedSenderDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+91 (98201) 44120", threadId = threadId)
            waitUntil { vm.uiState.value.isMarkedNotSpam }

            assertEquals(0, metadataDao.getByKeyCalls.get())
            assertEquals(0, trustedSenderDao.getAllCalls.get())
            assertEquals(1, trustedSenderDao.existsCalls.get())
            assertTrue(vm.uiState.value.isMarkedNotSpam)
        }

    @Test
    fun `opening conversation survives failing promo opt-out DAO reads and writes without crashing`() =
        runBlocking {
            val threadId = 44L
            val sender = "+919820144121"
            val failingMetadataDao =
                object : AppMetadataDao {
                    val getByKeyCalls = AtomicInteger(0)

                    override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                        if (key.startsWith("promo_opt_out:")) {
                            kotlinx.coroutines.flow.flow {
                                error("disk full")
                            }
                        } else {
                            flowOf(null)
                        }

                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        getByKeyCalls.incrementAndGet()
                        return null
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = emptyList()

                    override suspend fun getByKeyPrefixRange(
                        prefixStart: String,
                        prefixEnd: String,
                    ): List<AppMetadataEntity> = error("disk full")

                    override suspend fun upsert(entity: AppMetadataEntity) = error("disk full")

                    override suspend fun deleteByKey(key: String) = error("disk full")
                }

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    appMetadataDao = failingMetadataDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = sender, threadId = threadId)
            waitUntil { vm.uiState.value.threadId == threadId }

            assertEquals(0, failingMetadataDao.getByKeyCalls.get())
            assertEquals(null, vm.uiState.value.promoOptOutRecord)
        }

    private suspend fun waitUntil(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class CountingAppMetadataDao(
        private val values: Map<String, String>,
        private val now: Long,
    ) : AppMetadataDao {
        val getByKeyCalls = AtomicInteger(0)
        val getByKeysCalls = AtomicInteger(0)
        val getByKeysBatches = CopyOnWriteArrayList<List<String>>()

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            getByKeyCalls.incrementAndGet()
            return values[key]?.let {
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = it,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            }
        }

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
            getByKeysCalls.incrementAndGet()
            val distinctKeys = keys.distinct()
            getByKeysBatches.add(distinctKeys)
            return distinctKeys.mapNotNull { key ->
                values[key]?.let {
                    AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = it,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                }
            }
        }

        override suspend fun upsert(entity: AppMetadataEntity) = Unit

        override suspend fun deleteByKey(key: String) = Unit
    }

    private class CountingTrustedSenderDao(
        private val rows: List<TrustedSenderEntity>,
    ) : TrustedSenderDao {
        val getAllCalls = AtomicInteger(0)
        val existsCalls = AtomicInteger(0)
        private val normalizedSet = rows.map { it.normalizedAddress }.toHashSet()

        override fun observeAll(): Flow<List<TrustedSenderEntity>> = flowOf(rows)

        override suspend fun getAll(): List<TrustedSenderEntity> {
            getAllCalls.incrementAndGet()
            return rows
        }

        override suspend fun upsert(entity: TrustedSenderEntity) = Unit

        override suspend fun upsertAll(entities: List<TrustedSenderEntity>) = Unit

        override suspend fun deleteById(trustedId: String): Int = 0

        override suspend fun deleteByIdsChunk(trustedIds: List<String>): Int = 0

        override suspend fun deleteAll(): Int = 0

        override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean {
            existsCalls.incrementAndGet()
            return normalizedAddress in normalizedSet
        }
    }
}
