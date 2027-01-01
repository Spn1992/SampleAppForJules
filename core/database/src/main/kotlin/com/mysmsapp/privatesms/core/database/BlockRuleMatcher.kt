package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable pre-parsed representation of a list of [BlockRuleEntity] rows.
 *
 * All rule types, normalized patterns, canonical phone numbers, TRAI principal-entity codes,
 * prefix digit sequences, and lowercase keywords are computed once at compile time so per-SMS
 * evaluation avoids repeated parsing, regex execution, and allocations.
 */
@Suppress("LongParameterList")
class CompiledBlockRuleSet internal constructor(
    internal val rules: List<CompiledBlockRule>,
    internal val hasSenderRules: Boolean,
    internal val hasHeaderRules: Boolean,
    internal val hasPrefixRules: Boolean,
    internal val hasKeywordRules: Boolean,
    internal val hasWildcardRules: Boolean = false,
    internal val hasNonNumericRules: Boolean = false,
    internal val hasInternationalPrefixRules: Boolean = false,
    internal val hasRegexRules: Boolean = false,
    internal val senderByCompact: Map<String, Int> = emptyMap(),
    internal val senderByCanonical: Map<String, Int> = emptyMap(),
    internal val headerByNormalizedPattern: Map<String, Int> = emptyMap(),
    internal val headerByCompactPattern: Map<String, Int> = emptyMap(),
    internal val headerByHeaderCode: Map<String, Int> = emptyMap(),
    internal val nonIndexedRules: List<CompiledBlockRule> = emptyList(),
    internal val nonIndexedRuleIndices: IntArray = IntArray(0),
) {
    val isEmpty: Boolean
        get() = rules.isEmpty()

    val size: Int
        get() = rules.size

    val hasBodyRules: Boolean
        get() = hasKeywordRules || hasRegexRules

    internal val needsCompactSender: Boolean
        get() = hasSenderRules || hasHeaderRules || hasPrefixRules

    internal val needsCanonicalSender: Boolean
        get() = hasSenderRules || hasPrefixRules

    internal val needsSenderDigits: Boolean
        get() = hasPrefixRules || hasWildcardRules

    internal fun findEarliestSenderMatchIndex(
        compactSender: String,
        canonicalSender: String,
    ): Int {
        if (compactSender.isEmpty()) return Int.MAX_VALUE
        var best = senderByCompact[compactSender] ?: Int.MAX_VALUE
        if (canonicalSender.isNotEmpty()) {
            val canonicalIdx = senderByCanonical[canonicalSender]
            if (canonicalIdx != null && canonicalIdx < best) {
                best = canonicalIdx
            }
        }
        return best
    }

    internal fun findEarliestHeaderMatchIndex(
        rawSenderUpper: String,
        compactSender: String,
        headerCode: String,
        normalizedHeaderSender: String,
    ): Int {
        if (rawSenderUpper.isEmpty()) return Int.MAX_VALUE
        var best = headerByNormalizedPattern[rawSenderUpper] ?: Int.MAX_VALUE
        val compactIdx = headerByCompactPattern[compactSender]
        if (compactIdx != null && compactIdx < best) {
            best = compactIdx
        }
        if (normalizedHeaderSender.isNotEmpty()) {
            val normalizedIdx = headerByNormalizedPattern[normalizedHeaderSender]
            if (normalizedIdx != null && normalizedIdx < best) {
                best = normalizedIdx
            }
        }
        if (headerCode.isNotEmpty()) {
            val codeIdx = headerByHeaderCode[headerCode]
            if (codeIdx != null && codeIdx < best) {
                best = codeIdx
            }
        }
        return best
    }

    companion object {
        val EMPTY =
            CompiledBlockRuleSet(
                rules = emptyList(),
                hasSenderRules = false,
                hasHeaderRules = false,
                hasPrefixRules = false,
                hasKeywordRules = false,
                hasWildcardRules = false,
                hasNonNumericRules = false,
                hasInternationalPrefixRules = false,
                hasRegexRules = false,
            )
    }
}

/**
 * Immutable pre-parsed snapshot combining compiled block rules and normalized trusted-sender
 * allowlist keys for batch evaluation without repeated database reads or normalization.
 */
class CompiledBlockRuleSnapshot internal constructor(
    internal val compiledRules: CompiledBlockRuleSet,
    internal val trustedSenderKeys: Set<String>,
) {
    val isEmpty: Boolean
        get() = compiledRules.isEmpty

    val ruleCount: Int
        get() = compiledRules.size

    val hasTrustedSenders: Boolean
        get() = trustedSenderKeys.isNotEmpty()

    val hasBodyRules: Boolean
        get() = compiledRules.hasBodyRules

    companion object {
        val EMPTY =
            CompiledBlockRuleSnapshot(
                compiledRules = CompiledBlockRuleSet.EMPTY,
                trustedSenderKeys = emptySet(),
            )
    }
}

internal data class CompiledBlockRule(
    val entity: BlockRuleEntity,
    val type: CompiledBlockRuleKind,
    val normalizedPattern: String,
    val compactPattern: String = "",
    val canonicalPattern: String = "",
    val parsedHeaderCode: String = "",
    val patternDigits: String = "",
    val lowerPattern: String = "",
    val matchDigitsFallback: Boolean = false,
    val internationalPrefixWithPlus: String? = null,
    val excludedLocalPrefix: String? = null,
    val compiledRegex: Pattern? = null,
)

/**
 * Shared deterministic block-rule matcher evaluating `SENDER`, `HEADER`, `PREFIX`, `KEYWORD`,
 * `WILDCARD`, `NON_NUMERIC`, and `INTERNATIONAL_PREFIX` rules stored in `block_rules`
 * (`BlockRuleDao`), with allowlist precedence from `trusted_senders` (`TrustedSenderDao`).
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
@Singleton
@Suppress("TooManyFunctions")
class BlockRuleMatcher private constructor(
    private val blockRuleDao: BlockRuleDao,
    private val trustedSenderDao: TrustedSenderDao?,
    @Suppress("UNUSED_PARAMETER") unusedMarker: Unit,
) {
    @Inject
    constructor(
        blockRuleDao: BlockRuleDao,
        trustedSenderDao: TrustedSenderDao,
    ) : this(
        blockRuleDao = blockRuleDao,
        trustedSenderDao = trustedSenderDao,
        unusedMarker = Unit,
    )

    constructor(blockRuleDao: BlockRuleDao) : this(
        blockRuleDao = blockRuleDao,
        trustedSenderDao = null,
        unusedMarker = Unit,
    )

    private class CachedCompiledRules(
        val sourceIdentity: List<BlockRuleEntity>?,
        val snapshot: Array<BlockRuleEntity>,
        val compiled: CompiledBlockRuleSet,
    )

    private class CachedTrustedSenders(
        val sourceIdentity: List<TrustedSenderEntity>?,
        val snapshot: Array<TrustedSenderEntity>,
        val normalizedKeys: Set<String>,
    )

    private val compiledCache = AtomicReference<CachedCompiledRules?>(null)
    private val trustedCache = AtomicReference<CachedTrustedSenders?>(null)

    suspend fun loadCompiledRules(): CompiledBlockRuleSet = getOrCompile(blockRuleDao.getAllRules())

    suspend fun loadCompiledSnapshot(): CompiledBlockRuleSnapshot {
        val compiledRules = loadCompiledRules()
        val trustedKeys = trustedSenderDao?.let { getOrCompileTrustedKeys(it.getAll()) }.orEmpty()
        if (compiledRules.isEmpty && trustedKeys.isEmpty()) return CompiledBlockRuleSnapshot.EMPTY
        return CompiledBlockRuleSnapshot(
            compiledRules = compiledRules,
            trustedSenderKeys = trustedKeys,
        )
    }

    fun compile(rules: List<BlockRuleEntity>): CompiledBlockRuleSet = compileRules(rules)

    fun isTrustedSender(
        snapshot: CompiledBlockRuleSnapshot,
        senderAddress: String?,
    ): Boolean {
        if (!snapshot.hasTrustedSenders || senderAddress.isNullOrBlank()) return false
        return matchesTrustedKeys(senderAddress, snapshot.trustedSenderKeys)
    }

    suspend fun isTrustedSender(senderAddress: String?): Boolean {
        val dao = trustedSenderDao ?: return false
        val normalized = normalizeTrustedSenderAddress(senderAddress)
        if (normalized.isEmpty()) return false
        if (dao.existsByNormalizedAddress(normalized)) return true
        val trustedKeys = getOrCompileTrustedKeys(dao.getAll())
        return matchesTrustedKeys(senderAddress, trustedKeys)
    }

    fun isTrustedSender(
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
    ): Boolean {
        if (trustedSenders.isEmpty() || senderAddress.isNullOrBlank()) return false
        val trustedKeys = getOrCompileTrustedKeys(trustedSenders)
        return matchesTrustedKeys(senderAddress, trustedKeys)
    }

    suspend fun isBlocked(senderAddress: String?): Boolean = findMatchingRule(senderAddress) != null

    suspend fun isBlocked(
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(senderAddress, messageBody, isSavedContact = isSavedContact) != null

    suspend fun findMatchingRule(senderAddress: String?): BlockRuleEntity? =
        findMatchingRule(
            senderAddress = senderAddress,
            messageBody = null,
            isSavedContact = false,
        )

    suspend fun findMatchingRule(
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? {
        val compiled = loadCompiledRules()
        if (compiled.isEmpty) return null
        if (isTrustedSender(senderAddress)) return null
        return findMatchingRule(
            compiledRules = compiled,
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        )
    }

    fun isBlocked(
        rules: List<BlockRuleEntity>,
        senderAddress: String?,
    ): Boolean = findMatchingRule(rules, senderAddress) != null

    fun isBlocked(
        rules: List<BlockRuleEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(rules, senderAddress, messageBody, isSavedContact = isSavedContact) != null

    fun isBlocked(
        rules: List<BlockRuleEntity>,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
    ): Boolean = findMatchingRule(rules, trustedSenders, senderAddress) != null

    fun isBlocked(
        rules: List<BlockRuleEntity>,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(rules, trustedSenders, senderAddress, messageBody, isSavedContact = isSavedContact) != null

    fun isBlocked(
        compiledRules: CompiledBlockRuleSet,
        senderAddress: String?,
    ): Boolean = findMatchingRule(compiledRules, senderAddress) != null

    fun isBlocked(
        compiledRules: CompiledBlockRuleSet,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(compiledRules, senderAddress, messageBody, isSavedContact = isSavedContact) != null

    fun isBlocked(
        compiledRules: CompiledBlockRuleSet,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
    ): Boolean = findMatchingRule(compiledRules, trustedSenders, senderAddress) != null

    fun isBlocked(
        compiledRules: CompiledBlockRuleSet,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(compiledRules, trustedSenders, senderAddress, messageBody, isSavedContact = isSavedContact) != null

    fun isBlocked(
        snapshot: CompiledBlockRuleSnapshot,
        senderAddress: String?,
    ): Boolean = findMatchingRule(snapshot, senderAddress) != null

    fun isBlocked(
        snapshot: CompiledBlockRuleSnapshot,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): Boolean = findMatchingRule(snapshot, senderAddress, messageBody, isSavedContact = isSavedContact) != null

    fun findMatchingRule(
        rules: List<BlockRuleEntity>,
        senderAddress: String?,
    ): BlockRuleEntity? =
        findMatchingRule(
            rules = rules,
            senderAddress = senderAddress,
            messageBody = null,
            isSavedContact = false,
        )

    fun findMatchingRule(
        rules: List<BlockRuleEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? {
        if (rules.isEmpty()) return null
        return findMatchingRule(
            compiledRules = getOrCompile(rules),
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        )
    }

    fun findMatchingRule(
        rules: List<BlockRuleEntity>,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
    ): BlockRuleEntity? =
        findMatchingRule(
            rules = rules,
            trustedSenders = trustedSenders,
            senderAddress = senderAddress,
            messageBody = null,
            isSavedContact = false,
        )

    fun findMatchingRule(
        rules: List<BlockRuleEntity>,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? {
        if (rules.isEmpty() || isTrustedSender(trustedSenders, senderAddress)) return null
        return findMatchingRule(
            compiledRules = getOrCompile(rules),
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        )
    }

    fun findMatchingRule(
        compiledRules: CompiledBlockRuleSet,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
    ): BlockRuleEntity? =
        findMatchingRule(
            compiledRules = compiledRules,
            trustedSenders = trustedSenders,
            senderAddress = senderAddress,
            messageBody = null,
            isSavedContact = false,
        )

    fun findMatchingRule(
        compiledRules: CompiledBlockRuleSet,
        trustedSenders: List<TrustedSenderEntity>,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? {
        if (compiledRules.isEmpty || isTrustedSender(trustedSenders, senderAddress)) return null
        return findMatchingRule(
            compiledRules = compiledRules,
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        )
    }

    fun findMatchingRule(
        snapshot: CompiledBlockRuleSnapshot,
        senderAddress: String?,
    ): BlockRuleEntity? =
        findMatchingRule(
            snapshot = snapshot,
            senderAddress = senderAddress,
            messageBody = null,
            isSavedContact = false,
        )

    fun findMatchingRule(
        snapshot: CompiledBlockRuleSnapshot,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? {
        if (snapshot.isEmpty) return null
        if (matchesTrustedKeys(senderAddress, snapshot.trustedSenderKeys)) return null
        return findMatchingRule(
            compiledRules = snapshot.compiledRules,
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        )
    }

    fun findMatchingRule(
        compiledRules: CompiledBlockRuleSet,
        senderAddress: String?,
    ): BlockRuleEntity? = Companion.findMatchingRule(compiledRules, senderAddress)

    fun findMatchingRule(
        compiledRules: CompiledBlockRuleSet,
        senderAddress: String?,
        messageBody: String?,
        isSavedContact: Boolean,
    ): BlockRuleEntity? = Companion.findMatchingRule(compiledRules, senderAddress, messageBody, isSavedContact = isSavedContact)

    private fun getOrCompileTrustedKeys(trustedSenders: List<TrustedSenderEntity>): Set<String> {
        if (trustedSenders.isEmpty()) return emptySet()
        val cached = trustedCache.get()
        if (cached != null && matchesSnapshot(cached.sourceIdentity, cached.snapshot, trustedSenders)) {
            return cached.normalizedKeys
        }
        val snapshot = trustedSenders.toTypedArray()
        val keys =
            buildSet(snapshot.size * 2) {
                for (entry in snapshot) {
                    val raw = entry.normalizedAddress.ifBlank { entry.displayAddress }
                    addNormalizedSenderKeys(raw)
                }
            }
        trustedCache.set(
            CachedTrustedSenders(
                sourceIdentity = trustedSenders.takeIf { isTrulyImmutableList(it) },
                snapshot = snapshot,
                normalizedKeys = keys,
            ),
        )
        return keys
    }

    private fun matchesTrustedKeys(
        senderAddress: String?,
        trustedKeys: Set<String>,
    ): Boolean {
        if (trustedKeys.isEmpty() || senderAddress.isNullOrBlank()) return false
        val raw = senderAddress.trim()
        val compact = compactSender(raw)
        if (compact.isNotEmpty() && compact in trustedKeys) return true
        val canonical = SenderAddressNormalizer.DEFAULT.normalize(raw)
        if (canonical.isNotEmpty() && canonical in trustedKeys) return true
        val parsed = TraiHeaderParser.parse(raw)
        val headerCode =
            parsed.principalEntityCode
                ?.trim()
                ?.uppercase(Locale.US)
                .orEmpty()
        if (headerCode.isNotEmpty() && headerCode in trustedKeys) return true
        val normalizedHeader = parsed.normalizedSender.trim().uppercase(Locale.US)
        return normalizedHeader.isNotEmpty() && normalizedHeader in trustedKeys
    }

    private fun MutableSet<String>.addNormalizedSenderKeys(rawAddress: String) {
        val trimmed = rawAddress.trim()
        if (trimmed.isEmpty()) return
        val compact = compactSender(trimmed)
        if (compact.isNotEmpty()) add(compact)
        val canonical = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        if (canonical.isNotEmpty()) add(canonical)
        val parsed = TraiHeaderParser.parse(trimmed)
        val headerCode =
            parsed.principalEntityCode
                ?.trim()
                ?.uppercase(Locale.US)
                .orEmpty()
        if (headerCode.isNotEmpty()) add(headerCode)
        val normalizedHeader = parsed.normalizedSender.trim().uppercase(Locale.US)
        if (normalizedHeader.isNotEmpty()) add(normalizedHeader)
    }

    internal fun getOrCompile(rules: List<BlockRuleEntity>): CompiledBlockRuleSet {
        if (rules.isEmpty()) return CompiledBlockRuleSet.EMPTY
        val cached = compiledCache.get()
        if (cached != null && matchesSnapshot(cached.sourceIdentity, cached.snapshot, rules)) {
            return cached.compiled
        }
        val snapshot = rules.toTypedArray()
        val compiled = compileRules(snapshot.asList())
        compiledCache.set(
            CachedCompiledRules(
                sourceIdentity = rules.takeIf { isTrulyImmutableList(it) },
                snapshot = snapshot,
                compiled = compiled,
            ),
        )
        return compiled
    }

    private fun <T> matchesSnapshot(
        sourceIdentity: List<T>?,
        snapshot: Array<T>,
        candidate: List<T>,
    ): Boolean {
        if (sourceIdentity === candidate) return true
        if (snapshot.size != candidate.size) return false
        if (candidate is RandomAccess) {
            for (i in snapshot.indices) {
                val expected = snapshot[i]
                val actual = candidate[i]
                if (expected !== actual && expected != actual) return false
            }
            return true
        }
        var index = 0
        for (actual in candidate) {
            val expected = snapshot[index++]
            if (expected !== actual && expected != actual) return false
        }
        return true
    }

    private fun isTrulyImmutableList(list: List<*>): Boolean {
        if (list.isEmpty()) return true
        val className = list.javaClass.name
        return className == "java.util.Collections\$SingletonList" ||
            className == "java.util.Collections\$EmptyList" ||
            className == "kotlin.collections.EmptyList" ||
            className.startsWith("java.util.ImmutableCollections\$")
    }

    companion object {
        const val NON_NUMERIC_PATTERN = ExtendedBlockRuleSupport.NON_NUMERIC_PATTERN
        const val NON_LOCAL_INTERNATIONAL_INPUT = ExtendedBlockRuleSupport.NON_LOCAL_INTERNATIONAL_INPUT
        const val DEFAULT_LOCAL_CALLING_CODE = ExtendedBlockRuleSupport.DEFAULT_LOCAL_CALLING_CODE
        const val NON_LOCAL_PREFIX = ExtendedBlockRuleSupport.NON_LOCAL_PREFIX
        const val MAX_REGEX_PATTERN_LENGTH = SafeRegexRuleSupport.MAX_REGEX_PATTERN_LENGTH
        const val DEFAULT_REGEX_MAX_STEPS = SafeRegexRuleSupport.DEFAULT_REGEX_MAX_STEPS

        private data class MessageEvaluationContext(
            val rawSender: String,
            val rawBody: String,
            val rawSenderUpper: String,
            val compactSender: String,
            val canonicalSender: String,
            val senderDigits: String,
            val headerCode: String,
            val normalizedHeaderSender: String,
            val lowerBody: String,
            val wildcardCompactSender: String,
            val isNonNumericSender: Boolean,
            val internationalForm: String?,
            val isExemptFromBodyRules: Boolean,
        )

        fun findMatchingRule(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
        ): BlockRuleEntity? =
            findMatchingRule(
                compiledRules = compiledRules,
                senderAddress = senderAddress,
                messageBody = null,
                isSavedContact = false,
            )

        fun findMatchingRule(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
            messageBody: String?,
            isSavedContact: Boolean,
        ): BlockRuleEntity? {
            if (compiledRules.isEmpty) return null
            val context = buildEvaluationContext(compiledRules, senderAddress, messageBody, isSavedContact)
            var bestIndex = Int.MAX_VALUE
            if (compiledRules.hasSenderRules) {
                bestIndex =
                    compiledRules.findEarliestSenderMatchIndex(
                        compactSender = context.compactSender,
                        canonicalSender = context.canonicalSender,
                    )
            }
            if (compiledRules.hasHeaderRules && bestIndex > 0) {
                val headerIndex =
                    compiledRules.findEarliestHeaderMatchIndex(
                        rawSenderUpper = context.rawSenderUpper,
                        compactSender = context.compactSender,
                        headerCode = context.headerCode,
                        normalizedHeaderSender = context.normalizedHeaderSender,
                    )
                if (headerIndex < bestIndex) {
                    bestIndex = headerIndex
                }
            }
            val nonIndexed = compiledRules.nonIndexedRules
            val nonIndexedIndices = compiledRules.nonIndexedRuleIndices
            for (i in nonIndexed.indices) {
                val ruleIndex = nonIndexedIndices[i]
                if (ruleIndex >= bestIndex) break
                if (matchesRule(nonIndexed[i], context)) {
                    bestIndex = ruleIndex
                    break
                }
            }
            return if (bestIndex != Int.MAX_VALUE) compiledRules.rules[bestIndex].entity else null
        }

        private data class HeaderAndExemptionContext(
            val rawUpper: String,
            val headerCode: String,
            val normalizedHeader: String,
            val isExemptFromBodyRules: Boolean,
        )

        private fun buildEvaluationContext(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
            messageBody: String?,
            isSavedContact: Boolean,
        ): MessageEvaluationContext {
            val rawSender = senderAddress.orEmpty().trim()
            val hasSender = rawSender.isNotEmpty()
            val compact = if (hasSender && compiledRules.needsCompactSender) compactSender(rawSender) else ""
            val canonical =
                if (hasSender && compiledRules.needsCanonicalSender) {
                    SenderAddressNormalizer.DEFAULT.normalize(rawSender)
                } else {
                    ""
                }
            val digits = if (hasSender && compiledRules.needsSenderDigits) extractDigits(rawSender) else ""
            val headerCtx = resolveHeaderAndExemption(rawSender, hasSender, compiledRules, isSavedContact)
            val evaluateBody = !headerCtx.isExemptFromBodyRules
            val lowerBody =
                if (compiledRules.hasKeywordRules && evaluateBody) {
                    messageBody?.trim()?.lowercase(Locale.US).orEmpty()
                } else {
                    ""
                }
            val rawBody =
                if (compiledRules.hasRegexRules && evaluateBody) {
                    messageBody?.trim().orEmpty()
                } else {
                    ""
                }
            val (wildcardCompact, nonNumeric, internationalForm) =
                extractExtendedSenderContext(rawSender, hasSender, compiledRules)
            return MessageEvaluationContext(
                rawSender = if (compiledRules.hasRegexRules && evaluateBody) rawSender else "",
                rawBody = rawBody,
                rawSenderUpper = headerCtx.rawUpper,
                compactSender = compact,
                canonicalSender = canonical,
                senderDigits = digits,
                headerCode = headerCtx.headerCode,
                normalizedHeaderSender = headerCtx.normalizedHeader,
                lowerBody = lowerBody,
                wildcardCompactSender = wildcardCompact,
                isNonNumericSender = nonNumeric,
                internationalForm = internationalForm,
                isExemptFromBodyRules = headerCtx.isExemptFromBodyRules,
            )
        }

        private fun resolveHeaderAndExemption(
            rawSender: String,
            hasSender: Boolean,
            compiledRules: CompiledBlockRuleSet,
            isSavedContact: Boolean,
        ): HeaderAndExemptionContext {
            val needsTraiParseForBody =
                !isSavedContact && (compiledRules.hasKeywordRules || compiledRules.hasRegexRules)
            val parsedTraiHeader =
                if (hasSender && (compiledRules.hasHeaderRules || needsTraiParseForBody)) {
                    TraiHeaderParser.parse(rawSender)
                } else {
                    null
                }
            val isExempt =
                isSavedContact ||
                    (
                        parsedTraiHeader != null &&
                            isSafeSenderForBodyRules(parsedTraiHeader.suffix, parsedTraiHeader.senderKind)
                    )
            if (!hasSender || !compiledRules.hasHeaderRules || parsedTraiHeader == null) {
                return HeaderAndExemptionContext("", "", "", isExempt)
            }
            val code =
                parsedTraiHeader.principalEntityCode
                    ?.trim()
                    ?.uppercase(Locale.US)
                    .orEmpty()
            val normalized = parsedTraiHeader.normalizedSender.trim().uppercase(Locale.US)
            return HeaderAndExemptionContext(
                rawUpper = rawSender.uppercase(Locale.US),
                headerCode = code,
                normalizedHeader = normalized,
                isExemptFromBodyRules = isExempt,
            )
        }

        private fun isSafeSenderForBodyRules(
            suffix: TraiSuffix,
            senderKind: SenderKind,
        ): Boolean =
            suffix == TraiSuffix.T ||
                suffix == TraiSuffix.S ||
                suffix == TraiSuffix.G ||
                senderKind == SenderKind.SERVICE_NUMERIC_160

        private fun extractExtendedSenderContext(
            rawSender: String,
            hasSender: Boolean,
            compiledRules: CompiledBlockRuleSet,
        ): Triple<String, Boolean, String?> {
            if (!hasSender) return Triple("", false, null)
            val wildcardCompact =
                if (compiledRules.hasWildcardRules) {
                    ExtendedBlockRuleSupport.compactForWildcard(rawSender)
                } else {
                    ""
                }
            val nonNumeric =
                compiledRules.hasNonNumericRules &&
                    ExtendedBlockRuleSupport.isNonNumericSender(rawSender)
            val internationalForm =
                if (compiledRules.hasInternationalPrefixRules) {
                    ExtendedBlockRuleSupport.extractInternationalForm(rawSender)
                } else {
                    null
                }
            return Triple(wildcardCompact, nonNumeric, internationalForm)
        }

        private fun matchesRule(
            rule: CompiledBlockRule,
            context: MessageEvaluationContext,
        ): Boolean =
            when (rule.type) {
                CompiledBlockRuleKind.SENDER ->
                    matchesSender(
                        rule = rule,
                        compactSender = context.compactSender,
                        canonicalSender = context.canonicalSender,
                    )

                CompiledBlockRuleKind.HEADER ->
                    matchesHeader(
                        rule = rule,
                        rawSenderUpper = context.rawSenderUpper,
                        compactSender = context.compactSender,
                        headerCode = context.headerCode,
                        normalizedHeaderSender = context.normalizedHeaderSender,
                    )

                CompiledBlockRuleKind.PREFIX ->
                    matchesPrefix(
                        rule = rule,
                        compactSender = context.compactSender,
                        senderDigits = context.senderDigits,
                        canonicalSender = context.canonicalSender,
                    )

                CompiledBlockRuleKind.KEYWORD ->
                    !context.isExemptFromBodyRules &&
                        context.lowerBody.isNotEmpty() &&
                        context.lowerBody.contains(rule.lowerPattern)

                CompiledBlockRuleKind.WILDCARD ->
                    ExtendedBlockRuleSupport.matchesWildcard(
                        rule = rule,
                        wildcardCompactSender = context.wildcardCompactSender,
                        senderDigits = context.senderDigits,
                    )

                CompiledBlockRuleKind.NON_NUMERIC ->
                    context.isNonNumericSender

                CompiledBlockRuleKind.INTERNATIONAL_PREFIX ->
                    ExtendedBlockRuleSupport.matchesInternationalPrefix(
                        rule = rule,
                        internationalForm = context.internationalForm,
                    )

                CompiledBlockRuleKind.REGEX ->
                    !context.isExemptFromBodyRules &&
                        matchesRegexRule(
                            rule = rule,
                            rawSender = context.rawSender,
                            rawBody = context.rawBody,
                        )
            }

        private fun matchesRegexRule(
            rule: CompiledBlockRule,
            rawSender: String,
            rawBody: String,
        ): Boolean {
            val compiled = rule.compiledRegex ?: return false
            if (rawBody.isNotEmpty() && SafeRegexRuleSupport.matchesSafely(compiled, rawBody)) {
                return true
            }
            return rawSender.isNotEmpty() && SafeRegexRuleSupport.matchesSafely(compiled, rawSender)
        }

        private fun matchesSender(
            rule: CompiledBlockRule,
            compactSender: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender == rule.normalizedPattern) return true
            return rule.canonicalPattern.isNotEmpty() &&
                canonicalSender.isNotEmpty() &&
                canonicalSender == rule.canonicalPattern
        }

        private fun matchesHeader(
            rule: CompiledBlockRule,
            rawSenderUpper: String,
            compactSender: String,
            headerCode: String,
            normalizedHeaderSender: String,
        ): Boolean {
            if (rawSenderUpper.isEmpty()) return false
            if (rawSenderUpper == rule.normalizedPattern || compactSender == rule.compactPattern) return true
            if (normalizedHeaderSender.isNotEmpty() && normalizedHeaderSender == rule.normalizedPattern) return true
            if (headerCode.isNotEmpty() && (headerCode == rule.normalizedPattern || headerCode == rule.compactPattern)) {
                return true
            }
            return rule.parsedHeaderCode.isNotEmpty() && headerCode.isNotEmpty() && headerCode == rule.parsedHeaderCode
        }

        private fun matchesPrefix(
            rule: CompiledBlockRule,
            compactSender: String,
            senderDigits: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender.startsWith(rule.normalizedPattern)) return true
            if (rule.patternDigits.isNotEmpty() && senderDigits.startsWith(rule.patternDigits)) return true
            if (canonicalSender.isNotEmpty() && canonicalSender.startsWith(rule.lowerPattern)) return true
            // Handle +91XXXXXXXXXX matched against 140 / 160 / national prefix
            return rule.patternDigits.isNotEmpty() &&
                senderDigits.length > ExtendedBlockRuleSupport.NATIONAL_NUMBER_DIGITS &&
                senderDigits.takeLast(ExtendedBlockRuleSupport.NATIONAL_NUMBER_DIGITS).startsWith(rule.patternDigits)
        }

        fun compileRules(
            rules: List<BlockRuleEntity>,
            defaultLocalCallingCode: String = DEFAULT_LOCAL_CALLING_CODE,
        ): CompiledBlockRuleSet {
            if (rules.isEmpty()) return CompiledBlockRuleSet.EMPTY
            val builder = CompiledBlockRuleSetBuilder(rules.size)
            for (rule in rules) {
                if (!rule.isEnabled) continue
                val entry = compileSingleRule(rule, defaultLocalCallingCode) ?: continue
                builder.add(entry)
            }
            return builder.build()
        }

        private class CompiledBlockRuleSetBuilder(
            initialCapacity: Int,
        ) {
            private val compiled = ArrayList<CompiledBlockRule>(initialCapacity)
            private var hasSender = false
            private var hasHeader = false
            private var hasPrefix = false
            private var hasKeyword = false
            private var hasWildcard = false
            private var hasNonNumeric = false
            private var hasInternationalPrefix = false
            private var hasRegex = false
            private var senderByCompact: HashMap<String, Int>? = null
            private var senderByCanonical: HashMap<String, Int>? = null
            private var headerByNormalizedPattern: HashMap<String, Int>? = null
            private var headerByCompactPattern: HashMap<String, Int>? = null
            private var headerByHeaderCode: HashMap<String, Int>? = null
            private var nonIndexedRules: ArrayList<CompiledBlockRule>? = null
            private var nonIndexedIndices: ArrayList<Int>? = null

            fun add(entry: CompiledBlockRule) {
                val ruleIndex = compiled.size
                compiled.add(entry)
                when (entry.type) {
                    CompiledBlockRuleKind.SENDER -> addSender(entry, ruleIndex)
                    CompiledBlockRuleKind.HEADER -> addHeader(entry, ruleIndex)
                    else -> addNonIndexed(entry, ruleIndex)
                }
            }

            private fun addSender(
                entry: CompiledBlockRule,
                ruleIndex: Int,
            ) {
                hasSender = true
                val compactMap = senderByCompact ?: HashMap<String, Int>().also { senderByCompact = it }
                compactMap.putIfAbsent(entry.normalizedPattern, ruleIndex)
                if (entry.canonicalPattern.isNotEmpty()) {
                    val canonicalMap = senderByCanonical ?: HashMap<String, Int>().also { senderByCanonical = it }
                    canonicalMap.putIfAbsent(entry.canonicalPattern, ruleIndex)
                }
            }

            private fun addHeader(
                entry: CompiledBlockRule,
                ruleIndex: Int,
            ) {
                hasHeader = true
                val normalizedMap =
                    headerByNormalizedPattern ?: HashMap<String, Int>().also { headerByNormalizedPattern = it }
                val compactMap =
                    headerByCompactPattern ?: HashMap<String, Int>().also { headerByCompactPattern = it }
                val codeMap =
                    headerByHeaderCode ?: HashMap<String, Int>().also { headerByHeaderCode = it }
                normalizedMap.putIfAbsent(entry.normalizedPattern, ruleIndex)
                compactMap.putIfAbsent(entry.compactPattern, ruleIndex)
                codeMap.putIfAbsent(entry.normalizedPattern, ruleIndex)
                if (entry.compactPattern.isNotEmpty()) {
                    codeMap.putIfAbsent(entry.compactPattern, ruleIndex)
                }
                if (entry.parsedHeaderCode.isNotEmpty()) {
                    codeMap.putIfAbsent(entry.parsedHeaderCode, ruleIndex)
                }
            }

            private fun addNonIndexed(
                entry: CompiledBlockRule,
                ruleIndex: Int,
            ) {
                when (entry.type) {
                    CompiledBlockRuleKind.PREFIX -> hasPrefix = true
                    CompiledBlockRuleKind.KEYWORD -> hasKeyword = true
                    CompiledBlockRuleKind.WILDCARD -> hasWildcard = true
                    CompiledBlockRuleKind.NON_NUMERIC -> hasNonNumeric = true
                    CompiledBlockRuleKind.INTERNATIONAL_PREFIX -> hasInternationalPrefix = true
                    CompiledBlockRuleKind.REGEX -> hasRegex = true
                    CompiledBlockRuleKind.SENDER, CompiledBlockRuleKind.HEADER -> Unit
                }
                val list = nonIndexedRules ?: ArrayList<CompiledBlockRule>().also { nonIndexedRules = it }
                val indices = nonIndexedIndices ?: ArrayList<Int>().also { nonIndexedIndices = it }
                list.add(entry)
                indices.add(ruleIndex)
            }

            fun build(): CompiledBlockRuleSet {
                if (compiled.isEmpty()) return CompiledBlockRuleSet.EMPTY
                val nonIndexedIndexArray =
                    nonIndexedIndices?.let { indices ->
                        IntArray(indices.size) { i -> indices[i] }
                    } ?: IntArray(0)
                return CompiledBlockRuleSet(
                    rules = compiled,
                    hasSenderRules = hasSender,
                    hasHeaderRules = hasHeader,
                    hasPrefixRules = hasPrefix,
                    hasKeywordRules = hasKeyword,
                    hasWildcardRules = hasWildcard,
                    hasNonNumericRules = hasNonNumeric,
                    hasInternationalPrefixRules = hasInternationalPrefix,
                    hasRegexRules = hasRegex,
                    senderByCompact = senderByCompact.orEmpty(),
                    senderByCanonical = senderByCanonical.orEmpty(),
                    headerByNormalizedPattern = headerByNormalizedPattern.orEmpty(),
                    headerByCompactPattern = headerByCompactPattern.orEmpty(),
                    headerByHeaderCode = headerByHeaderCode.orEmpty(),
                    nonIndexedRules = nonIndexedRules.orEmpty(),
                    nonIndexedRuleIndices = nonIndexedIndexArray,
                )
            }
        }

        private fun compileSingleRule(
            rule: BlockRuleEntity,
            defaultLocalCallingCode: String,
        ): CompiledBlockRule? {
            val kind = parseRuleKind(rule.ruleType) ?: return null
            val rawSource = rule.normalizedPattern.ifBlank { rule.pattern }
            return when (kind) {
                CompiledBlockRuleKind.NON_NUMERIC ->
                    CompiledBlockRule(
                        entity = rule,
                        type = kind,
                        normalizedPattern = rawSource.ifBlank { NON_NUMERIC_PATTERN },
                    )

                CompiledBlockRuleKind.WILDCARD ->
                    ExtendedBlockRuleSupport.compileWildcardRule(rule, rawSource)

                CompiledBlockRuleKind.INTERNATIONAL_PREFIX ->
                    ExtendedBlockRuleSupport.compileInternationalPrefixRule(rule, rawSource, defaultLocalCallingCode)

                CompiledBlockRuleKind.REGEX ->
                    SafeRegexRuleSupport.compileRule(rule, rawSource)

                else -> compileLegacyRule(rule, kind, rawSource)
            }
        }

        private fun compileLegacyRule(
            rule: BlockRuleEntity,
            kind: CompiledBlockRuleKind,
            rawSource: String,
        ): CompiledBlockRule? {
            val legacyType =
                when (kind) {
                    CompiledBlockRuleKind.SENDER -> BlockRuleType.SENDER
                    CompiledBlockRuleKind.HEADER -> BlockRuleType.HEADER
                    CompiledBlockRuleKind.PREFIX -> BlockRuleType.PREFIX
                    CompiledBlockRuleKind.KEYWORD -> BlockRuleType.KEYWORD
                    else -> return null
                }
            val pattern = normalizePattern(legacyType, rawSource)
            if (pattern.isEmpty()) return null
            return when (kind) {
                CompiledBlockRuleKind.SENDER ->
                    CompiledBlockRule(
                        entity = rule,
                        type = kind,
                        normalizedPattern = pattern,
                        canonicalPattern = SenderAddressNormalizer.DEFAULT.normalize(pattern),
                    )

                CompiledBlockRuleKind.HEADER ->
                    CompiledBlockRule(
                        entity = rule,
                        type = kind,
                        normalizedPattern = pattern,
                        compactPattern = compactSender(pattern),
                        parsedHeaderCode =
                            TraiHeaderParser
                                .parse(pattern)
                                .principalEntityCode
                                ?.uppercase(Locale.US)
                                .orEmpty(),
                    )

                CompiledBlockRuleKind.PREFIX ->
                    CompiledBlockRule(
                        entity = rule,
                        type = kind,
                        normalizedPattern = pattern,
                        patternDigits = extractDigits(pattern),
                        lowerPattern = pattern.lowercase(Locale.US),
                    )

                CompiledBlockRuleKind.KEYWORD ->
                    CompiledBlockRule(
                        entity = rule,
                        type = kind,
                        normalizedPattern = pattern,
                        lowerPattern = pattern,
                    )

                else -> null
            }
        }

        fun compactSender(value: String): String {
            if (value.isEmpty()) return ""
            val sb = StringBuilder(value.length)
            var hasNonAscii = false
            for (i in value.indices) {
                val ch = value[i]
                if (ch == '-' || ch.isWhitespace()) continue
                if (ch.code >= ASCII_LIMIT) {
                    hasNonAscii = true
                    sb.append(ch)
                } else if (ch in 'a'..'z') {
                    sb.append(Char(ch.code - ASCII_CASE_OFFSET))
                } else {
                    sb.append(ch)
                }
            }
            val result = sb.toString()
            return if (hasNonAscii) result.uppercase(Locale.US) else result
        }

        fun normalizePattern(
            type: BlockRuleType,
            value: String,
        ): String =
            when (type) {
                BlockRuleType.SENDER, BlockRuleType.PREFIX -> compactSender(value)
                BlockRuleType.HEADER -> value.trim().uppercase(Locale.US)
                BlockRuleType.KEYWORD -> value.trim().lowercase(Locale.US)
            }

        fun normalizeWildcardCompact(value: String): String = ExtendedBlockRuleSupport.normalizeWildcardCompact(value)

        fun isValidWildcardCompact(compact: String): Boolean = ExtendedBlockRuleSupport.isValidWildcardCompact(compact)

        fun normalizeCallingCode(raw: String): String? = ExtendedBlockRuleSupport.normalizeCallingCode(raw)

        fun matchesGlob(
            pattern: String,
            text: String,
        ): Boolean = ExtendedBlockRuleSupport.matchesGlob(pattern, text)

        fun compactForWildcard(value: String): String = ExtendedBlockRuleSupport.compactForWildcard(value)

        fun isNonNumericSender(senderAddress: String): Boolean = ExtendedBlockRuleSupport.isNonNumericSender(senderAddress)

        fun extractInternationalForm(senderAddress: String): String? = ExtendedBlockRuleSupport.extractInternationalForm(senderAddress)

        fun validateRegexPattern(rawPattern: String): RegexRuleValidationResult = SafeRegexRuleSupport.validate(rawPattern)

        fun extractDigits(value: String): String {
            val sb = StringBuilder(value.length)
            for (i in value.indices) {
                val ch = value[i]
                if (ch.isDigit()) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        fun normalizeTrustedSenderAddress(senderAddress: String?): String {
            val trimmed = senderAddress.orEmpty().trim()
            if (trimmed.isEmpty()) return ""
            val canonical = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            return canonical.ifEmpty { compactSender(trimmed) }
        }

        private fun parseRuleKind(rawType: String): CompiledBlockRuleKind? =
            when (rawType) {
                "SENDER" -> CompiledBlockRuleKind.SENDER
                "HEADER" -> CompiledBlockRuleKind.HEADER
                "PREFIX" -> CompiledBlockRuleKind.PREFIX
                "KEYWORD" -> CompiledBlockRuleKind.KEYWORD
                "WILDCARD" -> CompiledBlockRuleKind.WILDCARD
                "NON_NUMERIC" -> CompiledBlockRuleKind.NON_NUMERIC
                "INTERNATIONAL_PREFIX" -> CompiledBlockRuleKind.INTERNATIONAL_PREFIX
                "REGEX" -> CompiledBlockRuleKind.REGEX
                else -> null
            }

        private const val ASCII_LIMIT = 128
        private const val ASCII_CASE_OFFSET = 32
    }
}
