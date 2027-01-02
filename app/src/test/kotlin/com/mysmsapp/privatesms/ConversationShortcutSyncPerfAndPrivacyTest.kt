package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationShortcutSyncPerfAndPrivacyTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
    }

    @Test
    @Suppress("LongMethod")
    fun selectCandidatesAndSyncLauncherShortcuts_evaluateBlockAndContactsLazilyOnLargeInbox() =
        runBlocking {
            val now = 1_760_000_000_000L
            val threads =
                (1..1_000).map { index ->
                    val isTopPinned = index == 10 || index == 20
                    val isTopBlocked = index == 1_000
                    sampleThread(
                        threadId = index.toLong(),
                        sender = "+155501%04d".format(index),
                        title = "Contact $index",
                        ts = now + index * 1_000L,
                        isPinned = isTopPinned,
                    ).copy(
                        snippet = if (isTopBlocked) "Instant loan spam" else "Hello $index",
                    )
                }

            val isBlockedEvalCount = AtomicInteger(0)
            val selected =
                ConversationShortcutManager.selectCandidates(
                    threads = threads,
                    isAppLockEnabled = false,
                    isAuthStateHydrated = true,
                    isBlocked = { thread ->
                        isBlockedEvalCount.incrementAndGet()
                        thread.threadId == 1_000L
                    },
                    maxCount = 4,
                )
            assertEquals(listOf(20L, 10L, 999L, 998L), selected.map { it.threadId })
            assertEquals(
                "selectCandidates must stop evaluating isBlocked once 4 eligible shortcuts are collected",
                5,
                isBlockedEvalCount.get(),
            )

            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-kw-large",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "instant loan",
                        normalizedPattern = "instant loan",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val contactLookupCalls = AtomicInteger(0)
                val contactAddressesQueried = AtomicInteger(0)
                val countingContacts =
                    object : ContactsResolver {
                        override fun hasReadContactsPermission(): Boolean = true

                        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                        override fun searchContacts(
                            query: String,
                            limit: Int,
                        ): List<ContactSummary> = emptyList()

                        override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                            contactLookupCalls.incrementAndGet()
                            contactAddressesQueried.addAndGet(addresses.size)
                            return addresses.associateWith { false }
                        }
                    }

                val startNanos = System.nanoTime()
                val synced =
                    syncLauncherShortcuts(
                        context = context,
                        threads = threads,
                        isAppLockEnabled = false,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { db.vaultTrashDao() },
                        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                        lastSyncedSignature = AtomicReference(null),
                        contactsResolverProvider = { countingContacts },
                    )
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                assertTrue(synced)
                assertEquals(
                    "syncLauncherShortcuts must query ContactsResolver only for the 5 top-ranked candidates evaluated",
                    5,
                    contactLookupCalls.get(),
                )
                assertEquals(5, contactAddressesQueried.get())
                assertTrue("1,000-thread shortcut sync should remain fast (< 5000ms), was ${elapsedMs}ms", elapsedMs < 5_000L)
                val published = ShortcutManagerCompat.getDynamicShortcuts(context).sortedBy { it.rank }
                assertEquals(
                    listOf("Contact 20", "Contact 10", "Contact 999", "Contact 998"),
                    published.map { it.shortLabel.toString() },
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun syncLauncherShortcuts_excludesTrashedNormalizedAddressAcrossDifferentThreadIds() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                seedShortcutSyncDb(db, now)
                val synced =
                    syncLauncherShortcuts(
                        context = context,
                        threads =
                            listOf(
                                sampleThread(threadId = 10L, sender = "+15550010", title = "Alice", ts = now + 1_000L),
                                sampleThread(threadId = 130L, sender = "+1 (555) 0030", title = "Trashed Sender Alias", ts = now + 9_000L),
                            ),
                        isAppLockEnabled = false,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { db.vaultTrashDao() },
                        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                        lastSyncedSignature = AtomicReference(null),
                    )
                assertTrue(synced)
                val published = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertEquals(listOf("Alice"), published.map { it.shortLabel.toString() })
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun syncLauncherShortcuts_filtersGroupMmsParticipantsInBatchAndRevokesDisqualifiedGroups() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                seedShortcutSyncDb(db, now)
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-group-kw",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "secret promo",
                        normalizedPattern = "secret promo",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
                val vaultedGroupId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(201L, "+15550201"))
                val trashedGroupId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(202L, "+15550202"))
                val blockedGroupId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(203L, "+15550203"))
                val bodyBlockedGroupId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(204L, "+15550204"))
                val vaultedPinned = buildTestShortcut(id = vaultedGroupId, label = "Vaulted Group")
                val trashedPinned = buildTestShortcut(id = trashedGroupId, label = "Trashed Group")
                val blockedPinned = buildTestShortcut(id = blockedGroupId, label = "Blocked Group")
                val bodyBlockedPinned = buildTestShortcut(id = bodyBlockedGroupId, label = "Body Blocked Group")
                ShortcutManagerCompat.requestPinShortcut(context, vaultedPinned, null)
                ShortcutManagerCompat.requestPinShortcut(context, trashedPinned, null)
                ShortcutManagerCompat.requestPinShortcut(context, blockedPinned, null)
                ShortcutManagerCompat.requestPinShortcut(context, bodyBlockedPinned, null)

                val batchCalls = AtomicInteger(0)
                val savedSenders = setOf("+15550205", "+15550206")
                val fakeContacts =
                    object : ContactsResolver {
                        override fun hasReadContactsPermission(): Boolean = true

                        override fun lookupByPhoneNumber(address: String): ContactSummary? =
                            if (address in savedSenders) ContactSummary(displayName = "Saved", phoneNumber = address) else null

                        override fun searchContacts(
                            query: String,
                            limit: Int,
                        ): List<ContactSummary> = emptyList()

                        override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> =
                            addresses.distinct().associateWith { it in savedSenders }
                    }

                val threads =
                    listOf(
                        sampleThread(201L, "+15550201", "Group Vaulted", now + 6_000L).copy(isMms = true),
                        sampleThread(202L, "+15550202", "Group Trashed", now + 5_000L).copy(isMms = true),
                        sampleThread(203L, "+15550203", "Group Blocked", now + 4_000L).copy(isMms = true),
                        sampleThread(204L, "+15550204", "Group Body Blocked", now + 3_000L).copy(
                            isMms = true,
                            snippet = "secret promo deal",
                        ),
                        sampleThread(205L, "+15550205", "Group Safe Saved", now + 2_000L).copy(
                            isMms = true,
                            snippet = "secret promo deal",
                        ),
                    )
                val participantsByThread =
                    mapOf(
                        201L to listOf("+15550201", "+1 (555) 0020", "+15559999"),
                        202L to listOf("+15550202", "+15550030", "+15559999"),
                        203L to listOf("+15550203", "SPAM-BLOCKED", "+15559999"),
                        204L to listOf("+15550204", "+15550299", "+15559999"),
                        205L to listOf("+15550205", "+15550206", "+15559999"),
                    )
                val revokedIdsCaptured = AtomicReference<Set<Long>>(emptySet())
                val synced =
                    syncLauncherShortcuts(
                        context = context,
                        threads = threads,
                        isAppLockEnabled = false,
                        isAuthStateHydrated = true,
                        vaultTrashDaoProvider = { db.vaultTrashDao() },
                        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                        lastSyncedSignature = AtomicReference(null),
                        onSyncDynamicShortcuts = { ctx, candidates, appLockEnabled, authHydrated, revokedIds, revokedSenders ->
                            revokedIdsCaptured.set(revokedIds.toSet())
                            ConversationShortcutManager.syncDynamicShortcuts(
                                context = ctx,
                                candidates = candidates,
                                isAppLockEnabled = appLockEnabled,
                                isAuthStateHydrated = authHydrated,
                                revokedThreadIds = revokedIds,
                                revokedSenderAddresses = revokedSenders,
                            )
                        },
                        contactsResolverProvider = { fakeContacts },
                        threadParticipantsBatchLoader = { requestedIds ->
                            batchCalls.incrementAndGet()
                            participantsByThread.filterKeys { it in requestedIds }
                        },
                        selfNumbersProvider = { listOf("+15559999") },
                    )
                assertTrue(synced)
                assertEquals("Group MMS participants must be loaded in a single batch call", 1, batchCalls.get())
                val published = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertEquals(listOf("Group Safe Saved"), published.map { it.shortLabel.toString() })
                val revoked = revokedIdsCaptured.get()
                assertTrue(201L in revoked)
                assertTrue(202L in revoked)
                assertTrue(203L in revoked)
                assertTrue(204L in revoked)
                assertFalse(205L in revoked)
                for (disabledShortcut in listOf(vaultedPinned, trashedPinned, blockedPinned, bodyBlockedPinned)) {
                    assertTrue(
                        "Disqualified Group MMS pinned shortcut ${disabledShortcut.id} must be disabled",
                        runCatching {
                            shortcutManager.requestPinShortcut(disabledShortcut.toShortcutInfo(), null)
                        }.exceptionOrNull() is IllegalArgumentException,
                    )
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun syncLauncherShortcuts_failsClosedAndRevokesGroupMmsOnMissingFailingOrEmptyParticipantLoader() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                val safeSms = sampleThread(301L, "+15550301", "Safe SMS", now + 1_000L)
                val groupMms = sampleThread(302L, "+15550302", "Group MMS", now + 2_000L).copy(isMms = true)
                val cases: List<Pair<String, (suspend (Collection<Long>) -> Map<Long, List<String>>)?>> =
                    listOf(
                        "missing loader" to null,
                        "throwing loader" to { throw SecurityException("denied") },
                        "empty participants" to { mapOf(302L to emptyList()) },
                        "self-only participants" to { mapOf(302L to listOf("+15559999")) },
                    )
                for ((label, loader) in cases) {
                    val revoked = AtomicReference<Set<Long>>(emptySet())
                    val synced =
                        syncLauncherShortcuts(
                            context = context,
                            threads = listOf(safeSms, groupMms),
                            isAppLockEnabled = false,
                            isAuthStateHydrated = true,
                            vaultTrashDaoProvider = { db.vaultTrashDao() },
                            blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
                            lastSyncedSignature = AtomicReference(null),
                            onSyncDynamicShortcuts = { ctx, candidates, appLockEnabled, authHydrated, revokedIds, revokedSenders ->
                                revoked.set(revokedIds.toSet())
                                ConversationShortcutManager.syncDynamicShortcuts(
                                    context = ctx,
                                    candidates = candidates,
                                    isAppLockEnabled = appLockEnabled,
                                    isAuthStateHydrated = authHydrated,
                                    revokedThreadIds = revokedIds,
                                    revokedSenderAddresses = revokedSenders,
                                )
                            },
                            threadParticipantsBatchLoader = loader,
                            selfNumbersProvider = { listOf("+15559999") },
                        )
                    assertTrue("Safe SMS should still sync for $label", synced)
                    assertEquals(
                        "Group MMS must fail closed for $label",
                        listOf("Safe SMS"),
                        ShortcutManagerCompat.getDynamicShortcuts(context).map { it.shortLabel.toString() },
                    )
                    assertTrue("Disqualified Group MMS must be revoked for $label", 302L in revoked.get())
                }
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
