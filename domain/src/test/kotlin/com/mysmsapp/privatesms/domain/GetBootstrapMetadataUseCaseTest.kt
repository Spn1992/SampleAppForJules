package com.mysmsapp.privatesms.domain

import com.mysmsapp.privatesms.core.model.DistributionFlavor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GetBootstrapMetadataUseCaseTest {
    @Test
    fun `use case returns bootstrap metadata from repository`() {
        val fakeRepo =
            object : BootstrapRepository {
                override fun readBootstrapMetadata(): BootstrapMetadata =
                    BootstrapMetadata(
                        appName = "MySMSApp",
                        applicationId = "com.mysmsapp.privatesms",
                        flavor = DistributionFlavor.OFFLINE,
                        databaseEncryptedWithSqlCipher = true,
                    )
            }
        val result = GetBootstrapMetadataUseCase(fakeRepo).invoke()
        assertEquals("com.mysmsapp.privatesms", result.applicationId)
        assertEquals(DistributionFlavor.OFFLINE, result.flavor)
        assertTrue(result.databaseEncryptedWithSqlCipher)
    }
}
