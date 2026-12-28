package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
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
            val deletedStagedFiles =
                runCatching { mmsPduStagingStore.get().clearAllStagedAndExportedFiles() }.getOrDefault(0)
            val deletedScheduledAttachmentFiles = wipeScheduledMmsAttachments(context)
            val deletedDraftAttachmentFiles = wipeDraftMmsAttachments(context)
            val deletedFiles = deletedStagedFiles + deletedScheduledAttachmentFiles + deletedDraftAttachmentFiles
            val canceledTriggers =
                runCatching { directBootScheduleCoordinator.get().clearAllScheduledTriggersAndAlarms() }.getOrDefault(0)
            return TelephonyDataErasureReport(
                clearedPreferenceStores = clearedPrefs,
                deletedStagedAndExportedFiles = deletedFiles,
                canceledDirectBootTriggers = canceledTriggers,
            )
        }

        companion object {
            private val TELEPHONY_PREFS_NAMES =
                listOf(
                    SharedPreferencesReconcilerWatermarkStore.PREFS_NAME,
                    SharedPreferencesTelephonySyncWatermarkStore.PREFS_NAME,
                    SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME,
                    SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
                    SharedPreferencesMmsTransferJournal.PREFS_NAME,
                )

            fun wipePersistedTelephonyState(context: Context): TelephonyDataErasureReport {
                val appContext = context.applicationContext ?: context
                val clearedPrefs = wipeTelephonySharedPreferences(appContext)
                val deletedStagedFiles =
                    runCatching {
                        MmsPduStagingStore(appContext).clearAllStagedAndExportedFiles()
                    }.getOrDefault(0)
                val deletedScheduledAttachmentFiles = wipeScheduledMmsAttachments(appContext)
                val deletedDraftAttachmentFiles = wipeDraftMmsAttachments(appContext)
                val deletedFiles = deletedStagedFiles + deletedScheduledAttachmentFiles + deletedDraftAttachmentFiles
                return TelephonyDataErasureReport(
                    clearedPreferenceStores = clearedPrefs,
                    deletedStagedAndExportedFiles = deletedFiles,
                    canceledDirectBootTriggers = 0,
                )
            }

            private fun wipeScheduledMmsAttachments(context: Context): Int =
                wipeAttachmentsSubdirectory(
                    context = context,
                    subdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME,
                )

            private fun wipeDraftMmsAttachments(context: Context): Int =
                wipeAttachmentsSubdirectory(
                    context = context,
                    subdirectory = DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME,
                )

            private fun wipeAttachmentsSubdirectory(
                context: Context,
                subdirectory: String,
            ): Int =
                runCatching {
                    val dir = File(context.filesDir, subdirectory)
                    if (!dir.exists() || !dir.isDirectory) return@runCatching 0
                    deleteDirectoryChildrenCountingFiles(dir)
                }.getOrDefault(0)

            private fun deleteDirectoryChildrenCountingFiles(dir: File): Int {
                val children = dir.listFiles() ?: return 0
                var deletedFiles = 0
                for (child in children) {
                    if (child.isDirectory) {
                        deletedFiles += deleteDirectoryChildrenCountingFiles(child)
                        child.delete()
                    } else if (child.delete()) {
                        deletedFiles += 1
                    }
                }
                return deletedFiles
            }

            private fun wipeTelephonySharedPreferences(context: Context): Int {
                var clearedCount = 0
                for (prefsName in TELEPHONY_PREFS_NAMES) {
                    val succeeded =
                        runCatching {
                            context
                                .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                                .edit()
                                .clear()
                                .commit()
                        }.getOrDefault(false)
                    if (succeeded) {
                        clearedCount += 1
                    }
                }
                return clearedCount
            }
        }
    }
