package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.domain.BootstrapMetadata
import com.mysmsapp.privatesms.domain.BootstrapRepository
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import com.mysmsapp.privatesms.feature.backup.BackupTransportPolicy
import com.mysmsapp.privatesms.feature.onboarding.OnboardingQuickSetupPreferencesStore
import com.mysmsapp.privatesms.feature.onboarding.OnboardingSystemBlocklistImporter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppBootstrapRepository
    @Inject
    constructor(
        private val backupTransportPolicy: BackupTransportPolicy,
    ) : BootstrapRepository {
        override fun readBootstrapMetadata(): BootstrapMetadata =
            BootstrapMetadata(
                appName = BuildConfig.APP_NAME,
                applicationId = "com.mysmsapp.privatesms",
                flavor =
                    if (BuildConfig.OFFLINE_ONLY || !backupTransportPolicy.requiresNetworkPermission) {
                        DistributionFlavor.OFFLINE
                    } else {
                        DistributionFlavor.STANDARD
                    },
                databaseEncryptedWithSqlCipher = true,
            )
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class BootstrapBindingModule {
    @Binds
    @Singleton
    abstract fun bindBootstrapRepository(impl: AppBootstrapRepository): BootstrapRepository

    @Binds
    @Singleton
    abstract fun bindTelephonySmsBatchIngestor(impl: SqlCipherTelephonySmsBatchIngestor): TelephonySmsBatchIngestor

    @Binds
    @Singleton
    abstract fun bindAppSecurityPreferencesStore(impl: SharedPreferencesAppSecurityPreferencesStore): AppSecurityPreferencesStore

    @Binds
    @Singleton
    abstract fun bindLocalDeviceIntegrityDetector(impl: AndroidLocalDeviceIntegrityDetector): LocalDeviceIntegrityDetector

    @Binds
    @Singleton
    abstract fun bindOtpExpiryPreferencesStore(impl: SharedPreferencesOtpExpiryPreferencesStore): OtpExpiryPreferencesStore

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindThemePreferenceBackupContributor(impl: ThemePreferenceBackupContributor): BackupExternalPreferencesContributor

    @Binds
    @Singleton
    abstract fun bindOnboardingQuickSetupPreferencesStore(
        impl: AppOnboardingQuickSetupPreferencesStore,
    ): OnboardingQuickSetupPreferencesStore

    @Binds
    @Singleton
    abstract fun bindOnboardingSystemBlocklistImporter(impl: AppOnboardingSystemBlocklistImporter): OnboardingSystemBlocklistImporter
}
