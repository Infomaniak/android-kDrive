/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.SavedStateHandle
import com.infomaniak.drive.data.models.DriveIdentity
import com.infomaniak.drive.data.models.SaveExternalEnvironment
import com.infomaniak.drive.data.models.SaveExternalEvent
import com.infomaniak.drive.data.models.SaveExternalSource
import com.infomaniak.drive.data.models.SaveExternalState
import com.infomaniak.drive.data.models.drive.Drive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SaveExternalFilesViewModelTest {

    @BeforeEach
    fun setUp() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
    }

    @AfterEach
    fun tearDown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun `initialization replays picker and drive events in their original order`() {
        val viewModel = SaveExternalFilesViewModel(SavedStateHandle())
        val driveB = drive(DRIVE_B)
        viewModel.startInitialization()
        viewModel.dispatch(
            SaveExternalEvent.PickerOk(DriveIdentity(USER_ID, DRIVE_B, false), FOLDER_ID, "Folder"),
        )
        viewModel.dispatch(SaveExternalEvent.DriveSelected(driveB.toIdentity()), driveB)

        val result = viewModel.applyInitialization(initialState(), source(), environment(), isPublicShare = false)

        assertEquals(DriveIdentity(USER_ID, DRIVE_B, false), result.state.pickerDrive)
        assertNull(result.state.destination)
        assertSame(driveB, result.selectedDrive)
    }

    @Test
    fun `initialization reconciles a drive selected by a restored dialog`() {
        val viewModel = SaveExternalFilesViewModel(SavedStateHandle())
        val driveB = drive(DRIVE_B)
        viewModel.startInitialization()
        viewModel.dispatch(SaveExternalEvent.DriveSelected(driveB.toIdentity()), driveB)

        val result = viewModel.applyInitialization(initialState(), source(), environment(), isPublicShare = false)

        assertEquals(DriveIdentity(USER_ID, DRIVE_B, false), result.state.pickerDrive)
        assertNull(result.state.destination)
        assertSame(driveB, result.selectedDrive)
    }

    private fun initialState() = SaveExternalState(
        pickerDrive = DriveIdentity(USER_ID, DRIVE_A, false),
        destination = null,
    )

    private fun source() = SaveExternalSource(
        userId = USER_ID,
        driveId = DRIVE_A,
        folderId = -1,
        currentUserId = USER_ID,
        currentDrive = null,
        preference = null,
    )

    private fun environment() = SaveExternalEnvironment(
        isUserConnected = { true },
        getDrive = { _, _, _ -> null },
        getFirstMemberDrive = { null },
        getFolderName = { _, _ -> null },
    )

    private fun drive(driveId: Int) = Drive(id = driveId, userId = USER_ID, name = "Drive $driveId")

    private fun Drive.toIdentity() = DriveIdentity(userId, id, sharedWithMe)

    companion object {
        private const val USER_ID = 1
        private const val DRIVE_A = 10
        private const val DRIVE_B = 20
        private const val FOLDER_ID = 51
    }
}
