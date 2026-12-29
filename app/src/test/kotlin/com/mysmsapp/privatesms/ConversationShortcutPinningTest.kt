package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ShortcutManager
import android.os.Build
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationShortcutPinningTest {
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
    fun requestPinConversationShortcut_pinsEligibleThreadAndRevokesOnVaultOrTrash() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        assertTrue(ConversationShortcutManager.canRequestPinShortcut(context))

        val result =
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = 55L,
                senderAddress = "+15550005555",
                displayTitle = "Priya",
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )

        assertEquals(PinConversationShortcutResult.PINNED, result)
        val expectedId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(55L, "+15550005555"))
        val pinnedIds =
            ShortcutManagerCompat
                .getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .map { it.id }
        assertTrue("Pinned shortcut should be registered on supported launcher", expectedId in pinnedIds)

        ConversationShortcutManager.revokeConversationShortcuts(
            context = context,
            threadIds = listOf(55L),
            senderAddresses = listOf("+15550005555"),
        )
        val pinnedShortcut = shortcutManager.pinnedShortcuts.first { it.id == expectedId }
        assertTrue(
            "Pinned shortcut must be disabled after vault/trash revocation",
            runCatching {
                shortcutManager.requestPinShortcut(pinnedShortcut, null)
            }.exceptionOrNull() is IllegalArgumentException,
        )
    }

    @Test
    fun requestPinConversationShortcut_returnsUnsupportedWhenLauncherDoesNotSupportPinning() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        Shadows.shadowOf(shortcutManager).setIsRequestPinShortcutSupported(false)

        assertFalse(ConversationShortcutManager.canRequestPinShortcut(context))
        val result =
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = 56L,
                senderAddress = "+15550005656",
                displayTitle = "Alex",
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        assertEquals(PinConversationShortcutResult.UNSUPPORTED_LAUNCHER, result)
    }

    @Test
    fun requestPinConversationShortcut_suppressesUnderWholeAppLockOrUnhydratedAuth() {
        assertEquals(
            PinConversationShortcutResult.SUPPRESSED,
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = 60L,
                senderAddress = "+15550006060",
                displayTitle = "Locked",
                isAppLockEnabled = true,
                isAuthStateHydrated = true,
            ),
        )
        assertEquals(
            PinConversationShortcutResult.SUPPRESSED,
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = 60L,
                senderAddress = "+15550006060",
                displayTitle = "Unhydrated",
                isAppLockEnabled = false,
                isAuthStateHydrated = false,
            ),
        )
        assertEquals(
            PinConversationShortcutResult.SUPPRESSED,
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = 60L,
                senderAddress = "+15550006060",
                displayTitle = "ReadError",
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
                hasPinStorageReadError = true,
            ),
        )
    }

    @Test
    fun requestPinConversationShortcut_rejectsVaultedTrashedBlockedAndBlankThreads() {
        val normalizedVaulted = SenderAddressNormalizer.DEFAULT.normalize("+15550007070")
        assertIneligiblePin(threadId = 70L, sender = "+15550007070", title = "Vault Owned", isVaultOwned = true)
        assertIneligiblePin(threadId = 71L, sender = "+15550007171", title = "Vaulted ID", vaultedIds = setOf(71L))
        assertIneligiblePin(
            threadId = 72L,
            sender = "+15550007070",
            title = "Vaulted Addr",
            vaultedAddresses = setOf(normalizedVaulted),
        )
        assertIneligiblePin(threadId = 73L, sender = "+15550007373", title = "Trashed", trashedIds = setOf(73L))
        assertIneligiblePin(threadId = 74L, sender = "+15550007474", title = "Blocked", isBlocked = true)
    }

    @Test
    fun requestPinConversationShortcutWithFeedback_enforcesDbVaultTrashBlockFilters() =
        runBlocking {
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                seedPinFilterDb(db, now = 1_760_000_000_000L)
                val matcher = BlockRuleMatcher(db.blockRuleDao())
                val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

                assertEquals(
                    context.getString(R.string.conversation_shortcut_pinned_feedback),
                    pinFeedbackFor(db, matcher, resolver, threadId = 10L, sender = "+15550010", title = "Safe Chat"),
                )
                assertEquals(
                    context.getString(R.string.conversation_shortcut_ineligible_feedback),
                    pinFeedbackFor(db, matcher, resolver, threadId = 20L, sender = "+15550020", title = "Vaulted Chat"),
                )
                assertEquals(
                    context.getString(R.string.conversation_shortcut_ineligible_feedback),
                    pinFeedbackFor(db, matcher, resolver, threadId = 30L, sender = "+15550030", title = "Trashed Chat"),
                )
                assertEquals(
                    context.getString(R.string.conversation_shortcut_ineligible_feedback),
                    pinFeedbackFor(db, matcher, resolver, threadId = 40L, sender = "+15550040", title = "Blocked Chat"),
                )
            } finally {
                db.close()
            }
        }

    @Suppress("LongParameterList")
    private fun assertIneligiblePin(
        threadId: Long,
        sender: String,
        title: String,
        isVaultOwned: Boolean = false,
        vaultedIds: Set<Long> = emptySet(),
        vaultedAddresses: Set<String> = emptySet(),
        trashedIds: Set<Long> = emptySet(),
        isBlocked: Boolean = false,
    ) {
        assertEquals(
            PinConversationShortcutResult.INELIGIBLE,
            ConversationShortcutManager.requestPinConversationShortcut(
                context = context,
                threadId = threadId,
                senderAddress = sender,
                displayTitle = title,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
                isVaultOwnedThread = isVaultOwned,
                vaultedThreadIds = vaultedIds,
                vaultedNormalizedAddresses = vaultedAddresses,
                trashedThreadIds = trashedIds,
                isBlocked = isBlocked,
            ),
        )
    }

    private suspend fun seedPinFilterDb(
        db: PrivateSmsDatabase,
        now: Long,
    ) {
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(threadId = 20L, normalizedAddressKey = "+15550020", lockedAtMillis = now),
        )
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                messageMetaId = 1L,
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
                ruleId = "block-pin-1",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "+15550040",
                normalizedPattern = "+15550040",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun pinFeedbackFor(
        db: PrivateSmsDatabase,
        matcher: BlockRuleMatcher,
        resolver: VaultMembershipResolver,
        threadId: Long,
        sender: String,
        title: String,
    ): String =
        requestPinConversationShortcutWithFeedback(
            context = context,
            threadId = threadId,
            senderAddress = sender,
            displayTitle = title,
            isAppLockEnabled = false,
            isAuthStateHydrated = true,
            isVaultOwnedThread = false,
            vaultTrashDaoProvider = { db.vaultTrashDao() },
            blockRuleMatcherProvider = { matcher },
            vaultMembershipResolverProvider = { resolver },
        )
}
