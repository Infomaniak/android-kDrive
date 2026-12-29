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
package com.infomaniak.drive.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.utils.Utils.ROOT_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FOLDER_ID_KEY = "copyFileToDriveFolderId"
private const val FOLDER_NAME_KEY = "copyFileToDriveFolderName"

fun isCopyDestinationConsistent(dest: UserDrive?, expectedUserId: Int, expectedDriveId: Int): Boolean =
    dest != null && dest.userId == expectedUserId && dest.driveId == expectedDriveId

private fun Drive.toUserDrive(userId: Int) = UserDrive(
    userId = userId,
    driveId = id,
    sharedWithMe = sharedWithMe,
)

class CopyFileToDriveViewModel(val savedStateHandle: SavedStateHandle) : ViewModel() {
    val sourceFile = MutableSharedFlow<File?>()
    val hasMultipleDrives = MutableStateFlow(false)

    private val _selectedDrive = MutableStateFlow<Drive?>(null)
    val selectedDrive = _selectedDrive.asStateFlow()

    private val userId: Int
        inline get() = savedStateHandle[CopyFileToDriveActivityArgs::userId.name] ?: -1

    private val sourceDriveId: Int
        inline get() = savedStateHandle[CopyFileToDriveActivityArgs::sourceDriveId.name] ?: -1

    private val fileId: Int
        inline get() = savedStateHandle[CopyFileToDriveActivityArgs::fileId.name] ?: -1

    private val pickerState = CopyFileToDrivePickerState(savedStateHandle, userId)
    private val _pickerResultRejected = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val pickerResultRejected: SharedFlow<Unit> = _pickerResultRejected.asSharedFlow()

    private val folderId = MutableStateFlow(savedStateHandle.get<Int?>(FOLDER_ID_KEY))
    private val _selectedFolderName = MutableStateFlow(savedStateHandle.get<String?>(FOLDER_NAME_KEY))
    val selectedFolderName: StateFlow<String?> = _selectedFolderName.asStateFlow()

    val canCopy: StateFlow<Boolean> = combine(_selectedDrive, folderId) { drive, folderId ->
        drive != null && folderId != null
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    init {
        loadSourceFile()
        loadSelectedDrive()
    }

    fun onFolderSelectionOpened(drive: Drive) {
        pickerState.onFolderSelectionOpened(drive.toUserDrive(userId))
    }

    fun onDriveSelected(drive: Drive) {
        val driveWasMissing = _selectedDrive.value == null
        val driveChanged = !isSameDrive(drive)
        if (driveChanged) clearFolderSelection()
        _selectedDrive.value = drive
        pickerState.onDriveSelected(drive.toUserDrive(userId))
        if (driveWasMissing || driveChanged) resolvePendingFolderSelection()
    }

    fun onFolderSelected(destinationUserDrive: UserDrive?, folderId: Int, folderName: String): Boolean {
        val selection = CopyFolderSelection(destinationUserDrive, folderId, folderName)
        return when (pickerState.onFolderSelected(selection, _selectedDrive.value?.toUserDrive(userId))) {
            CopyFolderSelectionResult.ACCEPTED -> applyFolderSelection(selection)
            CopyFolderSelectionResult.DEFERRED -> true
            CopyFolderSelectionResult.REJECTED -> false
        }
    }

    fun getCopyDestination(): CopyDestination? {
        val drive = _selectedDrive.value ?: return null
        val folderId = folderId.value ?: return null

        return CopyDestination(folderId = folderId, folderName = selectedFolderName.value, driveId = drive.id)
    }

    private fun isSameDrive(drive: Drive): Boolean {
        val selectedDrive = _selectedDrive.value
        return if (selectedDrive != null) {
            selectedDrive.id == drive.id
        } else {
            pickerState.expectedDrive?.let { it.userId == userId && it.driveId == drive.id } == true
        }
    }

    private fun applyFolderSelection(selection: CopyFolderSelection): Boolean {
        val drive = _selectedDrive.value ?: return false
        if (!isCopyDestinationConsistent(selection.destinationUserDrive, userId, drive.id)) return false

        folderId.value = selection.folderId
        savedStateHandle[FOLDER_ID_KEY] = selection.folderId
        val folderName = selection.folderName.takeIf { it.isNotEmpty() }
            ?: if (selection.folderId == ROOT_ID) drive.name else null
        _selectedFolderName.value = folderName
        savedStateHandle[FOLDER_NAME_KEY] = folderName
        return true
    }

    private fun resolvePendingFolderSelection() {
        val resolution = pickerState.resolvePendingFolderSelection(_selectedDrive.value?.toUserDrive(userId)) ?: return
        if (!resolution.accepted || !applyFolderSelection(resolution.selection)) {
            _pickerResultRejected.tryEmit(Unit)
        }
    }

    private fun clearFolderSelection() {
        folderId.value = null
        _selectedFolderName.value = null
        savedStateHandle.remove<Int>(FOLDER_ID_KEY)
        savedStateHandle.remove<String>(FOLDER_NAME_KEY)
    }

    private fun loadSourceFile() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (fileId == -1 || sourceDriveId == -1 || userId == -1) sourceFile.emit(null)

                val isSourceSharedWithMe = DriveInfosController.getDrive(driveId = sourceDriveId)?.sharedWithMe == true
                val sourceUserDrive = UserDrive(userId = userId, driveId = sourceDriveId, sharedWithMe = isSourceSharedWithMe)

                sourceFile.emit(FileController.getFileByUidOrId(fileId, sourceUserDrive))
            }
        }
    }

    private fun loadSelectedDrive() {
        viewModelScope.launch {
            val eligibleDrives = withContext(Dispatchers.IO) {
                DriveInfosController.getEligibleDestinationDrives(
                    userId = userId,
                    excludedDriveId = sourceDriveId,
                    sharedWithMe = false,
                )
            }
            hasMultipleDrives.emit(eligibleDrives.size > 1)
            val expected = pickerState.expectedDrive
            val restoredDriveId = pickerState.restoredDriveId(eligibleDrives.map { it.id })
            val restoredDrive = eligibleDrives.firstOrNull { it.id == restoredDriveId }
            val previousDriveId = _selectedDrive.value?.id ?: expected?.driveId
            if (previousDriveId != restoredDrive?.id) clearFolderSelection()
            _selectedDrive.emit(restoredDrive)
            if (restoredDrive != null) {
                pickerState.onDriveSelected(restoredDrive.toUserDrive(userId))
            } else {
                pickerState.clearExpectedDrive()
            }
            if (pickerState.pendingFolderSelection != null && expected == null) {
                pickerState.clearPendingFolderSelection()
                _pickerResultRejected.tryEmit(Unit)
            } else {
                resolvePendingFolderSelection()
            }
        }
    }

    data class CopyDestination(val folderId: Int, val folderName: String?, val driveId: Int)
}
