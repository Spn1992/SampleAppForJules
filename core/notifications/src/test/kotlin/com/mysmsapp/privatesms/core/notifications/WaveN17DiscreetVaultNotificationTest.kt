package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN17DiscreetVaultNotificationTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun prepareContext(): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
            }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter =
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        pm.addIntentFilterForActivity(
            android.content.ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
        return context
    }

    @Test
    fun `label sanitizer strips control chars, collapses whitespace, caps length, and falls back to neutral label`() {
        val fallback = "New update available"
        assertEquals(fallback, DiscreetVaultNotificationLabelSanitizer.resolveDisplayLabel("", fallback))
        assertEquals(fallback, DiscreetVaultNotificationLabelSanitizer.resolveDisplayLabel("  \n\t\u0007\u200B  ", fallback))
        assertEquals(
            "Sync complete",
            DiscreetVaultNotificationLabelSanitizer.resolveDisplayLabel("  Sync\n\t  complete\u0000 ", fallback),
        )
        val longInput = "A".repeat(80)
        assertEquals(
            DiscreetVaultNotificationLabelSanitizer.MAX_LABEL_LENGTH,
            DiscreetVaultNotificationLabelSanitizer.sanitize(longInput).length,
        )
    }

    @Test
    fun `encrypted store defaults to disabled and resolver fails closed on store exceptions`() =
        runBlocking {
            val store = AppMetadataDiscreetVaultNotificationPreferencesStore(db.appMetadataDao())

            val initial = store.observePreferences().first()
            assertFalse(initial.enabled)
            assertEquals("", initial.customLabel)

            store.setEnabled(true)
            store.setCustomLabel("  Sync\ncomplete ")
            val updated = store.getPreferences()
            assertTrue(updated.enabled)
            assertEquals("Sync complete", updated.customLabel)

            val failingStore =
                object : DiscreetVaultNotificationPreferencesStore {
                    override fun observePreferences(): Flow<DiscreetVaultNotificationPreferences> = error("simulated failure")

                    override suspend fun getPreferences(): DiscreetVaultNotificationPreferences = error("simulated db failure")

                    override suspend fun setEnabled(enabled: Boolean) = Unit

                    override suspend fun setCustomLabel(label: String?) = Unit
                }
            val resolved =
                DiscreetVaultNotificationPreferencesResolver.resolveSuspend(
                    preferencesStore = failingStore,
                    stores = null,
                )
            assertFalse("Resolver must fail closed when encrypted store throws", resolved.enabled)
            assertEquals("", resolved.customLabel)
        }

    @Test
    @Suppress("LongMethod")
    fun `privacy filter keeps vaulted threads blocked for normal notifications while allowing discreet opt-in check`() =
        runBlocking {
            val now = 1_000_000L
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 10L, normalizedAddressKey = "+15551234567", lockedAtMillis = now),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 11L, normalizedAddressKey = "+15551234568", lockedAtMillis = now),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 12L, normalizedAddressKey = "+15551234569", lockedAtMillis = now),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 13L, normalizedAddressKey = "+15550009999", lockedAtMillis = now),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:11", isMuted = true, updatedAtMillis = now),
            )
            db.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread:12",
                value = (now + 60_000L).toString(),
                nowMillis = now,
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "block_1",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+15550009999",
                    normalizedPattern = "+15550009999",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val trashedMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "+15551234567",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 55L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = now,
                        isRead = false,
                        displayTitle = "Trashed",
                        previewSummary = "Trashed",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashedMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 56L,
                    suppressedProviderUri = "content://sms/inbox/56",
                    envelopeFingerprint = "fp_56",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = now,
                ),
            )

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    clockMillis = { now },
                )

            assertFalse(
                "Normal notifications must NEVER post for vaulted threads",
                filter.shouldPostIncomingNotification(
                    threadId = 10L,
                    senderAddress = "+15551234567",
                    providerMessageUri = "content://sms/inbox/1",
                ),
            )
            assertTrue(
                "Discreet Vault alert should be allowed for active vaulted thread",
                filter.shouldPostDiscreetVaultNotification(
                    threadId = 10L,
                    senderAddress = "+15551234567",
                    providerMessageUri = "content://sms/inbox/1",
                ),
            )
            assertFalse(
                "Non-vaulted thread must not trigger discreet Vault alert",
                filter.shouldPostDiscreetVaultNotification(
                    threadId = 99L,
                    senderAddress = "+15550001111",
                    providerMessageUri = "content://sms/inbox/2",
                ),
            )
            assertFalse(
                "Muted vaulted thread must be suppressed",
                filter.shouldPostDiscreetVaultNotification(11L, "+15551234568", "content://sms/inbox/3"),
            )
            assertFalse(
                "Snoozed vaulted thread must be suppressed",
                filter.shouldPostDiscreetVaultNotification(12L, "+15551234569", "content://sms/inbox/4"),
            )
            assertFalse(
                "Blocked sender must be suppressed",
                filter.shouldPostDiscreetVaultNotification(13L, "+15550009999", "content://sms/inbox/5"),
            )
            assertFalse(
                "Trashed message must be suppressed",
                filter.shouldPostDiscreetVaultNotification(10L, "+15551234567", "content://sms/inbox/55"),
            )
            assertFalse(
                "Tombstoned message must be suppressed",
                filter.shouldPostDiscreetVaultNotification(10L, "+15551234567", "content://sms/inbox/56"),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `discreet Vault notification is off by default, posts silent zero-PII collapsed alert when on, and clears on open or wipe`() =
        runBlocking {
            val context = prepareContext()
            val now = 2_000_000L
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15558887777", lockedAtMillis = now),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 43L, normalizedAddressKey = "+15559996666", lockedAtMillis = now),
            )
            val discreetStore = AppMetadataDiscreetVaultNotificationPreferencesStore(db.appMetadataDao())
            val privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    discreetVaultPreferencesStore = discreetStore,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val shadowManager = shadowOf(manager)

            try {
                // Default OFF: posts nothing.
                dispatcher.notifyDiscreetVaultMessageSuspend(
                    messageUri = Uri.parse("content://sms/inbox/700"),
                    sender = "+15558887777",
                    threadId = 42L,
                )
                assertTrue("Discreet Vault alert must not post while disabled", shadowManager.allNotifications.isEmpty())

                // Enable with custom neutral label.
                discreetStore.setEnabled(true)
                discreetStore.setCustomLabel("Sync complete")

                dispatcher.notifyDiscreetVaultMessageSuspend(
                    messageUri = Uri.parse("content://sms/inbox/701"),
                    sender = "+15558887777",
                    threadId = 42L,
                )
                // Second vaulted message from another thread must collapse to the same single notification ID.
                dispatcher.notifyDiscreetVaultMessageSuspend(
                    messageUri = Uri.parse("content://sms/inbox/702"),
                    sender = "+15559996666",
                    threadId = 43L,
                )

                // Verify dedicated channel properties.
                val channel = manager.getNotificationChannel(NotificationChannelRouter.CHANNEL_VAULT_DISCREET)
                assertNotNull("Discreet Vault channel must be registered", channel)
                assertEquals(NotificationManager.IMPORTANCE_LOW, channel!!.importance)
                assertEquals(Notification.VISIBILITY_SECRET, channel.lockscreenVisibility)
                assertFalse("Discreet Vault channel must not allow bubbles", channel.canBubble())
                assertFalse(
                    "Channel name must not mention Vault",
                    channel.name.toString().contains("vault", ignoreCase = true),
                )

                // Verify single collapsed notification with zero PII and zero Vault leakage.
                assertEquals(1, shadowManager.allNotifications.size)
                val posted = shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
                assertNotNull(posted)
                assertEquals(NotificationChannelRouter.CHANNEL_VAULT_DISCREET, posted!!.channelId)
                assertEquals(Notification.VISIBILITY_SECRET, posted.visibility)
                assertNull("Discreet Vault notification must not attach action buttons", posted.actions)
                assertNotEquals(
                    "Discreet Vault notification must not join incoming SMS group",
                    NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES,
                    posted.group,
                )

                val title =
                    posted.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString()
                        .orEmpty()
                val text =
                    posted.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertEquals("Sync complete", text)
                assertFalse("Title must not mention Vault", title.contains("vault", ignoreCase = true))
                assertFalse("Title must not leak sender", title.contains("555"))
                assertFalse("Text must not mention Vault", text.contains("vault", ignoreCase = true))
                assertFalse("Text must not leak sender", text.contains("555"))
                assertFalse("Text must not leak message count", text.contains("2"))

                // Verify tap intent carries only neutral destination and zero PII extras.
                val tapIntent = shadowOf(posted.contentIntent).savedIntent
                assertEquals(
                    NotificationActionContract.DESTINATION_VAULT_DISCREET,
                    tapIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                )
                assertFalse(tapIntent.hasExtra(NotificationActionContract.EXTRA_THREAD_ID))
                assertFalse(tapIntent.hasExtra(NotificationActionContract.EXTRA_SENDER))
                assertFalse(tapIntent.hasExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
                assertFalse(tapIntent.hasExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID))
                assertFalse(tapIntent.hasExtra(NotificationActionContract.EXTRA_MESSAGE_URI))

                // Verify clearDiscreetVaultNotification cancels it.
                dispatcher.clearDiscreetVaultNotification()
                assertNull(shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))

                // Re-post and verify data erasure wipe cancels it.
                dispatcher.notifyDiscreetVaultMessageSuspend(
                    messageUri = Uri.parse("content://sms/inbox/703"),
                    sender = "+15558887777",
                    threadId = 42L,
                )
                assertNotNull(shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))
                DatabaseDataErasureNotifier.notifyAllAppDataErased()
                assertNull(shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }
}
