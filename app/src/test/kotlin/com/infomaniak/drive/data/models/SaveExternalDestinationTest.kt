/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.data.models

import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.utils.Utils.ROOT_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SaveExternalDestinationTest {

    @Test
    fun `issue 1737 shared destination remains eligible outside public share`() {
        val reduction = reducer().reduce(
            SaveExternalState(pickerDrive = driveA, destination = null),
            SaveExternalEvent.PickerOk(identity(DRIVE_B, sharedWithMe = true), FOLDER_ID, "X"),
        )

        assertEquals(UploadTarget(USER_A, DRIVE_B, FOLDER_ID), uploadTarget(reduction.state, isPublicShare = false))
    }

    @Test
    fun `public share upload target uses destination ids and rejects another drive`() {
        val validState = SaveExternalState(
            pickerDrive = driveA,
            destination = destination(sharedWithMe = true),
        )
        val invalidState = SaveExternalState(
            pickerDrive = driveA,
            destination = destination(driveId = DRIVE_B),
        )

        assertEquals(UploadTarget(USER_A, DRIVE_A, FOLDER_ID), uploadTarget(validState, isPublicShare = true))
        assertNull(uploadTarget(invalidState, isPublicShare = true))
    }

    @Test
    fun `public share target rejects invalid user drive and folder ids`() {
        val invalidDestinations = listOf(
            destination(userId = USER_B),
            destination(driveId = 0),
            destination(folderId = ROOT_ID - 1),
        )

        invalidDestinations.forEach { destination ->
            val state = SaveExternalState(pickerDrive = driveA, destination = destination)
            assertNull(uploadTarget(state, isPublicShare = true))
        }
    }

    @Test
    fun `selecting another drive clears the destination`() {
        val newPickerDrive = identity(DRIVE_B)

        val reduction = reducer().reduce(initialState, SaveExternalEvent.DriveSelected(newPickerDrive))

        assertEquals(SaveExternalState(newPickerDrive, null), reduction.state)
    }

    @Test
    fun `selecting the same drive leaves the existing identity untouched`() {
        val reduction = reducer().reduce(initialState, SaveExternalEvent.DriveSelected(identity(DRIVE_A)))

        assertEquals(initialState, reduction.state)
    }

    @Test
    fun `selecting an external drive is rejected`() {
        val reduction = reducer().reduce(
            initialState,
            SaveExternalEvent.DriveSelected(identity(DRIVE_B, sharedWithMe = true)),
        )

        assertEquals(initialState, reduction.state)
    }

    @Test
    fun `canceling the picker is a no op`() {
        val reduction = reducer().reduce(initialState, SaveExternalEvent.PickerCanceled)

        assertEquals(initialState, reduction.state)
    }

    @Test
    fun `malformed or drive less picker results clear the destination`() {
        val malformed = reducer().reduce(initialState, SaveExternalEvent.PickerMalformed)
        val missingDrive = reducer().reduce(
            initialState,
            SaveExternalEvent.PickerOk(null, FOLDER_ID, "X"),
        )

        assertNull(malformed.state.destination)
        assertNull(missingDrive.state.destination)
        assertEquals(driveA, malformed.state.pickerDrive)
        assertEquals(driveA, missingDrive.state.pickerDrive)
    }

    @Test
    fun `picker results validate user folder id and name`() {
        val differentUser = reducer().reduce(
            initialState,
            SaveExternalEvent.PickerOk(identity(DRIVE_A, userId = USER_B), FOLDER_ID, "X"),
        )
        val invalidFolder = reducer().reduce(
            initialState,
            SaveExternalEvent.PickerOk(identity(DRIVE_A), ROOT_ID - 1, "X"),
        )
        val emptyName = reducer().reduce(
            initialState,
            SaveExternalEvent.PickerOk(identity(DRIVE_A), FOLDER_ID, ""),
        )
        val root = reducer().reduce(
            initialState,
            SaveExternalEvent.PickerOk(identity(DRIVE_A), ROOT_ID, "Root"),
        )

        assertNull(differentUser.state.destination)
        assertNull(invalidFolder.state.destination)
        assertNull(emptyName.state.destination)
        assertEquals(ROOT_ID, root.state.destination?.folderId)
    }

    @Test
    fun `public share rejects other drives regardless of their shared flag`() {
        listOf(false, true).forEach { sharedWithMe ->
            val reduction = reducer(isPublicShare = true).reduce(
                SaveExternalState(pickerDrive = driveA, destination = null),
                SaveExternalEvent.PickerOk(identity(DRIVE_B, sharedWithMe = sharedWithMe), FOLDER_ID, "X"),
            )

            assertNull(reduction.state.destination)
            assertEquals(SaveExternalEffect.PublicShareOtherDriveRejected, reduction.effect)
        }
    }

    @Test
    fun `public share accepts a shared folder belonging to the picker drive`() {
        val reduction = reducer(isPublicShare = true).reduce(
            SaveExternalState(pickerDrive = driveA, destination = null),
            SaveExternalEvent.PickerOk(identity(DRIVE_A, sharedWithMe = true), FOLDER_ID, "X"),
        )

        assertNull(reduction.effect)
        assertEquals(UploadTarget(USER_A, DRIVE_A, FOLDER_ID), uploadTarget(reduction.state, isPublicShare = true))
    }

    @Test
    fun `save blocker prioritizes maintenance over quota`() {
        val maintenance = Drive(name = "Drive A", maintenance = true, usedSize = 10, size = 10)
        val full = Drive(usedSize = 10, size = 10)
        val available = Drive(usedSize = 0, size = 10)

        assertNull(saveBlocker(null))
        assertEquals(SaveBlocker.Maintenance("Drive A"), saveBlocker(maintenance))
        assertEquals(SaveBlocker.QuotaExceeded, saveBlocker(full))
        assertNull(saveBlocker(available))
    }

    private fun reducer(isPublicShare: Boolean = false) = SaveExternalReducer(
        source = SaveExternalSource(
            userId = USER_A,
            driveId = DRIVE_A,
            folderId = -1,
            currentUserId = USER_A,
            currentDrive = null,
            preference = null,
        ),
        isPublicShare = isPublicShare,
        environment = SaveExternalEnvironment(
            isUserConnected = { true },
            getDrive = { _, _, _ -> null },
            getFirstMemberDrive = { null },
            getFolderName = { _, _ -> null },
        ),
    )

    private fun identity(
        driveId: Int,
        userId: Int = USER_A,
        sharedWithMe: Boolean = false,
    ) = DriveIdentity(userId, driveId, sharedWithMe)

    private fun destination(
        driveId: Int = DRIVE_A,
        userId: Int = USER_A,
        sharedWithMe: Boolean = false,
        folderId: Int = FOLDER_ID,
        folderName: String = "X",
    ) = SaveDestination(identity(driveId, userId, sharedWithMe), folderId, folderName)

    companion object {
        private const val USER_A = 1
        private const val USER_B = 2
        private const val DRIVE_A = 10
        private const val DRIVE_B = 20
        private const val FOLDER_ID = 51

        private val driveA = DriveIdentity(USER_A, DRIVE_A, sharedWithMe = false)
        private val initialState = SaveExternalState(
            pickerDrive = driveA,
            destination = SaveDestination(driveA, FOLDER_ID, "X"),
        )
    }
}
