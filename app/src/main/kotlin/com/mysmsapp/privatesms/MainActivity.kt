package com.mysmsapp.privatesms

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.MmsCarrierLimits
import com.mysmsapp.privatesms.core.model.SimSubscriptionInfo
import com.mysmsapp.privatesms.core.telephony.MmsEngineLocator

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = MmsEngineLocator.get(this)

        setContent {
            MaterialTheme {
                var sims by remember { mutableStateOf(container.subscriptionProvider.listActiveSimSubscriptions()) }
                var activeLimits by remember {
                    val subId = sims.firstOrNull()?.subscriptionId ?: -1
                    mutableStateOf(container.carrierConfigReader.getLimitsForSubscription(subId))
                }
                var lastSweptCount by remember { mutableIntStateOf(0) }
                var isDefaultSms by remember { mutableStateOf(checkIsDefaultSmsApp()) }

                val roleLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) {
                    isDefaultSms = checkIsDefaultSmsApp()
                }

                MmsArchitectureDashboardScreen(
                    isOfflineFlavor = BuildConfig.IS_OFFLINE_FLAVOR,
                    isDefaultSmsApp = isDefaultSms,
                    subscriptions = sims,
                    carrierLimits = activeLimits,
                    lastSweptFiles = lastSweptCount,
                    onRequestDefaultSmsRole = {
                        buildSmsRoleRequestIntent()?.let { roleLauncher.launch(it) }
                    },
                    onRefreshSimLimits = {
                        sims = container.subscriptionProvider.listActiveSimSubscriptions()
                        val subId = sims.firstOrNull()?.subscriptionId ?: -1
                        activeLimits = container.carrierConfigReader.getLimitsForSubscription(subId)
                    },
                    onSweepCache = {
                        lastSweptCount = container.stagingFileManager.sweepStaleFiles(maxAgeMillis = 0L)
                    }
                )
            }
        }
    }

    private fun checkIsDefaultSmsApp(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(this) == packageName
        }
    }

    private fun buildSmsRoleRequestIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            } else {
                null
            }
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
            }
        }
    }
}

@Composable
fun MmsArchitectureDashboardScreen(
    isOfflineFlavor: Boolean,
    isDefaultSmsApp: Boolean,
    subscriptions: List<SimSubscriptionInfo>,
    carrierLimits: MmsCarrierLimits,
    lastSweptFiles: Int,
    onRequestDefaultSmsRole: () -> Unit,
    onRefreshSimLimits: () -> Unit,
    onSweepCache: () -> Unit
) {
    Scaffold { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.mms_arch_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.mms_arch_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (isOfflineFlavor) "Build Flavor: offline (Zero INTERNET permission)" else "Build Flavor: standard",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Default SMS Role: ${if (isDefaultSmsApp) "Active" else "Not Held"}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Transport: OS SmsManager IPC + Scoped FileProvider (Apache-2.0 AOSP PDU)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "SIM & Carrier MMS Configuration",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Active SIMs detected: ${subscriptions.size}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        subscriptions.forEach { sim ->
                            Text(
                                text = "Slot ${sim.simSlotIndex + 1}: ${sim.displayName.ifBlank { sim.carrierName.ifBlank { "SIM ${sim.subscriptionId}" } }} (subId=${sim.subscriptionId})",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Max MMS Size: ${carrierLimits.maxMessageSizeBytes / 1024} KiB | Image Max: ${carrierLimits.maxImageWidthPx}x${carrierLimits.maxImageHeightPx}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "Group MMS: ${if (carrierLimits.isGroupMmsEnabled) "Supported" else "Disabled"} | Max Recipients: ${carrierLimits.recipientLimit}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isDefaultSmsApp) {
                        Button(
                            onClick = onRequestDefaultSmsRole,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = "Request Default SMS Role" }
                        ) {
                            Text(text = stringResource(R.string.request_sms_role_cta))
                        }
                    }
                    OutlinedButton(
                        onClick = onRefreshSimLimits,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { contentDescription = "Refresh SIM Carrier MMS Limits" }
                    ) {
                        Text(text = stringResource(R.string.refresh_sim_limits_cta))
                    }
                }

                OutlinedButton(
                    onClick = onSweepCache,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Sweep Staged PDU Cache" }
                ) {
                    Text(text = "${stringResource(R.string.sweep_pdu_cache_cta)} (Last removed: $lastSweptFiles)")
                }
            }
        }
    }
}
