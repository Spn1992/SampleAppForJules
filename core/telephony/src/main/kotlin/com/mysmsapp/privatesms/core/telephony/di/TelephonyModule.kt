package com.mysmsapp.privatesms.core.telephony.di

import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyPageReader
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.TelephonyPageReader
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.SystemMobileDataAvailabilityChecker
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
    abstract fun bindTelephonyInboxThreadLoader(
        impl: ContentResolverTelephonyInboxThreadLoader,
    ): TelephonyInboxThreadLoader

    @Binds
    @Singleton
    abstract fun bindTelephonyPageReader(
        impl: ContentResolverTelephonyPageReader,
    ): TelephonyPageReader

    @Binds
    @Singleton
    abstract fun bindBackgroundInboxSorter(
        impl: DefaultBackgroundInboxSorter,
    ): BackgroundInboxSorter

    @Binds
    @Singleton
    abstract fun bindSmsTransportGateway(
        impl: AndroidSmsTransportGateway,
    ): SmsTransportGateway

    @Binds
    @Singleton
    abstract fun bindMobileDataAvailabilityChecker(
        impl: SystemMobileDataAvailabilityChecker,
    ): MobileDataAvailabilityChecker
}
