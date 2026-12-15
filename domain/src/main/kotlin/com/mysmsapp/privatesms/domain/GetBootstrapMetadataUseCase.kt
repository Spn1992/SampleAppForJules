package com.mysmsapp.privatesms.domain

import com.mysmsapp.privatesms.core.model.DistributionFlavor
import javax.inject.Inject

data class BootstrapMetadata(
    val appName: String,
    val applicationId: String,
    val flavor: DistributionFlavor,
    val databaseEncryptedWithSqlCipher: Boolean,
)

interface BootstrapRepository {
    fun readBootstrapMetadata(): BootstrapMetadata
}

class GetBootstrapMetadataUseCase
    @Inject
    constructor(
        private val repository: BootstrapRepository,
    ) {
        operator fun invoke(): BootstrapMetadata = repository.readBootstrapMetadata()
    }
