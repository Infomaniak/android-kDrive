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
import com.infomaniak.drive.utils.Utils.ROOT_ID

internal data class DriveDocument(val name: String, val id: Int)

/**
 * Pure helpers to parse and relate kDrive SAF document ids, kept free of Android/Realm
 * dependencies so they can be unit tested on the JVM.
 *
 * Document id formats:
 * - `userId`                          → user root
 * - `userId/-1`                       → My shares container
 * - `userId/-1/driveName@driveId/1`   → drive root inside My shares
 * - `userId/-2`                       → Shared with me container
 * - `userId/-2/driveName@driveId/fileId` → file inside Shared with me
 * - `userId/driveName@driveId/fileId` → flat file/folder inside a drive
 */
internal object DocumentIds {

    const val SEPARATOR = "/"
    const val DRIVE_SEPARATOR = "@"
    const val MY_SHARES_FOLDER_ID = -1
    const val SHARED_WITHME_FOLDER_ID = -2

    private val SHARED_URI_REGEX = Regex("\\d+/-\\d+/.+$DRIVE_SEPARATOR\\d+/\\d+")

    fun getUserId(documentId: String): String = documentId.substringBefore(SEPARATOR)

    fun getFileIdFromDocumentId(documentId: String): Int = documentId.substringAfterLast(SEPARATOR).toInt()

    fun getDriveFromDocId(documentId: String): DriveDocument {
        val parentDocumentId = documentId.substringBeforeLast(SEPARATOR)
        return if (documentId.contains(DRIVE_SEPARATOR)) {
            val drivePath = parentDocumentId.substringAfter(SEPARATOR)
            val driveName = drivePath.substringBeforeLast(DRIVE_SEPARATOR)
            val driveId = drivePath.substringAfterLast(DRIVE_SEPARATOR).toInt()
            DriveDocument(name = driveName, id = driveId)
        } else DriveDocument(name = "", id = -1)
    }

    fun comeFromSharedWithMe(documentId: String): Boolean =
        documentId.split(SEPARATOR).getOrNull(1) == SHARED_WITHME_FOLDER_ID.toString()

    /**
     * True when both drives belong to the same user and drive id, ignoring the shared-with-me
     * flag: the API scopes requests by user and drive only, so two drives with different flags
     * but the same ids target the same remote drive.
     */
    fun isSameUserAndDrive(left: UserDrive, right: UserDrive): Boolean =
        left.userId == right.userId && left.driveId == right.driveId

    fun isSharedUri(documentId: String): Boolean = documentId.matches(SHARED_URI_REGEX)

    fun createFileDocumentId(parentDocumentId: String, fileId: Int, parent: String? = null): String {
        val parentPath = if (parent == null) "" else "$parent$SEPARATOR"
        return parentDocumentId.substringBeforeLast(SEPARATOR) + SEPARATOR + parentPath + fileId.toString()
    }

    /**
     * True only when [documentId] lies strictly below [parentDocumentId] in the document id tree.
     * Refuses a blank parent: an unparsable id must never be treated as an ancestor.
     */
    fun isDocumentIdDescendantOf(parentDocumentId: String, documentId: String): Boolean {
        if (parentDocumentId.isBlank() || parentDocumentId == documentId) return false
        return documentId.startsWith("$parentDocumentId$SEPARATOR")
    }

    /**
     * True only when [childPath] is a strict descendant of [parentPath] among remote paths.
     * Refuses blank paths: a path missing from the cache must never grant access by accident.
     */
    fun isStrictPathDescendant(childPath: String, parentPath: String): Boolean {
        if (childPath.isBlank() || parentPath.isBlank() || childPath == parentPath) return false
        return childPath.startsWith(parentPath.trimEnd('/') + SEPARATOR)
    }

    fun computeDocumentType(documentId: String): CloudDocumentType {
        val userId = getUserId(documentId)
        if (documentId == userId) return CloudDocumentType.RootFolder

        val fileFolderId = getFileIdFromDocumentId(documentId)
        val isMySharesRoot = isSharedUri(documentId)
                && fileFolderId == ROOT_ID
                && documentId.split(SEPARATOR).getOrNull(1) == MY_SHARES_FOLDER_ID.toString()

        if (isMySharesRoot) return CloudDocumentType.DriveFromMySharesFolder

        return when (fileFolderId) {
            SHARED_WITHME_FOLDER_ID -> CloudDocumentType.SharedWithMeFolder
            MY_SHARES_FOLDER_ID -> CloudDocumentType.MySharesFolder
            ROOT_ID -> CloudDocumentType.DriveFolder
            else -> {
                val userDrive = UserDrive(
                    userId = userId.toInt(),
                    driveId = getDriveFromDocId(documentId).id,
                    sharedWithMe = comeFromSharedWithMe(documentId)
                )
                CloudDocumentType.FileOrFolder(fileFolderId, userDrive = userDrive)
            }
        }
    }

    /**
     * Relationship check for virtual container parents (everything but a FileOrFolder).
     *
     * Drive roots (`userId/driveName@driveId/1`) and drive roots inside My shares carry the root
     * fileId in their id, so the prefix to test is the drive segment itself; testing the full
     * document id would reject every direct child of such a root.
     */
    fun isChildOfVirtualContainer(parentDocumentId: String, documentId: String): Boolean =
        when (computeDocumentType(parentDocumentId)) {
            is CloudDocumentType.DriveFolder,
            is CloudDocumentType.DriveFromMySharesFolder,
            // The tested prefix drops the root fileId, so the root itself would otherwise
            // match its own prefix: refuse it explicitly. The parsed drive ids must also
            // match, otherwise a grant like "1/Team@5/1" would accept ids of another drive
            // (e.g. "1/Team@5/Other@9/42").
            -> parentDocumentId != documentId &&
                    isSameDriveInIds(parentDocumentId, documentId) &&
                    isDocumentIdDescendantOf(parentDocumentId.substringBeforeLast(SEPARATOR), documentId)

            else -> isDocumentIdDescendantOf(parentDocumentId, documentId)
        }

    private fun isSameDriveInIds(parentDocumentId: String, documentId: String): Boolean {
        // Deep or malformed ids cannot resolve a drive id: refuse them instead of crashing on
        // a client-supplied value.
        val parentDriveId = runCatching { getDriveFromDocId(parentDocumentId).id }.getOrNull() ?: return false
        val documentDriveId = runCatching { getDriveFromDocId(documentId).id }.getOrNull() ?: return false
        return parentDriveId == documentDriveId
    }
}
