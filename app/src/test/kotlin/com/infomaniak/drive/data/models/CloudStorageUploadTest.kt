/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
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
package com.infomaniak.drive.data.models

import com.infomaniak.drive.utils.CloudStorageDocument
import com.infomaniak.drive.utils.cloudStorageWriteKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudStorageUploadTest {

    @Test
    fun `document id matches across rename and move`() {
        val upload = cloudDocument(fileId = FILE_ID, remoteFolder = 10, fileName = "old.txt")

        assertTrue(upload.matches(USER_ID, DRIVE_ID, FILE_ID, 20, "new.txt"))
    }

    @Test
    fun `document matching isolates accounts drives and files`() {
        val upload = cloudDocument(fileId = FILE_ID)

        assertFalse(upload.matches(USER_ID + 1, DRIVE_ID, FILE_ID, 10, "document.txt"))
        assertFalse(upload.matches(USER_ID, DRIVE_ID + 1, FILE_ID, 10, "document.txt"))
        assertFalse(upload.matches(USER_ID, DRIVE_ID, FILE_ID + 1, 10, "document.txt"))
    }

    @Test
    fun `legacy uploads match only the same remote location`() {
        val upload = cloudDocument(fileId = null)

        assertTrue(upload.matches(USER_ID, DRIVE_ID, FILE_ID, 10, "document.txt"))
        assertFalse(upload.matches(USER_ID, DRIVE_ID, FILE_ID, 11, "document.txt"))
        assertFalse(upload.matches(USER_ID, DRIVE_ID, FILE_ID, 10, "renamed.txt"))
    }

    @Test
    fun `write keys isolate documents and support legacy uploads`() {
        val upload = cloudDocument(fileId = FILE_ID)
        val legacyUpload = cloudDocument(fileId = null)

        assertEquals(cloudStorageWriteKey(USER_ID, DRIVE_ID, FILE_ID), upload.writeKey())
        assertNotEquals(cloudStorageWriteKey(USER_ID, DRIVE_ID, FILE_ID + 1), upload.writeKey())
        assertNotEquals(upload.writeKey(), legacyUpload.writeKey())
        assertNotEquals(legacyUpload.writeKey(), legacyUpload.copy(remoteFolder = 11).writeKey())
    }

    private fun cloudDocument(
        fileId: Int?,
        remoteFolder: Int = 10,
        fileName: String = "document.txt",
    ) = CloudStorageDocument(
        userId = USER_ID,
        driveId = DRIVE_ID,
        fileId = fileId,
        remoteFolder = remoteFolder,
        fileName = fileName,
    )

    companion object {
        private const val USER_ID = 7
        private const val DRIVE_ID = 42
        private const val FILE_ID = 100
    }
}
