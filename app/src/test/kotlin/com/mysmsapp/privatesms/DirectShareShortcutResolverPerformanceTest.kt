package com.mysmsapp.privatesms

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.DirectShareThreadSummaryProjection
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashedThreadAddressProjection
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DirectShareShortcutResolverPerformanceTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    @Suppress("LongMethod")
    fun resolveDirectShareShortcutRecipient_usesNarrowProjectionTargetedTrashAndO1ContactsOnLargeInbox() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                val entities =
                    (1..1_000).map { index ->
                        InboxThreadSummaryEntity(
                            threadKey = "thread:$index",
                            threadId = index.toLong(),
                            latestMessageRowId = index * 10L,
                            latestMessageIsMms = false,
                            senderAddress = "+155510%04d".format(index),
                            snippet = "Hello from thread $index",
                            timestampEpochMs = now + index * 1_000L,
                            latestMessageIsRead = true,
                            subId = 1,
                            mmsDownloadState = "NONE",
                            unreadCount = 0,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = now + index * 1_000L,
                        )
                    }
                db.inboxThreadSummaryDao().upsertAll(entities)
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 999_001L,
                        threadId = 999_001L,
                        address = "+15559990001",
                        displayTitle = "+15559990001",
                        previewSummary = "Trashed",
                        isRead = true,
                        timestampMillis = now,
                        storageState = MessageStorageState.TRASH_OWNED,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "kw-direct-share-large",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "instant loan",
                        normalizedPattern = "instant loan",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )

                val realSummaryDao = db.inboxThreadSummaryDao()
                val narrowProjectionCalls = AtomicInteger(0)
                val guardedSummaryDao =
                    object : InboxThreadSummaryDao by realSummaryDao {
                        override suspend fun getAll(): List<InboxThreadSummaryEntity> =
                            throw AssertionError("Direct Share must use narrow getDirectShareSummaries() instead of getAll()")

                        override suspend fun getDirectShareSummaries(): List<DirectShareThreadSummaryProjection> {
                            narrowProjectionCalls.incrementAndGet()
                            return realSummaryDao.getDirectShareSummaries()
                        }
                    }

                val realVaultDao = db.vaultTrashDao()
                val vaultDaoProviderCalls = AtomicInteger(0)
                val guardedVaultDao =
                    object : VaultTrashDao by realVaultDao {
                        override suspend fun getDistinctTrashedThreadAddresses(): List<TrashedThreadAddressProjection> =
                            throw AssertionError(
                                "Direct Share must use targeted trash lookup instead of getDistinctTrashedThreadAddresses()",
                            )
                    }

                val matcherProviderCalls = AtomicInteger(0)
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

                        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

                        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                            contactLookupCalls.incrementAndGet()
                            contactAddressesQueried.addAndGet(addresses.size)
                            return addresses.associateWith { false }
                        }
                    }

                val sharedMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
                val sources =
                    DirectShareLookupSources(
                        inboxThreadSummaryDaoProvider = { guardedSummaryDao },
                        vaultTrashDaoProvider = {
                            vaultDaoProviderCalls.incrementAndGet()
                            guardedVaultDao
                        },
                        blockRuleMatcherProvider = {
                            matcherProviderCalls.incrementAndGet()
                            sharedMatcher
                        },
                        vaultMembershipResolverProvider = { VaultMembershipResolver(guardedVaultDao, db.appMetadataDao()) },
                        contactsResolverProvider = { countingContacts },
                    )
                val policy =
                    DirectShareResolutionPolicy(
                        isAuthStateHydrated = true,
                        isAppLocked = false,
                        isAppLockEnabled = false,
                        hasPinStorageReadError = false,
                        isDecoyVaultActive = false,
                        isDisguisedLauncherAliasActive = false,
                    )

                // 1. Unmatched shortcut ID must return "" without touching VaultTrashDao, BlockRuleMatcher, or ContactsResolver
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient("chat_0000000000000000", policy, sources),
                )
                assertEquals(1, narrowProjectionCalls.get())
                assertEquals("Unmatched shortcut ID must not touch VaultTrashDao", 0, vaultDaoProviderCalls.get())
                assertEquals("Unmatched shortcut ID must not touch BlockRuleMatcher", 0, matcherProviderCalls.get())
                assertEquals("Unmatched shortcut ID must not touch ContactsResolver", 0, contactLookupCalls.get())

                // 2. Matched non-MMS shortcut ID must resolve with at most 1 ContactsResolver lookup
                val targetSender = "+1555100500"
                val targetShortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(500L, targetSender))
                val startNanos = System.nanoTime()
                val resolved = resolveDirectShareShortcutRecipient(targetShortcutId, policy, sources)
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                assertEquals(targetSender, resolved)
                assertEquals(2, narrowProjectionCalls.get())
                assertEquals(1, vaultDaoProviderCalls.get())
                assertEquals(1, matcherProviderCalls.get())
                assertEquals("Single-sender Direct Share match must do at most 1 contact lookup", 1, contactLookupCalls.get())
                assertEquals(1, contactAddressesQueried.get())
                assertTrue("1,000-thread Direct Share resolution should remain fast (< 5000ms), was ${elapsedMs}ms", elapsedMs < 5_000L)
            } finally {
                db.close()
            }
        }
}
