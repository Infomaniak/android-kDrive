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

import android.os.Parcelable
import com.infomaniak.drive.utils.Utils.ROOT_ID
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Parcelize
@Serializable
data class DriveIdentity(
    val userId: Int,
    val driveId: Int,
    val sharedWithMe: Boolean,
) : Parcelable

@Parcelize
@Serializable
data class SaveDestination(
    val drive: DriveIdentity,
    val folderId: Int,
    val folderName: String,
) : Parcelable

@Serializable
data class SaveExternalPrefV2(
    val version: Int,
    val userId: Int,
    val pickerDriveId: Int,
    val destination: SaveDestination?,
) {
    constructor(
        userId: Int,
        pickerDriveId: Int,
        destination: SaveDestination?,
    ) : this(VERSION, userId, pickerDriveId, destination)

    companion object {
        const val VERSION = 2
    }
}

object SaveExternalPrefV2Codec {

    private val prefJson = Json { ignoreUnknownKeys = true }

    fun encode(pref: SaveExternalPrefV2): String = prefJson.encodeToString(pref)

    fun decode(raw: String?): SaveExternalPrefV2? = raw?.let {
        runCatching { prefJson.decodeFromString<SaveExternalPrefV2>(it) }
            .getOrNull()
            ?.takeIf { pref -> pref.version == SaveExternalPrefV2.VERSION }
    }
}

internal fun migrateLegacyPref(
    userId: Int,
    driveId: Int,
    folderId: Int,
    isUserConnected: (Int) -> Boolean,
    getMemberDriveName: (Int, Int) -> String?,
    getFolderName: (Int, Int, Int) -> String?,
): SaveExternalPrefV2? {
    if (userId <= 0 || driveId <= 0 || folderId < ROOT_ID || !isUserConnected(userId)) return null

    val driveName = getMemberDriveName(userId, driveId) ?: return null
    val folderName = if (folderId == ROOT_ID) {
        driveName.ifEmpty { "/" }
    } else {
        getFolderName(userId, driveId, folderId)?.takeIf { it.isNotEmpty() } ?: return null
    }

    return SaveExternalPrefV2(
        userId = userId,
        pickerDriveId = driveId,
        destination = SaveDestination(
            drive = DriveIdentity(userId, driveId, sharedWithMe = false),
            folderId = folderId,
            folderName = folderName,
        ),
    )
}
