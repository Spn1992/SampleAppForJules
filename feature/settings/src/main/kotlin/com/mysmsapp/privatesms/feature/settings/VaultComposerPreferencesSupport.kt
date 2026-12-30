package com.mysmsapp.privatesms.feature.settings

import android.telephony.SubscriptionManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SignatureSettings
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultComposerPreferencesEntryPoint {
    fun vaultComposerAppMetadataDao(): AppMetadataDao
}

internal data class VaultComposerPreferences(
    val simpleCharactersEnabled: Boolean = false,
    val signatureSettings: SignatureSettings = SignatureSettings(),
    val appMetadataDao: AppMetadataDao? = null,
)

@Composable
internal fun rememberVaultComposerPreferences(
    appMetadataDao: AppMetadataDao?,
    activeSims: List<ActiveSimSlot>,
    isVaultUnlocked: Boolean,
): VaultComposerPreferences {
    val context = LocalContext.current
    val entryPoint =
        remember(context) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    VaultComposerPreferencesEntryPoint::class.java,
                )
            }.getOrNull()
        }
    val effectiveDao = appMetadataDao ?: entryPoint?.vaultComposerAppMetadataDao()
    val simIds =
        remember(activeSims) {
            activeSims
                .map { it.subscriptionId }
                .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                .distinct()
        }
    var simpleCharactersEnabled by remember { mutableStateOf(false) }
    var signatureSettings by remember { mutableStateOf(SignatureSettings()) }

    LaunchedEffect(effectiveDao, simIds, isVaultUnlocked) {
        if (!isVaultUnlocked || effectiveDao == null) {
            simpleCharactersEnabled = false
            signatureSettings = SignatureSettings()
            return@LaunchedEffect
        }
        val loaded =
            withContext(Dispatchers.IO) {
                loadVaultComposerPreferencesSuspend(
                    appMetadataDao = effectiveDao,
                    subscriptionIds = simIds,
                )
            }
        simpleCharactersEnabled = loaded.first
        signatureSettings = loaded.second
    }

    return VaultComposerPreferences(
        simpleCharactersEnabled = simpleCharactersEnabled,
        signatureSettings = signatureSettings,
        appMetadataDao = effectiveDao,
    )
}

internal suspend fun loadVaultComposerPreferencesSuspend(
    appMetadataDao: AppMetadataDao,
    subscriptionIds: List<Int>,
): Pair<Boolean, SignatureSettings> {
    val keys =
        buildList {
            add(TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED)
            add(SmsSignatureResolver.KEY_SIGNATURE_ENABLED)
            add(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)
            subscriptionIds
                .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                .distinct()
                .forEach { subId -> add(SmsSignatureResolver.simSignatureKey(subId)) }
        }
    val valuesByKey =
        runCatching {
            appMetadataDao
                .getByKeys(keys)
                .associateBy({ it.metadataKey }, { it.metadataValue })
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyMap())

    val simpleCharacters =
        valuesByKey[TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED]
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.toBooleanStrictOrNull()
            ?: TelephonyMetadataPreferenceReader.DEFAULT_ENABLED

    val signatureSettings =
        SmsSignatureResolver.loadSignatureSettings(
            subscriptionIds = subscriptionIds,
            readMetadata = { key -> valuesByKey[key] },
        )
    return simpleCharacters to signatureSettings
}

internal suspend fun loadVaultThreadSignatureOverrideSuspend(
    appMetadataDao: AppMetadataDao,
    thread: PrivateVaultThreadSummary,
): ConversationSignatureOverride {
    val sender = thread.replyAddress?.trim()?.takeIf { it.isNotEmpty() } ?: thread.address
    val overrideKeys =
        PerThreadNotificationChannelManager
            .candidateThreadKeys(
                threadId = thread.threadId.takeIf { it > 0L },
                sender = sender,
            ).map(SmsSignatureResolver::threadSignatureKey)
            .distinct()
    if (overrideKeys.isEmpty()) return ConversationSignatureOverride.Inherit
    val valuesByKey =
        runCatching {
            appMetadataDao
                .getByKeys(overrideKeys)
                .associateBy({ it.metadataKey }, { it.metadataValue })
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyMap())
    return overrideKeys
        .firstNotNullOfOrNull { key -> valuesByKey[key]?.takeIf { it.isNotBlank() } }
        ?.let(SmsSignatureResolver::parseConversationOverride)
        ?: ConversationSignatureOverride.Inherit
}
