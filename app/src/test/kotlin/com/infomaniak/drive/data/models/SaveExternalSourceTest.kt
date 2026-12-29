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

class SaveExternalSourceTest {

    @Test
    fun `report collision resolves the own folder when shared cache has the same id`() {
        val sharedDriveB = SaveExternalDriveInfo(
            identity = DriveIdentity(USER_A, DRIVE_B, sharedWithMe = true),
            name = "Shared drive B",
        )
        val state = resolveInitialState(
            source(driveId = DRIVE_A, folderId = FOLDER_ID),
            environment(
                drives = listOf(driveA, sharedDriveB),
                folderNames = mapOf(
                    (driveA.identity to FOLDER_ID) to "Own folder",
                    (sharedDriveB.identity to FOLDER_ID) to "Shared folder",
                ),
            ),
            isPublicShare = false,
        )

        assertEquals(SaveDestination(driveA.identity, FOLDER_ID, "Own folder"), state.destination)
        assertEquals(UploadTarget(USER_A, DRIVE_A, FOLDER_ID), uploadTarget(state, isPublicShare = false))
    }

    @Test
    fun `share sheet restores a valid versioned preference`() {
        val state = resolveInitialState(
            source(userId = SHARE_SHEET_USER_ID, preference = preference()),
            environment(),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveA.identity, destinationB), state)
    }

    @Test
    fun `share sheet falls back when the preference drive is not a member drive`() {
        val state = resolveInitialState(
            source(
                userId = SHARE_SHEET_USER_ID,
                preference = preference(pickerDriveId = DRIVE_EXTERNAL),
            ),
            environment(),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveA.identity, null), state)
    }

    @Test
    fun `matching preference is accepted outside public share and rejected inside it`() {
        val source = source(folderId = -1, preference = preference())

        val regularState = resolveInitialState(source, environment(), isPublicShare = false)
        val publicState = resolveInitialState(source, environment(), isPublicShare = true)

        assertEquals(destinationB, regularState.destination)
        assertNull(publicState.destination)
        assertEquals(driveA.identity, publicState.pickerDrive)
    }

    @Test
    fun `non matching preference is ignored for explicit arguments`() {
        val state = resolveInitialState(
            source(folderId = -1, preference = preference(pickerDriveId = DRIVE_B)),
            environment(),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveA.identity, null), state)
    }

    @Test
    fun `explicit member drive resolves its folder destination`() {
        val state = resolveInitialState(
            source(folderId = FOLDER_ID),
            environment(folderNames = mapOf(driveA.identity to FOLDER_ID to "Reports")),
            isPublicShare = false,
        )

        assertEquals(
            SaveExternalState(
                pickerDrive = driveA.identity,
                destination = SaveDestination(driveA.identity, FOLDER_ID, "Reports"),
            ),
            state,
        )
    }

    @Test
    fun `explicit member folder in shared cache keeps the member identity`() {
        val sharedIdentity = driveA.identity.copy(sharedWithMe = true)

        val state = resolveInitialState(
            source(folderId = FOLDER_ID),
            environment(folderNames = mapOf((sharedIdentity to FOLDER_ID) to "Shared cache folder")),
            isPublicShare = false,
        )

        assertEquals(
            SaveExternalState(
                pickerDrive = driveA.identity,
                destination = SaveDestination(driveA.identity, FOLDER_ID, "Shared cache folder"),
            ),
            state,
        )
    }

    @Test
    fun `explicit member folder shared cache lookup is scoped to the same drive`() {
        val otherDriveSharedIdentity = driveB.identity.copy(sharedWithMe = true)

        val state = resolveInitialState(
            source(folderId = FOLDER_ID),
            environment(folderNames = mapOf((otherDriveSharedIdentity to FOLDER_ID) to "Other drive folder")),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveA.identity, null), state)
    }

    @Test
    fun `explicit external drive keeps its destination and uses a member picker drive`() {
        val state = resolveInitialState(
            source(driveId = DRIVE_EXTERNAL, folderId = FOLDER_ID),
            environment(folderNames = mapOf(externalDrive.identity to FOLDER_ID to "External folder")),
            isPublicShare = false,
        )

        assertEquals(
            SaveExternalState(
                pickerDrive = driveA.identity,
                destination = SaveDestination(externalDrive.identity, FOLDER_ID, "External folder"),
            ),
            state,
        )
    }

    @Test
    fun `explicit unknown drive falls back without a destination`() {
        val state = resolveInitialState(
            source(driveId = UNKNOWN_DRIVE_ID, folderId = FOLDER_ID),
            environment(),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveA.identity, null), state)
    }

    @Test
    fun `explicit root uses the drive name without a cached root file`() {
        var folderLookups = 0

        val state = resolveInitialState(
            source(folderId = ROOT_ID),
            environment(onFolderLookup = { folderLookups++ }),
            isPublicShare = false,
        )

        assertEquals("Drive A", state.destination?.folderName)
        assertEquals(ROOT_ID, state.destination?.folderId)
        assertEquals(0, folderLookups)
    }

    @Test
    fun `negative folder ids are treated as arguments without a folder`() {
        listOf(-1, -5).forEach { folderId ->
            val state = resolveInitialState(
                source(folderId = folderId, preference = preference()),
                environment(),
                isPublicShare = false,
            )

            assertEquals(destinationB, state.destination)
        }
    }

    @Test
    fun `valid restored state is preserved`() {
        val state = SaveExternalState(driveA.identity, destinationB)

        assertEquals(state, restoreState(state, source(), environment(), isPublicShare = false))
    }

    @Test
    fun `restored destination from another user is rejected`() {
        val state = SaveExternalState(
            pickerDrive = driveA.identity,
            destination = SaveDestination(driveBUserB.identity, FOLDER_ID, "X"),
        )

        val restored = restoreState(state, source(), environment(), isPublicShare = false)

        assertEquals(driveA.identity, restored.pickerDrive)
        assertNull(restored.destination)
    }

    @Test
    fun `restored destination with an unresolved drive is rejected`() {
        val state = SaveExternalState(driveA.identity, destinationB)

        val restored = restoreState(
            state,
            source(),
            environment(drives = listOf(driveA)),
            isPublicShare = false,
        )

        assertEquals(driveA.identity, restored.pickerDrive)
        assertNull(restored.destination)
    }

    @Test
    fun `restored state from a disconnected user is initialized again`() {
        val restoredPicker = SaveExternalState(driveA.identity, destinationB)
        val sourceB = source(
            userId = USER_B,
            driveId = DRIVE_B,
            currentUserId = USER_B,
            currentDrive = driveBUserB,
        )

        val restored = restoreState(
            restoredPicker,
            sourceB,
            environment(connectedUsers = setOf(USER_B), drives = listOf(driveA, driveBUserB)),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveBUserB.identity, null), restored)
    }

    @Test
    fun `removed or external restored picker drive is initialized again`() {
        val restoredPicker = SaveExternalState(driveA.identity, destinationB)
        val sourceB = source(
            userId = USER_B,
            driveId = DRIVE_B,
            currentUserId = USER_B,
            currentDrive = driveBUserB,
        )
        val externalA = driveA.copy(identity = driveA.identity.copy(sharedWithMe = true))

        val removed = restoreState(
            restoredPicker,
            sourceB,
            environment(drives = listOf(driveBUserB)),
            isPublicShare = false,
        )
        val external = restoreState(
            restoredPicker,
            sourceB,
            environment(drives = listOf(externalA, driveBUserB)),
            isPublicShare = false,
        )

        assertEquals(SaveExternalState(driveBUserB.identity, null), removed)
        assertEquals(SaveExternalState(driveBUserB.identity, null), external)
    }

    private fun source(
        userId: Int = USER_A,
        driveId: Int = DRIVE_A,
        folderId: Int = -1,
        currentUserId: Int = USER_A,
        currentDrive: SaveExternalDriveInfo? = driveA,
        preference: SaveExternalPrefV2? = null,
    ) = SaveExternalSource(userId, driveId, folderId, currentUserId, currentDrive, preference)

    private fun preference(
        userId: Int = USER_A,
        pickerDriveId: Int = DRIVE_A,
        destination: SaveDestination? = destinationB,
    ) = SaveExternalPrefV2(userId, pickerDriveId, destination)

    private fun environment(
        connectedUsers: Set<Int> = setOf(USER_A, USER_B),
        drives: List<SaveExternalDriveInfo> = listOf(driveA, driveB, driveBUserB, externalDrive),
        folderNames: Map<Pair<DriveIdentity, Int>, String> = emptyMap(),
        onFolderLookup: () -> Unit = {},
    ) = SaveExternalEnvironment(
        isUserConnected = { userId -> userId in connectedUsers },
        getDrive = { userId, driveId, sharedWithMe ->
            drives.firstOrNull { drive ->
                val identity = drive.identity
                identity.userId == userId && identity.driveId == driveId &&
                        (sharedWithMe == null || identity.sharedWithMe == sharedWithMe)
            }
        },
        getFirstMemberDrive = { userId ->
            drives.firstOrNull { drive ->
                drive.identity.userId == userId && !drive.identity.sharedWithMe
            }
        },
        getFolderName = { drive, folderId ->
            onFolderLookup()
            folderNames[drive to folderId]
        },
    )

    companion object {
        private const val SHARE_SHEET_USER_ID = -1
        private const val USER_A = 1
        private const val USER_B = 2
        private const val DRIVE_A = 10
        private const val DRIVE_B = 20
        private const val DRIVE_EXTERNAL = 30
        private const val UNKNOWN_DRIVE_ID = 999
        private const val FOLDER_ID = 51

        private val driveA = SaveExternalDriveInfo(
            identity = DriveIdentity(USER_A, DRIVE_A, sharedWithMe = false),
            name = "Drive A",
        )
        private val driveB = SaveExternalDriveInfo(
            identity = DriveIdentity(USER_A, DRIVE_B, sharedWithMe = false),
            name = "Drive B",
        )
        private val driveBUserB = SaveExternalDriveInfo(
            identity = DriveIdentity(USER_B, DRIVE_B, sharedWithMe = false),
            name = "Drive B user B",
        )
        private val externalDrive = SaveExternalDriveInfo(
            identity = DriveIdentity(USER_A, DRIVE_EXTERNAL, sharedWithMe = true),
            name = "External drive",
        )
        private val destinationB = SaveDestination(
            drive = DriveIdentity(USER_A, DRIVE_B, sharedWithMe = true),
            folderId = FOLDER_ID,
            folderName = "Shared folder",
        )
    }
}
