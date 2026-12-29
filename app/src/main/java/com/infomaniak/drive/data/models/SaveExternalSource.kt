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

import com.infomaniak.drive.utils.Utils.ROOT_ID

private const val SHARE_SHEET_USER_ID = -1

data class SaveExternalDriveInfo(
    val identity: DriveIdentity,
    val name: String,
)

data class SaveExternalSource(
    val userId: Int,
    val driveId: Int,
    val folderId: Int,
    val currentUserId: Int,
    val currentDrive: SaveExternalDriveInfo?,
    val preference: SaveExternalPrefV2?,
)

data class SaveExternalEnvironment(
    val isUserConnected: (userId: Int) -> Boolean,
    val getDrive: (userId: Int, driveId: Int, sharedWithMe: Boolean?) -> SaveExternalDriveInfo?,
    val getFirstMemberDrive: (userId: Int) -> SaveExternalDriveInfo?,
    val getFolderName: (drive: DriveIdentity, folderId: Int) -> String?,
)

fun resolveInitialState(
    source: SaveExternalSource,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveExternalState = when {
    source.userId == SHARE_SHEET_USER_ID -> resolveShareSheetSource(source, environment, isPublicShare)
    source.folderId >= ROOT_ID -> resolveExplicitFolderSource(source, environment, isPublicShare)
    else -> resolveExplicitSourceWithoutFolder(source, environment, isPublicShare)
}

fun restoreState(
    state: SaveExternalState,
    source: SaveExternalSource,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveExternalState {
    val restoredPickerDrive = state.pickerDrive
    val pickerDrive = restoredPickerDrive?.let {
        environment.connectedMemberDrive(it.userId, it.driveId)
    }

    if (pickerDrive == null) return resolveInitialState(source, environment, isPublicShare)

    return SaveExternalState(
        pickerDrive = pickerDrive.identity,
        destination = state.destination?.validatedDestination(pickerDrive.identity, environment, isPublicShare),
    )
}

private fun resolveShareSheetSource(
    source: SaveExternalSource,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveExternalState {
    val preference = source.preference ?: return fallbackState(source, environment)
    val pickerDrive = environment.connectedMemberDrive(preference.userId, preference.pickerDriveId)
        ?: return fallbackState(source, environment)

    return SaveExternalState(
        pickerDrive = pickerDrive.identity,
        destination = preference.destination?.validatedDestination(pickerDrive.identity, environment, isPublicShare),
    )
}

private fun resolveExplicitFolderSource(
    source: SaveExternalSource,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveExternalState {
    if (source.userId <= 0 || !environment.isUserConnected(source.userId)) {
        return fallbackState(source, environment)
    }

    val argumentDrive = environment.getDrive(source.userId, source.driveId, null)
        ?: return fallbackState(source, environment)
    val memberDrive = environment.connectedMemberDrive(source.userId, source.driveId)

    if (memberDrive != null) {
        val destination = memberDrive.toDestination(source.folderId, environment)
            ?: environment.getFolderName(memberDrive.identity.copy(sharedWithMe = true), source.folderId)
                ?.takeIf { it.isNotEmpty() }
                ?.let { folderName -> SaveDestination(memberDrive.identity, source.folderId, folderName) }
        return SaveExternalState(
            pickerDrive = memberDrive.identity,
            destination = destination?.validatedDestination(memberDrive.identity, environment, isPublicShare),
        )
    }

    if (!argumentDrive.identity.sharedWithMe) return fallbackState(source, environment)

    val currentPickerDrive = source.currentDrive
        ?.takeIf { source.currentUserId == source.userId }
        ?.let { environment.connectedMemberDrive(source.userId, it.identity.driveId) }
    val pickerDrive = currentPickerDrive ?: environment.firstConnectedMemberDrive(source.userId)
        ?: return fallbackState(source, environment)

    return SaveExternalState(
        pickerDrive = pickerDrive.identity,
        destination = argumentDrive.toDestination(source.folderId, environment)
            ?.validatedDestination(pickerDrive.identity, environment, isPublicShare),
    )
}

private fun resolveExplicitSourceWithoutFolder(
    source: SaveExternalSource,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveExternalState {
    val pickerDrive = environment.connectedMemberDrive(source.userId, source.driveId)
        ?: return fallbackState(source, environment)
    val preference = source.preference?.takeIf {
        it.userId == source.userId && it.pickerDriveId == source.driveId
    }

    return SaveExternalState(
        pickerDrive = pickerDrive.identity,
        destination = preference?.destination?.validatedDestination(pickerDrive.identity, environment, isPublicShare),
    )
}

private fun fallbackState(source: SaveExternalSource, environment: SaveExternalEnvironment): SaveExternalState {
    val currentDrive = source.currentDrive ?: return SaveExternalState(null, null)
    val pickerDrive = environment.connectedMemberDrive(source.currentUserId, currentDrive.identity.driveId)
        ?: return SaveExternalState(null, null)
    return SaveExternalState(pickerDrive.identity, null)
}

private fun SaveExternalEnvironment.connectedMemberDrive(userId: Int, driveId: Int): SaveExternalDriveInfo? {
    if (userId <= 0 || driveId <= 0 || !isUserConnected(userId)) return null
    return getDrive(userId, driveId, false)
}

private fun SaveExternalEnvironment.firstConnectedMemberDrive(userId: Int): SaveExternalDriveInfo? {
    if (userId <= 0 || !isUserConnected(userId)) return null
    return getFirstMemberDrive(userId)
}

private fun SaveExternalDriveInfo.toDestination(
    folderId: Int,
    environment: SaveExternalEnvironment,
): SaveDestination? {
    val folderName = if (folderId == ROOT_ID) {
        name.ifEmpty { "/" }
    } else {
        environment.getFolderName(identity, folderId)?.takeIf { it.isNotEmpty() } ?: return null
    }
    return SaveDestination(drive = identity, folderId = folderId, folderName = folderName)
}

private fun SaveDestination.validatedDestination(
    pickerDrive: DriveIdentity,
    environment: SaveExternalEnvironment,
    isPublicShare: Boolean,
): SaveDestination? {
    if (!isValidFor(pickerDrive, isPublicShare)) return null
    return takeIf { environment.getDrive(drive.userId, drive.driveId, null) != null }
}
