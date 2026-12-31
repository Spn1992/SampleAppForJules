package com.mysmsapp.privatesms.feature.blocking

import androidx.annotation.StringRes

enum class StarterSpamPackId(
    val tagKey: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
) {
    LOAN_OFFERS(
        tagKey = "loan_offers",
        titleRes = R.string.blocking_starter_pack_loan_offers_title,
        descriptionRes = R.string.blocking_starter_pack_loan_offers_desc,
    ),
    GAMBLING_BETTING(
        tagKey = "gambling_betting",
        titleRes = R.string.blocking_starter_pack_gambling_title,
        descriptionRes = R.string.blocking_starter_pack_gambling_desc,
    ),
    PROMOTIONAL_TEXTS(
        tagKey = "promotional_texts",
        titleRes = R.string.blocking_starter_pack_promotional_title,
        descriptionRes = R.string.blocking_starter_pack_promotional_desc,
    ),
    POLITICAL_SPAM(
        tagKey = "political_spam",
        titleRes = R.string.blocking_starter_pack_political_title,
        descriptionRes = R.string.blocking_starter_pack_political_desc,
    ),
}

data class StarterSpamPackRuleSpec(
    val kind: BlockingRuleKind,
    val pattern: String,
)

data class StarterSpamPack(
    val id: StarterSpamPackId,
    val rules: List<StarterSpamPackRuleSpec>,
) {
    @get:StringRes
    val titleRes: Int
        get() = id.titleRes

    @get:StringRes
    val descriptionRes: Int
        get() = id.descriptionRes

    val ruleCount: Int
        get() = rules.size
}

internal object StarterSpamPacks {
    val allPacks: List<StarterSpamPack> =
        listOf(
            StarterSpamPack(
                id = StarterSpamPackId.LOAN_OFFERS,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "instant loan"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "pre-approved loan"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "personal loan offer"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.HEADER, "LOAN"),
                        StarterSpamPackRuleSpec(
                            BlockingRuleKind.REGEX,
                            """\b(loan|credit)\s+(approved|sanctioned|disbursed)\b""",
                        ),
                    ),
            ),
            StarterSpamPack(
                id = StarterSpamPackId.GAMBLING_BETTING,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "online casino"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "betting bonus"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "rummy cash"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "fantasy jackpot"),
                        StarterSpamPackRuleSpec(
                            BlockingRuleKind.REGEX,
                            """\b(casino|jackpot|betting|poker)\s+(bonus|win|cash)\b""",
                        ),
                    ),
            ),
            StarterSpamPack(
                id = StarterSpamPackId.PROMOTIONAL_TEXTS,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(BlockingRuleKind.PREFIX, "140"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "limited time offer"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "flash sale"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "exclusive discount"),
                        StarterSpamPackRuleSpec(
                            BlockingRuleKind.REGEX,
                            """\b(flat|upto|up to)\s+\d{1,2}%\s+off\b""",
                        ),
                    ),
            ),
            StarterSpamPack(
                id = StarterSpamPackId.POLITICAL_SPAM,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "vote for"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "election rally"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "campaign donation"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.HEADER, "VOTE"),
                        StarterSpamPackRuleSpec(
                            BlockingRuleKind.REGEX,
                            """\b(vote|elect|campaign)\s+(now|today|for)\b""",
                        ),
                    ),
            ),
        )

    private val packsById: Map<StarterSpamPackId, StarterSpamPack> = allPacks.associateBy { it.id }

    fun findById(id: StarterSpamPackId): StarterSpamPack = requireNotNull(packsById[id])

    fun toParsedBlocklistImport(pack: StarterSpamPack): ParsedBlocklistImport {
        val accumulator = ImportParseAccumulator()
        for (rule in pack.rules) {
            val candidate = BlocklistTransferCodec.normalizeRule(rule.kind, rule.pattern)
            if (candidate == null) {
                accumulator.skippedInvalidCount++
            } else {
                accumulator.addRule(candidate)
            }
        }
        return accumulator.build(BlocklistImportFormat.JSON)
    }
}
