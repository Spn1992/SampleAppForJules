package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class FailedNotificationSuspendTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `notifyFailedMessageSuspend resolves preview privacy mode without runBlocking and matches parity`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = suspendingStore,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/401"),
                recipient = "+15551234567",
                threadId = 42L,
                recipientDisplayName = "Aarav",
            )

            val notifications = shadowOf(notificationManager).allNotifications
            assertEquals(1, notifications.size)
            val text =
                notifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected recipient display name in full-preview failed notification, got: $text", text.contains("Aarav"))
            assertEquals(1, suspendingStore.getModeCalls)
        }

    @Test
    fun `notifyFailedMessageSuspend redacts recipient when HIDE_SENDER_AND_CONTENT is enabled`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = suspendingStore,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/402"),
                recipient = "+15559876543",
                threadId = 43L,
                recipientDisplayName = "Priya",
            )

            val notifications = shadowOf(notificationManager).allNotifications
            assertEquals(1, notifications.size)
            val text =
                notifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Recipient display name must be redacted, got: $text", text.contains("Priya"))
            assertFalse("Recipient phone number must be redacted, got: $text", text.contains("5559876543"))
        }

    @Test
    fun `notifyFailedMessageSuspend propagates CancellationException from preview preferences store`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val cancellingStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(NotificationPreviewPrivacyMode.DEFAULT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode {
                        yield()
                        throw CancellationException("caller cancelled")
                    }

                    override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
                        // no-op
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = cancellingStore,
                )

            try {
                dispatcher.notifyFailedMessageSuspend(
                    messageUri = Uri.parse("content://sms/403"),
                    recipient = "+15550001111",
                    threadId = 44L,
                )
                fail("Expected CancellationException to propagate out of notifyFailedMessageSuspend")
            } catch (expected: CancellationException) {
                assertEquals("caller cancelled", expected.message)
            }
        }

    @Test
    fun `OtpClipboardAutoClearDelayResolver propagates CancellationException from AppMetadataDao`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val realDao = db.appMetadataDao()
            val cancellingDao =
                object : AppMetadataDao by realDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        yield()
                        throw CancellationException("otp delay lookup cancelled")
                    }
                }
            val stores = NotificationRoutingStores(appMetadataDao = cancellingDao)

            try {
                OtpClipboardAutoClearDelayResolver.resolveConfiguredDelaySecondsSuspend(
                    context = context,
                    stores = stores,
                )
                fail("Expected CancellationException to propagate out of OtpClipboardAutoClearDelayResolver")
            } catch (expected: CancellationException) {
                assertEquals("otp delay lookup cancelled", expected.message)
            }
        }

    @Test
    fun `NotificationSafetyAndRoutingResolver propagates CancellationException from override DAO`() =
        runTest {
            val realOverrideDao = db.singleMessageOverrideDao()
            val cancellingOverrideDao =
                object : SingleMessageOverrideDao by realOverrideDao {
                    override suspend fun getByMessageIds(messageIds: List<String>): List<SingleMessageOverrideEntity> {
                        yield()
                        throw CancellationException("routing override lookup cancelled")
                    }
                }
            val stores = NotificationRoutingStores(singleMessageOverrideDao = cancellingOverrideDao)

            try {
                NotificationSafetyAndRoutingResolver.resolveSuspend(
                    messageUri = Uri.parse("content://sms/404"),
                    sender = "+15550002222",
                    body = "Hello",
                    category = null,
                    categoryOverride = null,
                    isScamFlagged = false,
                    phishingBanner = null,
                    stores = stores,
                )
                fail("Expected CancellationException to propagate out of NotificationSafetyAndRoutingResolver")
            } catch (expected: CancellationException) {
                assertEquals("routing override lookup cancelled", expected.message)
            }
        }

    @Test
    fun `synchronous notifyFailedMessage compatibility wrapper delegates to suspending privacy mode read`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager = context.getSystemService(NotificationManager::class.java)!!
        val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = privacyFilter,
                previewPreferencesStore = suspendingStore,
            )

        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/405"),
            recipient = "+15551112222",
            threadId = 45L,
            recipientDisplayName = "Kiran",
        )

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)
        val text =
            notifications
                .single()
                .extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse("Recipient display name must be redacted via sync wrapper, got: $text", text.contains("Kiran"))
        assertEquals(1, suspendingStore.getModeCalls)
    }

    @Test
    fun `notifyFailedMessageSuspend suppresses vaulted thread while posting public control notification`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100099",
                    lockedAtMillis = 1_730_000_000_000L,
                ),
            )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                )

            assertFalse(privacyFilter.shouldPostIncomingNotification(42L, "+15550100099", "content://sms/99", null))
            assertFalse(privacyFilter.shouldPostFailedMessageNotification(42L, "+15550100099", "content://sms/99"))

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/99"),
                recipient = "+15550100099",
                threadId = 42L,
                recipientDisplayName = "Secret Vault Contact",
            )
            assertTrue(
                "Vaulted thread must post zero failed-message notifications",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/100"),
                recipient = "+15550100100",
                threadId = 99L,
                recipientDisplayName = "Public Control Contact",
            )
            val posted = shadowOf(notificationManager).allNotifications
            assertEquals(1, posted.size)
            val text =
                posted
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected public control recipient in notification, got: $text", text.contains("Public Control Contact"))
        }

    @Test
    fun `notifyFailedMessageSuspend suppresses vaulted normalized address variants when threadId is null or changed`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 70L,
                    normalizedAddressKey = "+919876543210",
                    lockedAtMillis = 1_730_000_000_000L,
                ),
            )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/701"),
                recipient = "9876543210",
                threadId = null,
                recipientDisplayName = "Vaulted Contact",
            )
            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/702"),
                recipient = "+91 98765-43210",
                threadId = 999L,
                recipientDisplayName = "Vaulted Contact",
            )

            assertTrue(
                "Formatted and national variants of vaulted address must be suppressed",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun `notifyFailedMessageSuspend suppresses VAULT_OWNED, TRASH_OWNED, and tombstoned message URIs`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val dao = db.vaultTrashDao()
            val nowMillis = 1_730_000_000_000L
            val vaultMetaId =
                dao.insertMessageMeta(
                    buildMessageMeta(
                        threadId = 201L,
                        address = "+15550100201",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 801L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        nowMillis = nowMillis,
                    ),
                )
            dao.insertMessageMeta(
                buildMessageMeta(
                    threadId = 202L,
                    address = "+15550100202",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = 802L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    nowMillis = nowMillis,
                ),
            )
            dao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 803L,
                    suppressedProviderUri = "content://sms/803",
                    envelopeFingerprint = "fp-803",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )
            val dispatcher = AndroidSmsNotificationDispatcher(context = context, privacyFilter = privacyFilter)

            dispatcher.notifyFailedMessageSuspend(Uri.parse("content://sms/801"), "+15550100201", 201L, "Vault Owned")
            dispatcher.notifyFailedMessageSuspend(Uri.parse("content://mms/802"), "+15550100202", 202L, "Trash Owned")
            dispatcher.notifyFailedMessageSuspend(Uri.parse("content://sms/803"), "+15550100203", 203L, "Tombstoned")

            assertTrue(
                "VAULT_OWNED, TRASH_OWNED, and tombstoned URIs must suppress failed notifications",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Suppress("LongParameterList")
    private fun buildMessageMeta(
        threadId: Long,
        address: String,
        protocol: MessageProtocol,
        providerMessageId: Long,
        storageState: MessageStorageState,
        nowMillis: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerMessageId,
            storageState = storageState,
            timestampMillis = nowMillis,
            isRead = true,
            displayTitle = address,
            previewSummary = "summary",
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )

    @Test
    fun `notifyFailedMessageSuspend suppresses comma-separated multi-recipient MMS summary when any recipient is vaulted`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 301L,
                    normalizedAddressKey = "+15550100302",
                    lockedAtMillis = 1_730_000_000_000L,
                ),
            )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://mms/901"),
                recipient = "+15550100301, +1 (555) 010-0302, +15550100303",
                threadId = null,
            )

            assertTrue(
                "Group MMS summary containing a vaulted recipient must be suppressed",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun `notifyFailedMessageSuspend cancels existing failed notification when conversation becomes vaulted`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                )
            val failedUri = Uri.parse("content://sms/950")

            dispatcher.notifyFailedMessageSuspend(
                messageUri = failedUri,
                recipient = "+15550100950",
                threadId = 95L,
                recipientDisplayName = "Soon Vaulted",
            )
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 95L,
                    normalizedAddressKey = "+15550100950",
                    lockedAtMillis = 1_730_000_000_000L,
                ),
            )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = failedUri,
                recipient = "+15550100950",
                threadId = 95L,
                recipientDisplayName = "Soon Vaulted",
            )
            assertTrue(
                "Existing failed notification for messageUri must be cancelled once vaulted",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun `notifyFailedMessageSuspend fails closed when privacy filter is null or DAO throws`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val throwingDao =
                Proxy.newProxyInstance(
                    VaultTrashDao::class.java.classLoader,
                    arrayOf(VaultTrashDao::class.java),
                ) { _, _, _ ->
                    throw IllegalStateException("SQLCipher unavailable")
                } as VaultTrashDao
            val dispatcherWithThrowingFilter =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(throwingDao),
                )
            val dispatcherWithoutFilter = AndroidSmsNotificationDispatcher(context)

            dispatcherWithThrowingFilter.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/961"),
                recipient = "+15550100961",
                threadId = 961L,
                recipientDisplayName = "Secret Contact",
            )
            dispatcherWithoutFilter.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/962"),
                recipient = "+15550100962",
                threadId = 962L,
                recipientDisplayName = "Secret Contact",
            )

            assertTrue(
                "Null filter and throwing DAO must both fail closed without posting notifications",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun `notifyFailedMessageSuspend propagates CancellationException from privacy filter DAO`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val cancellingDao =
                Proxy.newProxyInstance(
                    VaultTrashDao::class.java.classLoader,
                    arrayOf(VaultTrashDao::class.java),
                ) { _, method, _ ->
                    if (method.name == "isThreadOrNormalizedAddressesVaulted" ||
                        method.name.startsWith("existsVaultedThread")
                    ) {
                        throw CancellationException("vault lookup cancelled")
                    }
                    null
                } as VaultTrashDao
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(cancellingDao),
                )

            try {
                dispatcher.notifyFailedMessageSuspend(
                    messageUri = Uri.parse("content://sms/971"),
                    recipient = "+15550100971",
                    threadId = 971L,
                )
                fail("Expected CancellationException to propagate out of notifyFailedMessageSuspend")
            } catch (expected: CancellationException) {
                assertEquals("vault lookup cancelled", expected.message)
            }
        }

    private class SuspendingPreviewPreferencesStore(
        private val mode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        var getModeCalls: Int = 0

        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(mode)

        override suspend fun getMode(): NotificationPreviewPrivacyMode {
            yield()
            getModeCalls += 1
            return mode
        }

        override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
            // no-op
        }
    }
}
