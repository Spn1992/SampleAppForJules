package com.mysmsapp.privatesms.feature.backup.drive

import android.content.Context
import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.mysmsapp.privatesms.core.security.TinkInitializer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Standard-flavor Google Drive OAuth token store backed by Android Keystore + Tink [Aead].
 *
 * Tokens are encrypted with AES-256-GCM AEAD and bound to [TOKEN_AAD] before persisting Base64
 * ciphertext in private preferences — plaintext OAuth tokens are never written to disk.
 */
@Singleton
class TinkDriveOAuthTokenStore(
    private val prefs: SharedPreferences,
    private val aeadProvider: () -> Aead?,
) : DriveOAuthTokenStore {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        prefs = context.getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE),
        aeadProvider = { buildKeystoreBackedAead(context) },
    )

    private val lock = Any()
    @Volatile
    private var cachedAead: Aead? = null

    private fun resolveAead(): Aead? {
        cachedAead?.let { return it }
        return synchronized(lock) {
            cachedAead ?: runCatching { aeadProvider() }.getOrNull()?.also { cachedAead = it }
        }
    }

    override fun getAccessToken(): String? {
        val encodedCiphertext = prefs.getString(KEY_ENCRYPTED_ACCESS_TOKEN, null) ?: return null
        val aead = resolveAead() ?: return null
        return runCatching {
            val ciphertext = Base64.getDecoder().decode(encodedCiphertext)
            val plaintext = aead.decrypt(ciphertext, TOKEN_AAD)
            String(plaintext, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    override fun saveAccessToken(token: String?) {
        if (token.isNullOrBlank()) {
            clear()
            return
        }
        val aead = resolveAead()
            ?: throw IllegalStateException("Keystore-backed Tink AEAD is unavailable for OAuth token storage")
        val ciphertext = aead.encrypt(token.toByteArray(StandardCharsets.UTF_8), TOKEN_AAD)
        val encoded = Base64.getEncoder().encodeToString(ciphertext)
        prefs.edit().putString(KEY_ENCRYPTED_ACCESS_TOKEN, encoded).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_ENCRYPTED_ACCESS_TOKEN).apply()
    }

    companion object {
        const val ENCRYPTED_PREFS_NAME = "privatesms_drive_oauth_aead_prefs"
        const val KEY_ENCRYPTED_ACCESS_TOKEN = "drive_oauth_token_aead_v1"
        private const val KEYSET_PREFS_NAME = "privatesms_drive_oauth_keyset_prefs"
        private const val KEYSET_NAME = "privatesms_drive_oauth_aead_keyset"
        private const val MASTER_KEY_URI = "android-keystore://privatesms_drive_oauth_master_key_v1"
        private val TOKEN_AAD = "privatesms_drive_oauth_token_v1".toByteArray(StandardCharsets.US_ASCII)

        private fun buildKeystoreBackedAead(context: Context): Aead {
            TinkInitializer.ensureRegistered()
            val keysetHandle = AndroidKeysetManager.Builder()
                .withSharedPref(context.applicationContext, KEYSET_NAME, KEYSET_PREFS_NAME)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            return keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }
}
