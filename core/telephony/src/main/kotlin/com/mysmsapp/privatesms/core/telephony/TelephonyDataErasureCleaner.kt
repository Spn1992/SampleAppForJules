package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class TelephonyDataErasureReport(
    val clearedPreferenceStores: Int,
    val deletedStagedAndExportedFiles: Int,
    val canceledDirectBootTriggers: Int,
)

/**
 * Cleans up all telephony-owned persisted state, caches, staged MMS files, and armed Direct Boot
 * triggers during full app data erasure.
 */
@Singleton
class TelephonyDataErasureCleaner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val syncWatermarkStore: Lazy<TelephonySyncWatermarkStore>,
        private val mmsTransferJournal: Lazy<MmsTransferJournal>,
        private val mmsPduStagingStore: Lazy<MmsPduStagingStore>,
        private val directBootScheduleCoordinator: Lazy<DirectBootScheduleCoordinator>,
        private val contactsResolver: Lazy<ContactsResolver>,
    ) {
        fun eraseAllTelephonyState(): TelephonyDataErasureReport {
            runCatching { syncWatermarkStore.get().reset() }
            runCatching { mmsTransferJournal.get().clearAll() }
            runCatching { contactsResolver.get().clearCache() }
            val clearedPrefs = wipeTelephonySharedPreferences(context)
            val deletedFiles = runCatching { mmsPduStagingStore.get().clearAllStagedAndExportedFiles() }.getOrDefault(0)
            val canceledTriggers =
                runCatching { directBootScheduleCoordinator.get().clearAllScheduledTriggersAndAlarms() }.getOrDefault(0)
            return TelephonyDataErasureReport(
                clearedPreferenceStores = clearedPrefs,
                deletedStagedAndExportedFiles = deletedFiles,
                canceledDirectBootTriggers = canceledTriggers,
            )
        }

        companion object {
            // Each entry represents a logical telephony preference store; OutboundSmsTrackerStore
            // persists both active trackers (PREFS_NAME) and failure details (FAILURE_PREFS_NAME).
            private val TELEPHONY_PREFS_STORES: List<List<String>> =
                listOf(
                    listOf(SharedPreferencesReconcilerWatermarkStore.PREFS_NAME),
                    listOf(SharedPreferencesTelephonySyncWatermarkStore.PREFS_NAME),
                    listOf(
                        SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME,
                        SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
                    ),
                    listOf(SharedPreferencesMmsTransferJournal.PREFS_NAME),
                )

            fun wipePersistedTelephonyState(context: Context): TelephonyDataErasureReport {
                val appContext = context.applicationContext ?: context
                val clearedPrefs = wipeTelephonySharedPreferences(appContext)
                val deletedFiles =
                    runCatching {
                        MmsPduStagingStore(appContext).clearAllStagedAndExportedFiles()
                    }.getOrDefault(0)
                return TelephonyDataErasureReport(
                    clearedPreferenceStores = clearedPrefs,
                    deletedStagedAndExportedFiles = deletedFiles,
                    canceledDirectBootTriggers = 0,
                )
            }

            private fun wipeTelephonySharedPreferences(context: Context): Int {
                var clearedCount = 0
                for (storePrefsNames in TELEPHONY_PREFS_STORES) {
                    var allSucceeded = true
                    for (prefsName in storePrefsNames) {
                        val succeeded =
                            runCatching {
                                context
                                    .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                                    .edit()
                                    .clear()
                                    .commit()
                            }.getOrDefault(false)
                        if (prefsName == SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME) {
                            runCatching { context.deleteSharedPreferences(prefsName) }
                        }
                        if (!succeeded) {
                            allSucceeded = false
                        }
                    }
                    if (allSucceeded) {
                        clearedCount += 1
                    }
                }
                return clearedCount
            }
        }
    }
