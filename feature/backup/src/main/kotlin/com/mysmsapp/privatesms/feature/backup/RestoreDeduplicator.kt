package com.mysmsapp.privatesms.feature.backup

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of planning a non-destructive restore merge (`SPEC.md` Section 4.11:
 * merge without duplicates and never overwrite existing messages without explicit confirmation).
 */
data class RestoreMergePlan<out T>(
    val toInsert: List<T>,
    val skippedDuplicates: List<T>,
)

/**
 * Deduplicates incoming SMS and MMS backup entries against existing device [RestoreFingerprint]s
 * as well as intra-archive duplicates.
 */
@Singleton
class RestoreDeduplicator @Inject constructor(
    private val fingerprinter: RestoreFingerprinter,
) {
    constructor() : this(RestoreFingerprinter())

    fun <T> planMerge(
        existingFingerprints: Set<RestoreFingerprint>,
        incomingItems: Iterable<T>,
        fingerprintSelector: (RestoreFingerprinter, T) -> RestoreFingerprint,
    ): RestoreMergePlan<T> {
        val seen = HashSet<RestoreFingerprint>(existingFingerprints.size + 16)
        seen.addAll(existingFingerprints)

        val toInsert = ArrayList<T>()
        val skippedDuplicates = ArrayList<T>()

        for (item in incomingItems) {
            val fingerprint = fingerprintSelector(fingerprinter, item)
            if (seen.add(fingerprint)) {
                toInsert.add(item)
            } else {
                skippedDuplicates.add(item)
            }
        }

        return RestoreMergePlan(
            toInsert = toInsert,
            skippedDuplicates = skippedDuplicates,
        )
    }
}
