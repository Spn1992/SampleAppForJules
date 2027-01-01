package com.mysmsapp.privatesms.intelligence.extractors

/**
 * Immutable, thread-safe, allocation-free Aho-Corasick DFA matcher over ASCII patterns.
 *
 * All transition and output tables are compiled once into flat primitive arrays during
 * initialization so [findFirstMatch] executes in a single `O(L)` pass with zero per-call heap
 * allocations while preserving exact rule priority order, optional ASCII word-boundary checks,
 * and single-pass exclusion rules.
 */
internal class AsciiAhoCorasickMatcher private constructor(
    private val table: TransitionTable,
    private val stateDirectPriority: IntArray,
    private val stateDirectMask: LongArray?,
    private val values: Array<String>,
    private val specialOutputs: SpecialOutputs?,
) {
    fun findFirstMatch(text: String): String? {
        if (text.isEmpty() || table.alphabetSize == 0) return null
        val special = specialOutputs
        return if (special == null) {
            findSimpleMatch(text)
        } else {
            findSpecialMatch(text, special)
        }
    }

    fun scanMask(text: String): Long {
        val direct = stateDirectMask ?: return 0L
        if (text.isEmpty() || table.alphabetSize == 0) return 0L
        val special = specialOutputs
        return if (special == null) {
            scanSimpleMask(text, direct)
        } else {
            scanSpecialMask(text, direct, special)
        }
    }

    private fun scanSimpleMask(
        text: String,
        direct: LongArray,
    ): Long {
        var state = 0
        var mask = 0L
        val len = text.length
        val symMap = table.charToSymbol
        val trans = table.transitions
        val width = table.alphabetSize
        for (i in 0 until len) {
            val code = text[i].code
            val sym = if (code < ASCII_LIMIT) symMap[code] else -1
            state = if (sym >= 0) trans[state * width + sym] else 0
            mask = mask or direct[state]
        }
        return mask
    }

    private fun scanSpecialMask(
        text: String,
        direct: LongArray,
        special: SpecialOutputs,
    ): Long {
        var state = 0
        var mask = 0L
        val len = text.length
        val symMap = table.charToSymbol
        val trans = table.transitions
        val width = table.alphabetSize
        val outStart = special.outputStart
        val outEnd = special.outputEnd
        for (i in 0 until len) {
            val code = text[i].code
            val sym = if (code < ASCII_LIMIT) symMap[code] else -1
            state = if (sym >= 0) trans[state * width + sym] else 0
            mask = mask or direct[state]
            if (outStart[state] < outEnd[state]) {
                mask = applyWordBoundaryOutputs(text, i, state, special, mask)
            }
        }
        return mask
    }

    private fun findSimpleMatch(text: String): String? {
        var state = 0
        var best = Int.MAX_VALUE
        val len = text.length
        val symMap = table.charToSymbol
        val trans = table.transitions
        val width = table.alphabetSize
        val direct = stateDirectPriority

        for (i in 0 until len) {
            val code = text[i].code
            val sym = if (code < ASCII_LIMIT) symMap[code] else -1
            state = if (sym >= 0) trans[state * width + sym] else 0
            val priority = direct[state]
            if (priority < best) {
                best = priority
                if (best == 0) return values[0]
            }
        }
        return if (best == Int.MAX_VALUE) null else values[best]
    }

    private fun findSpecialMatch(
        text: String,
        special: SpecialOutputs,
    ): String? {
        var state = 0
        var bestUnconditional = Int.MAX_VALUE
        var matchedGuardedMask = 0L
        var excludedMask = 0L
        val len = text.length
        val symMap = table.charToSymbol
        val trans = table.transitions
        val width = table.alphabetSize
        val direct = stateDirectPriority
        val outStart = special.outputStart
        val outEnd = special.outputEnd
        val outKind = special.outKind
        val outRef = special.outPriorityOrGroup
        val outLen = special.outPatternLength
        val canEarlyExitOnZero = !special.firstRuleGuarded

        for (i in 0 until len) {
            val code = text[i].code
            val sym = if (code < ASCII_LIMIT) symMap[code] else -1
            state = if (sym >= 0) trans[state * width + sym] else 0
            val directPriority = direct[state]
            if (directPriority < bestUnconditional) {
                bestUnconditional = directPriority
            }
            val start = outStart[state]
            val end = outEnd[state]
            for (k in start until end) {
                val kind = outKind[k]
                val ref = outRef[k]
                when {
                    kind == KIND_WORD_BOUNDARY && ref < bestUnconditional && isWordBoundaryMatch(text, i, outLen[k]) ->
                        bestUnconditional = ref
                    kind == KIND_GUARDED ->
                        matchedGuardedMask = matchedGuardedMask or (1L shl ref)
                    kind == KIND_EXCLUSION ->
                        excludedMask = excludedMask or (1L shl ref)
                }
            }
            if (bestUnconditional == 0 && canEarlyExitOnZero) return values[0]
        }
        val best = resolveBestPriority(bestUnconditional, matchedGuardedMask and excludedMask.inv(), special.groupPriorities)
        return if (best == Int.MAX_VALUE) null else values[best]
    }

    private fun resolveBestPriority(
        bestUnconditional: Int,
        validGuardedMask: Long,
        groupPriorities: IntArray,
    ): Int {
        var best = bestUnconditional
        var remaining = validGuardedMask
        while (remaining != 0L) {
            val group = remaining.countTrailingZeroBits()
            val priority = groupPriorities[group]
            if (priority < best) best = priority
            remaining = remaining and (remaining - 1L)
        }
        return best
    }

    private fun isWordBoundaryMatch(
        text: String,
        endIdx: Int,
        patternLen: Int,
    ): Boolean {
        val startIdx = endIdx - patternLen + 1
        val beforeOk = startIdx == 0 || !isAsciiWordChar(text[startIdx - 1])
        val afterIdx = endIdx + 1
        val afterOk = afterIdx == text.length || !isAsciiWordChar(text[afterIdx])
        return beforeOk && afterOk
    }

    private class TransitionTable(
        val charToSymbol: IntArray,
        val alphabetSize: Int,
        val transitions: IntArray,
    )

    private class SpecialOutputs(
        val outputStart: IntArray,
        val outputEnd: IntArray,
        val outKind: ByteArray,
        val outPriorityOrGroup: IntArray,
        val outPatternLength: IntArray,
        val groupPriorities: IntArray,
    ) {
        val firstRuleGuarded: Boolean = groupPriorities.any { it == 0 }
    }

    private data class PatternRegistration(
        val pattern: String,
        val kind: Byte,
        val priorityOrGroup: Int,
    )

    private data class OutputEntry(
        val kind: Byte,
        val priorityOrGroup: Int,
        val patternLength: Int,
    )

    internal class Builder {
        private val values = ArrayList<String>()
        private val registrations = ArrayList<PatternRegistration>()
        private val groupPriorities = ArrayList<Int>()

        fun addValue(value: String): Int {
            val priority = values.size
            values.add(value)
            return priority
        }

        fun addPatterns(
            value: String,
            vararg patterns: String,
        ): Int {
            val priority = addValue(value)
            for (pattern in patterns) {
                addPattern(priority, pattern)
            }
            return priority
        }

        fun addPattern(
            priority: Int,
            pattern: String,
            requireWordBoundary: Boolean = false,
        ) {
            require(pattern.isNotEmpty()) { "Pattern must not be empty" }
            val kind = if (requireWordBoundary) KIND_WORD_BOUNDARY else KIND_UNCONDITIONAL
            registrations.add(PatternRegistration(pattern, kind, priority))
        }

        fun addGuardedPattern(
            value: String,
            pattern: String,
            vararg exclusionPatterns: String,
        ): Int {
            val priority = addValue(value)
            addGuardedPattern(priority, pattern, *exclusionPatterns)
            return priority
        }

        fun addGuardedPattern(
            priority: Int,
            pattern: String,
            vararg exclusionPatterns: String,
        ) {
            require(pattern.isNotEmpty()) { "Pattern must not be empty" }
            require(exclusionPatterns.isNotEmpty()) { "Guarded pattern requires at least one exclusion" }
            require(groupPriorities.size < Long.SIZE_BITS) { "At most 64 exclusion groups are supported" }
            val group = groupPriorities.size
            groupPriorities.add(priority)
            registrations.add(PatternRegistration(pattern, KIND_GUARDED, group))
            for (exclusion in exclusionPatterns) {
                require(exclusion.isNotEmpty()) { "Exclusion pattern must not be empty" }
                registrations.add(PatternRegistration(exclusion, KIND_EXCLUSION, group))
            }
        }

        fun build(enableBitmask: Boolean = false): AsciiAhoCorasickMatcher {
            val charToSymbol = IntArray(ASCII_LIMIT) { -1 }
            val alphabetSize = collectAlphabet(charToSymbol)
            if (alphabetSize == 0) {
                return AsciiAhoCorasickMatcher(
                    table = TransitionTable(charToSymbol, 0, IntArray(0)),
                    stateDirectPriority = IntArray(0),
                    stateDirectMask = if (enableBitmask) LongArray(0) else null,
                    values = values.toTypedArray(),
                    specialOutputs = null,
                )
            }
            val trieTransitions = ArrayList<IntArray>()
            val stateOutputs = ArrayList<ArrayList<OutputEntry>>()
            buildTrie(charToSymbol, alphabetSize, trieTransitions, stateOutputs)
            completeDfa(alphabetSize, trieTransitions, stateOutputs)
            return compileMatcher(charToSymbol, alphabetSize, trieTransitions, stateOutputs, enableBitmask)
        }

        private fun collectAlphabet(charToSymbol: IntArray): Int {
            var nextSymbol = 0
            for (reg in registrations) {
                for (ch in reg.pattern) {
                    val code = ch.code
                    require(code in 0 until ASCII_LIMIT) { "Non-ASCII pattern character: $ch" }
                    if (charToSymbol[code] < 0) {
                        charToSymbol[code] = nextSymbol++
                    }
                }
            }
            return nextSymbol
        }

        private fun buildTrie(
            charToSymbol: IntArray,
            alphabetSize: Int,
            trieTransitions: ArrayList<IntArray>,
            stateOutputs: ArrayList<ArrayList<OutputEntry>>,
        ) {
            trieTransitions.add(IntArray(alphabetSize) { -1 })
            stateOutputs.add(ArrayList())
            for (reg in registrations) {
                var state = 0
                for (ch in reg.pattern) {
                    val sym = charToSymbol[ch.code]
                    var next = trieTransitions[state][sym]
                    if (next < 0) {
                        next = trieTransitions.size
                        trieTransitions[state][sym] = next
                        trieTransitions.add(IntArray(alphabetSize) { -1 })
                        stateOutputs.add(ArrayList())
                    }
                    state = next
                }
                stateOutputs[state].add(OutputEntry(reg.kind, reg.priorityOrGroup, reg.pattern.length))
            }
        }

        private fun completeDfa(
            alphabetSize: Int,
            trieTransitions: ArrayList<IntArray>,
            stateOutputs: ArrayList<ArrayList<OutputEntry>>,
        ) {
            val stateCount = trieTransitions.size
            val fail = IntArray(stateCount)
            val queue = IntArray(stateCount)
            var head = 0
            var tail = 0
            val rootRow = trieTransitions[0]
            for (sym in 0 until alphabetSize) {
                val child = rootRow[sym]
                if (child >= 0) {
                    fail[child] = 0
                    queue[tail++] = child
                } else {
                    rootRow[sym] = 0
                }
            }
            while (head < tail) {
                val state = queue[head++]
                val failState = fail[state]
                stateOutputs[state].addAll(stateOutputs[failState])
                val row = trieTransitions[state]
                val failRow = trieTransitions[failState]
                for (sym in 0 until alphabetSize) {
                    val child = row[sym]
                    if (child >= 0) {
                        fail[child] = failRow[sym]
                        queue[tail++] = child
                    } else {
                        row[sym] = failRow[sym]
                    }
                }
            }
        }

        private fun compileMatcher(
            charToSymbol: IntArray,
            alphabetSize: Int,
            trieTransitions: ArrayList<IntArray>,
            stateOutputs: ArrayList<ArrayList<OutputEntry>>,
            enableBitmask: Boolean,
        ): AsciiAhoCorasickMatcher {
            val stateCount = trieTransitions.size
            val transitions = IntArray(stateCount * alphabetSize)
            val stateDirectPriority = IntArray(stateCount) { Int.MAX_VALUE }
            val stateDirectMask = if (enableBitmask) LongArray(stateCount) else null
            val outputStart = IntArray(stateCount)
            val outputEnd = IntArray(stateCount)
            val flatSpecial = ArrayList<OutputEntry>()

            for (state in 0 until stateCount) {
                trieTransitions[state].copyInto(transitions, destinationOffset = state * alphabetSize)
                outputStart[state] = flatSpecial.size
                populateStateOutputs(state, stateOutputs[state], stateDirectPriority, stateDirectMask, flatSpecial)
                outputEnd[state] = flatSpecial.size
            }

            val specialOutputs =
                if (flatSpecial.isEmpty()) {
                    null
                } else {
                    SpecialOutputs(
                        outputStart = outputStart,
                        outputEnd = outputEnd,
                        outKind = ByteArray(flatSpecial.size) { flatSpecial[it].kind },
                        outPriorityOrGroup = IntArray(flatSpecial.size) { flatSpecial[it].priorityOrGroup },
                        outPatternLength = IntArray(flatSpecial.size) { flatSpecial[it].patternLength },
                        groupPriorities = IntArray(groupPriorities.size) { groupPriorities[it] },
                    )
                }

            return AsciiAhoCorasickMatcher(
                table = TransitionTable(charToSymbol, alphabetSize, transitions),
                stateDirectPriority = stateDirectPriority,
                stateDirectMask = stateDirectMask,
                values = values.toTypedArray(),
                specialOutputs = specialOutputs,
            )
        }
    }

    companion object {
        private const val ASCII_LIMIT = 128
        private const val KIND_UNCONDITIONAL: Byte = 0
        private const val KIND_WORD_BOUNDARY: Byte = 1
        private const val KIND_GUARDED: Byte = 2
        private const val KIND_EXCLUSION: Byte = 3

        fun fromTokenPairs(vararg entries: Pair<String, String>): AsciiAhoCorasickMatcher =
            Builder()
                .apply {
                    for ((token, value) in entries) {
                        addPatterns(value, token)
                    }
                }.build()

        private fun isAsciiWordChar(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_'

        private fun validatedBitMask(bitIndex: Int): Long {
            require(bitIndex in 0 until Long.SIZE_BITS) { "Bitmask index out of range: $bitIndex" }
            return 1L shl bitIndex
        }

        private fun populateStateOutputs(
            state: Int,
            entries: List<OutputEntry>,
            stateDirectPriority: IntArray,
            stateDirectMask: LongArray?,
            flatSpecial: ArrayList<OutputEntry>,
        ) {
            val seenSpecial = LinkedHashSet<OutputEntry>()
            for (entry in entries) {
                if (entry.kind == KIND_UNCONDITIONAL) {
                    stateDirectPriority[state] = minOf(stateDirectPriority[state], entry.priorityOrGroup)
                    if (stateDirectMask != null) {
                        stateDirectMask[state] = stateDirectMask[state] or validatedBitMask(entry.priorityOrGroup)
                    }
                } else if (seenSpecial.add(entry)) {
                    if (stateDirectMask != null && entry.kind == KIND_WORD_BOUNDARY) {
                        validatedBitMask(entry.priorityOrGroup)
                    }
                    flatSpecial.add(entry)
                }
            }
        }

        private fun applyWordBoundaryOutputs(
            text: String,
            endIdx: Int,
            state: Int,
            special: SpecialOutputs,
            initialMask: Long,
        ): Long {
            var mask = initialMask
            val start = special.outputStart[state]
            val end = special.outputEnd[state]
            val outKind = special.outKind
            val outRef = special.outPriorityOrGroup
            val outLen = special.outPatternLength
            for (k in start until end) {
                if (outKind[k] != KIND_WORD_BOUNDARY) continue
                val bit = 1L shl outRef[k]
                if ((mask and bit) == 0L && isWordBoundaryAt(text, endIdx, outLen[k])) {
                    mask = mask or bit
                }
            }
            return mask
        }

        private fun isWordBoundaryAt(
            text: String,
            endIdx: Int,
            patternLen: Int,
        ): Boolean {
            val startIdx = endIdx - patternLen + 1
            val beforeOk = startIdx == 0 || !isAsciiWordChar(text[startIdx - 1])
            val afterIdx = endIdx + 1
            val afterOk = afterIdx == text.length || !isAsciiWordChar(text[afterIdx])
            return beforeOk && afterOk
        }
    }
}
