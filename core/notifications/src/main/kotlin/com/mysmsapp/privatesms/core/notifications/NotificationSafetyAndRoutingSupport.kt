package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.CompiledKeywordRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordSortingRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional persistence collaborators used by [AndroidSmsNotificationDispatcher] to:
 * 1. Resolve the user's persisted OTP clipboard auto-clear delay setting.
 * 2. Resolve user category overrides (`SingleMessageOverrideDao`, `ScopedMoveRuleDao`, `KeywordSortingRuleDao`).
 * 3. Detect phishing/scam flags (`ClassificationAuditDao`).
 */
@Singleton
@Suppress("LongParameterList")
class NotificationRoutingStores private constructor(
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val classificationAuditDaoProvider: (() -> ClassificationAuditDao?)?,
    private val keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)? = null,
    private val conversationNotificationPreferenceDaoProvider: (() -> ConversationNotificationPreferenceDao?)? = null,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)? = null,
    private val inboxThreadSummaryDaoProvider: (() -> InboxThreadSummaryDao?)? = null,
) {
    @Inject
    @Suppress("LongParameterList")
    constructor(
        appMetadataDao: Lazy<AppMetadataDao>,
        scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        classificationAuditDao: Lazy<ClassificationAuditDao>,
        keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        conversationNotificationPreferenceDao: Lazy<ConversationNotificationPreferenceDao>,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        inboxThreadSummaryDao: Lazy<InboxThreadSummaryDao>,
    ) : this(
        appMetadataDaoProvider = { appMetadataDao.get() },
        scopedMoveRuleDaoProvider = { scopedMoveRuleDao.get() },
        singleMessageOverrideDaoProvider = { singleMessageOverrideDao.get() },
        classificationAuditDaoProvider = { classificationAuditDao.get() },
        keywordSortingRuleDaoProvider = { keywordSortingRuleDao.get() },
        conversationNotificationPreferenceDaoProvider = { conversationNotificationPreferenceDao.get() },
        threadTriageStateDaoProvider = { threadTriageStateDao.get() },
        inboxThreadSummaryDaoProvider = { inboxThreadSummaryDao.get() },
    )

    @Suppress("LongParameterList")
    constructor(
        appMetadataDao: AppMetadataDao? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        classificationAuditDao: ClassificationAuditDao? = null,
        keywordSortingRuleDao: KeywordSortingRuleDao? = null,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao? = null,
        threadTriageStateDao: ThreadTriageStateDao? = null,
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
    ) : this(
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        classificationAuditDaoProvider = classificationAuditDao?.let { dao -> { dao } },
        keywordSortingRuleDaoProvider = keywordSortingRuleDao?.let { dao -> { dao } },
        conversationNotificationPreferenceDaoProvider = conversationNotificationPreferenceDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        inboxThreadSummaryDaoProvider = inboxThreadSummaryDao?.let { dao -> { dao } },
    )

    private val keywordRuleMatcherCache = KeywordRuleMatcherCache()

    init {
        val weakSelf = WeakReference(this)
        lateinit var listener: () -> Unit
        listener = {
            val stores = weakSelf.get()
            if (stores == null) {
                DatabaseDataErasureNotifier.unregisterListener(listener)
            } else {
                stores.clearKeywordRuleMatcherCache()
            }
        }
        DatabaseDataErasureNotifier.registerListener(listener)
    }

    internal fun appMetadataDaoOrNull(): AppMetadataDao? = appMetadataDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun scopedMoveRuleDaoOrNull(): ScopedMoveRuleDao? = scopedMoveRuleDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun singleMessageOverrideDaoOrNull(): SingleMessageOverrideDao? =
        singleMessageOverrideDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun classificationAuditDaoOrNull(): ClassificationAuditDao? =
        classificationAuditDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun keywordSortingRuleDaoOrNull(): KeywordSortingRuleDao? =
        keywordSortingRuleDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal suspend fun compiledKeywordRuleMatcherOrNull(): CompiledKeywordRuleMatcher? {
        keywordRuleMatcherCache.currentOrNull()?.let { return it }
        val dao = keywordSortingRuleDaoOrNull() ?: return null
        return keywordRuleMatcherCache.getOrLoad(dao)
    }

    internal fun clearKeywordRuleMatcherCache() {
        keywordRuleMatcherCache.clear()
    }

    internal fun conversationNotificationPreferenceDaoOrNull(): ConversationNotificationPreferenceDao? =
        conversationNotificationPreferenceDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun threadTriageStateDaoOrNull(): ThreadTriageStateDao? =
        threadTriageStateDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun inboxThreadSummaryDaoOrNull(): InboxThreadSummaryDao? =
        inboxThreadSummaryDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }
}

private class KeywordRuleMatcherCache {
    private data class CachedKeywordRuleMatcher(
        val entities: List<KeywordSortingRuleEntity>,
        val matcher: CompiledKeywordRuleMatcher,
    )

    private val stateLock = Any()
    private val loadMutex = Mutex()
    private val cachedMatcher = AtomicReference<CachedKeywordRuleMatcher?>(null)
    private val observerJob = AtomicReference<Job?>(null)
    private val observerScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    private var cacheGeneration: Long = 0L

    fun currentOrNull(): CompiledKeywordRuleMatcher? = cachedMatcher.get()?.matcher

    suspend fun getOrLoad(dao: KeywordSortingRuleDao): CompiledKeywordRuleMatcher? {
        cachedMatcher.get()?.let { return it.matcher }
        return loadMutex.withLock {
            cachedMatcher.get()?.let { return@withLock it.matcher }
            val loadGeneration = synchronized(stateLock) { cacheGeneration }
            try {
                val entities = dao.getEnabledSnapshot()
                val compiled = compileMatcher(entities)
                val committed =
                    synchronized(stateLock) {
                        if (cacheGeneration != loadGeneration) {
                            false
                        } else {
                            cachedMatcher.set(CachedKeywordRuleMatcher(entities = entities, matcher = compiled))
                            ensureObserverLocked(dao = dao, observerGeneration = loadGeneration)
                            true
                        }
                    }
                if (committed) compiled else null
            } catch (throwable: CancellationException) {
                throw throwable
            } catch (_: Throwable) {
                clear()
                null
            }
        }
    }

    fun clear() {
        synchronized(stateLock) {
            cacheGeneration++
            cachedMatcher.set(null)
            observerJob.getAndSet(null)?.cancel()
        }
    }

    private fun ensureObserverLocked(
        dao: KeywordSortingRuleDao,
        observerGeneration: Long,
    ) {
        val existing = observerJob.get()
        if (existing != null && existing.isActive) return
        val job =
            observerScope.launch {
                try {
                    dao.observeEnabled().collect { entities ->
                        if (synchronized(stateLock) { cacheGeneration != observerGeneration }) {
                            return@collect
                        }
                        val current = cachedMatcher.get()
                        if (current != null && current.entities == entities) {
                            return@collect
                        }
                        val compiled = compileMatcher(entities)
                        synchronized(stateLock) {
                            if (cacheGeneration == observerGeneration) {
                                cachedMatcher.set(
                                    CachedKeywordRuleMatcher(entities = entities, matcher = compiled),
                                )
                            }
                        }
                    }
                } catch (throwable: CancellationException) {
                    throw throwable
                } catch (_: Throwable) {
                    synchronized(stateLock) {
                        if (cacheGeneration == observerGeneration) {
                            cacheGeneration++
                            cachedMatcher.set(null)
                            observerJob.getAndSet(null)?.cancel()
                        }
                    }
                }
            }
        observerJob.getAndSet(job)?.cancel()
    }

    private fun compileMatcher(entities: List<KeywordSortingRuleEntity>): CompiledKeywordRuleMatcher {
        if (entities.isEmpty()) return CompiledKeywordRuleMatcher.EMPTY
        return KeywordSortingRuleMatcher.compile(entities.map { it.toMatchSpec() })
    }
}

internal data class ResolvedNotificationRouting(
    val resolvedCategory: SmsCategory?,
    val isScamOrPhishing: Boolean,
)

internal object OtpClipboardAutoClearDelayResolver {
    suspend fun resolveConfiguredDelaySecondsSuspend(
        context: Context,
        stores: NotificationRoutingStores?,
    ): Int? {
        val dao = stores?.appMetadataDaoOrNull()
        val persistedFromDb =
            if (dao != null) {
                runCatching {
                    dao
                        .getByKey(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                        ?.metadataValue
                        ?.toIntOrNull()
                        ?.coerceAtLeast(0)
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrNull()
            } else {
                null
            }
        if (persistedFromDb != null) {
            return persistedFromDb
        }
        return runCatching {
            withContext(Dispatchers.IO) {
                val prefs =
                    context.getSharedPreferences(
                        NotificationActionContract.SECURITY_PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                if (prefs.contains(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)) {
                    prefs
                        .getInt(
                            NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                            NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        ).coerceAtLeast(0)
                } else {
                    null
                }
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
    }
}

@Suppress("TooManyFunctions")
internal object NotificationSafetyAndRoutingResolver {
    private val SCAM_LURE_PATTERN =
        Regex(
            """\b(?:kyc\s+(?:suspended|blocked|expired|pending|frozen)|""" +
                """account\s+(?:blocked|suspended|frozen|deactivated|closed)|""" +
                """electricity\s+(?:bill|power)\s+.*disconnect|""" +
                """power\s+will\s+be\s+disconnected|""" +
                """update\s+(?:your\s+)?(?:kyc|pan)|""" +
                """click\s+(?:here|now|the\s+link)\s+(?:to\s+verify|immediately)|""" +
                """urgent\s+action\s+required|""" +
                """you\s+have\s+won\s+(?:a\s+)?(?:lottery|prize|jackpot))\b""",
        )

    private val RISKY_URL_PATTERN =
        Regex(
            """(?:https?://(?:\d{1,3}\.){3}\d{1,3}|https?://\S*xn--|\b(?:bit\.ly|tinyurl\.com|t\.co|cutt\.ly|rb\.gy|shorturl\.at|is\.gd|rebrand\.ly|ow\.ly|goo\.gl)/\S+|\.apk(?:\b|[?#]))""",
        )

    private val INSECURE_HTTP_URL_PATTERN = Regex("""\bhttp://\S+""")

    private val INSTITUTION_LURE_PATTERN =
        Regex(
            """\b(?:kyc|pan\s+card|aadhaar|aadhar|bank\s+account|sbi|hdfc|icici|axis\s+bank|""" +
                """kotak|yono|netbanking|debit\s+card|credit\s+card|upi\s+(?:id|pin|account)|""" +
                """electricity\s+(?:bill|power|board)|power\s+disconnection|customs|""" +
                """india\s+post|dhl|fedex|courier\s+held|e-challan|challan|fastag|""" +
                """income\s+tax|rbi|debited|credited)\b""",
        )

    private val URGENCY_PATTERN =
        Regex(
            """\b(?:immediately|urgent|disconnected\s+tonight|blocked\s+today|""" +
                """within\s+\d+\s+hours?|suspended|blocked|disconnected|deactivated|frozen|""" +
                """will\s+be\s+closed|avoid\s+(?:suspension|disconnection|blocking)|verify\s+now)\b""",
        )

    private val PERSONAL_PHONE_PATTERN = Regex("""^\+?\d{10,15}$""")
    private val PHONE_FORMAT_CHARS_PATTERN = Regex("""[\s\-()]""")

    private val baselineScorer: JointSmsScorer by lazy { JointSmsScorer() }

    @Suppress("LongParameterList")
    suspend fun resolveSuspend(
        messageUri: Uri?,
        sender: String,
        body: String,
        category: SmsCategory?,
        categoryOverride: SmsCategory?,
        isScamFlagged: Boolean,
        phishingBanner: PhishingBanner?,
        stores: NotificationRoutingStores?,
    ): ResolvedNotificationRouting {
        val candidateIds = candidateMessageIds(messageUri)
        val (resolvedCategory, auditPhishingOrSpam) =
            resolvePersistedRoutingAndAuditSuspend(
                candidateIds = candidateIds,
                sender = sender,
                body = body,
                callerCategory = category,
                categoryOverride = categoryOverride,
                stores = stores,
            )
        val scamOrPhishing =
            isScamFlagged ||
                phishingBanner != null ||
                auditPhishingOrSpam ||
                resolvedCategory == SmsCategory.SPAM ||
                matchesNotificationScamHeuristics(sender, body)
        return ResolvedNotificationRouting(
            resolvedCategory = resolvedCategory,
            isScamOrPhishing = scamOrPhishing,
        )
    }

    internal fun candidateMessageIds(messageUri: Uri?): List<String> {
        val raw = messageUri?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        val ids = LinkedHashSet<String>(3)
        ids.add(raw)
        val parsedId =
            runCatching { ContentUris.parseId(messageUri!!) }
                .getOrNull()
                ?.takeIf { it > 0L }
        if (parsedId != null) {
            val prefix = if (raw.contains("/mms", ignoreCase = true)) "mms" else "sms"
            ids.add("$prefix:$parsedId")
            ids.add(parsedId.toString())
        }
        return ids.toList()
    }

    @Suppress("ReturnCount")
    internal fun matchesNotificationScamHeuristics(
        sender: String,
        body: String,
    ): Boolean {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return false
        val lowerBody = trimmedBody.lowercase(Locale.ROOT)
        if (SCAM_LURE_PATTERN.containsMatchIn(lowerBody)) return true
        if (RISKY_URL_PATTERN.containsMatchIn(lowerBody)) return true

        val header = TraiHeaderParser.parse(sender.trim())
        val isOfficialNonPromoHeader =
            header.suffix == TraiSuffix.T ||
                header.suffix == TraiSuffix.S ||
                header.suffix == TraiSuffix.G
        if (!isOfficialNonPromoHeader && INSECURE_HTTP_URL_PATTERN.containsMatchIn(lowerBody)) {
            return true
        }

        val hasInstitutionLure = INSTITUTION_LURE_PATTERN.containsMatchIn(lowerBody)
        val hasUrgency = URGENCY_PATTERN.containsMatchIn(lowerBody)
        if (header.suffix == TraiSuffix.P && (hasInstitutionLure || hasUrgency)) {
            return true
        }
        return hasInstitutionLure && hasUrgency && (isPersonalPhoneSender(sender) || !isOfficialNonPromoHeader)
    }

    private fun isPersonalPhoneSender(sender: String): Boolean {
        val trimmed = sender.trim()
        if (trimmed.isEmpty()) return false
        val digitsOnly = trimmed.replace(PHONE_FORMAT_CHARS_PATTERN, "")
        return PERSONAL_PHONE_PATTERN.matches(digitsOnly)
    }

    @Suppress("LongParameterList")
    private suspend fun resolvePersistedRoutingAndAuditSuspend(
        candidateIds: List<String>,
        sender: String,
        body: String,
        callerCategory: SmsCategory?,
        categoryOverride: SmsCategory?,
        stores: NotificationRoutingStores?,
    ): Pair<SmsCategory?, Boolean> {
        if (stores == null) {
            return (categoryOverride ?: callerCategory) to false
        }
        return runCatching {
            val resolvedCategory =
                categoryOverride
                    ?: findSingleMessageOverride(candidateIds, stores)
                    ?: findMatchingScopedRuleCategory(sender, body, stores)
                    ?: findMatchingKeywordRuleCategory(sender, body, stores)
                    ?: callerCategory
            val auditPhishingOrSpam = isAuditPhishingOrSpam(candidateIds, stores)
            resolvedCategory to auditPhishingOrSpam
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            (categoryOverride ?: callerCategory) to false
        }
    }

    private suspend fun findSingleMessageOverride(
        candidateIds: List<String>,
        stores: NotificationRoutingStores,
    ): SmsCategory? {
        if (candidateIds.isEmpty()) return null
        val dao = stores.singleMessageOverrideDaoOrNull() ?: return null
        return runCatching {
            val overridesById = dao.getByMessageIds(candidateIds).associateBy { it.messageId }
            candidateIds
                .firstNotNullOfOrNull { id -> overridesById[id] }
                ?.toModel()
                ?.targetCategory
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
    }

    private suspend fun findMatchingScopedRuleCategory(
        sender: String,
        body: String,
        stores: NotificationRoutingStores,
    ): SmsCategory? {
        val dao = stores.scopedMoveRuleDaoOrNull() ?: return null
        if (sender.isBlank() || NotificationChannelRouter.isOtpMessage(body)) return null
        if (TraiHeaderParser.parse(sender.trim()).suffix == TraiSuffix.P) return null
        val rules = loadScopedRulesForSender(dao, sender)
        if (rules.isEmpty()) return null
        var baselineEvaluated = false
        var baselineDecision: ClassificationDecision? = null
        val getBaselineDecision: () -> ClassificationDecision? = {
            if (!baselineEvaluated) {
                baselineEvaluated = true
                baselineDecision = classifyBaselineSafely("notif-scoped-safety", sender, body)
            }
            baselineDecision
        }
        val contentIntentLabels =
            if (rules.any { it.scope == RuleScope.SIMILAR_MESSAGES }) {
                getBaselineDecision()?.labels
            } else {
                null
            }
        val matchedRule = matchScopedRule(rules, body, contentIntentLabels) ?: return null
        if (matchedRule.targetCategory != SmsCategory.TRANSACTIONS) {
            val decision = getBaselineDecision() ?: return null
            if (decision.verifiedAnchor?.isProtectedFromScopedDemotion == true) {
                return SmsCategory.TRANSACTIONS
            }
        }
        return matchedRule.targetCategory
    }

    private suspend fun loadScopedRulesForSender(
        dao: ScopedMoveRuleDao,
        sender: String,
    ): List<ScopedMoveRule> {
        val traiNormalized = TraiHeaderParser.parse(sender).normalizedSender
        val addressNormalized = SenderAddressNormalizer.DEFAULT.normalize(sender)
        val lookupKeys =
            buildList {
                if (traiNormalized.isNotBlank()) add(traiNormalized)
                if (addressNormalized.isNotBlank() && addressNormalized != traiNormalized) {
                    add(addressNormalized)
                }
            }
        if (lookupKeys.isEmpty()) return emptyList()
        return runCatching {
            val rulesBySender = dao.getRulesForSenders(lookupKeys).groupBy { it.normalizedSender }
            lookupKeys.firstNotNullOfOrNull { key ->
                rulesBySender[key]?.takeIf { it.isNotEmpty() }?.map { it.toModel() }
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
            .orEmpty()
    }

    private fun matchScopedRule(
        rules: List<ScopedMoveRule>,
        body: String,
        contentIntentLabels: Set<MessageLabel>?,
    ): ScopedMoveRule? {
        val similarMatch =
            if (contentIntentLabels != null) {
                val templateHash = SmsTemplateNormalizer.computeTemplateHash(body)
                rules.firstOrNull { rule ->
                    rule.scope == RuleScope.SIMILAR_MESSAGES &&
                        rule.intentLabels == contentIntentLabels &&
                        rule.normalizedTemplateHash == templateHash
                }
            } else {
                null
            }
        return similarMatch ?: rules.firstOrNull { it.scope == RuleScope.ALL_NON_OTP }
    }

    private fun classifyBaselineSafely(
        messageId: String,
        sender: String,
        body: String,
    ): ClassificationDecision? =
        runCatching {
            baselineScorer.classify(
                sms =
                    IncomingSms(
                        messageId = messageId,
                        sender = sender,
                        body = body,
                    ),
                includeTemplateHash = false,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()

    private suspend fun findMatchingKeywordRuleCategory(
        sender: String,
        body: String,
        stores: NotificationRoutingStores,
    ): SmsCategory? {
        if (body.isBlank() || NotificationChannelRouter.isOtpMessage(body)) return null
        if (TraiHeaderParser.parse(sender.trim()).suffix == TraiSuffix.P) return null
        val matcher = stores.compiledKeywordRuleMatcherOrNull()
        if (matcher == null || matcher.isEmpty) return null
        val matchedCategory = matcher.findFirstMatch(body)?.targetCategory ?: return null
        if (matchedCategory != SmsCategory.TRANSACTIONS) {
            val baselineDecision = classifyBaselineSafely("notif-keyword-safety", sender, body)
            if (baselineDecision?.verifiedAnchor?.isProtectedFromScopedDemotion == true) {
                return SmsCategory.TRANSACTIONS
            }
        }
        return matchedCategory
    }

    private suspend fun isAuditPhishingOrSpam(
        candidateIds: List<String>,
        stores: NotificationRoutingStores,
    ): Boolean {
        if (candidateIds.isEmpty()) return false
        val dao = stores.classificationAuditDaoOrNull() ?: return false
        return runCatching {
            dao
                .getByMessageIds(candidateIds)
                .any { audit -> audit.phishingFlagged || audit.category == SmsCategory.SPAM.name }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(false)
    }
}
