package com.mysmsapp.privatesms.core.database

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class DatabaseBootstrapTest {
    @Test
    fun `database configuration forbids destructive migrations and sets canonical encrypted filename`() {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        assertEquals("privatesms_encrypted.db", DatabaseMigrations.DATABASE_NAME)
    }
}
