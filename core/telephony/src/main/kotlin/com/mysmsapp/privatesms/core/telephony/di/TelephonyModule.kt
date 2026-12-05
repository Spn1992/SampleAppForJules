package com.mysmsapp.privatesms.core.telephony.di

import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class TelephonyModule {

    @Binds
    @Singleton
    abstract fun bindInstallSourceDetector(
        impl: AndroidInstallSourceDetector,
    ): InstallSourceDetector

    @Binds
    @Singleton
    abstract fun bindSmsRoleController(
        impl: AndroidSmsRoleController,
    ): SmsRoleController

    @Binds
    @Singleton
    abstract fun bindOnboardingStateStore(
        impl: DataStoreOnboardingStateStore,
    ): OnboardingStateStore

    @Binds
    @Singleton
    abstract fun bindTelephonyInboxCounter(
        impl: ContentResolverTelephonyInboxCounter,
    ): TelephonyInboxCounter

    @Binds
    @Singleton
    abstract fun bindBackgroundInboxSorter(
        impl: DefaultBackgroundInboxSorter,
    ): BackgroundInboxSorter
}
