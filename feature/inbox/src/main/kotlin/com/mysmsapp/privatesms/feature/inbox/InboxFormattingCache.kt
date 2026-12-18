package com.mysmsapp.privatesms.feature.inbox

import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object InboxFormattingCache {
    private const val MAX_FORMATTER_CACHE_SIZE = 32
    private val formatterCache = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()

    val WHITESPACE_REGEX: Regex = Regex("\\s+")

    fun dateTimeFormatter(
        pattern: String,
        locale: Locale = Locale.getDefault(),
    ): DateTimeFormatter {
        val key = pattern to locale
        formatterCache[key]?.let { return it }
        if (formatterCache.size >= MAX_FORMATTER_CACHE_SIZE) {
            formatterCache.clear()
        }
        val created = DateTimeFormatter.ofPattern(pattern, locale)
        return formatterCache.putIfAbsent(key, created) ?: created
    }
}
