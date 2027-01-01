package com.mysmsapp.privatesms.core.model

/**
 * Lightweight offline callback for checking whether an incoming sender belongs to the user's
 * saved phonebook contacts without coupling `:core:notifications` or `:core:database` to
 * Android `ContactsContract` / `:core:telephony`.
 */
fun interface SavedContactMembershipChecker {
    fun isSavedContact(senderAddress: String): Boolean

    fun isSavedContactBatch(addresses: Collection<String>): Map<String, Boolean> = addresses.associateWith { isSavedContact(it) }

    companion object {
        val EMPTY: SavedContactMembershipChecker = SavedContactMembershipChecker { false }
    }
}
