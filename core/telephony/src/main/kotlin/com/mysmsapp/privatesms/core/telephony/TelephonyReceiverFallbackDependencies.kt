package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.KeystoreFinancePinStore
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway

internal object FailClosedVaultPinStore : VaultPinStore {
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

    override fun read(): VaultPinRecord = VaultPinRecord(appLockEnabled = true)

    override fun write(record: VaultPinRecord) = Unit

    override fun clear() = Unit
}

internal object FailClosedFinancePinStore : FinancePinStore {
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

    override fun read(): FinancePinRecord = FinancePinRecord(financeLockEnabled = true)

    override fun write(record: FinancePinRecord) = Unit

    override fun clear() = Unit
}

internal data class TelephonyReceiverFallbackBundle(
    val onboardingStateStore: DataStoreOnboardingStateStore,
    val smsRoleController: AndroidSmsRoleController,
    val accessGuard: TelephonyAccessGuard,
    val backgroundInboxSorter: BackgroundInboxSorter,
    val vaultAuthSessionManager: VaultAuthSessionManager,
    val notificationDispatcher: AndroidSmsNotificationDispatcher,
    val smsTransportGateway: AndroidSmsTransportGateway,
    val activeSimProvider: ActiveSimProvider,
)

internal object TelephonyReceiverFallbackFactory {
    fun createVaultAuthSessionManager(
        context: Context,
        pinStoreFactory: (Context) -> VaultPinStore = { KeystoreVaultPinStore(it) },
    ): VaultAuthSessionManager {
        val appContext = context.applicationContext ?: context
        return runCatching {
            VaultAuthSessionManager(pinStoreFactory(appContext))
        }.getOrElse {
            VaultAuthSessionManager(FailClosedVaultPinStore)
        }
    }

    fun createFinanceAuthSessionManager(
        context: Context,
        pinStoreFactory: (Context) -> FinancePinStore = { KeystoreFinancePinStore(it) },
    ): FinanceAuthSessionManager {
        val appContext = context.applicationContext ?: context
        return runCatching {
            FinanceAuthSessionManager(pinStoreFactory(appContext))
        }.getOrElse {
            FinanceAuthSessionManager(FailClosedFinancePinStore)
        }
    }

    fun create(
        context: Context,
        pinStoreFactory: (Context) -> VaultPinStore = { KeystoreVaultPinStore(it) },
    ): TelephonyReceiverFallbackBundle {
        val appContext = context.applicationContext ?: context
        val authSessionManager = createVaultAuthSessionManager(appContext, pinStoreFactory)
        val onboardingStore = DataStoreOnboardingStateStore(appContext)
        val roleController = AndroidSmsRoleController(appContext)
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val counter = ContentResolverTelephonyInboxCounter(appContext, guard)
        val activeSimProvider = AndroidActiveSimProvider(appContext)
        val threadLoader =
            ContentResolverTelephonyInboxThreadLoader(
                context = appContext,
                accessGuard = guard,
                activeSimProvider = activeSimProvider,
            )
        val sorter: BackgroundInboxSorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = counter,
                threadLoader = threadLoader,
            )
        val notifications =
            AndroidSmsNotificationDispatcher(
                context = appContext,
                vaultAuthSessionManager = authSessionManager,
            )
        val transport = AndroidSmsTransportGateway(appContext)
        return TelephonyReceiverFallbackBundle(
            onboardingStateStore = onboardingStore,
            smsRoleController = roleController,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            vaultAuthSessionManager = authSessionManager,
            notificationDispatcher = notifications,
            smsTransportGateway = transport,
            activeSimProvider = activeSimProvider,
        )
    }
}
