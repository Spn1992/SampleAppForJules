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
    @StringRes val noteRes: Int? = null,
)

enum class StarterSpamPackApplyState {
    NOT_APPLIED,
    PARTIALLY_APPLIED,
    APPLIED,
}

data class StarterSpamPackStatus(
    val packId: StarterSpamPackId,
    val activeRuleCount: Int,
    val totalRuleCount: Int,
    val activeRuleKeys: Set<Pair<String, String>> = emptySet(),
) {
    val state: StarterSpamPackApplyState
        get() =
            when {
                totalRuleCount > 0 && activeRuleCount >= totalRuleCount -> StarterSpamPackApplyState.APPLIED
                activeRuleCount > 0 -> StarterSpamPackApplyState.PARTIALLY_APPLIED
                else -> StarterSpamPackApplyState.NOT_APPLIED
            }

    val isFullyApplied: Boolean
        get() = state == StarterSpamPackApplyState.APPLIED

    val isPartiallyApplied: Boolean
        get() = state == StarterSpamPackApplyState.PARTIALLY_APPLIED

    val remainingRuleCount: Int
        get() = (totalRuleCount - activeRuleCount).coerceAtLeast(0)
}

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
                            kind = BlockingRuleKind.REGEX,
                            pattern = """\b(avail|apply|get)\s+(instant|quick|pre-approved)\s+(loan|credit)\b""",
                            noteRes = R.string.blocking_starter_pack_rule_note_safe_sender_regex,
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
                            kind = BlockingRuleKind.REGEX,
                            pattern = """\b(casino|jackpot|betting|poker)\s+(bonus|win|cash)\b""",
                            noteRes = R.string.blocking_starter_pack_rule_note_safe_sender_regex,
                        ),
                    ),
            ),
            StarterSpamPack(
                id = StarterSpamPackId.PROMOTIONAL_TEXTS,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(
                            kind = BlockingRuleKind.PREFIX,
                            pattern = "140",
                            noteRes = R.string.blocking_starter_pack_rule_note_trai_140,
                        ),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "limited time offer"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "flash sale"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "exclusive discount"),
                        StarterSpamPackRuleSpec(
                            kind = BlockingRuleKind.REGEX,
                            pattern = """\b(flat|upto|up to)\s+\d{1,2}%\s+off\b""",
                            noteRes = R.string.blocking_starter_pack_rule_note_safe_sender_regex,
                        ),
                    ),
            ),
            StarterSpamPack(
                id = StarterSpamPackId.POLITICAL_SPAM,
                rules =
                    listOf(
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "cast your vote"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "election rally"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.KEYWORD, "campaign donation"),
                        StarterSpamPackRuleSpec(BlockingRuleKind.HEADER, "VOTE"),
                        StarterSpamPackRuleSpec(
                            kind = BlockingRuleKind.REGEX,
                            pattern = """\b(election|political)\s+(campaign|rally|manifesto|donation)\b""",
                            noteRes = R.string.blocking_starter_pack_rule_note_safe_sender_regex,
                        ),
                    ),
            ),
        )

    private val packsById: Map<StarterSpamPackId, StarterSpamPack> = allPacks.associateBy { it.id }

    fun findById(id: StarterSpamPackId): StarterSpamPack = requireNotNull(packsById[id])

    fun normalizedRuleKey(spec: StarterSpamPackRuleSpec): Pair<String, String>? =
        BlocklistTransferCodec.normalizeRule(spec.kind, spec.pattern)?.dedupKey

    fun computeStatuses(sourceRules: List<BlockRuleItem>): Map<StarterSpamPackId, StarterSpamPackStatus> {
        val enabledKeys =
            sourceRules
                .asSequence()
                .filter { it.isEnabled }
                .mapNotNull { rule -> BlocklistTransferCodec.normalizeRule(rule.kind, rule.pattern)?.dedupKey }
                .toHashSet()
        return allPacks.associate { pack ->
            val matchedKeys = HashSet<Pair<String, String>>(pack.rules.size)
            for (spec in pack.rules) {
                val key = normalizedRuleKey(spec) ?: continue
                if (key in enabledKeys) {
                    matchedKeys.add(key)
                }
            }
            pack.id to
                StarterSpamPackStatus(
                    packId = pack.id,
                    activeRuleCount = matchedKeys.size,
                    totalRuleCount = pack.ruleCount,
                    activeRuleKeys = matchedKeys,
                )
        }
    }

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
