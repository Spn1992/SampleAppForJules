package com.mysmsapp.privatesms.core.database

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DatabaseBootstrapTest {
    @Test
    fun `both databases forbid destructive migrations, register explicit 1_2 migrations, and use canonical filenames`() {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        assertEquals("privatesms_encrypted.db", DatabaseMigrations.DATABASE_NAME)
        assertTrue(DatabaseMigrations.allMigrations.any { it.startVersion == 1 && it.endVersion == 2 })

        assertFalse(PassbookDatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        assertEquals("passbook_encrypted.db", PassbookDatabaseMigrations.DATABASE_NAME)
        assertTrue(PassbookDatabaseMigrations.allMigrations.any { it.startVersion == 1 && it.endVersion == 2 })
    }
}
