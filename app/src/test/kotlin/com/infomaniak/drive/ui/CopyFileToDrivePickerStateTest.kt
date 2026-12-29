/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui

import androidx.lifecycle.SavedStateHandle
import com.infomaniak.drive.data.models.UserDrive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CopyFileToDrivePickerStateTest {

    @Test
    fun `deferred result survives process recreation and uses the persisted drive`() {
        val state = SavedStateHandle()
        val picker = CopyFileToDrivePickerState(state, USER_ID)
        picker.onFolderSelectionOpened(UserDrive(USER_ID, DRIVE_B))
        val selection = CopyFolderSelection(UserDrive(USER_ID, DRIVE_B), FOLDER_ID, "Folder")

        assertEquals(CopyFolderSelectionResult.DEFERRED, picker.onFolderSelected(selection, null))
        val restored = CopyFileToDrivePickerState(copy(state), USER_ID)

        assertEquals(DRIVE_B, restored.restoredDriveId(listOf(DRIVE_A, DRIVE_B)))
        val resolution = restored.resolvePendingFolderSelection(UserDrive(USER_ID, DRIVE_B))
        assertTrue(resolution?.accepted == true)
        assertEquals(selection, resolution?.selection)
        assertNull(restored.pendingFolderSelection)
    }

    @Test
    fun `deferred result is rejected when the restored drive differs`() {
        val picker = CopyFileToDrivePickerState(SavedStateHandle(), USER_ID)
        picker.onFolderSelectionOpened(UserDrive(USER_ID, DRIVE_A))
        val selection = CopyFolderSelection(UserDrive(USER_ID, DRIVE_A), FOLDER_ID, "Folder")
        assertEquals(CopyFolderSelectionResult.DEFERRED, picker.onFolderSelected(selection, null))

        val resolution = picker.resolvePendingFolderSelection(UserDrive(USER_ID, DRIVE_B))

        assertFalse(resolution?.accepted == true)
        assertNull(picker.pendingFolderSelection)
    }

    @Test
    fun `result is rejected immediately when it does not match the expected drive`() {
        val picker = CopyFileToDrivePickerState(SavedStateHandle(), USER_ID)
        picker.onFolderSelectionOpened(UserDrive(USER_ID, DRIVE_A))
        val selection = CopyFolderSelection(UserDrive(USER_ID, DRIVE_B), FOLDER_ID, "Folder")

        assertEquals(CopyFolderSelectionResult.REJECTED, picker.onFolderSelected(selection, null))
        assertNull(picker.pendingFolderSelection)
    }

    private fun copy(state: SavedStateHandle) = SavedStateHandle(
        state.keys().associateWith { state.get<Any?>(it) }
    )

    companion object {
        private const val USER_ID = 1
        private const val DRIVE_A = 10
        private const val DRIVE_B = 20
        private const val FOLDER_ID = 51
    }
}
