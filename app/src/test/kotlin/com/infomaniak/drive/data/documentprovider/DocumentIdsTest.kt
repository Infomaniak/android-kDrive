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

import com.infomaniak.drive.data.models.UserDrive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DocumentIdsTest {

    //region Document id parsing

    @Test
    fun `getUserId extracts the user segment`() {
        assertEquals("1", DocumentIds.getUserId("1"))
        assertEquals("1", DocumentIds.getUserId("1/Team@5/42"))
        assertEquals("12", DocumentIds.getUserId("12/-2/x@9/42"))
    }

    @Test
    fun `getFileIdFromDocumentId extracts the trailing file id`() {
        assertEquals(42, DocumentIds.getFileIdFromDocumentId("1/Team@5/42"))
        assertEquals(1, DocumentIds.getFileIdFromDocumentId("1/Team@5/1"))
        assertEquals(1, DocumentIds.getFileIdFromDocumentId("1"))
    }

    @Test
    fun `getDriveFromDocId parses drive name and id`() {
        val drive = DocumentIds.getDriveFromDocId("1/Team@5/42")
        assertEquals("Team", drive.name)
        assertEquals(5, drive.id)
    }

    @Test
    fun `getDriveFromDocId keeps only the last separator as id delimiter`() {
        // A drive name may itself contain "@": only the last "@" separates name from id.
        val drive = DocumentIds.getDriveFromDocId("1/My@Drive@7/42")
        assertEquals("My@Drive", drive.name)
        assertEquals(7, drive.id)
    }

    @Test
    fun `getDriveFromDocId returns no drive for user and virtual roots`() {
        assertEquals(DriveDocument(name = "", id = -1), DocumentIds.getDriveFromDocId("1"))
        assertEquals(DriveDocument(name = "", id = -1), DocumentIds.getDriveFromDocId("1/-1"))
        assertEquals(DriveDocument(name = "", id = -1), DocumentIds.getDriveFromDocId("1/-2"))
    }

    @Test
    fun `comeFromSharedWithMe matches only the exact second segment`() {
        assertTrue(DocumentIds.comeFromSharedWithMe("1/-2"))
        assertTrue(DocumentIds.comeFromSharedWithMe("1/-2/x@9/42"))

        assertFalse(DocumentIds.comeFromSharedWithMe("1"))
        assertFalse(DocumentIds.comeFromSharedWithMe("1/-1"))
        assertFalse(DocumentIds.comeFromSharedWithMe("1/-1/Team@5/42"))
        // Regression A-#5: "-2" appearing inside a drive name must not flip the realm.
        assertFalse(DocumentIds.comeFromSharedWithMe("1/Backup-2022@5/42"))
        assertFalse(DocumentIds.comeFromSharedWithMe("1/Team@-25/42"))
    }

    @Test
    fun `isSharedUri matches shared subtrees only`() {
        assertTrue(DocumentIds.isSharedUri("1/-1/Team@5/1"))
        assertTrue(DocumentIds.isSharedUri("1/-2/Team@5/42"))
        assertTrue(DocumentIds.isSharedUri("12/-2/Drive name@34/56"))

        assertFalse(DocumentIds.isSharedUri("1"))
        assertFalse(DocumentIds.isSharedUri("1/-1"))
        assertFalse(DocumentIds.isSharedUri("1/Team@5/1"))
        assertFalse(DocumentIds.isSharedUri("1/Team@5/42"))
    }

    @Test
    fun `createFileDocumentId appends the file id to the parent prefix`() {
        assertEquals("1/Team@5/42", DocumentIds.createFileDocumentId("1/Team@5/1", 42))
        assertEquals("1/Team@5/42", DocumentIds.createFileDocumentId("1/Team@5/1", 42, parent = null))
    }

    @Test
    fun `createFileDocumentId inserts the shared-with-me drive path when provided`() {
        assertEquals(
            "1/-2/Team@5/42",
            DocumentIds.createFileDocumentId("1/-2", 42, parent = "-2/Team@5"),
        )
    }

    //endregion

    //region computeDocumentType

    @Test
    fun `computeDocumentType recognizes the user root`() {
        assertEquals(CloudDocumentType.RootFolder, DocumentIds.computeDocumentType("1"))
    }

    @Test
    fun `computeDocumentType recognizes virtual containers`() {
        assertEquals(CloudDocumentType.MySharesFolder, DocumentIds.computeDocumentType("1/-1"))
        assertEquals(CloudDocumentType.SharedWithMeFolder, DocumentIds.computeDocumentType("1/-2"))
    }

    @Test
    fun `computeDocumentType recognizes drive roots`() {
        assertEquals(CloudDocumentType.DriveFolder, DocumentIds.computeDocumentType("1/Team@5/1"))
    }

    @Test
    fun `computeDocumentType recognizes drive roots inside My shares`() {
        assertEquals(CloudDocumentType.DriveFromMySharesFolder, DocumentIds.computeDocumentType("1/-1/Team@5/1"))
    }

    @Test
    fun `computeDocumentType maps plain files to their user drive`() {
        val type = DocumentIds.computeDocumentType("1/Team@5/42")
        assertEquals(CloudDocumentType.FileOrFolder(fileId = 42, userDrive = UserDrive(1, 5, false)), type)
    }

    @Test
    fun `computeDocumentType maps shared-with-me files to a shared user drive`() {
        val type = DocumentIds.computeDocumentType("1/-2/Team@5/42")
        assertEquals(CloudDocumentType.FileOrFolder(fileId = 42, userDrive = UserDrive(1, 5, sharedWithMe = true)), type)
    }

    @Test
    fun `same file id in different drives yields different document types`() {
        // Regression C-#7: file ids alone are ambiguous across drives of the same realm.
        val typeA = DocumentIds.computeDocumentType("1/A@5/42")
        val typeB = DocumentIds.computeDocumentType("1/B@9/42")

        assertTrue(typeA is CloudDocumentType.FileOrFolder)
        assertTrue(typeB is CloudDocumentType.FileOrFolder)
        assertTrue(typeA != typeB)
    }

    //endregion

    //region isDocumentIdDescendantOf

    @Test
    fun `direct child id is a descendant of its parent id`() {
        assertTrue(DocumentIds.isDocumentIdDescendantOf("1/Team@5", "1/Team@5/42"))
        assertTrue(DocumentIds.isDocumentIdDescendantOf("1", "1/Team@5/42"))
    }

    @Test
    fun `prefix similarity without separator is not a descendant`() {
        // Regression A-#2 (id form): "Team@55" must not live under "Team@5".
        assertFalse(DocumentIds.isDocumentIdDescendantOf("1/Team@5", "1/Team@55/1"))
    }

    @Test
    fun `identical ids are not strict descendants`() {
        assertFalse(DocumentIds.isDocumentIdDescendantOf("1/Team@5/42", "1/Team@5/42"))
    }

    @Test
    fun `blank parent id never grants descent`() {
        assertFalse(DocumentIds.isDocumentIdDescendantOf("", "1/Team@5/42"))
    }

    @Test
    fun `deep descendants are matched`() {
        assertTrue(DocumentIds.isDocumentIdDescendantOf("1", "1/-1/Team@5/1"))
        assertTrue(DocumentIds.isDocumentIdDescendantOf("1/-2", "1/-2/Team@5/42"))
    }

    //endregion

    //region isStrictPathDescendant (remote paths)

    @Test
    fun `child path under parent path is a descendant`() {
        assertTrue(DocumentIds.isStrictPathDescendant(childPath = "/Projets/kDrive/doc.txt", parentPath = "/Projets"))
    }

    @Test
    fun `sibling path sharing a prefix is not a descendant`() {
        // Regression A-#2: "/Projets2/…" must not pass as a child of "/Projets".
        assertFalse(DocumentIds.isStrictPathDescendant(childPath = "/Projets2/x", parentPath = "/Projets"))
    }

    @Test
    fun `identical paths are not strict descendants`() {
        assertFalse(DocumentIds.isStrictPathDescendant(childPath = "/Projets", parentPath = "/Projets"))
    }

    @Test
    fun `blank paths never grant descent`() {
        // generateAndSavePath returns "" when the file is missing from the cache and generatePath
        // returns "" when the parent cannot be resolved: both must refuse.
        assertFalse(DocumentIds.isStrictPathDescendant(childPath = "", parentPath = "/Projets"))
        assertFalse(DocumentIds.isStrictPathDescendant(childPath = "/Projets/x", parentPath = ""))
        assertFalse(DocumentIds.isStrictPathDescendant(childPath = "", parentPath = ""))
    }

    @Test
    fun `trailing slash on the parent path is tolerated`() {
        assertTrue(DocumentIds.isStrictPathDescendant(childPath = "/Projets/x", parentPath = "/Projets/"))
    }

    @Test
    fun `nested descendants are matched`() {
        assertTrue(DocumentIds.isStrictPathDescendant(childPath = "/Projets/Sub/Deep/x", parentPath = "/Projets"))
    }

    //endregion

    //region isChildOfVirtualContainer (B-#1)

    @Test
    fun `nested id of another drive is refused under a drive root`() {
        // Regression wave 2 #8: the drive boundary must be enforced, not only the prefix. The
        // nested "Other@9" drive path resolves to drive 9, not to the granted drive 5.
        assertFalse(
            DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "1/Team@5/Other@9/42")
        )
    }

    @Test
    fun `nested id of another drive is refused under a My shares drive root`() {
        assertFalse(
            DocumentIds.isChildOfVirtualContainer(
                parentDocumentId = "1/-1/Team@5/1",
                documentId = "1/-1/Team@5/Other@9/42",
            )
        )
    }

    @Test
    fun `malformed nested id is refused instead of crashing`() {
        // The document id format is flat: "1/Team@5/100/42" is not a legitimate id, and
        // resolving a drive from it must not crash the provider.
        assertFalse(
            DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "1/Team@5/100/42")
        )
    }

    @Test
    fun `direct child of a drive root is accepted`() {
        // Regression B-#1: the root id itself must not be part of the tested prefix.
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "1/Team@5/42"))
    }

    @Test
    fun `direct child of a My shares drive root is accepted`() {
        assertTrue(
            DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-1/Team@5/1", documentId = "1/-1/Team@5/42")
        )
    }

    @Test
    fun `child of another drive is refused under a drive root`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "1/Other@9/42"))
    }

    @Test
    fun `child of another user is refused under a drive root`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "2/Team@5/42"))
    }

    @Test
    fun `drive root is not its own child`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/Team@5/1", documentId = "1/Team@5/1"))
    }

    @Test
    fun `child of the user root is accepted`() {
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1", documentId = "1/Team@5/1"))
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1", documentId = "1/-1"))
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1", documentId = "1/-2"))
    }

    @Test
    fun `child of SharedWithMe root is accepted`() {
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-2", documentId = "1/-2/Team@5/42"))
    }

    @Test
    fun `child of My shares root is accepted`() {
        assertTrue(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-1", documentId = "1/-1/Team@5/1"))
    }

    @Test
    fun `plain drive file is not a child of SharedWithMe root`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-2", documentId = "1/Team@5/42"))
    }

    @Test
    fun `plain drive file is not a child of My shares root`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-1", documentId = "1/Team@5/42"))
    }

    @Test
    fun `SharedWithMe child is not a child of My shares root`() {
        assertFalse(DocumentIds.isChildOfVirtualContainer(parentDocumentId = "1/-1", documentId = "1/-2/Team@5/42"))
    }

    //endregion

    //region isSameUserAndDrive (move target guard)

    @Test
    fun `same user and drive match`() {
        assertTrue(
            DocumentIds.isSameUserAndDrive(
                left = UserDrive(userId = 1, driveId = 5),
                right = UserDrive(userId = 1, driveId = 5),
            )
        )
    }

    @Test
    fun `different drive ids do not match`() {
        assertFalse(
            DocumentIds.isSameUserAndDrive(
                left = UserDrive(userId = 1, driveId = 5),
                right = UserDrive(userId = 1, driveId = 9),
            )
        )
    }

    @Test
    fun `different user ids do not match`() {
        assertFalse(
            DocumentIds.isSameUserAndDrive(
                left = UserDrive(userId = 1, driveId = 5),
                right = UserDrive(userId = 2, driveId = 5),
            )
        )
    }

    @Test
    fun `shared-with-me flag does not affect the match`() {
        assertTrue(
            DocumentIds.isSameUserAndDrive(
                left = UserDrive(userId = 1, driveId = 5, sharedWithMe = true),
                right = UserDrive(userId = 1, driveId = 5, sharedWithMe = false),
            )
        )
    }

    //endregion
}
