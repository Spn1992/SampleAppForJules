package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsNotificationImagePreviewTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private val utc: ZoneId = ZoneId.of("UTC")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class FakePreviewPreferencesStore(
        initialMode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        private val state = MutableStateFlow(initialMode)

        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = state

        override suspend fun getMode(): NotificationPreviewPrivacyMode = state.value

        override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
            state.value = mode
        }
    }

    private fun createDispatcher(
        previewMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ): AndroidSmsNotificationDispatcher {
        val nowMillis = 1_771_000_000_000L
        val privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                appMetadataDao = db.appMetadataDao(),
                clockMillis = { nowMillis },
            )
        return AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            vaultAuthSessionManager = vaultAuthSessionManager,
            routingStores =
                NotificationRoutingStores(
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            previewPreferencesStore = FakePreviewPreferencesStore(previewMode),
            clockMillis = { nowMillis },
            zoneIdProvider = { utc },
        )
    }

    private fun activeNonSummaryNotification(
        manager: NotificationManager,
        notificationId: Int,
    ): Notification? = manager.activeNotifications.firstOrNull { it.id == notificationId }?.notification

    @Test
    fun `eligible incoming photo MMS attaches setData thumbnail while publicVersion stays strictly text-only`() =
        runTest {
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val stagedUri =
                Uri.parse(
                    "content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/thumb_0123456789abcdef0123456789abcdef.jpg",
                )
            val providerCalls = AtomicInteger(0)

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/401"),
                sender = "+15551112222",
                subject = "Sunset photo",
                retryableDownloadPending = false,
                threadId = 401L,
                senderDisplayName = "Alex",
                mediaAttachmentProvider = {
                    providerCalls.incrementAndGet()
                    NotificationMediaAttachment(
                        mimeType = "image/jpeg",
                        contentUri = stagedUri,
                    )
                },
            )

            assertEquals(1, providerCalls.get())
            val notificationId = dispatcher.threadNotificationId(401L, "+15551112222")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull("Expected incoming MMS notification to be posted", posted)

            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull("Expected MessagingStyle on incoming MMS notification", style)
            val lastMessage = style!!.messages.last()
            assertEquals("image/jpeg", lastMessage.dataMimeType)
            assertEquals(stagedUri, lastMessage.dataUri)

            // publicVersion must remain strictly text-only with no MessagingStyle or media data
            val publicVersion = posted.publicVersion
            assertNotNull("Expected redacted publicVersion on lockscreen", publicVersion)
            assertNull(
                "publicVersion must never carry MessagingStyle media attachments",
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(publicVersion!!),
            )
            assertEquals(
                context.getString(R.string.notification_redacted_new_mms),
                publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        }

    @Test
    fun `HIDE_SENDER_AND_CONTENT skips thumbnail staging and posts redacted text-only notification`() =
        runTest {
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val providerCalls = AtomicInteger(0)
            val stagedUri =
                Uri.parse(
                    "content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/thumb_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.jpg",
                )

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/402"),
                sender = "+15551112223",
                subject = "Private photo",
                retryableDownloadPending = false,
                threadId = 402L,
                mediaAttachmentProvider = {
                    providerCalls.incrementAndGet()
                    NotificationMediaAttachment("image/jpeg", stagedUri)
                },
            )

            assertEquals("Thumbnail staging must not run under HIDE_SENDER_AND_CONTENT", 0, providerCalls.get())
            val notificationId = dispatcher.threadNotificationId(402L, "+15551112223")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull(posted)
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!))
        }

    @Test
    fun `whole-app lock skips thumbnail staging and posts redacted text-only notification`() =
        runTest {
            val auth =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val dispatcher =
                createDispatcher(
                    previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    vaultAuthSessionManager = auth,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val providerCalls = AtomicInteger(0)
            val stagedUri =
                Uri.parse(
                    "content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/thumb_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb.jpg",
                )

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/403"),
                sender = "+15551112224",
                subject = "Locked photo",
                retryableDownloadPending = false,
                threadId = 403L,
                mediaAttachmentProvider = {
                    providerCalls.incrementAndGet()
                    NotificationMediaAttachment("image/jpeg", stagedUri)
                },
            )

            assertEquals("Thumbnail staging must not run while whole-app lock is active", 0, providerCalls.get())
            val notificationId = dispatcher.threadNotificationId(403L, "+15551112224")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull(posted)
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!))
        }

    @Test
    fun `vaulted, quarantined, and muted threads skip thumbnail staging and suppress notification`() =
        runTest {
            val nowMillis = 1_771_000_000_000L
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 404L,
                    normalizedAddressKey = "+15551112225",
                    lockedAtMillis = nowMillis,
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:405",
                    isMuted = true,
                ),
            )
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:406",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                ),
            )

            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val providerCalls = AtomicInteger(0)
            val stagedUri =
                Uri.parse(
                    "content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/thumb_cccccccccccccccccccccccccccccccc.jpg",
                )

            listOf(
                404L to "+15551112225",
                405L to "+15551112226",
                406L to "+15551112227",
            ).forEach { (threadId, sender) ->
                dispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/$threadId"),
                    sender = sender,
                    subject = "Sensitive photo",
                    retryableDownloadPending = false,
                    threadId = threadId,
                    mediaAttachmentProvider = {
                        providerCalls.incrementAndGet()
                        NotificationMediaAttachment("image/jpeg", stagedUri)
                    },
                )
                assertNull(
                    "Expected no notification for restricted thread $threadId",
                    activeNonSummaryNotification(manager, dispatcher.threadNotificationId(threadId, sender)),
                )
            }
            assertEquals("Thumbnail staging must not run for vaulted or muted threads", 0, providerCalls.get())
        }

    @Test
    fun `scam-flagged MMS skips thumbnail staging and omits setData`() =
        runTest {
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val providerCalls = AtomicInteger(0)
            val stagedUri =
                Uri.parse(
                    "content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/thumb_dddddddddddddddddddddddddddddddd.jpg",
                )

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/407"),
                sender = "+15559990001",
                subject = "Claim prize",
                retryableDownloadPending = false,
                threadId = 407L,
                isScamFlagged = true,
                routingOptions =
                    IncomingNotificationRoutingOptions(
                        phishingBanner =
                            PhishingBanner(
                                ruleId = "RULE_SCAM",
                                title = "Suspicious message",
                                description = "Suspicious link",
                            ),
                    ),
                mediaAttachment = NotificationMediaAttachment("image/jpeg", stagedUri),
                mediaAttachmentProvider = {
                    providerCalls.incrementAndGet()
                    NotificationMediaAttachment("image/jpeg", stagedUri)
                },
            )

            assertEquals("Thumbnail staging must not run for scam-flagged MMS", 0, providerCalls.get())
            val notificationId = dispatcher.threadNotificationId(407L, "+15559990001")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull(posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull(style)
            val lastMessage = style!!.messages.last()
            assertNull("Scam-flagged MMS must not attach media data", lastMessage.dataUri)
            assertNull("Scam-flagged MMS must not attach media MIME type", lastMessage.dataMimeType)
        }

    @Test
    fun `failing mediaAttachmentProvider falls back safely to text-only MMS notification`() =
        runTest {
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/408"),
                sender = "+15551112229",
                subject = "Corrupt image test",
                retryableDownloadPending = false,
                threadId = 408L,
                senderDisplayName = "Jordan",
                mediaAttachmentProvider = {
                    throw IOException("Malformed image payload")
                },
            )

            val notificationId = dispatcher.threadNotificationId(408L, "+15551112229")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull("Malformed image must still post text-only notification", posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull(style)
            val lastMessage = style!!.messages.last()
            assertNull(lastMessage.dataUri)
            assertTrue(lastMessage.text.toString().contains("Corrupt image test"))
        }
}
