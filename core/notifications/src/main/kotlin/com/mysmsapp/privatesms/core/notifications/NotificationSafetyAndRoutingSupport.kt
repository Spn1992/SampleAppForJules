package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.net.Uri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional persistence collaborators used by [AndroidSmsNotificationDispatcher] to:
 * 1. Resolve the user's persisted OTP clipboard auto-clear delay setting.
 * 2. Resolve user category overrides (`SingleMessageOverrideDao`, `ScopedMoveRuleDao`).
 * 3. Detect phishing/scam flags (`ClassificationAuditDao`).
 */
@Singleton
class NotificationRoutingStores private constructor(
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val classificationAuditDaoProvider: (() -> ClassificationAuditDao?)?,
) {
    @Inject
    constructor(
        appMetadataDao: Lazy<AppMetadataDao>,
        scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        classificationAuditDao: Lazy<ClassificationAuditDao>,
    ) : this(
        appMetadataDaoProvider = { appMetadataDao.get() },
        scopedMoveRuleDaoProvider = { scopedMoveRuleDao.get() },
        singleMessageOverrideDaoProvider = { singleMessageOverrideDao.get() },
        classificationAuditDaoProvider = { classificationAuditDao.get() },
    )

    constructor(
        appMetadataDao: AppMetadataDao? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        classificationAuditDao: ClassificationAuditDao? = null,
    ) : this(
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        classificationAuditDaoProvider = classificationAuditDao?.let { dao -> { dao } },
    )

    internal fun appMetadataDaoOrNull(): AppMetadataDao? = appMetadataDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun scopedMoveRuleDaoOrNull(): ScopedMoveRuleDao? = scopedMoveRuleDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun singleMessageOverrideDaoOrNull(): SingleMessageOverrideDao? =
        singleMessageOverrideDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }

    internal fun classificationAuditDaoOrNull(): ClassificationAuditDao? =
        classificationAuditDaoProvider?.let { runCatching { it.invoke() }.getOrNull() }
}

internal data class ResolvedNotificationRouting(
    val resolvedCategory: SmsCategory?,
    val isScamOrPhishing: Boolean,
)

internal object OtpClipboardAutoClearDelayResolver {
    fun resolveConfiguredDelaySeconds(
        context: Context,
        stores: NotificationRoutingStores?,
    ): Int? {
        val dao = stores?.appMetadataDaoOrNull()
        if (dao != null) {
            val persistedFromDb =
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        dao
                            .getByKey(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                            ?.metadataValue
                            ?.toIntOrNull()
                            ?.coerceAtLeast(0)
                    }
                }.getOrNull()
            if (persistedFromDb != null) {
                return persistedFromDb
            }
        }
        return runCatching {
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
        }.getOrNull()
    }
}

internal object NotificationSafetyAndRoutingResolver {
    private val SCAM_LURE_PATTERN =
        Regex(
            """\b(?:kyc\s+(?:suspended|blocked|expired|pending|frozen)|""" +
                """account\s+(?:blocked|suspended|frozen|deactivated)|""" +
                """electricity\s+(?:bill|power)\s+.*disconnect|""" +
                """power\s+will\s+be\s+disconnected|""" +
                """update\s+(?:your\s+)?(?:kyc|pan)|""" +
                """click\s+(?:here|now)\s+to\s+verify|""" +
                """you\s+have\s+won\s+(?:a\s+)?(?:lottery|prize|jackpot))\b""",
        )

    private val RISKY_URL_PATTERN =
        Regex(
            """(?:https?://(?:\d{1,3}\.){3}\d{1,3}|https?://\S*xn--|\b(?:bit\.ly|tinyurl\.com|cutt\.ly|rb\.gy|is\.gd)/\S+|\.apk(?:\b|[?#]))""",
        )

    private val INSTITUTION_LURE_PATTERN =
        Regex(
            """\b(?:kyc|pan\s+card|aadhaar|bank\s+account|sbi|hdfc|icici|axis\s+bank|""" +
                """electricity\s+bill|customs\s+parcel|income\s+tax|rbi|debited|credited)\b""",
        )

    private val URGENCY_PATTERN =
        Regex(
            """\b(?:immediately|urgent|tonight|today|within\s+\d+\s+hours?|suspended|blocked|disconnected|verify\s+now)\b""",
        )

    private val PERSONAL_PHONE_PATTERN = Regex("""^\+?\d{10,15}$""")

    @Suppress("LongParameterList")
    fun resolve(
        messageUri: Uri?,
        sender: String,
        body: String,
        category: SmsCategory?,
        categoryOverride: SmsCategory?,
        isScamFlagged: Boolean,
        phishingBanner: PhishingBanner?,
        stores: NotificationRoutingStores?,
    ): ResolvedNotificationRouting {
        val messageId = messageUri?.toString().orEmpty()
        val resolvedCategory =
            resolveEffectiveCategory(
                messageId = messageId,
                sender = sender,
                body = body,
                callerCategory = category,
                categoryOverride = categoryOverride,
                stores = stores,
            )
        val auditPhishingOrSpam = isAuditPhishingOrSpam(messageId, stores)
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

    internal fun matchesNotificationScamHeuristics(
        sender: String,
        body: String,
    ): Boolean {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return false
        val lowerBody = trimmedBody.lowercase(Locale.ROOT)
        if (SCAM_LURE_PATTERN.containsMatchIn(lowerBody)) return true
        if (RISKY_URL_PATTERN.containsMatchIn(lowerBody)) return true
        val hasInstitutionLure = INSTITUTION_LURE_PATTERN.containsMatchIn(lowerBody)
        val hasUrgency = URGENCY_PATTERN.containsMatchIn(lowerBody)
        val header = TraiHeaderParser.parse(sender.trim())
        if (header.suffix == TraiSuffix.P && (hasInstitutionLure || hasUrgency)) {
            return true
        }
        return hasInstitutionLure && hasUrgency && isPersonalPhoneSender(sender)
    }

    private fun isPersonalPhoneSender(sender: String): Boolean {
        val trimmed = sender.trim()
        if (trimmed.isEmpty()) return false
        val digitsOnly = trimmed.replace(Regex("""[\s\-()]"""), "")
        return PERSONAL_PHONE_PATTERN.matches(digitsOnly)
    }

    @Suppress("LongParameterList")
    private fun resolveEffectiveCategory(
        messageId: String,
        sender: String,
        body: String,
        callerCategory: SmsCategory?,
        categoryOverride: SmsCategory?,
        stores: NotificationRoutingStores?,
    ): SmsCategory? {
        if (categoryOverride != null) return categoryOverride
        val singleOverride = findSingleMessageOverride(messageId, stores)
        if (singleOverride != null) return singleOverride
        val scopedOverride = findMatchingScopedRuleCategory(sender, body, stores)
        if (scopedOverride != null) return scopedOverride
        return callerCategory
    }

    private fun findSingleMessageOverride(
        messageId: String,
        stores: NotificationRoutingStores?,
    ): SmsCategory? {
        if (messageId.isBlank()) return null
        val dao = stores?.singleMessageOverrideDaoOrNull() ?: return null
        return runCatching {
            runBlocking(Dispatchers.IO) {
                dao
                    .getAllOverrides()
                    .firstOrNull { it.messageId == messageId }
                    ?.toModel()
                    ?.targetCategory
            }
        }.getOrNull()
    }

    private fun findMatchingScopedRuleCategory(
        sender: String,
        body: String,
        stores: NotificationRoutingStores?,
    ): SmsCategory? {
        val dao = stores?.scopedMoveRuleDaoOrNull() ?: return null
        if (sender.isBlank() || NotificationChannelRouter.isOtpMessage(body)) return null
        val normalizedSender = TraiHeaderParser.parse(sender).normalizedSender
        if (normalizedSender.isBlank()) return null
        val rules =
            runCatching {
                runBlocking(Dispatchers.IO) {
                    dao.getRulesForSender(normalizedSender).map { it.toModel() }
                }
            }.getOrDefault(emptyList())
        if (rules.isEmpty()) return null
        return matchScopedRule(rules, body)?.targetCategory
    }

    private fun matchScopedRule(
        rules: List<ScopedMoveRule>,
        body: String,
    ): ScopedMoveRule? {
        val templateHash = SmsTemplateNormalizer.computeTemplateHash(body)
        val similarMatch =
            rules.firstOrNull { rule ->
                rule.scope == RuleScope.SIMILAR_MESSAGES &&
                    rule.normalizedTemplateHash == templateHash
            }
        return similarMatch ?: rules.firstOrNull { it.scope == RuleScope.ALL_NON_OTP }
    }

    private fun isAuditPhishingOrSpam(
        messageId: String,
        stores: NotificationRoutingStores?,
    ): Boolean {
        if (messageId.isBlank()) return false
        val dao = stores?.classificationAuditDaoOrNull() ?: return false
        return runCatching {
            runBlocking(Dispatchers.IO) {
                val audit = dao.getByMessageId(messageId) ?: return@runBlocking false
                audit.phishingFlagged || audit.category == SmsCategory.SPAM.name
            }
        }.getOrDefault(false)
    }
}
