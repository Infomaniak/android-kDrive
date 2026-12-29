/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.data.models

import com.infomaniak.drive.utils.Utils.ROOT_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SaveDestinationTest {

    @Test
    fun `codec round trip preserves the complete destination identity`() {
        val pref = SaveExternalPrefV2(
            userId = USER_ID,
            pickerDriveId = DRIVE_ID,
            destination = SaveDestination(
                drive = DriveIdentity(USER_ID, SHARED_DRIVE_ID, sharedWithMe = true),
                folderId = FOLDER_ID,
                folderName = "Reports",
            ),
        )

        assertEquals(pref, SaveExternalPrefV2Codec.decode(SaveExternalPrefV2Codec.encode(pref)))
    }

    @Test
    fun `codec ignores unknown keys`() {
        val raw = """{"version":2,"userId":1,"pickerDriveId":10,"destination":null,"futureKey":true}"""

        assertEquals(SaveExternalPrefV2(USER_ID, DRIVE_ID, null), SaveExternalPrefV2Codec.decode(raw))
    }

    @Test
    fun `codec ignores an unsupported version`() {
        val raw = """{"version":3,"userId":1,"pickerDriveId":10,"destination":null}"""

        assertNull(SaveExternalPrefV2Codec.decode(raw))
    }

    @Test
    fun `codec returns null for garbage or missing input`() {
        assertNull(SaveExternalPrefV2Codec.decode("not json"))
        assertNull(SaveExternalPrefV2Codec.decode(null))
    }

    @Test
    fun `legacy migration resolves a folder in the member drive`() {
        var folderRequest: Triple<Int, Int, Int>? = null

        val pref = migrate(
            getFolderName = { userId, driveId, folderId ->
                folderRequest = Triple(userId, driveId, folderId)
                "Reports"
            },
        )

        assertEquals(
            SaveExternalPrefV2(
                userId = USER_ID,
                pickerDriveId = DRIVE_ID,
                destination = SaveDestination(
                    drive = DriveIdentity(USER_ID, DRIVE_ID, sharedWithMe = false),
                    folderId = FOLDER_ID,
                    folderName = "Reports",
                ),
            ),
            pref,
        )
        assertEquals(Triple(USER_ID, DRIVE_ID, FOLDER_ID), folderRequest)
    }

    @Test
    fun `legacy migration rejects a folder absent from the non shared resolver`() {
        val pref = migrate(getFolderName = { _, _, _ -> null })

        assertNull(pref)
    }

    @Test
    fun `legacy migration uses the drive name at root without a folder lookup`() {
        val pref = migrate(
            folderId = ROOT_ID,
            getMemberDriveName = { _, _ -> "Drive A" },
            getFolderName = { _, _, _ -> error("The root folder must not be looked up") },
        )

        assertEquals("Drive A", pref?.destination?.folderName)
        assertEquals(ROOT_ID, pref?.destination?.folderId)
    }

    @Test
    fun `legacy migration falls back to slash for an empty root drive name`() {
        val pref = migrate(
            folderId = ROOT_ID,
            getMemberDriveName = { _, _ -> "" },
            getFolderName = { _, _, _ -> error("The root folder must not be looked up") },
        )

        assertEquals("/", pref?.destination?.folderName)
    }

    @Test
    fun `legacy migration rejects an external or unknown member drive`() {
        val driveRoles = mapOf(DRIVE_ID to false, SHARED_DRIVE_ID to true)
        val getMemberDriveName: (Int, Int) -> String? = { _, driveId ->
            when (driveRoles[driveId]) {
                false -> "Drive A"
                else -> null
            }
        }

        val externalDrive = migrate(driveId = SHARED_DRIVE_ID, getMemberDriveName = getMemberDriveName)
        val unknownDrive = migrate(driveId = UNKNOWN_DRIVE_ID, getMemberDriveName = getMemberDriveName)

        assertNull(externalDrive)
        assertNull(unknownDrive)
    }

    @Test
    fun `legacy migration rejects a disconnected user before resolving drives`() {
        var driveLookups = 0

        val pref = migrate(
            isUserConnected = { false },
            getMemberDriveName = { _, _ ->
                driveLookups++
                "Drive A"
            },
        )

        assertNull(pref)
        assertEquals(0, driveLookups)
    }

    @Test
    fun `legacy migration rejects invalid identifiers`() {
        assertNull(migrate(userId = 0))
        assertNull(migrate(driveId = 0))
        assertNull(migrate(folderId = ROOT_ID - 1))
    }

    private fun migrate(
        userId: Int = USER_ID,
        driveId: Int = DRIVE_ID,
        folderId: Int = FOLDER_ID,
        isUserConnected: (Int) -> Boolean = { true },
        getMemberDriveName: (Int, Int) -> String? = { _, _ -> "Drive A" },
        getFolderName: (Int, Int, Int) -> String? = { _, _, _ -> "Reports" },
    ): SaveExternalPrefV2? = migrateLegacyPref(
        userId = userId,
        driveId = driveId,
        folderId = folderId,
        isUserConnected = isUserConnected,
        getMemberDriveName = getMemberDriveName,
        getFolderName = getFolderName,
    )

    companion object {
        private const val USER_ID = 1
        private const val DRIVE_ID = 10
        private const val SHARED_DRIVE_ID = 20
        private const val UNKNOWN_DRIVE_ID = 999
        private const val FOLDER_ID = 51
    }
}
