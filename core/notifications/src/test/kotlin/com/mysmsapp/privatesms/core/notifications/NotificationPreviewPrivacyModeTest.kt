package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationPreviewPrivacyModeTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var allowAllPrivacyFilter: MessageNotificationPrivacyFilter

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
        allowAllPrivacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `store defaults to HIDE_OTP_CODES and persists updates in AppMetadataDao`() =
        runBlocking {
            val dao = db.appMetadataDao()
            val store = AppMetadataNotificationPreviewPreferencesStore(dao)

            assertEquals(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, store.observeMode().first())

            dao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = 1_000L,
            )
            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT, store.observeMode().first())

            dao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
                nowMillis = 1_500L,
            )
            assertEquals(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY, store.observeMode().first())

            // Legacy hide-previews flag keeps precedence over SHOW_SENDER_ONLY until cleared
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                NotificationPreviewPrivacyMode.resolveEffectiveMode(
                    persistedModeRaw = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
                    hideSensitivePreviewsRaw = "true",
                ),
            )

            dao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 2_000L,
            )
            assertEquals(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS, store.getMode())
            assertEquals(
                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                dao.getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)?.metadataValue,
            )
        }

    @Test
    fun `HIDE_OTP_CODES default masks OTP in preview and MessagingStyle while keeping Copy OTP action`() {
        val context = prepareContext()
        val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = allowAllPrivacyFilter,
                previewPreferencesStore = store,
            )

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/501"),
            sender = "AD-HDFCBK-S",
            body = "Use OTP 739104 to verify your login.",
            subId = 1,
            threadId = 51L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notif =
            shadowOf(manager)
                .allNotifications
                .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

        assertEquals(Notification.VISIBILITY_PRIVATE, notif.visibility)
        assertNotNull(notif.publicVersion)
        val previewText =
            notif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse("OTP code must be masked in notification text", previewText.contains("739104"))
        assertTrue("Masked placeholder should appear in preview text", previewText.contains("••••••"))

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        assertNotNull(style)
        val styleText =
            style!!
                .messages
                .single()
                .text
                .toString()
        assertFalse("OTP code must be masked in MessagingStyle", styleText.contains("739104"))
        assertTrue(styleText.contains("••••••"))

        val copyOtpAction = notif.actions?.firstOrNull { it.title == "Copy OTP" }
        assertNotNull("Copy OTP action must remain available in HIDE_OTP_CODES mode", copyOtpAction)
    }

    @Test
    fun `SHOW_FULL_PREVIEWS displays unmasked OTP when unlocked while keeping lock-screen publicVersion redacted`() =
        runBlocking {
            val context = prepareContext()
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 1_000L,
            )

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    previewPreferencesStore = store,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/502"),
                sender = "AD-HDFCBK-S",
                body = "Use OTP 739104 to verify your login.",
                subId = 1,
                threadId = 52L,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val notif =
                shadowOf(manager)
                    .allNotifications
                    .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

            assertEquals(Notification.VISIBILITY_PRIVATE, notif.visibility)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)!!
            assertEquals(
                "Use OTP 739104 to verify your login.",
                style.messages
                    .single()
                    .text
                    .toString(),
            )
            val publicText =
                notif.publicVersion.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Lock-screen publicVersion must remain redacted", publicText.contains("739104"))
            assertEquals("New message", publicText)
        }

    @Test
    fun `HIDE_SENDER_AND_CONTENT redacts SMS, MMS, inline reply, and failed message notifications`() =
        runBlocking {
            val context = prepareContext()
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = 1_000L,
            )

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    previewPreferencesStore = store,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/503"),
                sender = "+919876543210",
                body = "Secret personal text 123456",
                subId = 1,
                threadId = 53L,
                senderDisplayName = "Aarav Sharma",
            )
            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/inbox/504"),
                sender = "+919876543211",
                subject = "Private invoice OTP 445566",
                retryableDownloadPending = false,
                subId = 1,
                threadId = 54L,
                senderDisplayName = "Priya Nair",
            )
            dispatcher.appendInlineReply(
                notificationId = 556,
                sender = "+919876543213",
                replyText = "Secret inline reply 998877",
                threadId = 56L,
                subId = 1,
                senderDisplayName = "Meera Iyer",
            )
            dispatcher.notifyFailedMessage(
                messageUri = Uri.parse("content://sms/failed/505"),
                recipient = "+919876543212",
                threadId = 55L,
                recipientDisplayName = "Rohan Mehta",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val posted =
                shadowOf(manager)
                    .allNotifications
                    .filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

            assertEquals(4, posted.size)
            posted.forEach(::assertFullyRedactedNotification)
        }

    private fun assertFullyRedactedNotification(notif: Notification) {
        val title =
            notif.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val text =
            notif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse(
            "Sender name must not appear: $title",
            title.contains("Aarav") || title.contains("Priya") || title.contains("Meera"),
        )
        assertFalse(
            "Message body must not appear: $text",
            text.contains("Secret") || text.contains("invoice") || text.contains("998877"),
        )
        assertFalse("Failed recipient must not appear: $text", text.contains("Rohan") || text.contains("9876543212"))
        assertNull(
            "MessagingStyle must be suppressed in HIDE_SENDER_AND_CONTENT",
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif),
        )
        assertTrue(
            "Reply/OTP actions must be suppressed in HIDE_SENDER_AND_CONTENT",
            notif.actions.isNullOrEmpty(),
        )
    }

    @Test
    fun `Whole-App Lock overrides SHOW_FULL_PREVIEWS with full redaction`() =
        runBlocking {
            val context = prepareContext()
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 1_000L,
            )

            val lockedSessionManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    vaultAuthSessionManager = lockedSessionManager,
                    previewPreferencesStore = store,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/506"),
                sender = "AD-HDFCBK-S",
                body = "Your OTP is 556677 for login.",
                subId = 1,
                threadId = 56L,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val notif =
                shadowOf(manager)
                    .allNotifications
                    .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

            val text =
                notif.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("New message", text)
            assertFalse(text.contains("556677"))
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif))
            assertTrue(notif.actions.isNullOrEmpty())
        }

    @Test
    fun `SHOW_SENDER_ONLY shows sender or conversation title with redacted body and suppresses history actions and bubbles`() =
        runBlocking {
            val context = prepareContext()
            val dispatcher = createSenderOnlyDispatcher(context)

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/601"),
                sender = "+919876543210",
                body = "Use OTP 739104 to verify your secret login.",
                subId = 1,
                threadId = 61L,
                senderDisplayName = "Aarav Sharma",
            )
            dispatcher.appendInlineReply(
                notificationId = 663,
                sender = "+919876543213",
                replyText = "Secret reply body 998877",
                threadId = 63L,
                subId = 1,
                senderDisplayName = "Meera Iyer",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val smsNotifId = dispatcher.threadNotificationId(61L, "+919876543210")
            val byId = manager.activeNotifications.associateBy({ it.id }, { it.notification })

            assertSenderOnlyNotification(
                notif = byId[smsNotifId]!!,
                expectedTitle = "Aarav Sharma",
                expectedBody = "New message",
                forbiddenSubstrings = listOf("739104", "secret login", "••••••"),
            )
            assertSenderOnlyNotification(
                notif = byId[663]!!,
                expectedTitle = "Meera Iyer",
                expectedBody = "New message",
                forbiddenSubstrings = listOf("Secret reply", "998877"),
            )
        }

    @Test
    fun `SHOW_SENDER_ONLY group MMS and repeating unread alert keep conversation title without leaking snippets`() =
        runBlocking {
            val context = prepareContext()
            val dispatcher = createSenderOnlyDispatcher(context)

            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/inbox/602"),
                sender = "+919876543211",
                subject = "confidential_invoice_2026.pdf",
                retryableDownloadPending = false,
                subId = 1,
                threadId = 62L,
                senderDisplayName = "Family Group",
                routingOptions = IncomingNotificationRoutingOptions(isGroupThread = true),
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val mmsNotifId = dispatcher.threadNotificationId(62L, "+919876543211")
            val mmsNotif = manager.activeNotifications.first { it.id == mmsNotifId }.notification
            assertSenderOnlyNotification(
                notif = mmsNotif,
                expectedTitle = "Family Group",
                expectedBody = "New multimedia message",
                forbiddenSubstrings = listOf("confidential_invoice_2026.pdf", "invoice"),
            )

            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES,
                value = "5",
                nowMillis = 1_100L,
            )
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT,
                value = "3",
                nowMillis = 1_100L,
            )
            val repeated =
                dispatcher.handleRepeatingUnreadAlertSuspend(
                    notificationId = mmsNotifId,
                    threadId = 62L,
                    attemptIndex = 1,
                    maxRepeats = 3,
                    intervalMinutes = 5,
                )
            assertTrue("Repeating unread alert should post in SHOW_SENDER_ONLY mode", repeated)
            val repeatedMmsNotif = manager.activeNotifications.first { it.id == mmsNotifId }.notification
            assertSenderOnlyNotification(
                notif = repeatedMmsNotif,
                expectedTitle = "Family Group",
                expectedBody = "New multimedia message",
                forbiddenSubstrings = listOf("confidential_invoice_2026.pdf", "invoice"),
            )
        }

    private suspend fun createSenderOnlyDispatcher(context: Context): AndroidSmsNotificationDispatcher {
        val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
        db.appMetadataDao().upsertValue(
            key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
            value = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
            nowMillis = 1_000L,
        )
        return AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = allowAllPrivacyFilter,
            previewPreferencesStore = store,
            routingStores = NotificationRoutingStores(appMetadataDao = db.appMetadataDao()),
            unreadThreadChecker = { _, _ -> true },
        )
    }

    @Test
    fun `Whole-App Lock overrides SHOW_SENDER_ONLY with full redaction`() =
        runBlocking {
            val context = prepareContext()
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
                nowMillis = 1_000L,
            )

            val lockedSessionManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    vaultAuthSessionManager = lockedSessionManager,
                    previewPreferencesStore = store,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/607"),
                sender = "+919876543210",
                body = "Private message text",
                subId = 1,
                threadId = 67L,
                senderDisplayName = "Aarav Sharma",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val notif =
                shadowOf(manager)
                    .allNotifications
                    .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            assertFullyRedactedNotification(notif)
        }

    @Test
    fun `preference storage error fails closed to HIDE_SENDER_AND_CONTENT`() =
        runBlocking {
            val context = prepareContext()
            val failingStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = emptyFlow()

                    override suspend fun getMode(): NotificationPreviewPrivacyMode {
                        error("Simulated preference storage failure")
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    previewPreferencesStore = failingStore,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/608"),
                sender = "+919876543210",
                body = "Secret content",
                subId = 1,
                threadId = 68L,
                senderDisplayName = "Aarav Sharma",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val notif =
                shadowOf(manager)
                    .allNotifications
                    .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            assertFullyRedactedNotification(notif)
        }

    private fun assertSenderOnlyNotification(
        notif: Notification,
        expectedTitle: String,
        expectedBody: String,
        forbiddenSubstrings: List<String>,
    ) {
        val title =
            notif.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val text =
            notif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedTitle, title)
        assertEquals(expectedBody, text)
        forbiddenSubstrings.forEach { forbidden ->
            assertFalse("Notification title must not leak '$forbidden': $title", title.contains(forbidden))
            assertFalse("Notification text must not leak '$forbidden': $text", text.contains(forbidden))
        }
        assertNull(
            "MessagingStyle must be suppressed in SHOW_SENDER_ONLY",
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif),
        )
        assertTrue(
            "Quick actions (reply/OTP/smart replies) must be suppressed in SHOW_SENDER_ONLY",
            notif.actions.isNullOrEmpty(),
        )
        assertNull("Bubbles must be suppressed in SHOW_SENDER_ONLY", notif.bubbleMetadata)
        assertEquals(Notification.VISIBILITY_PRIVATE, notif.visibility)
        assertNotNull("Lock-screen publicVersion must still be attached", notif.publicVersion)
        val publicTitle =
            notif.publicVersion.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val publicText =
            notif.publicVersion.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse("Lock-screen publicVersion must not leak sender name", publicTitle.contains(expectedTitle))
        assertEquals(expectedBody, publicText)
    }

    @Test
    fun `maskOtpCodeInText fast path preserves ASCII boundary and fallback parity`() {
        // Adjacent ASCII letters/digits: no bounded match -> falls back to plain substring replace.
        assertEquals(
            "Ref••••••X",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("Ref123456X", "123456"),
        )
        assertEquals(
            "9••••••0",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("91234560", "123456"),
        )

        // Adjacent non-ASCII characters are NOT in ASCII [A-Za-z0-9], so they count as bounded.
        assertEquals(
            "कोड••••••है and ID123456",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("कोड123456है and ID123456", "123456"),
        )
        assertEquals(
            "é••••••é and Ref123456",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("é123456é and Ref123456", "123456"),
        )

        // Repeated bounded occurrences are all masked.
        assertEquals(
            "OTP •••••• (repeat: ••••••).",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("OTP 739104 (repeat: 739104).", "739104"),
        )

        // Unbounded occurrence followed by a bounded occurrence masks only the bounded occurrence.
        assertEquals(
            "ID123456 and OTP ••••••",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("ID123456 and OTP 123456", "123456"),
        )
        // Overlapping unbounded prefix followed by a bounded occurrence still advances by 1 and masks the bounded match.
        assertEquals(
            "121212 and ••••••",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("121212 and 1212", "1212"),
        )
        // Bounded occurrence followed by an unbounded occurrence masks only the bounded occurrence.
        assertEquals(
            "OTP •••••• for Ref123456X",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("OTP 123456 for Ref123456X", "123456"),
        )

        // Exact string, punctuation boundaries, and regex metacharacters.
        assertEquals(
            "••••••",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("739104", "739104"),
        )
        assertEquals(
            "Code:••••••!",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("Code:12.34!", "12.34"),
        )

        // Spaced and hyphenated codes fall back to the flexible separator pattern.
        assertEquals(
            "Your code is •••••• for login.",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("Your code is 739 104 for login.", "739104"),
        )
        assertEquals(
            "Your code is •••••• for login.",
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("Your code is 739-104 for login.", "739104"),
        )

        // Blank code or empty text is a no-op.
        assertEquals("Keep 123456", NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("Keep 123456", "   "))
        assertEquals("", NotificationPreviewPrivacyModeResolver.maskOtpCodeInText("", "123456"))
    }

    @Test
    fun `policy properties exhaustively define redaction rules for every privacy mode`() {
        val expectedByMode =
            mapOf(
                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS to listOf(false, false, false, false),
                NotificationPreviewPrivacyMode.HIDE_OTP_CODES to listOf(false, false, true, false),
                NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY to listOf(false, true, false, true),
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT to listOf(true, true, false, true),
            )

        assertEquals(NotificationPreviewPrivacyMode.entries.toSet(), expectedByMode.keys)
        for (mode in NotificationPreviewPrivacyMode.entries) {
            val actual =
                listOf(
                    mode.hidesSenderIdentity,
                    mode.hidesMessageContent,
                    mode.masksOtpCodes,
                    mode.redactsNonMessageAlertDetails,
                )
            assertEquals("Unexpected policy flags for $mode", expectedByMode.getValue(mode), actual)
        }
    }

    @Test
    fun `SHOW_SENDER_ONLY keeps failed message recipient visible while hiding it under Whole-App Lock`() =
        runBlocking {
            val context = prepareContext()
            val dispatcher = createSenderOnlyDispatcher(context)

            dispatcher.notifyFailedMessage(
                messageUri = Uri.parse("content://sms/failed/609"),
                recipient = "+919876543212",
                threadId = 69L,
                recipientDisplayName = "Rohan Mehta",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val failedNotif =
                shadowOf(manager)
                    .allNotifications
                    .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            val text =
                failedNotif.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected recipient visible in SHOW_SENDER_ONLY failed alert: $text", text.contains("Rohan Mehta"))
            val publicText =
                failedNotif.publicVersion.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Lock-screen publicVersion must redact failed recipient", publicText.contains("Rohan Mehta"))
        }

    @Test
    fun `maskOtpCodesInPreviewText masks extracted OTPs and preserves non-OTP text`() {
        assertEquals(
            "Use OTP •••••• to verify your login.",
            maskOtpCodesInPreviewText("Use OTP 739104 to verify your login."),
        )
        assertEquals(
            "Dinner at 7pm near Gate 4",
            maskOtpCodesInPreviewText("Dinner at 7pm near Gate 4"),
        )
        assertEquals("   ", maskOtpCodesInPreviewText("   "))
    }

    private fun prepareContext(): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val launchIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                `package` = context.packageName
            }
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = context.packageName
                        name = "${context.packageName}.MainActivity"
                    }
            }
        shadowOf(context.packageManager).addResolveInfoForIntent(launchIntent, resolveInfo)
        return context
    }
}
