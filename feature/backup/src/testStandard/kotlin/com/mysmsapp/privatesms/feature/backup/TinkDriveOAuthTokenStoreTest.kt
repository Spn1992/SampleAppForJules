package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.mysmsapp.privatesms.core.security.TinkInitializer
import com.mysmsapp.privatesms.feature.backup.drive.TinkDriveOAuthTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TinkDriveOAuthTokenStoreTest {

    @Test
    fun oauthTokenStore_encryptsTokenWithTinkAead_neverStoresPlaintext_andRejectsTampering() {
        TinkInitializer.ensureRegistered()
        val aead: Aead = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_drive_oauth_aead_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val store = TinkDriveOAuthTokenStore(prefs = prefs, aeadProvider = { aead })
        val secretToken = "ya29.a0AfH6SMC_super_secret_oauth_token"

        store.saveAccessToken(secretToken)

        // Stored SharedPreferences value must be encrypted ciphertext, never plaintext.
        val rawStored = prefs.getString(TinkDriveOAuthTokenStore.KEY_ENCRYPTED_ACCESS_TOKEN, null)
        assertNotNull(rawStored)
        assertFalse(rawStored!!.contains(secretToken))
        assertFalse(rawStored.contains("ya29."))

        // Decrypts cleanly back to the original token.
        assertEquals(secretToken, store.getAccessToken())

        // Tampering with ciphertext causes AEAD decryption failure and returns null cleanly.
        prefs.edit()
            .putString(TinkDriveOAuthTokenStore.KEY_ENCRYPTED_ACCESS_TOKEN, "dGFtcGVyZWQtY2lwaGVydGV4dA==")
            .commit()
        assertNull(store.getAccessToken())

        // Clearing removes the stored entry.
        store.saveAccessToken(secretToken)
        store.clear()
        assertNull(store.getAccessToken())
        assertFalse(prefs.contains(TinkDriveOAuthTokenStore.KEY_ENCRYPTED_ACCESS_TOKEN))
    }
}
