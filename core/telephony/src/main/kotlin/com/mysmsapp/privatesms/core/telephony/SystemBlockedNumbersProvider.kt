package com.mysmsapp.privatesms.core.telephony

import android.content.ContentValues
import android.content.Context
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class SystemBlockedNumberEntry(
    val originalNumber: String,
    val e164Number: String? = null,
)

enum class SystemBlocklistUnavailableReason {
    SMS_ROLE_NOT_HELD,
    USER_CANNOT_BLOCK,
    SECURITY_EXCEPTION,
    PROVIDER_ERROR,
}

sealed interface SystemBlocklistReadResult {
    data class Success(
        val entries: List<SystemBlockedNumberEntry>,
    ) : SystemBlocklistReadResult

    data class Unavailable(
        val reason: SystemBlocklistUnavailableReason,
    ) : SystemBlocklistReadResult
}

sealed interface SystemBlocklistWriteResult {
    data object Applied : SystemBlocklistWriteResult

    data class Unavailable(
        val reason: SystemBlocklistUnavailableReason,
    ) : SystemBlocklistWriteResult
}

/**
 * Role-gated abstraction over Android's [BlockedNumberContract] system blocklist.
 *
 * Strictly offline and requires no additional manifest or runtime permissions because
 * Android grants default SMS apps (`ROLE_SMS`) read/write access directly on API 26+.
 */
interface SystemBlockedNumbersProvider {
    fun isAvailable(): Boolean

    fun unavailableReason(): SystemBlocklistUnavailableReason?

    suspend fun queryBlockedNumbers(): SystemBlocklistReadResult

    suspend fun blockNumber(number: String): SystemBlocklistWriteResult

    suspend fun unblockNumber(number: String): SystemBlocklistWriteResult
}

object UnavailableSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
    override fun isAvailable(): Boolean = false

    override fun unavailableReason(): SystemBlocklistUnavailableReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD

    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
        SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)

    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult =
        SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)

    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult =
        SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)
}

@Singleton
@Suppress("LongParameterList")
class AndroidSystemBlockedNumbersProvider internal constructor(
    private val context: Context,
    private val smsRoleController: SmsRoleController,
    private val canCurrentUserBlock: (Context) -> Boolean,
    private val queryEntries: (Context) -> List<SystemBlockedNumberEntry>,
    private val insertBlockedNumber: (Context, String) -> Unit,
    private val deleteBlockedNumber: (Context, String) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SystemBlockedNumbersProvider {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        smsRoleController: SmsRoleController,
    ) : this(
        context = context,
        smsRoleController = smsRoleController,
        canCurrentUserBlock = { ctx -> BlockedNumberContract.canCurrentUserBlockNumbers(ctx) },
        queryEntries = ::querySystemBlockedNumberEntries,
        insertBlockedNumber = ::insertSystemBlockedNumber,
        deleteBlockedNumber = ::deleteSystemBlockedNumber,
        ioDispatcher = Dispatchers.IO,
    )

    override fun isAvailable(): Boolean = unavailableReason() == null

    override fun unavailableReason(): SystemBlocklistUnavailableReason? {
        if (!smsRoleController.isSmsRoleHeld()) {
            return SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD
        }
        return try {
            if (canCurrentUserBlock(context)) {
                null
            } else {
                SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            SystemBlocklistUnavailableReason.SECURITY_EXCEPTION
        } catch (_: IllegalArgumentException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        } catch (_: IllegalStateException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        } catch (_: UnsupportedOperationException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        }
    }

    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
        withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistReadResult.Unavailable(unavailable)
            } else {
                try {
                    SystemBlocklistReadResult.Success(queryEntries(context))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
                } catch (_: IllegalArgumentException) {
                    SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: IllegalStateException) {
                    SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: UnsupportedOperationException) {
                    SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                }
            }
        }

    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
        val cleaned = number.trim()
        if (cleaned.isEmpty()) return SystemBlocklistWriteResult.Applied
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistWriteResult.Unavailable(unavailable)
            } else {
                try {
                    insertBlockedNumber(context, cleaned)
                    SystemBlocklistWriteResult.Applied
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
                } catch (_: IllegalArgumentException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: IllegalStateException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: UnsupportedOperationException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                }
            }
        }
    }

    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
        val cleaned = number.trim()
        if (cleaned.isEmpty()) return SystemBlocklistWriteResult.Applied
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistWriteResult.Unavailable(unavailable)
            } else {
                try {
                    deleteBlockedNumber(context, cleaned)
                    SystemBlocklistWriteResult.Applied
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
                } catch (_: IllegalArgumentException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: IllegalStateException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                } catch (_: UnsupportedOperationException) {
                    SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                }
            }
        }
    }
}

private fun querySystemBlockedNumberEntries(context: Context): List<SystemBlockedNumberEntry> {
    val projection =
        arrayOf(
            BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
            BlockedNumbers.COLUMN_E164_NUMBER,
        )
    val results = mutableListOf<SystemBlockedNumberEntry>()
    context.contentResolver
        .query(
            BlockedNumbers.CONTENT_URI,
            projection,
            null,
            null,
            null,
        )?.use { cursor ->
            val originalIdx = cursor.getColumnIndex(BlockedNumbers.COLUMN_ORIGINAL_NUMBER)
            val e164Idx = cursor.getColumnIndex(BlockedNumbers.COLUMN_E164_NUMBER)
            while (cursor.moveToNext()) {
                val original = if (originalIdx >= 0) cursor.getString(originalIdx)?.trim().orEmpty() else ""
                val e164 = if (e164Idx >= 0) cursor.getString(e164Idx)?.trim()?.takeIf { it.isNotEmpty() } else null
                if (original.isNotEmpty() || e164 != null) {
                    results.add(
                        SystemBlockedNumberEntry(
                            originalNumber = original.ifEmpty { e164.orEmpty() },
                            e164Number = e164,
                        ),
                    )
                }
            }
        }
    return results
}

private fun insertSystemBlockedNumber(
    context: Context,
    number: String,
) {
    if (BlockedNumberContract.isBlocked(context, number)) return
    val values =
        ContentValues().apply {
            put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number)
        }
    context.contentResolver.insert(BlockedNumbers.CONTENT_URI, values)
}

private fun deleteSystemBlockedNumber(
    context: Context,
    number: String,
) {
    BlockedNumberContract.unblock(context, number)
}
