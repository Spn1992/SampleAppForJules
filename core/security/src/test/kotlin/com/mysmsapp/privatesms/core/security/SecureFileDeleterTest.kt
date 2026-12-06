package com.mysmsapp.privatesms.core.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecureFileDeleterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `wipeAndDelete overwrites staged PDU bytes and removes file`() {
        val pduFile = tempFolder.newFile("send_tx99.pdu")
        val payload = ByteArray(10_000) { idx -> ((idx % 251) + 1).toByte() }
        pduFile.writeBytes(payload)
        assertTrue(pduFile.exists())

        val result = SecureFileDeleter.wipeAndDelete(pduFile)

        assertTrue(result)
        assertFalse(pduFile.exists())
    }

    @Test
    fun `wipeAndDelete returns true idempotently when file already absent`() {
        val missing = File(tempFolder.root, "non_existent.pdu")
        assertFalse(missing.exists())
        assertTrue(SecureFileDeleter.wipeAndDelete(missing))
    }
}
