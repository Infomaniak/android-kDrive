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
package com.infomaniak.drive.data.documentprovider

import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudStorageProviderShareDocumentIdTest {

    @Test
    fun `shared with me document id is bound to the selected file source drive`() {
        // The victim's current Drive also contains a file with the same numeric ID: the document ID
        // must resolve to the selected shared file (source Drive 4963000), never to the victim's
        // private file (current Drive 4721566).
        val file = File(id = 6, driveId = 4963000, name = "Start_with_kDrive.pdf")
        val userDrive = UserDrive(userId = 3356077, driveId = 4721566, sharedWithMe = true)

        val documentId = CloudStorageProvider.createShareDocumentId(file, userDrive)

        assertEquals("3356077/-2/Start_with_kDrive.pdf@4963000/6", documentId)
    }

    @Test
    fun `shared with me document id format matches the provider shared with me listing`() {
        val file = File(id = 42, driveId = 10, name = "report.pdf")

        val documentId = CloudStorageProvider.createSharedWithMeFileDocumentId(userId = 7, file)

        assertEquals("7/-2/report.pdf@10/42", documentId)
    }

    @Test
    fun `shared with me document id round trips to the source drive identity`() {
        val file = File(id = 6, driveId = 4963000, name = "Start_with_kDrive.pdf")

        val documentId = CloudStorageProvider.createSharedWithMeFileDocumentId(userId = 3356077, file)!!

        assertEquals(3356077, CloudStorageProvider.getUserId(documentId).toInt())
        assertTrue(CloudStorageProvider.comeFromSharedWithMe(documentId))
        assertEquals(4963000, CloudStorageProvider.getDriveFromDocId(documentId).id)
        assertEquals(6, CloudStorageProvider.getFileIdFromDocumentId(documentId))
    }

    @Test
    fun `document id is rejected for an invalid file identity`() {
        val zeroIdFile = File(id = 0, driveId = 4963000, name = "colliding.pdf")
        val zeroDriveFile = File(id = 6, driveId = 0, name = "colliding.pdf")

        assertNull(CloudStorageProvider.createSharedWithMeFileDocumentId(userId = 7, zeroIdFile))
        assertNull(CloudStorageProvider.createSharedWithMeFileDocumentId(userId = 7, zeroDriveFile))
        assertNull(
            CloudStorageProvider.createShareDocumentId(
                zeroIdFile,
                UserDrive(userId = 7, driveId = 99, sharedWithMe = false),
            )
        )
    }

    @Test
    fun `current drive document id is rejected when the file belongs to another drive`() {
        val file = File(id = 6, driveId = 4963000, name = "other-drive.pdf")

        assertNull(
            CloudStorageProvider.createShareDocumentId(
                file,
                UserDrive(userId = 7, driveId = 99, sharedWithMe = false),
            )
        )
    }
}
