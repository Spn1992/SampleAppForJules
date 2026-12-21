package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.logging.SensitiveDataRedactor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class RecoveryKeyRedactionTest {
    @Test
    fun `SensitiveDataRedactor completely scrubs live generated 52-char RecoveryKey printableCode values`() {
        repeat(25) {
            val recoveryKey = RecoveryKey.generate()
            val rawPrintable = recoveryKey.printableCode
            val ungrouped = rawPrintable.replace("-", "")

            val redactedGrouped = SensitiveDataRedactor.redact("Slot2 unlock key $rawPrintable failed")
            assertEquals("Slot2 unlock key [REDACTED_RECOVERY_KEY] failed", redactedGrouped)
            assertFalse(redactedGrouped.contains(rawPrintable))

            val redactedUngrouped = SensitiveDataRedactor.redact("Slot2 raw $ungrouped failed")
            assertEquals("Slot2 raw [REDACTED_RECOVERY_KEY] failed", redactedUngrouped)
            assertFalse(redactedUngrouped.contains(ungrouped))

            val diagnosticLine = SensitiveDataRedactor.scrubDiagnosticLine("BackupTrace printableCode=$rawPrintable")
            assertEquals("BackupTrace printableCode=[REDACTED_TEXT]", diagnosticLine)
            assertFalse(diagnosticLine.contains(rawPrintable.take(4)))
        }

        val legacyKey = LegacyPrintableRecoveryKeyTestFixture.nextLegacyPrintableKey()
        val redactedLegacy = SensitiveDataRedactor.redact("Archive key $legacyKey")
        assertEquals("Archive key [REDACTED_RECOVERY_KEY]", redactedLegacy)
    }
}
