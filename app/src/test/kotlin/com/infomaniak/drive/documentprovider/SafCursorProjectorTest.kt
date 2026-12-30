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
package com.infomaniak.drive.documentprovider

import android.database.Cursor
import android.provider.DocumentsContract
import com.infomaniak.drive.data.documentprovider.SafCursorProjector
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Projection applied when serving a stored listing back to a client whose requery asks for a
 * different (possibly wider) projection. The Cursor-based overloads are exercised by the
 * androidTest SAF harness (SafReproTest).
 */
class SafCursorProjectorTest {

    private val flags = DocumentsContract.Document.COLUMN_FLAGS
    private val size = DocumentsContract.Document.COLUMN_SIZE
    private val lastModified = DocumentsContract.Document.COLUMN_LAST_MODIFIED
    private val name = DocumentsContract.Document.COLUMN_DISPLAY_NAME

    @Test
    fun `projectRow keeps target column order`() {
        val sourceRow = mapOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID to "10/root/my-drive@1/file@7",
            name to "report.pdf",
            size to 42L,
        )

        val projected = SafCursorProjector.projectRow(sourceRow, listOf(size, name))

        assertEquals(listOf(42L, "report.pdf"), projected)
    }

    @Test
    fun `missing numeric columns fall back to zero defaults`() {
        val sourceRow = mapOf(name to "file.txt")

        val projected = SafCursorProjector.projectRow(sourceRow, listOf(flags, size, lastModified))

        assertEquals(0, projected[0])
        assertEquals(0L, projected[1])
        assertEquals(0L, projected[2])
    }

    @Test
    fun `missing non numeric columns fall back to null`() {
        val projected = SafCursorProjector.projectRow(emptyMap(), listOf(name))

        assertEquals(listOf<Any?>(null), projected)
    }

    @Test
    fun `explicit null value is kept as null and not replaced by a default`() {
        val sourceRow: Map<String, Any?> = mapOf(size to null)

        val projected = SafCursorProjector.projectRow(sourceRow, listOf(size))

        assertEquals(listOf<Any?>(null), projected)
    }

    @Test
    fun `readRow keeps null numeric values as null instead of reading them as zero`() {
        val cursor = mockk<Cursor> {
            every { getColumnIndex(name) } returns 0
            every { getColumnIndex(size) } returns 1
            every { getColumnIndex(lastModified) } returns 2
            every { isNull(0) } returns false
            every { isNull(1) } returns true
            every { isNull(2) } returns true
            every { getString(0) } returns "blob.bin"
        }

        val read = SafCursorProjector.readRow(cursor, listOf(name, size, lastModified))

        assertEquals("blob.bin", read[name])
        assertNull(read[size])
        assertNull(read[lastModified])
    }

    @Test
    fun `defaultValueForMissingColumn matches documents contract types`() {
        assertEquals(0, SafCursorProjector.defaultValueForMissingColumn(flags))
        assertEquals(0L, SafCursorProjector.defaultValueForMissingColumn(size))
        assertEquals(0L, SafCursorProjector.defaultValueForMissingColumn(lastModified))
        assertEquals(null, SafCursorProjector.defaultValueForMissingColumn(name))
        assertEquals(null, SafCursorProjector.defaultValueForMissingColumn(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
    }
}
