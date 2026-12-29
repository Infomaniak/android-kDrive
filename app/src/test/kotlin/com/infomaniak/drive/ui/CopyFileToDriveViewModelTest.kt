/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui

import com.infomaniak.drive.data.models.UserDrive
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CopyFileToDriveViewModelTest {

    @Test
    fun `copy destination accepts only the selected user and drive`() {
        assertTrue(isCopyDestinationConsistent(UserDrive(USER_ID, DRIVE_ID), USER_ID, DRIVE_ID))
        assertFalse(isCopyDestinationConsistent(UserDrive(OTHER_USER_ID, DRIVE_ID), USER_ID, DRIVE_ID))
        assertFalse(isCopyDestinationConsistent(UserDrive(USER_ID, OTHER_DRIVE_ID), USER_ID, DRIVE_ID))
        assertFalse(isCopyDestinationConsistent(null, USER_ID, DRIVE_ID))
    }

    @Test
    fun `copy destination identity ignores display name and shared flag`() {
        val destination = UserDrive(
            userId = USER_ID,
            driveId = DRIVE_ID,
            sharedWithMe = true,
            driveName = "A different display name",
        )

        assertTrue(isCopyDestinationConsistent(destination, USER_ID, DRIVE_ID))
    }

    companion object {
        private const val USER_ID = 1
        private const val OTHER_USER_ID = 2
        private const val DRIVE_ID = 10
        private const val OTHER_DRIVE_ID = 20
    }
}
