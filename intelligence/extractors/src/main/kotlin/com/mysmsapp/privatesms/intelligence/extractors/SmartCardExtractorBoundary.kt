package com.mysmsapp.privatesms.intelligence.extractors

import android.content.Context
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.GeneralSmartReminder
import com.mysmsapp.privatesms.core.model.GeneralSmartReminderCategory
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.OtpCardModel
import com.mysmsapp.privatesms.core.model.VersionedIntelligencePlugin
import com.mysmsapp.privatesms.intelligence.rules.OfflineRulePackAssetReader
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Unified output from a pluggable on-device smart card extractor.
 */
data class SmartCardExtractionOutput(
    val otpCard: OtpCardModel? = null,
    val reminders: List<GeneralSmartReminder> = emptyList(),
    val passbookEntry: FinancialTransaction? = null,
)

/**
 * Versioned smart card extractor plugin registered via Hilt multibinding (`@IntoSet`).
 */
interface SmartCardExtractorPlugin : VersionedIntelligencePlugin {
    fun extract(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): SmartCardExtractionOutput
}

@Serializable
data class OtpRulePackConfig(
    val version: String,
    val defaultExpiryMinutes: Int = 10,
    val otpRules: List<OtpPatternRule>,
    val negativeGuardPatterns: List<String> = emptyList(),
    val brandHints: Map<String, String> = emptyMap(),
)

@Serializable
data class OtpPatternRule(
    val id: String,
    val pattern: String,
    val description: String,
)

@Singleton
class OtpRulePackExtractorPlugin(
    private val config: OtpRulePackConfig,
) : SmartCardExtractorPlugin {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(loadConfig(context))

    override val pluginId: String = PLUGIN_ID
    override val rulePackVersion: String = config.version
    override val kind: IntelligencePluginKind = IntelligencePluginKind.OTP_EXTRACTOR

    private val compiledRules = config.otpRules.map { it to Regex(it.pattern, RegexOption.IGNORE_CASE) }
    private val negativeGuards = config.negativeGuardPatterns.map { Regex(it, RegexOption.IGNORE_CASE) }

    override fun extract(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): SmartCardExtractionOutput {
        val body = sms.body
        if (body.isBlank()) return SmartCardExtractionOutput()
        if (negativeGuards.any { it.containsMatchIn(body) } && !OTP_EXPLICIT_WORD.containsMatchIn(body)) {
            return SmartCardExtractionOutput()
        }

        for ((rule, regex) in compiledRules) {
            val match = regex.find(body) ?: continue
            val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (!isSafeOtpCandidate(candidate, body, match.range)) continue

            val serviceName = resolveServiceName(sms.sender, body)
            val expiryMs = sms.timestampEpochMs + (config.defaultExpiryMinutes * 60_000L)
            return SmartCardExtractionOutput(
                otpCard = OtpCardModel(
                    messageId = sms.messageId,
                    code = candidate,
                    serviceName = serviceName,
                    senderAddress = sms.sender,
                    timestampEpochMs = sms.timestampEpochMs,
                    expiresAtEpochMs = expiryMs,
                    ruleId = rule.id,
                    rulePackVersion = rulePackVersion,
                ),
            )
        }
        return SmartCardExtractionOutput()
    }

    private fun isSafeOtpCandidate(candidate: String, body: String, matchRange: IntRange): Boolean {
        if (candidate.length !in 4..8) return false
        if (candidate.none { it.isDigit() }) return false
        // Reject years like 2025/2026 unless explicitly labeled with "otp is" / "code is"
        if (candidate.length == 4 && candidate.toIntOrNull() in 2020..2035) {
            val prefix = body.substring(maxOf(0, matchRange.first - 15), matchRange.first).lowercase(Locale.ROOT)
            if (!prefix.contains("otp") && !prefix.contains("code")) return false
        }
        val candidateStart = body.indexOf(candidate, startIndex = matchRange.first).takeIf { it >= 0 } ?: matchRange.first
        val preceding = body.substring(maxOf(0, candidateStart - 16), candidateStart)
        if (FALSE_POSITIVE_PRECEDING.containsMatchIn(preceding)) return false
        val followingEnd = minOf(body.length, candidateStart + candidate.length + 4)
        val following = body.substring(candidateStart + candidate.length, followingEnd)
        // Reject decimal amounts like 1450.00 or date fragments like 12/05
        if (following.startsWith(".") && following.getOrNull(1)?.isDigit() == true) return false
        if (following.startsWith("/") || preceding.endsWith("/")) return false
        if (preceding.endsWith("XX", ignoreCase = true) || preceding.endsWith("**")) return false
        return true
    }

    private fun resolveServiceName(sender: String, body: String): String {
        val parsed = TraiHeaderParser.parse(sender)
        val upperEntity = parsed.principalEntityCode.orEmpty().uppercase(Locale.ROOT)
        config.brandHints[upperEntity]?.let { return it }
        for ((key, brand) in config.brandHints) {
            if (upperEntity.contains(key) || body.contains(brand, ignoreCase = true)) {
                return brand
            }
        }
        return parsed.principalEntityCode?.takeIf { it.isNotBlank() } ?: sender.ifBlank { "Verification" }
    }

    companion object {
        const val PLUGIN_ID = "extractor.otp"
        const val DEFAULT_ASSET_PATH = "rule_packs/otp_rules_v2.json"

        private val OTP_EXPLICIT_WORD = Regex("\\b(?:otp|one[\\s-]time\\s+password|verification\\s+code)\\b", RegexOption.IGNORE_CASE)
        private val FALSE_POSITIVE_PRECEDING = Regex("(?:rs\\.?|inr|₹|pnr|a/c|acct|ending|\\+91)\\s*[:#-]?\\s*$", RegexOption.IGNORE_CASE)
        private val JSON = Json { ignoreUnknownKeys = true }

        fun loadConfig(context: Context? = null, assetPath: String = DEFAULT_ASSET_PATH): OtpRulePackConfig {
            val raw = OfflineRulePackAssetReader.readText(assetPath, context)
            return JSON.decodeFromString(raw)
        }

        fun fromJson(rawJson: String): OtpRulePackExtractorPlugin =
            OtpRulePackExtractorPlugin(JSON.decodeFromString<OtpRulePackConfig>(rawJson))
    }
}

@Serializable
data class SmartReminderRulePackConfig(
    val version: String,
    val exclusionPattern: String,
    val rules: List<SmartReminderPatternRule>,
)

@Serializable
data class SmartReminderPatternRule(
    val id: String,
    val category: String,
    val triggerPattern: String,
    val refPattern: String? = null,
    val titleTemplate: String,
    val secondaryPattern: String? = null,
    val datePattern: String? = null,
    val amountPattern: String? = null,
    val defaultProvider: String,
)

@Singleton
class SmartReminderRulePackExtractorPlugin(
    private val config: SmartReminderRulePackConfig,
) : SmartCardExtractorPlugin {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(loadConfig(context))

    override val pluginId: String = PLUGIN_ID
    override val rulePackVersion: String = config.version
    override val kind: IntelligencePluginKind = IntelligencePluginKind.REMINDER_EXTRACTOR

    private val exclusionRegex = Regex(config.exclusionPattern, RegexOption.IGNORE_CASE)
    private val compiledRules = config.rules.map { rule ->
        CompiledReminderRule(
            rule = rule,
            category = GeneralSmartReminderCategory.valueOf(rule.category),
            triggerRegex = Regex(rule.triggerPattern, RegexOption.IGNORE_CASE),
            refRegex = rule.refPattern?.let { Regex(it, RegexOption.IGNORE_CASE) },
            secondaryRegex = rule.secondaryPattern?.let { Regex(it, RegexOption.IGNORE_CASE) },
            dateRegex = rule.datePattern?.let { Regex(it, RegexOption.IGNORE_CASE) },
            amountRegex = rule.amountPattern?.let { Regex(it, RegexOption.IGNORE_CASE) },
        )
    }

    override fun extract(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): SmartCardExtractionOutput {
        val body = sms.body
        if (body.isBlank() || exclusionRegex.containsMatchIn(body)) {
            return SmartCardExtractionOutput()
        }

        val extracted = mutableListOf<GeneralSmartReminder>()
        for (compiled in compiledRules) {
            if (!compiled.triggerRegex.containsMatchIn(body)) continue

            val ref = compiled.refRegex?.find(body)?.groupValues?.getOrNull(1)?.trim()
            val secondary = compiled.secondaryRegex?.find(body)?.value?.trim()
            val provider = resolveProvider(sms.sender, compiled.rule.defaultProvider)
            val amountPaise = compiled.amountRegex?.find(body)?.groupValues?.getOrNull(1)
                ?.replace(",", "")
                ?.toDoubleOrNull()
                ?.let { Math.round(it * 100.0) }
            val dueAtMillis = compiled.dateRegex?.find(body)?.groupValues?.getOrNull(1)
                ?.let { parseApproximateDateMillis(it, sms.timestampEpochMs) }
                ?: (sms.timestampEpochMs + 86_400_000L)

            val title = compiled.rule.titleTemplate
                .replace("{ref}", ref ?: "")
                .replace("{provider}", provider)
                .replace("{secondary}", secondary ?: provider)
                .replace(Regex("\\s+·\\s*$"), "")
                .trim()

            extracted += GeneralSmartReminder(
                reminderId = "rem:${compiled.category.name.lowercase(Locale.ROOT)}:${sms.messageId}",
                sourceSmsId = sms.messageId,
                category = compiled.category,
                title = title,
                provider = provider,
                dueAtEpochMillis = dueAtMillis,
                amountPaise = amountPaise,
                pnrOrRef = ref,
                secondaryInfo = secondary,
                state = "ACTIVE",
                ruleId = compiled.rule.id,
                rulePackVersion = rulePackVersion,
            )
            // Deterministic first-match per message to avoid duplicate cards across overlapping rules
            break
        }
        return SmartCardExtractionOutput(reminders = extracted)
    }

    private fun resolveProvider(sender: String, fallback: String): String {
        val parsed = TraiHeaderParser.parse(sender)
        val entity = parsed.principalEntityCode.orEmpty().trim()
        return if (entity.isNotBlank() && entity.any { it.isLetter() }) entity else fallback
    }

    private fun parseApproximateDateMillis(dateToken: String, fallbackBaseMs: Long): Long {
        val normalized = dateToken.trim().replace('/', '-').replace(Regex("\\s+"), "-")
        val zone = ZoneId.systemDefault()
        val baseDate = java.time.Instant.ofEpochMilli(fallbackBaseMs).atZone(zone).toLocalDate()
        for (fmt in DATE_FORMATTERS) {
            runCatching {
                val parsed = LocalDate.parse(normalized, fmt)
                return parsed.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            }
        }
        runCatching {
            val withYear = "$normalized-${baseDate.year}"
            val parsed = LocalDate.parse(withYear, DAY_MONTH_YEAR_FMT)
            return parsed.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        }
        return fallbackBaseMs + 86_400_000L
    }

    private data class CompiledReminderRule(
        val rule: SmartReminderPatternRule,
        val category: GeneralSmartReminderCategory,
        val triggerRegex: Regex,
        val refRegex: Regex?,
        val secondaryRegex: Regex?,
        val dateRegex: Regex?,
        val amountRegex: Regex?,
    )

    companion object {
        const val PLUGIN_ID = "extractor.smart_reminder"
        const val DEFAULT_ASSET_PATH = "rule_packs/smart_reminders_rules_v2.json"
        private val JSON = Json { ignoreUnknownKeys = true }
        private val DAY_MONTH_YEAR_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH)
        private val DATE_FORMATTERS: List<DateTimeFormatter> = listOf(
            DAY_MONTH_YEAR_FMT,
            DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-M-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yy", Locale.ENGLISH),
        )

        fun loadConfig(context: Context? = null, assetPath: String = DEFAULT_ASSET_PATH): SmartReminderRulePackConfig {
            val raw = OfflineRulePackAssetReader.readText(assetPath, context)
            return JSON.decodeFromString(raw)
        }

        fun fromJson(rawJson: String): SmartReminderRulePackExtractorPlugin =
            SmartReminderRulePackExtractorPlugin(JSON.decodeFromString<SmartReminderRulePackConfig>(rawJson))
    }
}

@Singleton
class PassbookLedgerExtractorPlugin @Inject constructor() : SmartCardExtractorPlugin {
    private val ledgerEngine = PassbookLedgerEngine()

    override val pluginId: String = PLUGIN_ID
    override val rulePackVersion: String = RULE_PACK_VERSION
    override val kind: IntelligencePluginKind = IntelligencePluginKind.PASSBOOK_EXTRACTOR

    override fun extract(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): SmartCardExtractionOutput {
        val entry: FinancialTransaction? = ledgerEngine.extractGated(sms, decision)
        return SmartCardExtractionOutput(passbookEntry = entry)
    }

    companion object {
        const val PLUGIN_ID = "extractor.passbook"
        const val RULE_PACK_VERSION = "2.4.0"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ExtractorPluginModule {
    @Binds
    @IntoSet
    abstract fun bindOtpExtractor(impl: OtpRulePackExtractorPlugin): SmartCardExtractorPlugin

    @Binds
    @IntoSet
    abstract fun bindSmartReminderExtractor(impl: SmartReminderRulePackExtractorPlugin): SmartCardExtractorPlugin

    @Binds
    @IntoSet
    abstract fun bindPassbookLedgerExtractor(impl: PassbookLedgerExtractorPlugin): SmartCardExtractorPlugin

    @Binds
    @IntoSet
    abstract fun bindOtpAsVersioned(impl: OtpRulePackExtractorPlugin): VersionedIntelligencePlugin

    @Binds
    @IntoSet
    abstract fun bindReminderAsVersioned(impl: SmartReminderRulePackExtractorPlugin): VersionedIntelligencePlugin

    @Binds
    @IntoSet
    abstract fun bindPassbookAsVersioned(impl: PassbookLedgerExtractorPlugin): VersionedIntelligencePlugin
}
