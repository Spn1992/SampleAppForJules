package com.mysmsapp.privatesms.core.telephony

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.SqlCipherDatabaseFactory
import com.mysmsapp.privatesms.core.security.AndroidKeystoreMasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/**
 * Background `WorkManager` worker that purges expired `TRASH_OWNED` rows and Tink ciphertext
 * attachment files after 30 days without touching `TelephonyProvider` (Requirement 7).
 */
class TrashPurgeWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val overrideCoordinator = testCoordinatorOverride
        if (overrideCoordinator != null) {
            overrideCoordinator.purgeExpiredTrash()
            return Result.success()
        }

        val keyWrapper = AndroidKeystoreMasterKeyWrapper()
        val database = SqlCipherDatabaseFactory.createEncryptedDatabase(applicationContext, keyWrapper)
        return try {
            val crypto = TinkStreamingAttachmentCrypto(applicationContext.filesDir, keyWrapper)
            val providerGateway = NoOpReadOnlyProviderGuardGateway()
            val coordinator = VaultTrashStateMachine(
                dao = database.vaultTrashDao(),
                providerGateway = providerGateway,
                attachmentCrypto = crypto,
            )
            coordinator.purgeExpiredTrash()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            database.close()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_recycle_bin_30d_purge"

        /**
         * Allows WorkManager `TestListenableWorkerBuilder` tests to supply an instrumented
         * [VaultTrashStateMachine] with controlled clock and database.
         */
        @Volatile
        var testCoordinatorOverride: VaultTrashStateMachine? = null

        fun scheduleDailyPurge(context: Context) {
            val request = PeriodicWorkRequestBuilder<TrashPurgeWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}

/**
 * Guard gateway used exclusively by [TrashPurgeWorker] guaranteeing at the type/runtime level
 * that 30-day Recycle Bin purges NEVER read, insert, or delete rows in `TelephonyProvider`.
 */
internal class NoOpReadOnlyProviderGuardGateway : TelephonyProviderGateway {
    private fun forbidden(): Nothing =
        throw UnsupportedOperationException("TrashPurgeWorker must never touch TelephonyProvider.")

    override fun readSmsEnvelope(providerSmsId: Long) = forbidden()
    override fun readMmsRecord(providerPduId: Long) = forbidden()
    override fun openMmsPartInputStream(partId: Long) = forbidden()
    override fun listAllSmsEnvelopes() = forbidden()
    override fun listAllMmsRecords() = forbidden()
    override fun deleteSms(providerSmsId: Long) = forbidden()
    override fun deleteMms(providerPduId: Long) = forbidden()
    override fun insertSms(envelope: com.mysmsapp.privatesms.core.model.SmsEnvelope) = forbidden()
    override fun insertMms(
        envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
        writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, java.io.OutputStream) -> Unit,
    ) = forbidden()
    override fun canonicalUri(
        protocol: com.mysmsapp.privatesms.core.model.MessageProtocol,
        providerId: Long,
    ) = forbidden()
}

data class DefaultSmsRoleSnapshot(
    val isDefaultSmsApp: Boolean,
    val currentDefaultPackage: String?,
    val ourPackageName: String,
)

/**
 * Checks Android's `RoleManager.ROLE_SMS` / `Telephony.Sms.getDefaultSmsPackage` status and
 * builds system role-change intents for both onboarding and guided default-SMS offboarding.
 */
class DefaultSmsRoleController(
    private val context: Context,
) : SmsRoleStatusContract {
    private val _roleState = MutableStateFlow(queryRoleState())
    val roleState: StateFlow<DefaultSmsRoleSnapshot> = _roleState.asStateFlow()

    override fun currentRoleState(): DefaultSmsRoleState {
        return if (refreshRoleState().isDefaultSmsApp) {
            DefaultSmsRoleState.HELD
        } else {
            DefaultSmsRoleState.NOT_REQUESTED
        }
    }

    fun refreshRoleState(): DefaultSmsRoleSnapshot {
        return queryRoleState().also { _roleState.value = it }
    }

    private fun queryRoleState(): DefaultSmsRoleSnapshot {
        val pkg = context.packageName
        val defaultPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        val holdsRole = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleHeld(RoleManager.ROLE_SMS) ?: (defaultPkg == pkg)
        } else {
            defaultPkg == pkg
        }
        return DefaultSmsRoleSnapshot(
            isDefaultSmsApp = holdsRole,
            currentDefaultPackage = defaultPkg,
            ourPackageName = pkg,
        )
    }

    /**
     * Builds the system intent allowing the user to switch their default SMS app after
     * completing the guided hidden-message restoration step.
     */
    fun createSwitchDefaultSmsAppSettingsIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Builds the system `ROLE_SMS` / `ACTION_CHANGE_DEFAULT` intent to request becoming
     * the default SMS app (`SPEC.md` Section 4.1).
     */
    fun createBecomeDefaultSmsAppIntent(): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                return roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            }
        }
        return Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
            putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
        }
    }
}
