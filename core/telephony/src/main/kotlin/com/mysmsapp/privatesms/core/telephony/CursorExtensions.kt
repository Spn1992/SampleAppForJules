@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.core.telephony

import android.database.Cursor

internal fun Cursor.getStringOrNull(columnIndex: Int): String? =
    if (columnIndex < 0 || isNull(columnIndex)) null else getString(columnIndex)

internal fun Cursor.getStringOrEmpty(columnIndex: Int): String =
    if (columnIndex < 0 || isNull(columnIndex)) "" else getString(columnIndex).orEmpty()

internal fun Cursor.getIntOrNull(columnIndex: Int): Int? = if (columnIndex < 0 || isNull(columnIndex)) null else getInt(columnIndex)

internal fun Cursor.getIntOrDefault(
    columnIndex: Int,
    defaultValue: Int,
): Int = if (columnIndex < 0 || isNull(columnIndex)) defaultValue else getInt(columnIndex)

internal fun Cursor.getLongOrNull(columnIndex: Int): Long? = if (columnIndex < 0 || isNull(columnIndex)) null else getLong(columnIndex)

internal fun Cursor.getLongOrDefault(
    columnIndex: Int,
    defaultValue: Long,
): Long = if (columnIndex < 0 || isNull(columnIndex)) defaultValue else getLong(columnIndex)

internal fun Cursor.getStringOrNull(column: String): String? = getStringOrNull(getColumnIndex(column))

internal fun Cursor.getStringOrEmpty(column: String): String = getStringOrEmpty(getColumnIndex(column))

internal fun Cursor.getIntOrNull(column: String): Int? = getIntOrNull(getColumnIndex(column))

internal fun Cursor.getIntOrDefault(
    column: String,
    defaultValue: Int,
): Int = getIntOrDefault(getColumnIndex(column), defaultValue)

internal fun Cursor.getLongOrNull(column: String): Long? = getLongOrNull(getColumnIndex(column))

internal fun Cursor.getLongOrDefault(
    column: String,
    defaultValue: Long,
): Long = getLongOrDefault(getColumnIndex(column), defaultValue)
