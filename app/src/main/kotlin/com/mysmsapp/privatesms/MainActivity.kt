package com.mysmsapp.privatesms

import android.app.Application
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SqlCipherDatabaseFactory
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.AndroidKeystoreMasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.inbox.DefaultSmsRoleBanner
import com.mysmsapp.privatesms.feature.settings.VaultAndRecycleBinStatefulRoute
import kotlinx.coroutines.flow.map

class PrivateSmsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            TrashPurgeWorker.scheduleDailyPurge(this)
        }
    }
}

class MainActivity : ComponentActivity() {
    private var database: PrivateSmsDatabase? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val keyWrapper = AndroidKeystoreMasterKeyWrapper()
        val db = SqlCipherDatabaseFactory.createEncryptedDatabase(applicationContext, keyWrapper)
        database = db

        val attachmentCrypto = TinkStreamingAttachmentCrypto(applicationContext.filesDir, keyWrapper)
        val providerGateway = AndroidTelephonyProviderGateway(applicationContext)
        val stateMachine = VaultTrashStateMachine(
            dao = db.vaultTrashDao(),
            providerGateway = providerGateway,
            attachmentCrypto = attachmentCrypto,
        )
        val authSessionManager = VaultAuthSessionManager()
        val roleController = DefaultSmsRoleController(applicationContext)

        setContent {
            PrivateSmsTheme {
                val roleState by roleController.roleState.collectAsState()
                val biometricLockedFlow = remember(authSessionManager) {
                    authSessionManager.isUnlocked.map { !it }
                }
                val inventory by stateMachine.observeInventory(biometricLockedFlow).collectAsState(
                    initial = VaultTrashInventory(0, 0, 0, true, 0, 0, null, emptyList())
                )

                Column(modifier = Modifier.fillMaxSize()) {
                    if (!roleState.isDefaultSmsApp) {
                        DefaultSmsRoleBanner(
                            isDefaultSmsApp = false,
                            inventory = inventory,
                            onOpenGuidedOffboarding = {},
                            onRequestDefaultSmsRole = {
                                runCatching {
                                    startActivity(roleController.createBecomeDefaultSmsAppIntent())
                                }
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = db.vaultTrashDao(),
                        authSessionManager = authSessionManager,
                        roleController = roleController,
                        onNavigateUpFromHub = { finish() },
                        onLaunchSystemDefaultSmsPicker = {
                            runCatching {
                                startActivity(roleController.createSwitchDefaultSmsAppSettingsIntent())
                            }
                        },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        database?.close()
        super.onDestroy()
    }
}

