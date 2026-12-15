package com.mysmsapp.privatesms.intelligence.rules

import android.content.Context
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RulePackConfig(
    val version: String,
    val transactionThreshold: Double = 0.55,
    val promotionThreshold: Double = 0.50,
    val suffixPriors: Map<TraiSuffix, SuffixPriorRule>,
    val failedTransactionGuardPattern: String,
    val conditionalOfferExclusionPattern: String,
    val positiveAnchors: List<PositiveAnchorRule>,
    val serviceUpdateRules: List<ServiceUpdateRule> = emptyList(),
    val bfsiSolicitationRules: List<WeightedPromoRule>,
    val generalPromotionalRules: List<WeightedPromoRule>,
    val promotionalHeaderPhishingRules: List<PhishingMismatchRule>,
)

@Serializable
data class SuffixPriorRule(
    val transactionPrior: Double,
    val promotionPrior: Double,
    val hardCapCategory: SmsCategory? = null,
    val autoLabels: List<MessageLabel> = emptyList(),
    val signalDescription: String,
)

@Serializable
data class PositiveAnchorRule(
    val id: String,
    val anchorType: VerifiedAnchorType,
    val pattern: String,
    val transactionWeight: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class ServiceUpdateRule(
    val id: String,
    val pattern: String,
    val transactionWeight: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class WeightedPromoRule(
    val id: String,
    val pattern: String,
    val promotionWeight: Double,
    val transactionPenalty: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class PhishingMismatchRule(
    val id: String,
    val pattern: String,
    val bannerTitle: String,
    val bannerDescription: String,
)

object RulePackLoader {
    const val DEFAULT_RESOURCE_PATH = "rule_packs/in_sms_rules_v1.json"

    private val json =
        Json {
            ignoreUnknownKeys = true
        }

    @Volatile
    private var cachedDefault: CompiledRulePack? = null

    fun loadDefault(context: Context? = null): CompiledRulePack {
        cachedDefault?.let { return it }
        synchronized(this) {
            cachedDefault?.let { return it }
            val rawJson = readJsonText(DEFAULT_RESOURCE_PATH, context)
            val compiled = CompiledRulePack.fromConfig(json.decodeFromString<RulePackConfig>(rawJson))
            cachedDefault = compiled
            return compiled
        }
    }

    fun fromJsonString(rawJson: String): CompiledRulePack = CompiledRulePack.fromConfig(json.decodeFromString<RulePackConfig>(rawJson))

    private fun readJsonText(
        path: String,
        context: Context?,
    ): String {
        val classLoader = RulePackLoader::class.java.classLoader
        val stream =
            classLoader?.getResourceAsStream(path)
                ?: context?.assets?.open(path)
                ?: throw IllegalStateException("Unable to load SMS rule pack at $path")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

class CompiledRulePack private constructor(
    val config: RulePackConfig,
    val failedTxnRegex: Regex,
    val conditionalOfferExclusionRegex: Regex,
    val compiledPositiveAnchors: List<CompiledPositiveAnchor>,
    val compiledServiceRules: List<CompiledServiceRule>,
    val compiledBfsiRules: List<CompiledPromoRule>,
    val compiledGeneralPromoRules: List<CompiledPromoRule>,
    val compiledPhishingRules: List<CompiledPhishingRule>,
) {
    data class CompiledPositiveAnchor(
        val rule: PositiveAnchorRule,
        val regex: Regex,
    )

    data class CompiledServiceRule(
        val rule: ServiceUpdateRule,
        val regex: Regex,
    )

    data class CompiledPromoRule(
        val rule: WeightedPromoRule,
        val regex: Regex,
    )

    data class CompiledPhishingRule(
        val rule: PhishingMismatchRule,
        val regex: Regex,
    )

    companion object {
        private val REGEX_OPTS = setOf(RegexOption.IGNORE_CASE)

        fun fromConfig(config: RulePackConfig): CompiledRulePack =
            CompiledRulePack(
                config = config,
                failedTxnRegex = Regex(config.failedTransactionGuardPattern, REGEX_OPTS),
                conditionalOfferExclusionRegex = Regex(config.conditionalOfferExclusionPattern, REGEX_OPTS),
                compiledPositiveAnchors =
                    config.positiveAnchors.map {
                        CompiledPositiveAnchor(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledServiceRules =
                    config.serviceUpdateRules.map {
                        CompiledServiceRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledBfsiRules =
                    config.bfsiSolicitationRules.map {
                        CompiledPromoRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledGeneralPromoRules =
                    config.generalPromotionalRules.map {
                        CompiledPromoRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledPhishingRules =
                    config.promotionalHeaderPhishingRules.map {
                        CompiledPhishingRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
            )
    }
}
