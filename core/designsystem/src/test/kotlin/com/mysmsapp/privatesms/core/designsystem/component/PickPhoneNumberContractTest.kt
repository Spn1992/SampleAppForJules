package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PickPhoneNumberContractTest {
    private val contract = PickPhoneNumberContract()

    @Test
    fun createIntent_targetsPhoneContentUriWithActionPick() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = contract.createIntent(context, null)

        assertEquals(Intent.ACTION_PICK, intent.action)
        assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, intent.data)
    }

    @Test
    fun parseResult_returnsUriOnlyOnResultOk() {
        val phoneUri = Uri.parse("content://com.android.contacts/data/42")
        val okIntent = Intent().setData(phoneUri)

        assertEquals(phoneUri, contract.parseResult(Activity.RESULT_OK, okIntent))
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, okIntent))
        assertNull(contract.parseResult(Activity.RESULT_OK, null))
    }
}
