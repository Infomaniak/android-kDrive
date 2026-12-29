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

import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.utils.Utils.ROOT_ID

data class SaveExternalState(
    val pickerDrive: DriveIdentity?,
    val destination: SaveDestination?,
)

data class UploadTarget(
    val userId: Int,
    val driveId: Int,
    val folderId: Int,
)

fun SaveDestination.isValidFor(pickerDrive: DriveIdentity?, isPublicShare: Boolean): Boolean {
    val picker = pickerDrive ?: return false
    return drive.userId == picker.userId && picker.userId > 0 &&
            drive.driveId > 0 &&
            folderId >= ROOT_ID &&
            folderName.isNotEmpty() &&
            (!isPublicShare || drive.driveId == picker.driveId)
}

fun uploadTarget(state: SaveExternalState, isPublicShare: Boolean): UploadTarget? {
    val destination = state.destination?.takeIf {
        it.isValidFor(state.pickerDrive, isPublicShare)
    } ?: return null

    return UploadTarget(
        userId = destination.drive.userId,
        driveId = destination.drive.driveId,
        folderId = destination.folderId,
    )
}

sealed interface SaveExternalEffect {
    data object PublicShareOtherDriveRejected : SaveExternalEffect
}

sealed interface SaveExternalEvent {
    data class Init(val source: SaveExternalSource) : SaveExternalEvent
    data class Restore(val state: SaveExternalState) : SaveExternalEvent
    data class DriveSelected(val drive: DriveIdentity) : SaveExternalEvent
    data class PickerOk(
        val destinationUserDrive: DriveIdentity?,
        val folderId: Int,
        val folderName: String?,
    ) : SaveExternalEvent

    data object PickerMalformed : SaveExternalEvent
    data object PickerCanceled : SaveExternalEvent
}

data class SaveExternalReduction(
    val state: SaveExternalState,
    val effect: SaveExternalEffect? = null,
)

class SaveExternalReducer(
    private val source: SaveExternalSource,
    private val isPublicShare: Boolean,
    private val environment: SaveExternalEnvironment,
) {

    fun reduce(state: SaveExternalState, event: SaveExternalEvent): SaveExternalReduction = when (event) {
        is SaveExternalEvent.Init -> SaveExternalReduction(
            resolveInitialState(event.source, environment, isPublicShare)
        )
        is SaveExternalEvent.Restore -> SaveExternalReduction(
            restoreState(event.state, source, environment, isPublicShare)
        )
        is SaveExternalEvent.DriveSelected -> reduceDriveSelected(state, event.drive)
        is SaveExternalEvent.PickerOk -> reducePickerOk(state, event)
        SaveExternalEvent.PickerMalformed -> SaveExternalReduction(state.copy(destination = null))
        SaveExternalEvent.PickerCanceled -> SaveExternalReduction(state)
    }

    private fun reduceDriveSelected(state: SaveExternalState, drive: DriveIdentity): SaveExternalReduction {
        if (drive.userId <= 0 || drive.driveId <= 0 || drive.sharedWithMe) {
            return SaveExternalReduction(state)
        }

        val pickerDrive = state.pickerDrive
        if (pickerDrive?.userId == drive.userId && pickerDrive.driveId == drive.driveId) {
            return SaveExternalReduction(state)
        }

        return SaveExternalReduction(state.copy(pickerDrive = drive, destination = null))
    }

    private fun reducePickerOk(state: SaveExternalState, event: SaveExternalEvent.PickerOk): SaveExternalReduction {
        val destination = event.destinationUserDrive?.let { drive ->
            event.folderName?.let { folderName ->
                SaveDestination(drive = drive, folderId = event.folderId, folderName = folderName)
            }
        } ?: return SaveExternalReduction(state.copy(destination = null))

        val isValid = destination.isValidFor(state.pickerDrive, isPublicShare)
        val effect = if (!isValid && isPublicShare && destination.isValidFor(state.pickerDrive, false)) {
            SaveExternalEffect.PublicShareOtherDriveRejected
        } else {
            null
        }

        return SaveExternalReduction(
            state = state.copy(destination = if (isValid) destination else null),
            effect = effect,
        )
    }
}

sealed interface SaveBlocker {
    data class Maintenance(val name: String) : SaveBlocker
    data object QuotaExceeded : SaveBlocker
}

fun saveBlocker(destDrive: Drive?): SaveBlocker? {
    if (destDrive == null) return null
    return when {
        destDrive.maintenance -> SaveBlocker.Maintenance(destDrive.name)
        destDrive.isDriveFull -> SaveBlocker.QuotaExceeded
        else -> null
    }
}
