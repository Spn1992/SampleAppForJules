package com.mysmsapp.privatesms.core.model

enum class DistributionFlavor(
    val supportsBackupNetwork: Boolean,
) {
    STANDARD(supportsBackupNetwork = true),
    OFFLINE(supportsBackupNetwork = false),
}

enum class MessageCategory {
    PERSONAL,
    TRANSACTIONS,
    PROMOTIONS,
    SPAM,
    GENERAL,
}

enum class TraiHeaderSuffix(
    val code: Char?,
    val defaultCategory: MessageCategory,
) {
    PROMOTIONAL('P', MessageCategory.PROMOTIONS),
    SERVICE('S', MessageCategory.TRANSACTIONS),
    TRANSACTIONAL('T', MessageCategory.TRANSACTIONS),
    GOVERNMENT('G', MessageCategory.TRANSACTIONS),
    UNCLASSIFIED(null, MessageCategory.GENERAL),
    ;

    companion object {
        fun fromSuffix(code: Char?): TraiHeaderSuffix =
            if (code == null) {
                UNCLASSIFIED
            } else {
                entries.firstOrNull { it.code != null && it.code.equals(code, ignoreCase = true) }
                    ?: UNCLASSIFIED
            }
    }
}

sealed interface AppError {
    val userMessageKey: String

    data class StorageError(
        override val userMessageKey: String,
        val causeType: String,
    ) : AppError

    data class SecurityError(
        override val userMessageKey: String,
        val recoverable: Boolean,
    ) : AppError

    data class ValidationError(
        override val userMessageKey: String,
    ) : AppError
}
