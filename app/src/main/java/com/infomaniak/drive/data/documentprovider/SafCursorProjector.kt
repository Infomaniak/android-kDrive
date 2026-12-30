/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2022-2026 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.drive.data.documentprovider

import android.database.Cursor
import android.provider.DocumentsContract

/**
 * Pure projection logic for replaying stored SAF listing rows (the restore path of
 * [CloudStorageProvider]) onto the projection a client requested. Columns absent from the source
 * are served with a default value instead of crashing on an invalid column index.
 */
internal object SafCursorProjector {

    fun defaultValueForMissingColumn(column: String): Any? = when (column) {
        DocumentsContract.Document.COLUMN_FLAGS -> 0
        DocumentsContract.Document.COLUMN_SIZE -> 0L
        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> 0L
        else -> null
    }

    /**
     * Projects [sourceRow] (values indexed by column name, absent key = column not in the source)
     * onto [targetColumns], in [targetColumns] order.
     */
    fun projectRow(sourceRow: Map<String, Any?>, targetColumns: List<String>): List<Any?> =
        targetColumns.map { column ->
            if (sourceRow.containsKey(column)) sourceRow[column] else defaultValueForMissingColumn(column)
        }

    /** Reads the row at [cursor]'s current position, for the requested [targetColumns] only. */
    fun readRow(cursor: Cursor, targetColumns: List<String>): Map<String, Any?> = buildMap {
        targetColumns.forEach { column ->
            val index = cursor.getColumnIndex(column)
            if (index >= 0) put(column, readTypedValue(cursor, index, column))
        }
    }

    fun projectRow(cursor: Cursor, targetColumns: List<String>): List<Any?> =
        projectRow(readRow(cursor, targetColumns), targetColumns)

    private fun readTypedValue(cursor: Cursor, index: Int, column: String): Any? {
        // Typed getters on a null field return zero (size = 0 bytes, last modified = epoch,
        // flags = 0), which would misrepresent unknown values as real ones: preserve nulls.
        if (cursor.isNull(index)) return null
        return when (column) {
            DocumentsContract.Document.COLUMN_FLAGS -> cursor.getInt(index)
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED -> cursor.getLong(index)
            else -> cursor.getString(index)
        }
    }
}
