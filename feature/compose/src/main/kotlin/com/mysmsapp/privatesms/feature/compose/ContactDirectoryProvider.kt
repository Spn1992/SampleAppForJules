package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

data class ContactSuggestion(
    val contactId: String,
    val displayName: String,
    val phoneNumber: String,
)

interface ContactDirectoryProvider {
    fun hasReadContactsPermission(): Boolean
    fun searchContacts(query: String, limit: Int = 6): List<ContactSuggestion>
}

object EmptyContactDirectoryProvider : ContactDirectoryProvider {
    override fun hasReadContactsPermission(): Boolean = false
    override fun searchContacts(query: String, limit: Int): List<ContactSuggestion> = emptyList()
}

@Singleton
class AndroidContactDirectoryProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : ContactDirectoryProvider {

    override fun hasReadContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED

    override fun searchContacts(query: String, limit: Int): List<ContactSuggestion> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || !hasReadContactsPermission()) {
            return emptyList()
        }
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone._ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} LIKE ? OR " +
            "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        val likeArg = "%$trimmed%"
        val results = mutableListOf<ContactSuggestion>()
        val seenNumbers = HashSet<String>()

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                arrayOf(likeArg, likeArg),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone._ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < limit) {
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    if (number.isEmpty()) continue
                    val normalized = number.replace(Regex("[\\s()-]"), "")
                    if (!seenNumbers.add(normalized)) continue
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else normalized
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else number
                    results += ContactSuggestion(
                        contactId = id,
                        displayName = name.ifBlank { number },
                        phoneNumber = number,
                    )
                }
            }
        }
        return results
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ComposeContactsModule {
    @Binds
    @Singleton
    abstract fun bindContactDirectoryProvider(
        impl: AndroidContactDirectoryProvider,
    ): ContactDirectoryProvider
}
