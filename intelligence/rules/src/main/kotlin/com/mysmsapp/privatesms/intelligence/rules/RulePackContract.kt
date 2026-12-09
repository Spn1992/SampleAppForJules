package com.mysmsapp.privatesms.intelligence.rules

import android.content.Context

/**
 * Versioned rule pack descriptor loaded strictly from APK assets or bundled classpath resources.
 * Zero network fetches or cloud services are ever invoked.
 */
data class RulePackDescriptor(
    val packId: String,
    val version: String,
    val assetPath: String,
)

/**
 * Loads offline JSON rule packs from APK assets (`Context.assets`) with a classpath fallback
 * so both Android runtime and pure-JVM unit tests share identical deterministic rule bundles.
 */
object OfflineRulePackAssetReader {
    fun readText(assetPath: String, context: Context? = null): String {
        val assetStream = runCatching { context?.assets?.open(assetPath) }.getOrNull()
        val stream = assetStream
            ?: OfflineRulePackAssetReader::class.java.classLoader?.getResourceAsStream(assetPath)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(assetPath)
            ?: throw IllegalStateException("Unable to load bundled offline rule pack at '$assetPath'")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

interface RulePackContract {
    val descriptor: RulePackDescriptor
}
