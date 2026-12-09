package com.mysmsapp.privatesms.intelligence.scam

import android.content.Context
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.mysmsapp.privatesms.core.model.ScamSignalResult
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VersionedIntelligencePlugin
import com.mysmsapp.privatesms.intelligence.rules.OfflineRulePackAssetReader
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Versioned on-device Scam Shield plugin registered via Hilt multibinding (`@IntoSet`).
 */
interface ScamSignalPlugin : VersionedIntelligencePlugin {
    override val kind: IntelligencePluginKind
        get() = IntelligencePluginKind.SCAM_DETECTOR

    fun evaluate(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): ScamSignalResult?
}

@Serializable
data class ScamShieldRulePackConfig(
    val version: String,
    val personalSenderPattern: String,
    val urlPattern: String,
    val impersonationKeywordsPattern: String,
    val rules: List<ScamShieldRule>,
)

@Serializable
data class ScamShieldRule(
    val id: String,
    val categoryLabel: String,
    val severity: String,
    val requiresPersonalSender: Boolean = false,
    val requiresPromotionalHeader: Boolean = false,
    val pattern: String,
    val title: String,
    val explanation: String,
)

@Singleton
class RulePackScamShieldPlugin(
    private val config: ScamShieldRulePackConfig,
) : ScamSignalPlugin {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(loadConfig(context))

    override val pluginId: String = PLUGIN_ID
    override val rulePackVersion: String = config.version

    private val personalSenderRegex = Regex(config.personalSenderPattern)
    private val urlRegex = Regex(config.urlPattern, RegexOption.IGNORE_CASE)
    private val compiledRules = config.rules.map { rule ->
        CompiledScamRule(
            rule = rule,
            severity = ScamSeverity.valueOf(rule.severity),
            regex = Regex(rule.pattern, RegexOption.IGNORE_CASE),
        )
    }

    override fun evaluate(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): ScamSignalResult? {
        val body = sms.body
        if (body.isBlank()) return null

        val normalizedSender = sms.sender.replace(Regex("[\\s\\-]"), "")
        val isPersonalSender = personalSenderRegex.matches(normalizedSender)
        val traiHeader = TraiHeaderParser.parse(sms.sender)
        val isPromotionalHeader = traiHeader.suffix == TraiSuffix.P

        val urls = urlRegex.findAll(body).map { it.value.trimEnd('.', ',', ')', ']') }.distinct().toList()
        val matched = mutableListOf<CompiledScamRule>()

        for (compiled in compiledRules) {
            if (compiled.rule.requiresPersonalSender && !isPersonalSender) continue
            if (compiled.rule.requiresPromotionalHeader && !isPromotionalHeader) continue
            if (compiled.regex.containsMatchIn(body)) {
                matched += compiled
            }
        }

        if (matched.isEmpty() && decision.phishingBanner == null) {
            return null
        }

        val topRule = matched.maxByOrNull { it.severity.ordinal }
        val severity = topRule?.severity ?: ScamSeverity.HIGH
        val categoryLabel = topRule?.rule?.categoryLabel ?: "Header Mismatch"
        val title = topRule?.rule?.title ?: decision.phishingBanner?.title ?: "Scam Shield Warning"
        val explanation = topRule?.rule?.explanation
            ?: decision.phishingBanner?.description
            ?: "Suspicious phishing signal detected on-device."
        val matchedIds = matched.map { it.rule.id }.ifEmpty { listOf("phishing.trai_mismatch") }
        val disableLinks = urls.isNotEmpty() && (isPersonalSender || isPromotionalHeader || severity >= ScamSeverity.MEDIUM)

        return ScamSignalResult(
            messageId = sms.messageId,
            severity = severity,
            categoryLabel = categoryLabel,
            title = title,
            explanation = explanation,
            matchedRuleIds = matchedIds,
            unknownSenderLinksDisabled = disableLinks,
            extractedUrls = urls,
            rulePackVersion = rulePackVersion,
        )
    }

    private data class CompiledScamRule(
        val rule: ScamShieldRule,
        val severity: ScamSeverity,
        val regex: Regex,
    )

    companion object {
        const val PLUGIN_ID = "scam.shield"
        const val DEFAULT_ASSET_PATH = "rule_packs/scam_shield_rules_v2.json"
        private val JSON = Json { ignoreUnknownKeys = true }

        fun loadConfig(context: Context? = null, assetPath: String = DEFAULT_ASSET_PATH): ScamShieldRulePackConfig {
            val raw = OfflineRulePackAssetReader.readText(assetPath, context)
            return JSON.decodeFromString(raw)
        }

        fun fromJson(rawJson: String): RulePackScamShieldPlugin =
            RulePackScamShieldPlugin(JSON.decodeFromString<ScamShieldRulePackConfig>(rawJson))
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ScamPluginModule {
    @Binds
    @IntoSet
    abstract fun bindScamShieldPlugin(impl: RulePackScamShieldPlugin): ScamSignalPlugin

    @Binds
    @IntoSet
    abstract fun bindScamShieldAsVersioned(impl: RulePackScamShieldPlugin): VersionedIntelligencePlugin
}
