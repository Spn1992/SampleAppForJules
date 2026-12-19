package com.mysmsapp.privatesms

import android.content.Context
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

const val DEFAULT_OTP_EXPIRY_MINUTES: Int = 10
val SUPPORTED_OTP_EXPIRY_MINUTES: List<Int> = listOf(5, 10, 15, 30)

internal fun normalizeOtpExpiryMinutes(minutes: Int): Int =
    SUPPORTED_OTP_EXPIRY_MINUTES.minByOrNull { option -> kotlin.math.abs(option - minutes) }
        ?: DEFAULT_OTP_EXPIRY_MINUTES

/**
 * App-local persisted OTP expiry preference read by [MainActivity] and [RecentOtpsSection]
 * without touching SQLCipher or `:feature:settings`.
 */
interface OtpExpiryPreferencesStore {
    val expiryMinutes: StateFlow<Int>

    fun currentExpiryMinutes(): Int = expiryMinutes.value

    fun currentExpiryMillis(): Long = currentExpiryMinutes().toLong() * 60_000L

    fun setExpiryMinutes(minutes: Int)

    fun clearAll() = Unit
}

@Singleton
class SharedPreferencesOtpExpiryPreferencesStore(
    context: Context,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OtpExpiryPreferencesStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        ioDispatcher = Dispatchers.IO,
    )

    private val appContext: Context = context.applicationContext ?: context
    private val stateLock = Any()
    private var hydrated: Boolean = false
    private var writtenBeforeHydration: Boolean = false

    private val storeScope =
        CoroutineScope(
            SupervisorJob() + ioDispatcher + CoroutineExceptionHandler { _, _ -> },
        )

    private val expiryMinutesState = MutableStateFlow(DEFAULT_OTP_EXPIRY_MINUTES)

    override val expiryMinutes: StateFlow<Int> = expiryMinutesState.asStateFlow()

    private val erasureListener: () -> Unit = { clearAll() }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        storeScope.launch {
            val persisted =
                runCatching {
                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    normalizeOtpExpiryMinutes(
                        prefs.getInt(KEY_OTP_EXPIRY_MINUTES, DEFAULT_OTP_EXPIRY_MINUTES),
                    )
                }.getOrNull()
            synchronized(stateLock) {
                hydrated = true
                if (persisted != null && !writtenBeforeHydration) {
                    expiryMinutesState.value = persisted
                }
            }
        }
    }

    override fun setExpiryMinutes(minutes: Int) {
        val normalized = normalizeOtpExpiryMinutes(minutes)
        synchronized(stateLock) {
            if (!hydrated) {
                writtenBeforeHydration = true
            }
            expiryMinutesState.value = normalized
        }
        storeScope.launch {
            val latest = synchronized(stateLock) { expiryMinutesState.value }
            runCatching {
                appContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_OTP_EXPIRY_MINUTES, latest)
                    .apply()
            }
        }
    }

    override fun clearAll() {
        synchronized(stateLock) {
            if (!hydrated) {
                writtenBeforeHydration = true
            }
            expiryMinutesState.value = DEFAULT_OTP_EXPIRY_MINUTES
        }
        runCatching {
            appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    companion object {
        internal const val PREFS_NAME = "privatesms_otp_expiry_prefs"
        internal const val KEY_OTP_EXPIRY_MINUTES = "recent_otp_expiry_minutes"
    }
}

class InMemoryOtpExpiryPreferencesStore(
    initialExpiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
) : OtpExpiryPreferencesStore {
    private val expiryMinutesState = MutableStateFlow(normalizeOtpExpiryMinutes(initialExpiryMinutes))

    override val expiryMinutes: StateFlow<Int> = expiryMinutesState.asStateFlow()

    override fun setExpiryMinutes(minutes: Int) {
        expiryMinutesState.value = normalizeOtpExpiryMinutes(minutes)
    }

    override fun clearAll() {
        expiryMinutesState.value = DEFAULT_OTP_EXPIRY_MINUTES
    }
}
