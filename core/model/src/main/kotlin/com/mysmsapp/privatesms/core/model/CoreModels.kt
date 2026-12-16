@file:Suppress("ktlint:standard:filename")

package com.mysmsapp.privatesms.core.model

enum class DistributionFlavor(
    val supportsBackupNetwork: Boolean,
) {
    STANDARD(supportsBackupNetwork = true),
    OFFLINE(supportsBackupNetwork = false),
}
