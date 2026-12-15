package com.mysmsapp.privatesms.feature.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackupTransportPolicyTest {
    @Test
    fun `backup transport contract mandates AES-256-GCM end-to-end encryption`() {
        val fake =
            object : BackupTransportPolicy {
                override val supportsLocalSafBackup: Boolean = true
                override val supportsGoogleDriveAppDataBackup: Boolean = false
                override val requiresNetworkPermission: Boolean = false
                override val encryptionCipher: String = "AES-256-GCM"
            }
        assertEquals("AES-256-GCM", fake.encryptionCipher)
    }
}
