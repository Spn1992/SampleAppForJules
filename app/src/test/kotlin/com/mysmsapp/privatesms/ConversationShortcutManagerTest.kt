package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashedThreadAddressProjection
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ConversationBubbleSupport
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationShortcutManagerTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConversationShortcutManager.clearAllShortcuts(context)
    }

    @After
    fun tearDown() {
        ConversationShortcutManager.clearAllShortcuts(context)
    }

    @Test
    fun selectCandidatesPrioritizesPinnedThenRecencyAndExcludesVaultedTrashedBlockedArchived() {
        val now = 1_760_000_000_000L
        val threads =
            listOf(
                sampleThread(threadId = 1L, sender = "+15550001", title = "Recent 1", ts = now + 1000L),
                sampleThread(threadId = 2L, sender = "+15550002", title = "Pinned Old", ts = now - 5000L, isPinned = true),
                sampleThread(threadId = 3L, sender = "+15550003", title = "Vaulted ID", ts = now + 9000L),
                sampleThread(threadId = 4L, sender = "+15550004", title = "Vaulted Addr", ts = now + 8000L),
                sampleThread(threadId = 5L, sender = "+15550005", title = "Trashed", ts = now + 7000L),
                sampleThread(threadId = 6L, sender = "+15550006", title = "Blocked", ts = now + 6000L),
                sampleThread(threadId = 7L, sender = "+15550007", title = "Archived", ts = now + 5000L).copy(isArchived = true),
                sampleThread(threadId = 8L, sender = "+15550008", title = "Recent 2", ts = now + 2000L),
                sampleThread(threadId = 9L, sender = "+15550009", title = "Recent 3", ts = now + 3000L),
                sampleThread(threadId = 10L, sender = "+15550010", title = "Recent 4", ts = now + 4000L),
            )

        val candidates =
            ConversationShortcutManager.selectCandidates(
                threads = threads,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
                vaultedThreadIds = setOf(3L),
                vaultedNormalizedAddresses = setOf(SenderAddressNormalizer.DEFAULT.normalize("+15550004")),
                trashedThreadIds = setOf(5L),
                isBlocked = { it.threadId == 6L },
                maxCount = 4,
            )

        assertEquals(listOf(2L, 10L, 9L, 8L), candidates.map { it.threadId })
        assertTrue(candidates.all { it.shortcutId.startsWith(LAUNCHER_CONVERSATION_SHORTCUT_PREFIX) })
    }

    @Test
    fun wholeAppLockOrUnhydratedAuthSuppressesAndClearsDynamicShortcuts() {
        val threads =
            listOf(
                sampleThread(threadId = 11L, sender = "+15550011", title = "Alice", ts = 1_760_000_000_000L),
            )

        val unlockedCandidates =
            ConversationShortcutManager.selectCandidates(
                threads = threads,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        assertEquals(1, unlockedCandidates.size)
        assertTrue(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = unlockedCandidates,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            ),
        )
        assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

        // Enabling Whole-App Lock suppresses selection and clears published shortcuts.
        assertTrue(
            ConversationShortcutManager
                .selectCandidates(
                    threads = threads,
                    isAppLockEnabled = true,
                    isAuthStateHydrated = true,
                ).isEmpty(),
        )
        assertTrue(
            ConversationShortcutManager
                .selectCandidates(
                    threads = threads,
                    isAppLockEnabled = false,
                    isAuthStateHydrated = false,
                ).isEmpty(),
        )
        assertFalse(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = unlockedCandidates,
                isAppLockEnabled = true,
                isAuthStateHydrated = true,
            ),
        )
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())
    }

    @Test
    fun shortcutIntentTargetsMainActivityWithExtraOpenConversation() {
        val intent =
            ConversationShortcutManager.buildConversationShortcutIntent(
                context = context,
                threadId = 77L,
                senderAddress = "+15559990000",
            )
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertTrue(intent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(77L, intent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
        assertEquals("+15559990000", intent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
    }

    @Test
    fun revokeConversationShortcutsRemovesLongLivedConvAndDisablesPinnedChatForTargetOnly() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        val lockedThreadId = 42L
        val lockedSender = "+15550004242"
        val otherThreadId = 84L
        val otherSender = "+15550008484"

        val lockedConvId = requireNotNull(ConversationBubbleSupport.shortcutIdForConversation(lockedThreadId, lockedSender))
        val lockedChatId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(lockedThreadId, lockedSender))
        val otherConvId = requireNotNull(ConversationBubbleSupport.shortcutIdForConversation(otherThreadId, otherSender))
        val otherChatId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(otherThreadId, otherSender))

        val lockedConv = buildTestShortcut(id = lockedConvId, label = "Vaulted Bubble", longLived = true)
        val otherConv = buildTestShortcut(id = otherConvId, label = "Active Bubble", longLived = true)
        val lockedPinnedChat = buildTestShortcut(id = lockedChatId, label = "Vaulted Chat")
        val otherPinnedChat = buildTestShortcut(id = otherChatId, label = "Active Chat")

        ShortcutManagerCompat.pushDynamicShortcut(context, lockedConv)
        ShortcutManagerCompat.pushDynamicShortcut(context, otherConv)
        ShortcutManagerCompat.requestPinShortcut(context, lockedPinnedChat, null)
        ShortcutManagerCompat.requestPinShortcut(context, otherPinnedChat, null)

        ConversationShortcutManager.revokeConversationShortcuts(
            context = context,
            threadIds = listOf(lockedThreadId),
            senderAddresses = listOf(lockedSender),
        )

        val remainingDynamicIds = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
        assertFalse("Locked conv_* shortcut must be removed", lockedConvId in remainingDynamicIds)
        assertTrue("Other conversation conv_* shortcut must remain active", otherConvId in remainingDynamicIds)
        assertTrue(
            "Locked pinned chat_* shortcut must be disabled",
            runCatching {
                shortcutManager.requestPinShortcut(lockedPinnedChat.toShortcutInfo(), null)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Other conversation pinned chat_* shortcut must remain active",
            shortcutManager.requestPinShortcut(otherPinnedChat.toShortcutInfo(), null),
        )
    }

    @Test
    fun syncDynamicShortcutsRevokesHiddenVaultedAndTrashedThreadsEvenWithActiveCandidates() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        val activeThread = sampleThread(threadId = 10L, sender = "+15550010", title = "Active", ts = 1_760_000_000_000L)
        val vaultedConvId = requireNotNull(ConversationBubbleSupport.shortcutIdForConversation(20L, "+15550020"))
        val trashedChatId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(30L, "+15550030"))

        val vaultedConv = buildTestShortcut(id = vaultedConvId, label = "Vaulted", longLived = true)
        val trashedPinned = buildTestShortcut(id = trashedChatId, label = "Trashed")
        ShortcutManagerCompat.pushDynamicShortcut(context, vaultedConv)
        ShortcutManagerCompat.requestPinShortcut(context, trashedPinned, null)

        val candidates =
            ConversationShortcutManager.selectCandidates(
                threads = listOf(activeThread),
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        assertTrue(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = candidates,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
                revokedThreadIds = listOf(20L, 30L),
                revokedSenderAddresses = listOf("+15550020", "+15550030"),
            ),
        )

        val remainingDynamicIds = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
        assertFalse("Vaulted conv_* shortcut must be revoked during sync", vaultedConvId in remainingDynamicIds)
        assertTrue(
            "Active candidate chat_* shortcut must remain published",
            candidates.single().shortcutId in remainingDynamicIds,
        )
        assertTrue(
            "Trashed pinned chat_* shortcut must be disabled during sync",
            runCatching {
                shortcutManager.requestPinShortcut(trashedPinned.toShortcutInfo(), null)
            }.exceptionOrNull() is IllegalArgumentException,
        )
    }

    @Test
    fun clearAllShortcutsRemovesChatAndConvShortcutsAndDisablesPinnedShortcuts() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        val dynamicChat = buildTestShortcut(id = "chat_dyn_1", label = "Alice Dynamic", longLived = true)
        val dynamicConv = buildTestShortcut(id = "conv_dyn_1", label = "Bob Dynamic", longLived = true)
        val pinnedChat = buildTestShortcut(id = "chat_pin_1", label = "Alice Pinned")
        val pinnedConv = buildTestShortcut(id = "conv_pin_1", label = "Bob Pinned")
        val otherPinned = buildTestShortcut(id = "other_9999", label = "Compose")

        ShortcutManagerCompat.pushDynamicShortcut(context, dynamicChat)
        ShortcutManagerCompat.pushDynamicShortcut(context, dynamicConv)
        ShortcutManagerCompat.requestPinShortcut(context, pinnedChat, null)
        ShortcutManagerCompat.requestPinShortcut(context, pinnedConv, null)
        ShortcutManagerCompat.requestPinShortcut(context, otherPinned, null)

        ConversationShortcutManager.clearAllShortcuts(context)

        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())

        // In Robolectric's ShadowShortcutManager, disabled pinned shortcuts are moved into
        // disabledPinnedShortcuts, causing subsequent requestPinShortcut calls for those IDs
        // to throw IllegalArgumentException while active pinned shortcuts continue to succeed.
        assertTrue(
            "chat_ pinned shortcut must be disabled by clearAllShortcuts",
            runCatching {
                shortcutManager.requestPinShortcut(pinnedChat.toShortcutInfo(), null)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "conv_ pinned shortcut must be disabled by clearAllShortcuts",
            runCatching {
                shortcutManager.requestPinShortcut(pinnedConv.toShortcutInfo(), null)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "Non-conversation pinned shortcut should remain active",
            shortcutManager.requestPinShortcut(otherPinned.toShortcutInfo(), null),
        )
    }

    @Test
    fun syncLauncherShortcutsReusesCachedBlockRuleMatcherUsesTrashProjectionAndSkipsUnchangedIpc() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                seedShortcutSyncDb(db, now)
                val realDao = db.vaultTrashDao()
                val projectionCalls = AtomicInteger(0)
                val guardedDao =
                    object : VaultTrashDao by realDao {
                        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> =
                            throw AssertionError("syncLauncherShortcuts must not call getMessagesByState($state)")

                        override suspend fun getDistinctTrashedThreadAddresses(): List<TrashedThreadAddressProjection> {
                            projectionCalls.incrementAndGet()
                            return realDao.getDistinctTrashedThreadAddresses()
                        }
                    }

                val sharedMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
                val firstCompiled = sharedMatcher.loadCompiledRules()
                val lastSignature = AtomicReference<LauncherShortcutSyncSignature?>(null)
                val syncIpcCalls = AtomicInteger(0)
                val clearCalls = AtomicInteger(0)
                val threads =
                    listOf(
                        sampleThread(threadId = 10L, sender = "+15550010", title = "Alice", ts = now + 1000L),
                        sampleThread(threadId = 20L, sender = "+15550020", title = "Vaulted", ts = now + 2000L),
                        sampleThread(threadId = 30L, sender = "+15550030", title = "Trashed", ts = now + 3000L),
                        sampleThread(threadId = 40L, sender = "SPAM-BLOCKED", title = "Spam", ts = now + 4000L),
                    )

                suspend fun runSync(isLocked: Boolean) {
                    syncLauncherShortcuts(
                        context = context,
                        threads = threads,
                        isAppLockEnabled = isLocked,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { guardedDao },
                        blockRuleMatcherProvider = { sharedMatcher },
                        lastSyncedSignature = lastSignature,
                        onClearAllShortcuts = { ctx ->
                            clearCalls.incrementAndGet()
                            ConversationShortcutManager.clearAllShortcuts(ctx)
                        },
                        onSyncDynamicShortcuts = { ctx, candidates, appLockEnabled, authHydrated, revokedIds, revokedSenders ->
                            syncIpcCalls.incrementAndGet()
                            ConversationShortcutManager.syncDynamicShortcuts(
                                context = ctx,
                                candidates = candidates,
                                isAppLockEnabled = appLockEnabled,
                                isAuthStateHydrated = authHydrated,
                                revokedThreadIds = revokedIds,
                                revokedSenderAddresses = revokedSenders,
                            )
                        },
                    )
                }

                repeat(10) { runSync(isLocked = false) }
                assertEquals("Lightweight TRASH_OWNED projection must be queried on each sync", 10, projectionCalls.get())
                assertEquals("Unchanged shortcut signature must invoke setDynamicShortcuts IPC only once", 1, syncIpcCalls.get())
                assertEquals(0, clearCalls.get())
                assertSame("Shared BlockRuleMatcher must reuse cached rules", firstCompiled, sharedMatcher.loadCompiledRules())
                assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

                runSync(isLocked = true)
                assertEquals(1, clearCalls.get())
                assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())

                runSync(isLocked = false)
                assertEquals(2, syncIpcCalls.get())
                assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)
            } finally {
                db.close()
            }
        }

    @Test
    fun syncLauncherShortcutsExcludesPreRegisteredVaultContact() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact("+15550099", "Vault PreReg", now)
                val synced =
                    syncLauncherShortcuts(
                        context = context,
                        threads =
                            listOf(
                                sampleThread(threadId = 10L, sender = "+15550010", title = "Alice", ts = now + 1000L),
                                sampleThread(threadId = 99L, sender = "+1 (555) 0099", title = "Vault PreReg", ts = now + 5000L),
                            ),
                        isAppLockEnabled = false,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { db.vaultTrashDao() },
                        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                        lastSyncedSignature = AtomicReference(null),
                        vaultMembershipResolverProvider = { VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()) },
                    )
                assertTrue(synced)
                val published = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertEquals(1, published.size)
                assertEquals("Alice", published.single().shortLabel.toString())
            } finally {
                db.close()
            }
        }

    @Test
    fun syncLauncherShortcutsFailsClosedOnCorruptedPreRegisteredMetadata() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                        metadataValue = "{not-valid-json",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now + 10_000L,
                    ),
                )
                val clearCalls = AtomicInteger(0)
                val synced =
                    syncLauncherShortcuts(
                        context = context,
                        threads = listOf(sampleThread(threadId = 10L, sender = "+15550010", title = "Alice", ts = now + 1000L)),
                        isAppLockEnabled = false,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { db.vaultTrashDao() },
                        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                        lastSyncedSignature = AtomicReference(null),
                        onClearAllShortcuts = { ctx ->
                            clearCalls.incrementAndGet()
                            ConversationShortcutManager.clearAllShortcuts(ctx)
                        },
                        vaultMembershipResolverProvider = { VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()) },
                    )
                assertFalse(synced)
                assertEquals(1, clearCalls.get())
                assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun syncLauncherShortcutsExemptsSavedContactsFromBodyRulesAndSkipsContactLookupForSenderOnlyRules() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                val savedSender = "+15550081"
                val unsavedSender = "+15550082"
                val batchCalls = AtomicInteger(0)
                val fakeContacts =
                    object : ContactsResolver {
                        override fun hasReadContactsPermission(): Boolean = true

                        override fun lookupByPhoneNumber(address: String): ContactSummary? =
                            if (address == savedSender) ContactSummary(displayName = "Alice", phoneNumber = address) else null

                        override fun searchContacts(
                            query: String,
                            limit: Int,
                        ): List<ContactSummary> = emptyList()

                        override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                            batchCalls.incrementAndGet()
                            return addresses.distinct().associateWith { it == savedSender }
                        }
                    }

                // Phase 1: sender-only rule -> must skip ContactsResolver
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-sender",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "SPAM-ONLY",
                        normalizedPattern = "spam-only",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val threads =
                    listOf(
                        sampleThread(threadId = 81L, sender = savedSender, title = "Alice", ts = now + 2_000L)
                            .copy(snippet = "Instant loan question"),
                        sampleThread(threadId = 82L, sender = unsavedSender, title = "Spammer", ts = now + 1_000L)
                            .copy(snippet = "Instant loan offer"),
                    )
                syncLauncherShortcuts(
                    context = context,
                    threads = threads,
                    isAppLockEnabled = false,
                    isAuthStateHydrated = true,
                    vaultTrashDaoProvider = { db.vaultTrashDao() },
                    blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                    lastSyncedSignature = AtomicReference(null),
                    contactsResolverProvider = { fakeContacts },
                )
                assertEquals("Sender-only rules must not query ContactsResolver", 0, batchCalls.get())
                assertEquals(2, ShortcutManagerCompat.getDynamicShortcuts(context).size)

                // Phase 2: add KEYWORD rule -> saved contact stays published, unsaved sender is excluded
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-kw",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "instant loan",
                        normalizedPattern = "instant loan",
                        createdAtEpochMillis = now + 1L,
                        updatedAtEpochMillis = now + 1L,
                    ),
                )
                syncLauncherShortcuts(
                    context = context,
                    threads = threads,
                    isAppLockEnabled = false,
                    isAuthStateHydrated = true,
                    vaultTrashDaoProvider = { db.vaultTrashDao() },
                    blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                    lastSyncedSignature = AtomicReference(null),
                    contactsResolverProvider = { fakeContacts },
                )
                assertEquals(1, batchCalls.get())
                val published = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertEquals(listOf("Alice"), published.map { it.shortLabel.toString() })
            } finally {
                db.close()
            }
        }

    private suspend fun seedShortcutSyncDb(
        db: PrivateSmsDatabase,
        now: Long,
    ) {
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(threadId = 20L, normalizedAddressKey = "+15550020", lockedAtMillis = now),
        )
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 300L,
                threadId = 30L,
                address = "+15550030",
                displayTitle = "+15550030",
                previewSummary = "Trashed",
                isRead = false,
                timestampMillis = now,
                storageState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
        db.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "block-1",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "SPAM-BLOCKED",
                normalizedPattern = "spam-blocked",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private fun buildTestShortcut(
        id: String,
        label: String,
        longLived: Boolean = false,
    ): ShortcutInfoCompat =
        ShortcutInfoCompat
            .Builder(context, id)
            .setShortLabel(label)
            .setIcon(IconCompat.createWithResource(context, android.R.drawable.sym_action_chat))
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
            .setLongLived(longLived)
            .build()

    private fun sampleThread(
        threadId: Long,
        sender: String,
        title: String,
        ts: Long,
        isPinned: Boolean = false,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = title,
            avatarInitials = title.take(2).uppercase(),
            snippet = "Snippet $threadId",
            timestampEpochMs = ts,
            formattedTimestamp = "10:00 AM",
            category = SmsCategory.PERSONAL,
            unreadCount = 1,
            isMms = false,
            isPinned = isPinned,
            isArchived = false,
        )
}
