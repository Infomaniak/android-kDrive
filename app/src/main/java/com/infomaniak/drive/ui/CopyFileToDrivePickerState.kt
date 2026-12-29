/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui

import android.os.Parcelable
import androidx.lifecycle.SavedStateHandle
import com.infomaniak.drive.data.models.UserDrive
import kotlinx.parcelize.Parcelize

@Parcelize
internal data class CopyFolderSelection(
    val destinationUserDrive: UserDrive?,
    val folderId: Int,
    val folderName: String,
) : Parcelable

internal enum class CopyFolderSelectionResult {
    ACCEPTED,
    DEFERRED,
    REJECTED,
}

internal data class CopyFolderSelectionResolution(
    val selection: CopyFolderSelection,
    val accepted: Boolean,
)

internal class CopyFileToDrivePickerState(
    private val savedStateHandle: SavedStateHandle,
    private val userId: Int,
) {

    var expectedDrive: UserDrive? = savedStateHandle.get(SELECTED_DRIVE_KEY)
        private set

    var pendingFolderSelection: CopyFolderSelection? = savedStateHandle.get(PENDING_FOLDER_SELECTION_KEY)
        private set

    fun onFolderSelectionOpened(drive: UserDrive) {
        persistDriveIdentity(drive)
        clearPendingFolderSelection()
    }

    fun onDriveSelected(drive: UserDrive) {
        persistDriveIdentity(drive)
    }

    fun onFolderSelected(
        selection: CopyFolderSelection,
        selectedDrive: UserDrive?,
    ): CopyFolderSelectionResult {
        clearPendingFolderSelection()
        if (selectedDrive != null) {
            return if (isConsistent(selection.destinationUserDrive, selectedDrive)) {
                CopyFolderSelectionResult.ACCEPTED
            } else {
                CopyFolderSelectionResult.REJECTED
            }
        }

        val expected = expectedDrive ?: return CopyFolderSelectionResult.REJECTED
        if (!isConsistent(selection.destinationUserDrive, expected)) return CopyFolderSelectionResult.REJECTED
        pendingFolderSelection = selection
        savedStateHandle[PENDING_FOLDER_SELECTION_KEY] = selection
        return CopyFolderSelectionResult.DEFERRED
    }

    fun resolvePendingFolderSelection(selectedDrive: UserDrive?): CopyFolderSelectionResolution? {
        val selection = pendingFolderSelection ?: return null
        clearPendingFolderSelection()
        val accepted = selectedDrive != null && isConsistent(selection.destinationUserDrive, selectedDrive)
        return CopyFolderSelectionResolution(selection, accepted)
    }

    fun restoredDriveId(eligibleDriveIds: List<Int>): Int? {
        val expected = expectedDrive
        return eligibleDriveIds.firstOrNull { driveId ->
            expected?.let { it.userId == userId && it.driveId == driveId } == true
        } ?: eligibleDriveIds.firstOrNull()
    }

    fun clearExpectedDrive() {
        expectedDrive = null
        savedStateHandle.remove<UserDrive>(SELECTED_DRIVE_KEY)
    }

    fun clearPendingFolderSelection() {
        pendingFolderSelection = null
        savedStateHandle.remove<CopyFolderSelection>(PENDING_FOLDER_SELECTION_KEY)
    }

    private fun persistDriveIdentity(drive: UserDrive) {
        expectedDrive = drive
        savedStateHandle[SELECTED_DRIVE_KEY] = drive
    }

    private fun isConsistent(destination: UserDrive?, expectedDrive: UserDrive): Boolean =
        expectedDrive.userId == userId && isCopyDestinationConsistent(destination, userId, expectedDrive.driveId)

    companion object {
        private const val SELECTED_DRIVE_KEY = "copyFileToDriveSelectedDrive"
        private const val PENDING_FOLDER_SELECTION_KEY = "copyFileToDrivePendingFolderSelection"
    }
}
