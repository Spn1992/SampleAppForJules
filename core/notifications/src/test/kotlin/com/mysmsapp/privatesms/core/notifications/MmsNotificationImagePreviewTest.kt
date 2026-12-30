package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsNotificationImagePreviewTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private val utc: ZoneId = ZoneId.of("UTC")

    private data class UriPermissionEvent(
        val packageName: String?,
        val uri: Uri,
        val modeFlags: Int,
    )

    private class UriPermissionSpyContext(
        base: Context,
    ) : ContextWrapper(base) {
        val granted = CopyOnWriteArrayList<UriPermissionEvent>()
        val revoked = CopyOnWriteArrayList<UriPermissionEvent>()

        override fun grantUriPermission(
            toPackage: String?,
            uri: Uri?,
            modeFlags: Int,
        ) {
            if (uri != null) {
                granted.add(UriPermissionEvent(toPackage, uri, modeFlags))
            }
            super.grantUriPermission(toPackage, uri, modeFlags)
        }

        override fun revokeUriPermission(
            toPackage: String?,
            uri: Uri?,
            modeFlags: Int,
        ) {
            if (uri != null) {
                revoked.add(UriPermissionEvent(toPackage, uri, modeFlags))
            }
            super.revokeUriPermission(toPackage, uri, modeFlags)
        }

        override fun revokeUriPermission(
            uri: Uri?,
            modeFlags: Int,
        ) {
            if (uri != null) {
                revoked.add(UriPermissionEvent(null, uri, modeFlags))
            }
            super.revokeUriPermission(uri, modeFlags)
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        File(context.cacheDir, NotificationThumbnailFileSupport.NOTIFICATION_THUMBNAIL_SUBDIR).deleteRecursively()
    }

    @After
    fun tearDown() {
        File(context.cacheDir, NotificationThumbnailFileSupport.NOTIFICATION_THUMBNAIL_SUBDIR).deleteRecursively()
        db.close()
    }

    private fun stageFakeThumbnailFile(fileName: String): Pair<Uri, File> {
        val dir = File(context.cacheDir, NotificationThumbnailFileSupport.NOTIFICATION_THUMBNAIL_SUBDIR).apply { mkdirs() }
        val file = File(dir, fileName).apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())) }
        val uri =
            Uri.parse(
                "content://${context.packageName}.mmsfileprovider/${NotificationThumbnailFileSupport.NOTIFICATION_THUMBNAIL_SUBDIR}/$fileName",
            )
        return uri to file
    }

    private suspend fun postPhotoMms(
        dispatcher: AndroidSmsNotificationDispatcher,
        threadId: Long,
        sender: String,
        stagedUri: Uri,
        subject: String = "Photo",
    ) {
        dispatcher.notifyIncomingMmsSuspend(
            mmsUri = Uri.parse("content://mms/inbox/$threadId"),
            sender = sender,
            subject = subject,
            retryableDownloadPending = false,
            threadId = threadId,
            mediaAttachment = NotificationMediaAttachment("image/jpeg", stagedUri),
        )
    }

    private class FakePreviewPreferencesStore(
        initialMode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        private val state = MutableStateFlow(initialMode)

        fun setMode(mode: NotificationPreviewPrivacyMode) {
            state.value = mode
        }

        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = state

        override suspend fun getMode(): NotificationPreviewPrivacyMode = state.value
    }

    private fun createDispatcher(
        previewMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        dispatcherContext: Context = context,
        previewStore: FakePreviewPreferencesStore = FakePreviewPreferencesStore(previewMode),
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
            context = dispatcherContext,
            privacyFilter = privacyFilter,
            vaultAuthSessionManager = vaultAuthSessionManager,
            routingStores =
                NotificationRoutingStores(
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            previewPreferencesStore = previewStore,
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
            val spyContext = UriPermissionSpyContext(context)
            val dispatcher =
                createDispatcher(
                    previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    dispatcherContext = spyContext,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val (stagedUri, stagedFile) = stageFakeThumbnailFile("thumb_0123456789abcdef0123456789abcdef.jpg")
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
            assertTrue(stagedFile.exists())
            val notificationId = dispatcher.threadNotificationId(401L, "+15551112222")
            val posted = activeNonSummaryNotification(manager, notificationId)!!
            val lastMessage =
                NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(posted)!!
                    .messages
                    .last()
            assertEquals("image/jpeg", lastMessage.dataMimeType)
            assertEquals(stagedUri, lastMessage.dataUri)
            assertTrue(
                spyContext.granted.any {
                    it.packageName == "com.android.systemui" &&
                        it.uri == stagedUri &&
                        it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION
                },
            )
            val savedDeleteIntent = shadowOf(posted.deleteIntent).savedIntent
            assertEquals(NotificationActionContract.ACTION_DISMISS_NOTIFICATION, savedDeleteIntent.action)
            assertEquals(notificationId, savedDeleteIntent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1))
            assertEquals(NotificationActionContract.ACTION_RECEIVER_CLASS_NAME, savedDeleteIntent.component?.className)

            val publicVersion = posted.publicVersion!!
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(publicVersion))
            assertEquals(
                context.getString(R.string.notification_redacted_new_mms),
                publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        }

    @Test
    fun `missing staged thumbnail file skips grantSystemUiReadPermission and setData on initial and reposted notifications`() =
        runTest {
            val spyContext = UriPermissionSpyContext(context)
            val dispatcher =
                createDispatcher(
                    previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    dispatcherContext = spyContext,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val (stagedUri, stagedFile) = stageFakeThumbnailFile("thumb_11111111111111111111111111111111.jpg")

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/409"),
                sender = "+15551112230",
                subject = "First photo",
                retryableDownloadPending = false,
                threadId = 409L,
                senderDisplayName = "Sam",
                mediaAttachment = NotificationMediaAttachment("image/jpeg", stagedUri),
            )
            assertEquals(1, spyContext.granted.size)

            // Delete the staged file on disk and trigger a re-render via a second message in the same thread
            assertTrue(stagedFile.delete())
            spyContext.granted.clear()

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/410"),
                sender = "+15551112230",
                body = "Follow-up text",
                threadId = 409L,
                senderDisplayName = "Sam",
            )

            assertTrue(
                "Missing staged thumbnail must not re-grant SystemUI read permission",
                spyContext.granted.isEmpty(),
            )
            val notificationId = dispatcher.threadNotificationId(409L, "+15551112230")
            val posted = activeNonSummaryNotification(manager, notificationId)
            assertNotNull(posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull(style)
            assertEquals(2, style!!.messages.size)
            assertNull("Missing thumbnail must be dropped from rendered message", style.messages[0].dataUri)
            assertNull("Missing thumbnail MIME must be dropped from rendered message", style.messages[0].dataMimeType)
        }

    @Test
    fun `cancelThread, cancelConversation, and cancelAll notifications revoke grants and delete thumbnails`() =
        runTest {
            val spyContext = UriPermissionSpyContext(context)
            val dispatcher = createDispatcher(dispatcherContext = spyContext)

            // 1. cancelThreadNotification
            val (uri1, file1) = stageFakeThumbnailFile("thumb_22222222222222222222222222222222.jpg")
            postPhotoMms(dispatcher, threadId = 501L, sender = "+15551115001", stagedUri = uri1)
            assertTrue(uri1 in dispatcher.activeStagedThumbnailUris())
            dispatcher.cancelThreadNotification(dispatcher.threadNotificationId(501L, "+15551115001"))
            assertFalse("cancelThreadNotification must delete staged thumbnail", file1.exists())
            assertTrue(
                spyContext.revoked.any {
                    it.packageName == "com.android.systemui" &&
                        it.uri == uri1 &&
                        it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION
                },
            )
            assertFalse(uri1 in dispatcher.activeStagedThumbnailUris())

            // 2. cancelConversationNotifications
            val (uri2, file2) = stageFakeThumbnailFile("thumb_33333333333333333333333333333333.jpg")
            postPhotoMms(dispatcher, threadId = 502L, sender = "+15551115002", stagedUri = uri2)
            dispatcher.cancelConversationNotifications(listOf(502L to "+15551115002"))
            assertFalse("cancelConversationNotifications must delete staged thumbnail", file2.exists())
            assertTrue(spyContext.revoked.any { it.uri == uri2 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })

            // 3. cancelAllActiveNotifications
            val (uri3, file3) = stageFakeThumbnailFile("thumb_44444444444444444444444444444444.jpg")
            val (uri4, file4) = stageFakeThumbnailFile("thumb_55555555555555555555555555555555.jpg")
            postPhotoMms(dispatcher, threadId = 503L, sender = "+15551115003", stagedUri = uri3)
            postPhotoMms(dispatcher, threadId = 504L, sender = "+15551115004", stagedUri = uri4)
            dispatcher.cancelAllActiveNotifications()
            assertFalse("cancelAllActiveNotifications must delete thread 503 thumbnail", file3.exists())
            assertFalse("cancelAllActiveNotifications must delete thread 504 thumbnail", file4.exists())
            assertTrue(spyContext.revoked.any { it.uri == uri3 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })
            assertTrue(spyContext.revoked.any { it.uri == uri4 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })
        }

    @Test
    fun `lock redaction on incoming dispatch, inline reply, and inline reply failure revokes grants and deletes thumbnails`() =
        runTest {
            val spyContext = UriPermissionSpyContext(context)
            val auth = VaultAuthSessionManager().apply { setAppLockEnabled(true) }
            auth.unlockAppWithBiometricSuccess()
            val previewStore = FakePreviewPreferencesStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val dispatcher =
                createDispatcher(
                    vaultAuthSessionManager = auth,
                    dispatcherContext = spyContext,
                    previewStore = previewStore,
                )

            // 1. dispatchRedactedIncomingNotificationSuspend under lock
            val (uri1, file1) = stageFakeThumbnailFile("thumb_66666666666666666666666666666666.jpg")
            postPhotoMms(dispatcher, threadId = 601L, sender = "+15551116001", stagedUri = uri1)
            auth.lockSession()
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/601"),
                sender = "+15551116001",
                body = "Message after lock",
                threadId = 601L,
            )
            assertFalse("Lock redaction on incoming dispatch must delete thumbnail", file1.exists())
            assertTrue(spyContext.revoked.any { it.uri == uri1 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })

            // 2. postInlineReplyNotification lock redaction
            auth.unlockAppWithBiometricSuccess()
            val (uri2, file2) = stageFakeThumbnailFile("thumb_77777777777777777777777777777777.jpg")
            postPhotoMms(dispatcher, threadId = 602L, sender = "+15551116002", stagedUri = uri2)
            previewStore.setMode(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
            dispatcher.appendInlineReplySuspend(
                notificationId = dispatcher.threadNotificationId(602L, "+15551116002"),
                sender = "+15551116002",
                replyText = "Secret reply",
                threadId = 602L,
            )
            assertFalse("Inline reply redaction must delete thumbnail", file2.exists())
            assertTrue(spyContext.revoked.any { it.uri == uri2 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })

            // 3. notifyInlineReplyFailedSuspend
            previewStore.setMode(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val (uri3, file3) = stageFakeThumbnailFile("thumb_88888888888888888888888888888888.jpg")
            postPhotoMms(dispatcher, threadId = 603L, sender = "+15551116003", stagedUri = uri3)
            dispatcher.notifyInlineReplyFailedSuspend(
                notificationId = dispatcher.threadNotificationId(603L, "+15551116003"),
                sender = "+15551116003",
                threadId = 603L,
                failureReason = "Radio unavailable",
            )
            assertFalse("notifyInlineReplyFailedSuspend must delete thumbnail", file3.exists())
            assertTrue(spyContext.revoked.any { it.uri == uri3 && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })
        }

    @Test
    fun `pruneInactiveThreadStates and history eviction beyond MAX_THREAD_HISTORY_MESSAGES revoke grants and delete thumbnails`() =
        runTest {
            val spyContext = UriPermissionSpyContext(context)
            val dispatcher = createDispatcher(dispatcherContext = spyContext)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            // 1. pruneInactiveThreadStates when notification is cleared externally from NotificationManager
            val (inactiveUri, inactiveFile) = stageFakeThumbnailFile("thumb_99999999999999999999999999999999.jpg")
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/701"),
                sender = "+15551117001",
                subject = "Externally dismissed photo",
                retryableDownloadPending = false,
                threadId = 701L,
                mediaAttachment = NotificationMediaAttachment("image/jpeg", inactiveUri),
            )
            manager.cancel(dispatcher.threadNotificationId(701L, "+15551117001"))

            // Recording another message triggers pruneInactiveThreadStates()
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/702"),
                sender = "+15551117002",
                body = "Trigger prune",
                threadId = 702L,
            )
            assertFalse("pruneInactiveThreadStates must delete inactive thread thumbnail", inactiveFile.exists())
            assertTrue(spyContext.revoked.any { it.uri == inactiveUri && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION })

            // 2. Eviction beyond MAX_THREAD_HISTORY_MESSAGES (20)
            val (evictedUri, evictedFile) = stageFakeThumbnailFile("thumb_1234567890abcdef1234567890abcdef.jpg")
            val (retainedUri, retainedFile) = stageFakeThumbnailFile("thumb_fedcba0987654321fedcba0987654321.jpg")
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/703"),
                sender = "+15551117003",
                subject = "Oldest photo",
                retryableDownloadPending = false,
                threadId = 703L,
                mediaAttachment = NotificationMediaAttachment("image/jpeg", evictedUri),
            )
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/704"),
                sender = "+15551117003",
                subject = "Second photo",
                retryableDownloadPending = false,
                threadId = 703L,
                mediaAttachment = NotificationMediaAttachment("image/jpeg", retainedUri),
            )
            repeat(19) { index ->
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/${800 + index}"),
                    sender = "+15551117003",
                    body = "Message #$index",
                    threadId = 703L,
                )
            }

            assertFalse("Evicted history thumbnail must be deleted", evictedFile.exists())
            assertTrue(
                "Evicted history thumbnail must revoke SystemUI read permission",
                spyContext.revoked.any { it.uri == evictedUri && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION },
            )
            assertTrue("Retained history thumbnail must remain on disk", retainedFile.exists())
            assertTrue(retainedUri in dispatcher.activeStagedThumbnailUris())
        }

    @Test
    fun `NotificationThumbnailFileSupport enforces strict confinement to cacheDir mms_notification_thumbs`() {
        val outsideFile = File(context.cacheDir, "outside.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val traversalUri =
                Uri.parse("content://${context.packageName}.mmsfileprovider/mms_notification_thumbs/..%2Foutside.jpg")
            val wrongSubdirUri =
                Uri.parse("content://${context.packageName}.mmsfileprovider/mms_pdu_staging/pdu_0123456789abcdef0123456789abcdef.mms")
            val wrongAuthorityUri =
                Uri.parse("content://com.evil.provider/mms_notification_thumbs/thumb_0123456789abcdef0123456789abcdef.jpg")
            val fileSchemeUri = Uri.fromFile(outsideFile)

            assertNull(NotificationThumbnailFileSupport.resolveConfinedThumbnailFile(context, traversalUri))
            assertNull(NotificationThumbnailFileSupport.resolveConfinedThumbnailFile(context, wrongSubdirUri))
            assertNull(NotificationThumbnailFileSupport.resolveConfinedThumbnailFile(context, wrongAuthorityUri))
            assertNull(NotificationThumbnailFileSupport.resolveConfinedThumbnailFile(context, fileSchemeUri))
            assertFalse(NotificationThumbnailFileSupport.deleteConfinedThumbnailFile(context, traversalUri))
            assertTrue("File outside mms_notification_thumbs must never be deleted", outsideFile.exists())
        } finally {
            outsideFile.delete()
        }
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
    fun `SHOW_SENDER_ONLY skips thumbnail staging, keeps sender title, and releases prior staged thumbnails`() =
        runTest {
            val spyContext = UriPermissionSpyContext(context)
            val previewStore = FakePreviewPreferencesStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)
            val dispatcher =
                createDispatcher(
                    dispatcherContext = spyContext,
                    previewStore = previewStore,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val providerCalls = AtomicInteger(0)
            val (stagedUri, stagedFile) = stageFakeThumbnailFile("thumb_abababababababababababababababab.jpg")

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/412"),
                sender = "+15551112232",
                subject = "beach_vacation.jpg",
                retryableDownloadPending = false,
                threadId = 412L,
                senderDisplayName = "Alex",
                mediaAttachment = NotificationMediaAttachment("image/jpeg", stagedUri),
                mediaAttachmentProvider = {
                    providerCalls.incrementAndGet()
                    NotificationMediaAttachment("image/jpeg", stagedUri)
                },
            )

            assertEquals("Thumbnail staging must not run under SHOW_SENDER_ONLY", 0, providerCalls.get())
            assertTrue("SystemUI URI permission must not be granted under SHOW_SENDER_ONLY", spyContext.granted.isEmpty())
            val notificationId = dispatcher.threadNotificationId(412L, "+15551112232")
            val posted = activeNonSummaryNotification(manager, notificationId)!!
            assertEquals("Alex", posted.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals(
                context.getString(R.string.notification_redacted_new_mms),
                posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted))
            assertTrue(posted.actions.isNullOrEmpty())

            // Stage a thumbnail under SHOW_FULL_PREVIEWS, then switch to SHOW_SENDER_ONLY and verify cleanup
            previewStore.setMode(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            postPhotoMms(dispatcher, threadId = 413L, sender = "+15551112233", stagedUri = stagedUri)
            assertTrue(stagedFile.exists())
            assertTrue(stagedUri in dispatcher.activeStagedThumbnailUris())

            previewStore.setMode(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/414"),
                sender = "+15551112233",
                body = "Second message after switching to sender-only",
                threadId = 413L,
                senderDisplayName = "Casey",
            )
            assertFalse("Switching to SHOW_SENDER_ONLY must delete previously staged thumbnail", stagedFile.exists())
            assertTrue(
                "Switching to SHOW_SENDER_ONLY must revoke SystemUI read permission",
                spyContext.revoked.any { it.uri == stagedUri && it.modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION },
            )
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
