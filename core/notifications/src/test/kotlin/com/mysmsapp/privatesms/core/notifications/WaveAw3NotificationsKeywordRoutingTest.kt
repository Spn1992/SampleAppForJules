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
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.CompiledKeywordRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAw3NotificationsKeywordRoutingTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var routingStores: NotificationRoutingStores
    private lateinit var dispatcher: AndroidSmsNotificationDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleDao = db.blockRuleDao(),
            )
        routingStores =
            NotificationRoutingStores(
                appMetadataDao = db.appMetadataDao(),
                scopedMoveRuleDao = db.scopedMoveRuleDao(),
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                classificationAuditDao = db.classificationAuditDao(),
                keywordSortingRuleDao = db.keywordSortingRuleDao(),
            )
        dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = privacyFilter,
                routingStores = routingStores,
            )
    }

    @After
    fun tearDown() {
        routingStores.clearKeywordRuleMatcherCache()
        db.close()
    }

    private fun notificationForThread(
        threadId: Long,
        sender: String,
    ): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(threadId, sender)
        return manager.activeNotifications.first { it.id == notificationId }.notification
    }

    private fun keywordRule(
        ruleId: String,
        keyword: String,
        category: SmsCategory,
        isEnabled: Boolean = true,
        priority: Int = 0,
    ): KeywordSortingRuleEntity =
        KeywordSortingRuleEntity(
            ruleId = ruleId,
            keyword = keyword,
            targetCategory = category.name,
            customFolderName = null,
            matchMode = KeywordMatchMode.CONTAINS.name,
            isEnabled = isEnabled,
            priority = priority,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        )

    @Test
    fun `enabled keyword rule routes incoming SMS and MMS to target category channel`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(
                keywordRule("kw-invoice", "invoice", SmsCategory.TRANSACTIONS),
            )
            db.keywordSortingRuleDao().upsert(
                keywordRule("kw-digest", "newsletter", SmsCategory.PROMOTIONS),
            )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8101"),
                sender = "+919800008101",
                body = "Your monthly invoice is ready.",
                threadId = 811L,
                senderDisplayName = "Billing",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                notificationForThread(811L, "+919800008101").channelId,
            )

            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/inbox/8102"),
                sender = "+919800008102",
                subject = "Weekly newsletter digest",
                retryableDownloadPending = false,
                threadId = 812L,
                senderDisplayName = "Updates",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                notificationForThread(812L, "+919800008102").channelId,
            )
        }

    @Test
    fun `disabled keyword rule is ignored and caller category applies`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(
                keywordRule("kw-off", "voucher", SmsCategory.PROMOTIONS, isEnabled = false),
            )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8103"),
                sender = "+919800008103",
                body = "Here is your voucher code for dinner",
                threadId = 813L,
                senderDisplayName = "Aarav",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                notificationForThread(813L, "+919800008103").channelId,
            )
        }

    @Test
    fun `single message override and scoped move rule take precedence over keyword rule`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(
                keywordRule("kw-promo", "statement", SmsCategory.PROMOTIONS),
            )
            db.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity.fromModel(
                    ScopedMoveRule(
                        ruleId = "scoped-tx",
                        normalizedSender = "AD-ACMEBK-S",
                        displaySender = "AD-ACMEBK-S",
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.TRANSACTIONS,
                        customFolderName = null,
                        normalizedTemplateHash = "",
                        intentLabels = emptySet(),
                        createdAtEpochMs = 1_000L,
                        updatedAtEpochMs = 1_000L,
                    ),
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8104"),
                sender = "AD-ACMEBK-S",
                body = "Your statement is ready",
                threadId = 814L,
                senderDisplayName = "Acme Bank",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                notificationForThread(814L, "AD-ACMEBK-S").channelId,
            )

            val singleUri = Uri.parse("content://sms/inbox/8105")
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = singleUri.toString(),
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = 2_000L,
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = singleUri,
                sender = "AD-ACMEBK-S",
                body = "Your statement is ready",
                threadId = 815L,
                senderDisplayName = "Acme Bank",
                category = SmsCategory.PROMOTIONS,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                notificationForThread(815L, "AD-ACMEBK-S").channelId,
            )
        }

    @Test
    fun `keyword rules respect OTP protection TRAI promotional cap spam reply suppression and muted senders`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(keywordRule("kw-otp", "login", SmsCategory.PROMOTIONS))
            db.keywordSortingRuleDao().upsert(keywordRule("kw-sale", "sale", SmsCategory.TRANSACTIONS))
            db.keywordSortingRuleDao().upsert(keywordRule("kw-spam", "crypto", SmsCategory.SPAM))

            // OTP stays on OTP channel
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8106"),
                sender = "AD-HDFCBK-S",
                body = "Your OTP is 654321 for login.",
                threadId = 816L,
                senderDisplayName = "HDFC",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_OTP,
                notificationForThread(816L, "AD-HDFCBK-S").channelId,
            )

            // TRAI -P promotional sender cannot be promoted to Transactions channel
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8107"),
                sender = "VM-SHOP-P",
                body = "Mega sale ends tonight!",
                threadId = 817L,
                senderDisplayName = "Shop",
                category = SmsCategory.PROMOTIONS,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                notificationForThread(817L, "VM-SHOP-P").channelId,
            )

            // Keyword rule targeting SPAM suppresses inline Reply and uses silent Promotions channel
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8108"),
                sender = "+919800008108",
                body = "Join this crypto group today",
                threadId = 818L,
                senderDisplayName = "Unknown",
                category = SmsCategory.PERSONAL,
            )
            val spamNotif = notificationForThread(818L, "+919800008108")
            assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, spamNotif.channelId)
            assertNull(spamNotif.actions?.firstOrNull { it.title?.toString() == "Reply" })

            // Muted sender remains completely suppressed even when keyword rule matches
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:+919800008109",
                    isMuted = true,
                    updatedAtMillis = 1_000L,
                ),
            )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val beforeCount = manager.activeNotifications.size
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8109"),
                sender = "+919800008109",
                body = "Join this crypto group today",
                threadId = 819L,
                senderDisplayName = "Muted",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(beforeCount, manager.activeNotifications.size)
        }

    @Test
    fun `keyword rules do not demote protected bank debit or security alert messages`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(keywordRule("kw-demote-promo", "hdfc", SmsCategory.PROMOTIONS))
            db.keywordSortingRuleDao().upsert(keywordRule("kw-demote-spam", "unauthorized", SmsCategory.SPAM))

            // Protected bank debit anchor matching a PROMOTIONS keyword rule still routes to Transactions
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8110"),
                sender = "AX-HDFCBK-S",
                body = "Rs. 1,250.00 debited from HDFC A/c XX4821 at SWIGGY on 05-Dec-2026.",
                threadId = 820L,
                senderDisplayName = "HDFC Bank",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                notificationForThread(820L, "AX-HDFCBK-S").channelId,
            )

            // Protected security alert anchor matching a SPAM keyword rule still routes to Transactions
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8111"),
                sender = "VM-ICICIB-T",
                body = "Security alert: Unauthorized login attempt detected on your NetBanking account.",
                threadId = 821L,
                senderDisplayName = "ICICI Bank",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                notificationForThread(821L, "VM-ICICIB-T").channelId,
            )
        }

    @Test
    fun `preview privacy store preserves createdAt timestamp via AppMetadataDao upsertValue`() =
        runBlocking {
            val dao = db.appMetadataDao()
            val store = AppMetadataNotificationPreviewPreferencesStore(dao)
            dao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 1_000L,
            )
            val firstRecord =
                dao.getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)!!

            dao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = 2_000L,
            )
            val updatedRecord =
                dao.getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)!!

            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name, updatedRecord.metadataValue)
            assertEquals(firstRecord.createdAtEpochMillis, updatedRecord.createdAtEpochMillis)
            assertTrue(updatedRecord.updatedAtEpochMillis >= firstRecord.updatedAtEpochMillis)
        }

    @Test
    fun `scoped rules do not demote protected debit mandate or security alerts while non-protected promos obey`() =
        runBlocking {
            val debitBody = "Rs. 1,250.00 debited from HDFC A/c XX4821 at SWIGGY on 05-Dec-2026."
            val mandateBody =
                "AutoPay pre-debit alert: Rs. 499.00 will be debited from HDFC A/c XX4821 on 28-Dec-2026 for Netflix Mandate Ref UMN12345."
            val securityBody = "Security alert: Unauthorized login attempt detected on your NetBanking account."
            val promoBody = "Exclusive festive offer: Get 10% cashback on HDFC credit card spends this weekend."
            val scorer = JointSmsScorer()
            val debitLabels = scorer.classify(IncomingSms("m-debit", "AX-HDFCBK-S", debitBody)).labels

            db.scopedMoveRuleDao().upsertRule(allNonOtpScopedRule("sc-all-promo", "AX-HDFCBK-S", SmsCategory.PROMOTIONS))
            db.scopedMoveRuleDao().upsertRule(
                similarMessagesScopedRule(
                    ruleId = "sc-sim-debit",
                    sender = "AX-HDFCBK-S",
                    category = SmsCategory.PROMOTIONS,
                    templateHash = SmsTemplateNormalizer.computeTemplateHash(debitBody),
                    intentLabels = debitLabels,
                ),
            )
            db.scopedMoveRuleDao().upsertRule(allNonOtpScopedRule("sc-all-spam", "VM-ICICIB-T", SmsCategory.SPAM))

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8201"),
                sender = "AX-HDFCBK-S",
                body = debitBody,
                threadId = 831L,
                senderDisplayName = "HDFC Bank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notificationForThread(831L, "AX-HDFCBK-S").channelId)

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8202"),
                sender = "AX-HDFCBK-S",
                body = mandateBody,
                threadId = 832L,
                senderDisplayName = "HDFC Bank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notificationForThread(832L, "AX-HDFCBK-S").channelId)

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8203"),
                sender = "VM-ICICIB-T",
                body = securityBody,
                threadId = 833L,
                senderDisplayName = "ICICI Bank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notificationForThread(833L, "VM-ICICIB-T").channelId)

            // Non-protected promotional message from the same bank sender still obeys the scoped move rule
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8204"),
                sender = "AX-HDFCBK-S",
                body = promoBody,
                threadId = 834L,
                senderDisplayName = "HDFC Bank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, notificationForThread(834L, "AX-HDFCBK-S").channelId)
        }

    @Test
    fun `scoped rules enforce TRAI promotional hard-cap and SIMILAR_MESSAGES intentLabels matching`() =
        runBlocking {
            db.scopedMoveRuleDao().upsertRule(allNonOtpScopedRule("sc-trai-p", "VM-SHOP-P", SmsCategory.TRANSACTIONS))
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8205"),
                sender = "VM-SHOP-P",
                body = "Mega sale ends tonight!",
                threadId = 835L,
                senderDisplayName = "Shop",
                category = SmsCategory.PROMOTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, notificationForThread(835L, "VM-SHOP-P").channelId)

            val statementBody = "Your monthly statement is ready for viewing."
            db.scopedMoveRuleDao().upsertRule(
                similarMessagesScopedRule(
                    ruleId = "sc-sim-mismatch",
                    sender = "AD-ACMEBK-S",
                    category = SmsCategory.PROMOTIONS,
                    templateHash = SmsTemplateNormalizer.computeTemplateHash(statementBody),
                    intentLabels = setOf(MessageLabel.SECURITY_ALERT),
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/8206"),
                sender = "AD-ACMEBK-S",
                body = statementBody,
                threadId = 836L,
                senderDisplayName = "Acme Bank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notificationForThread(836L, "AD-ACMEBK-S").channelId)
        }

    @Test
    fun `repeated incoming SMS dispatches reuse cached keyword matcher with a single initial DB read`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(keywordRule("kw-cache", "invoice", SmsCategory.TRANSACTIONS))
            val countingDao = CountingKeywordSortingRuleDao(db.keywordSortingRuleDao())
            val cachedStores = NotificationRoutingStores(keywordSortingRuleDao = countingDao)
            val cachedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = cachedStores,
                )
            try {
                // Lazy initialization: constructor must not query or observe the DAO
                assertEquals(0, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(0, countingDao.observeEnabledCalls.get())

                repeat(4) { index ->
                    cachedDispatcher.notifyIncomingSms(
                        messageUri = Uri.parse("content://sms/inbox/${8301 + index}"),
                        sender = "+91980000${8301 + index}",
                        body = "Monthly invoice #$index is ready",
                        threadId = 840L + index,
                        senderDisplayName = "Billing",
                        category = SmsCategory.PERSONAL,
                    )
                    assertEquals(
                        NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                        notificationForThread(840L + index, "+91980000${8301 + index}").channelId,
                    )
                }

                assertEquals(1, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(1, countingDao.observeEnabledCalls.get())
                assertSame(
                    cachedStores.compiledKeywordRuleMatcherOrNull(),
                    cachedStores.compiledKeywordRuleMatcherOrNull(),
                )
            } finally {
                cachedStores.clearKeywordRuleMatcherCache()
            }
        }

    @Test
    fun `rule upserts and enable toggles refresh cached keyword matcher reactively`() =
        runBlocking {
            val countingDao = CountingKeywordSortingRuleDao(db.keywordSortingRuleDao())
            val cachedStores = NotificationRoutingStores(keywordSortingRuleDao = countingDao)
            val cachedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = cachedStores,
                )
            try {
                // Warm cache while empty
                cachedDispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/8311"),
                    sender = "+919800008311",
                    body = "Weekly newsletter digest for Sunday",
                    threadId = 851L,
                    senderDisplayName = "Updates",
                    category = SmsCategory.PERSONAL,
                )
                assertEquals(NotificationChannelRouter.CHANNEL_PERSONAL, notificationForThread(851L, "+919800008311").channelId)

                // Upsert enabled rule and await reactive refresh
                db.keywordSortingRuleDao().upsert(keywordRule("kw-newsletter", "newsletter", SmsCategory.PROMOTIONS))
                awaitCondition { cachedStores.compiledKeywordRuleMatcherOrNull()?.findFirstMatch("newsletter") != null }
                cachedDispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/8312"),
                    sender = "+919800008312",
                    body = "Weekly newsletter digest for Sunday",
                    threadId = 852L,
                    senderDisplayName = "Updates",
                    category = SmsCategory.PERSONAL,
                )
                assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, notificationForThread(852L, "+919800008312").channelId)

                // Disable rule and await reactive refresh
                db.keywordSortingRuleDao().setEnabled("kw-newsletter", isEnabled = false, updatedAtEpochMs = 2_000L)
                awaitCondition { cachedStores.compiledKeywordRuleMatcherOrNull()?.isEmpty == true }
                cachedDispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/8313"),
                    sender = "+919800008313",
                    body = "Weekly newsletter digest for Sunday",
                    threadId = 853L,
                    senderDisplayName = "Updates",
                    category = SmsCategory.PERSONAL,
                )
                assertEquals(NotificationChannelRouter.CHANNEL_PERSONAL, notificationForThread(853L, "+919800008313").channelId)
                assertEquals(1, countingDao.getEnabledSnapshotCalls.get())
            } finally {
                cachedStores.clearKeywordRuleMatcherCache()
            }
        }

    @Test
    fun `data erasure clears cached keyword matcher and resets observation`() =
        runBlocking {
            db.keywordSortingRuleDao().upsert(keywordRule("kw-erase", "receipt", SmsCategory.TRANSACTIONS))
            val countingDao = CountingKeywordSortingRuleDao(db.keywordSortingRuleDao())
            val cachedStores = NotificationRoutingStores(keywordSortingRuleDao = countingDao)
            val cachedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = cachedStores,
                )
            try {
                cachedDispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/8321"),
                    sender = "+919800008321",
                    body = "Payment receipt attached",
                    threadId = 861L,
                    senderDisplayName = "Store",
                    category = SmsCategory.PERSONAL,
                )
                assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notificationForThread(861L, "+919800008321").channelId)
                assertEquals(1, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(1, countingDao.observeEnabledCalls.get())

                db.keywordSortingRuleDao().clearAll()
                DatabaseDataErasureNotifier.notifyAllAppDataErased()

                cachedDispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/8322"),
                    sender = "+919800008322",
                    body = "Payment receipt attached",
                    threadId = 862L,
                    senderDisplayName = "Store",
                    category = SmsCategory.PERSONAL,
                )
                assertEquals(NotificationChannelRouter.CHANNEL_PERSONAL, notificationForThread(862L, "+919800008322").channelId)
                assertEquals(2, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(2, countingDao.observeEnabledCalls.get())
            } finally {
                cachedStores.clearKeywordRuleMatcherCache()
            }
        }

    @Test
    fun `empty enabled rule sets are cached without repeated DB queries and errors recover cleanly`() =
        runBlocking {
            val countingDao = CountingKeywordSortingRuleDao(db.keywordSortingRuleDao())
            val cachedStores = NotificationRoutingStores(keywordSortingRuleDao = countingDao)
            val cachedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = cachedStores,
                )
            try {
                countingDao.failNextGetEnabledSnapshot = true
                assertNull(cachedStores.compiledKeywordRuleMatcherOrNull())
                assertEquals(1, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(0, countingDao.observeEnabledCalls.get())

                repeat(3) { index ->
                    cachedDispatcher.notifyIncomingSms(
                        messageUri = Uri.parse("content://sms/inbox/${8331 + index}"),
                        sender = "+91980000${8331 + index}",
                        body = "Hello there #$index",
                        threadId = 870L + index,
                        senderDisplayName = "Friend",
                        category = SmsCategory.PERSONAL,
                    )
                    assertEquals(
                        NotificationChannelRouter.CHANNEL_PERSONAL,
                        notificationForThread(870L + index, "+91980000${8331 + index}").channelId,
                    )
                }

                assertEquals(2, countingDao.getEnabledSnapshotCalls.get())
                assertEquals(1, countingDao.observeEnabledCalls.get())
                assertSame(CompiledKeywordRuleMatcher.EMPTY, cachedStores.compiledKeywordRuleMatcherOrNull())
            } finally {
                cachedStores.clearKeywordRuleMatcherCache()
            }
        }
}

private class CountingKeywordSortingRuleDao(
    private val delegate: KeywordSortingRuleDao,
) : KeywordSortingRuleDao by delegate {
    val getEnabledSnapshotCalls = AtomicInteger(0)
    val observeEnabledCalls = AtomicInteger(0)

    @Volatile
    var failNextGetEnabledSnapshot: Boolean = false

    override suspend fun getEnabledSnapshot(): List<KeywordSortingRuleEntity> {
        getEnabledSnapshotCalls.incrementAndGet()
        if (failNextGetEnabledSnapshot) {
            failNextGetEnabledSnapshot = false
            throw IllegalStateException("Simulated SQLCipher read failure")
        }
        return delegate.getEnabledSnapshot()
    }

    override fun observeEnabled(): Flow<List<KeywordSortingRuleEntity>> {
        observeEnabledCalls.incrementAndGet()
        return delegate.observeEnabled()
    }
}

private suspend fun awaitCondition(
    timeoutMs: Long = 2_000L,
    predicate: suspend () -> Boolean,
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (predicate()) return
        delay(10L)
    }
    assertTrue("Condition was not met within ${timeoutMs}ms", predicate())
}

private fun allNonOtpScopedRule(
    ruleId: String,
    sender: String,
    category: SmsCategory,
): ScopedMoveRuleEntity =
    ScopedMoveRuleEntity.fromModel(
        ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = RuleScope.ALL_NON_OTP,
            targetCategory = category,
            customFolderName = null,
            normalizedTemplateHash = "",
            intentLabels = emptySet(),
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        ),
    )

private fun similarMessagesScopedRule(
    ruleId: String,
    sender: String,
    category: SmsCategory,
    templateHash: String,
    intentLabels: Set<MessageLabel>,
): ScopedMoveRuleEntity =
    ScopedMoveRuleEntity.fromModel(
        ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = RuleScope.SIMILAR_MESSAGES,
            targetCategory = category,
            customFolderName = null,
            normalizedTemplateHash = templateHash,
            intentLabels = intentLabels,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        ),
    )
