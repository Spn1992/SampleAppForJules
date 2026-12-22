package com.mysmsapp.privatesms.core.telephony

import android.content.res.Resources
import android.database.Cursor
import android.provider.ContactsContract

internal data class ContactSummaryColumns(
    val displayName: String,
    val number: String,
    val photoThumbnailUri: String,
    val lookupKey: String,
    val type: String,
    val label: String,
)

internal data class ContactSummaryFallback(
    val displayName: String = "",
    val photoThumbnailUri: String? = null,
    val lookupKey: String? = null,
)

internal val PHONE_COLUMNS =
    ContactSummaryColumns(
        displayName = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        number = ContactsContract.CommonDataKinds.Phone.NUMBER,
        photoThumbnailUri = ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
        lookupKey = ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        type = ContactsContract.CommonDataKinds.Phone.TYPE,
        label = ContactsContract.CommonDataKinds.Phone.LABEL,
    )

internal val PHONE_LOOKUP_COLUMNS =
    ContactSummaryColumns(
        displayName = ContactsContract.PhoneLookup.DISPLAY_NAME,
        number = ContactsContract.PhoneLookup.NUMBER,
        photoThumbnailUri = ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
        lookupKey = ContactsContract.PhoneLookup.LOOKUP_KEY,
        type = ContactsContract.PhoneLookup.TYPE,
        label = ContactsContract.PhoneLookup.LABEL,
    )

internal fun Cursor.resolvePhoneTypeLabel(
    resources: Resources,
    columns: ContactSummaryColumns = PHONE_COLUMNS,
): String? {
    val type = getIntOrNull(columns.type) ?: return null
    val customLabel = getStringOrEmpty(columns.label)
    return runCatching {
        ContactsContract.CommonDataKinds.Phone
            .getTypeLabel(resources, type, customLabel)
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

internal fun Cursor.readContactSummary(
    resources: Resources,
    phoneNumber: String,
    displayName: String? = null,
    columns: ContactSummaryColumns = PHONE_COLUMNS,
    fallback: ContactSummaryFallback? = null,
): ContactSummary {
    val resolvedDisplayName =
        displayName
            ?: getStringOrEmpty(columns.displayName)
                .trim()
                .ifEmpty { fallback?.displayName.orEmpty().ifEmpty { phoneNumber } }
    val photoThumbnailUri =
        getStringOrEmpty(columns.photoThumbnailUri).takeIf { it.isNotBlank() }
            ?: fallback?.photoThumbnailUri
    val lookupKey =
        getStringOrEmpty(columns.lookupKey).takeIf { it.isNotBlank() }
            ?: fallback?.lookupKey
    return ContactSummary(
        displayName = resolvedDisplayName,
        phoneNumber = phoneNumber,
        photoThumbnailUri = photoThumbnailUri,
        phoneTypeLabel = resolvePhoneTypeLabel(resources, columns),
        lookupKey = lookupKey,
    )
}
