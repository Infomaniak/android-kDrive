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
package com.infomaniak.drive.utils

import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.file.SpecialFolder.SharedWithMe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileParentNavigationTest {

    @Test
    fun `ordinary file parent is available without a cached Realm relationship`() {
        val file = File(id = 12, parentId = 42, driveId = 2)

        val parent = resolveFileParent(file, UserDrive(userId = 1, driveId = 2)) { _, _ ->
            error("An ordinary file's parent must not depend on the cache")
        }

        assertEquals(FileParentDestination(id = 42, name = "", driveId = 2), parent)
    }

    @Test
    fun `file without a parent does not expose a destination`() {
        val file = File(id = 1, parentId = 0, driveId = 2)

        assertNull(resolveFileParent(file, UserDrive(userId = 1, driveId = 2)) { _, _ ->
            error("An ordinary file's parent must not depend on the cache")
        })
    }

    @Test
    fun `directly shared file uses the shared root instead of its private physical parent`() {
        val file = File(id = 12, parentId = 42, driveId = 2)
        val userDrive = UserDrive(userId = 1, driveId = 2, sharedWithMe = true)
        val sharedRoot = File(id = SharedWithMe.id)

        val parent = resolveFileParent(file, userDrive) { fileId, source ->
            assertEquals(12, fileId)
            assertEquals(userDrive, source)
            sharedRoot
        }

        assertEquals(FileParentDestination(id = SharedWithMe.id, name = "", driveId = 2), parent)
    }

    @Test
    fun `nested shared file keeps its accessible parent and drive context`() {
        val file = File(id = 12, parentId = 42, driveId = 2)
        val userDrive = UserDrive(userId = 1, driveId = 2, sharedWithMe = true)
        val sharedFolder = File(id = 42, name = "Shared folder", driveId = 2)

        assertEquals(FileParentDestination(id = 42, name = "Shared folder", driveId = 2), resolveFileParent(file, userDrive) { _, source ->
            assertEquals(userDrive, source)
            sharedFolder
        })
    }

    @Test
    fun `shared file does not fall back to a potentially inaccessible physical parent`() {
        val file = File(id = 12, parentId = 42, driveId = 2)
        val userDrive = UserDrive(userId = 1, driveId = 2, sharedWithMe = true)

        assertNull(resolveFileParent(file, userDrive) { _, _ -> null })
    }
}
