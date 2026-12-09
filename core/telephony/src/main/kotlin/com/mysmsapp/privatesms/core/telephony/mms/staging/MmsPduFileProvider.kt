package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import androidx.core.content.FileProvider
import com.mysmsapp.privatesms.core.telephony.R

/**
 * Dedicated [FileProvider] exposing strictly single-file temporary MMS PDU URIs
 * from `cacheDir/mms_pdu_staging/` (`@xml/mms_pdu_file_paths`) to Android's system
 * `SmsManager` multimedia IPC process.
 */
class MmsPduFileProvider : FileProvider(R.xml.mms_pdu_file_paths) {
    companion object {
        const val AUTHORITY_SUFFIX: String = ".mmsfileprovider"

        fun authorityFor(context: Context): String = context.packageName + AUTHORITY_SUFFIX
    }
}
