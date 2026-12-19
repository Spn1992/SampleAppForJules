package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxUnreadWidgetTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        InboxUnreadWidgetProvider.testStateLoader = null
        db.close()
    }

    @Test
    fun manifestDeclaresExportedInboxUnreadWidgetProviderWithMetadata() {
        val pm = context.packageManager
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName)
        val receivers = pm.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA)
        val match = receivers.firstOrNull { it.activityInfo.name == InboxUnreadWidgetProvider::class.java.name }
        assertNotNull("InboxUnreadWidgetProvider must be registered for APPWIDGET_UPDATE", match)
        assertTrue("InboxUnreadWidgetProvider must be exported", match!!.activityInfo.exported)
        val metaRes = match.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0
        assertEquals(R.xml.inbox_unread_widget_info, metaRes)
    }

    @Test
    fun loadStateFiltersOutVaultedTrashedMutedBlockedAndCapsAtFiveUnreadRows() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            seedFilterTestData(now)

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                )
            val contacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == "+15550000007") {
                            ContactSummary(displayName = "Alice", phoneNumber = address)
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    authSessionManager = auth,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    privacyFilter = filter,
                    contactsResolver = contacts,
                )

            assertTrue("Expected Content state, got $state", state is InboxUnreadWidgetState.Content)
            val content = state as InboxUnreadWidgetState.Content
            assertEquals(7, content.totalUnreadThreads)
            assertEquals(MAX_WIDGET_UNREAD_ROWS, content.rows.size)
            assertEquals(listOf(7L, 6L, 5L, 4L, 3L), content.rows.map { it.threadId })
            assertEquals("Alice", content.rows.first().displayTitle)
            assertFalse(content.rows.any { it.threadId in setOf(20L, 30L, 40L, 50L, 60L) })
        }

    private suspend fun seedFilterTestData(now: Long) {
        val summaries =
            buildList {
                for (i in 1..7) {
                    add(sampleSummary(i.toLong(), "+1555000000$i", "Visible unread #$i", now + i * 1_000L, i))
                }
                add(sampleSummary(20L, "+15550000020", "Already read", now + 99_000L, 0))
                add(sampleSummary(30L, "+15550000030", "Secret vault text", now + 98_000L, 3))
                add(sampleSummary(40L, "+15550000040", "Trashed message", now + 97_000L, 2))
                add(sampleSummary(50L, "+15550000050", "Muted sender", now + 96_000L, 1))
                add(sampleSummary(60L, "SPAM-BLOCKED", "Blocked promo", now + 95_000L, 4))
            }
        db.inboxThreadSummaryDao().upsertAll(summaries)
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(threadId = 30L, normalizedAddressKey = "+15550000030", lockedAtMillis = now),
        )
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 140L,
                threadId = 40L,
                address = "+15550000040",
                displayTitle = "+15550000040",
                previewSummary = "Trashed message",
                isRead = false,
                timestampMillis = now + 97_000L,
                storageState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
        db.threadTriageStateDao().upsert(
            ThreadTriageStateEntity(threadKey = "thread:50", isMuted = true, updatedAtMillis = now),
        )
        db.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "block-rule-1",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "SPAM-BLOCKED",
                normalizedPattern = "spam-blocked",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    @Test
    fun wholeAppLockRedactsAllSenderNamesAndSnippetsInRemoteViews() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = true)
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    sampleSummary(
                        threadId = 1L,
                        sender = "SecretBank",
                        snippet = "Your OTP is 987654",
                        timestampMs = 1_760_000_000_000L,
                        unreadCount = 2,
                    ),
                ),
            )
            val filter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao())

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    authSessionManager = auth,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    privacyFilter = filter,
                )
            assertEquals(InboxUnreadWidgetState.Locked, state)

            val remoteViews = InboxUnreadWidgetRenderer.buildRemoteViews(context, state)
            val inflated = remoteViews.apply(context, FrameLayout(context))
            assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_locked_container).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_rows_container).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_compose_button).visibility)

            val row0Sender = inflated.findViewById<TextView>(R.id.widget_row_0_sender).text.toString()
            val row0Snippet = inflated.findViewById<TextView>(R.id.widget_row_0_snippet).text.toString()
            assertEquals("", row0Sender)
            assertEquals("", row0Snippet)
        }

    @Test
    fun emptyStateRendersAllCaughtUpAndKeepsComposeVisible() {
        val remoteViews = InboxUnreadWidgetRenderer.buildRemoteViews(context, InboxUnreadWidgetState.Empty)
        val inflated = remoteViews.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_empty_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_rows_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_locked_container).visibility)
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_compose_button).visibility)
    }

    @Test
    fun widgetIntentsMatchMainActivityConversationAndComposeContracts() {
        val composeIntent = InboxUnreadWidgetRenderer.buildComposeIntent(context)
        assertEquals(ComponentName(context, MainActivity::class.java), composeIntent.component)
        assertTrue(composeIntent.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false))
        assertNotNull(extractComposeDraftFromActivityIntent(composeIntent))

        val row =
            InboxWidgetRow(
                threadKey = "thread:42",
                threadId = 42L,
                senderAddress = "+15551234567",
                displayTitle = "Bob",
                snippet = "Hello there",
                timestampEpochMs = 1_760_000_000_000L,
                unreadCount = 3,
            )
        val conversationIntent = InboxUnreadWidgetRenderer.buildConversationIntent(context, row)
        assertEquals(ComponentName(context, MainActivity::class.java), conversationIntent.component)
        assertTrue(conversationIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(42L, conversationIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
        assertEquals("+15551234567", conversationIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
    }

    private fun newUnlockedAuthSession(appLockEnabled: Boolean): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            setAppLockEnabled(appLockEnabled)
        }

    private fun sampleSummary(
        threadId: Long,
        sender: String,
        snippet: String,
        timestampMs: Long,
        unreadCount: Int,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = 100L + threadId,
            latestMessageIsMms = false,
            senderAddress = sender,
            snippet = snippet,
            timestampEpochMs = timestampMs,
            latestMessageIsRead = unreadCount == 0,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = unreadCount,
            isOtp = false,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = timestampMs,
        )
}
