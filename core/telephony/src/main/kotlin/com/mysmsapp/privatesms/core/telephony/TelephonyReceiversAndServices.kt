package com.mysmsapp.privatesms.core.telephony

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.MmsMetadataSyncRepositoryFactory
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.KeystoreDatabaseKeyProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Provides lazy application-scoped MMS services for platform `BroadcastReceiver` entrypoints,
 * while allowing tests to inject deterministic instances.
 */
object MmsEngineLocator {
    @Volatile
    private var overrideContainer: MmsEngineContainer? = null

    @Volatile
    private var defaultContainer: MmsEngineContainer? = null

    fun setOverrideForTesting(container: MmsEngineContainer?) {
        overrideContainer = container
    }

    fun get(context: Context): MmsEngineContainer {
        overrideContainer?.let { return it }
        defaultContainer?.let { return it }
        return synchronized(this) {
            defaultContainer ?: createDefault(context.applicationContext).also {
                defaultContainer = it
            }
        }
    }

    private fun createDefault(appContext: Context): MmsEngineContainer {
        val logger = PrivacySafeLogger()
        val keyProvider = KeystoreDatabaseKeyProvider(appContext, logger)
        val syncRepo = MmsMetadataSyncRepositoryFactory.createEncrypted(appContext, keyProvider)
        val subProvider = SubscriptionSmsManagerFactory(appContext, logger)
        val carrierReader = MmsCarrierConfigReader(subProvider)
        val payloadBuilder = MmsPduPayloadBuilder(appContext, logger)
        val stagingManager = MmsStagingFileManager(appContext, logger = logger)
        val persistence = MmsPersistenceCoordinator(appContext, syncRepo, logger = logger)
        val mmsClient = PlatformMmsClient(
            context = appContext,
            smsManagerProvider = subProvider,
            carrierConfigReader = carrierReader,
            payloadBuilder = payloadBuilder,
            stagingFileManager = stagingManager,
            persistenceCoordinator = persistence,
            logger = logger
        )
        val wapPushProcessor = WapPushProcessor(
            smsManagerProvider = subProvider,
            carrierConfigReader = carrierReader,
            persistenceCoordinator = persistence,
            mmsClient = mmsClient,
            logger = logger
        )
        return MmsEngineContainer(
            logger = logger,
            subscriptionProvider = subProvider,
            carrierConfigReader = carrierReader,
            stagingFileManager = stagingManager,
            mmsClient = mmsClient,
            wapPushProcessor = wapPushProcessor
        )
    }
}

data class MmsEngineContainer(
    val logger: PrivacySafeLogger,
    val subscriptionProvider: SubscriptionSmsManagerProvider,
    val carrierConfigReader: MmsCarrierConfigReader,
    val stagingFileManager: MmsStagingFileManager,
    val mmsClient: PlatformMmsClient,
    val wapPushProcessor: WapPushProcessor
)

/**
 * Default SMS app `WAP_PUSH_DELIVER` receiver (`android.permission.BROADCAST_WAP_PUSH`).
 * Uses `goAsync()` for bounded header parsing and delegates transfer execution to OS `SmsManager` IPC.
 */
class WapPushDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                MmsEngineLocator.get(appContext).wapPushProcessor.processWapPushIntent(intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Non-exported callback receiver invoked via explicit internal `PendingIntent` when
 * `SmsManager.sendMultimediaMessage` or `SmsManager.downloadMultimediaMessage` completes.
 */
class MmsTransferResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || intent.action != PlatformMmsClient.ACTION_MMS_TRANSFER_RESULT) {
            return
        }
        val currentResultCode = resultCode
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                MmsEngineLocator.get(appContext).mmsClient.handleTransferCallback(
                    resultCode = currentResultCode,
                    intent = intent
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Default SMS app `SMS_DELIVER` receiver (`android.permission.BROADCAST_SMS`) required by `RoleManager.ROLE_SMS`.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        MmsEngineLocator.get(context).logger.i("SmsDeliverReceiver", "sms_deliver_received")
    }
}

/**
 * Default SMS app quick-reply service (`android.permission.SEND_RESPOND_VIA_MESSAGE`) required by `RoleManager.ROLE_SMS`.
 */
class RespondViaMessageService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
