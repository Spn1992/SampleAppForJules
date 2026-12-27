package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.result.contract.ActivityResultContract

/**
 * Picks a specific contact phone-number entry via [ContactsContract.CommonDataKinds.Phone.CONTENT_URI].
 *
 * Standard Android pickers grant a temporary per-URI read permission for the selected phone row,
 * allowing callers to read the number directly without requesting `READ_CONTACTS`. OEM pickers
 * that return a contact-level URI remain supported via the caller's fallback resolver.
 */
class PickPhoneNumberContract : ActivityResultContract<Void?, Uri?>() {
    override fun createIntent(
        context: Context,
        input: Void?,
    ): Intent =
        Intent(
            Intent.ACTION_PICK,
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        )

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? =
        if (resultCode == Activity.RESULT_OK) {
            intent?.data
        } else {
            null
        }
}
