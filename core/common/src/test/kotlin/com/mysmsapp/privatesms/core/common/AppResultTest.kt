package com.mysmsapp.privatesms.core.common

import com.mysmsapp.privatesms.core.model.AppError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppResultTest {
    @Test
    fun `AppResult wraps typed values and structured errors`() {
        val ok: AppResult<Int> = AppResult.Success(42)
        val fail: AppResult<Int> = AppResult.Failure(AppError.ValidationError("error.invalid_input"))

        assertEquals(AppResult.Success(42), ok)
        assertTrue(fail is AppResult.Failure)
    }
}
