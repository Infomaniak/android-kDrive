/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2022-2024 Infomaniak Network SA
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

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
import com.infomaniak.core.auth.AccessTokenUsageInterceptor.ApiCallRecord
import com.infomaniak.core.sharedvalues.SharedValues
import com.infomaniak.core.sharedvalues.sharedValue
import com.infomaniak.core.sharedvalues.sharedValueWithOrdinal
import com.infomaniak.core.sharedvalues.transaction
import com.infomaniak.drive.R
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.File.SortType
import com.infomaniak.drive.data.models.File.SortTypeUsage
import com.infomaniak.drive.data.models.SyncSettings.SavePicturesDate
import com.infomaniak.drive.ui.bottomSheetDialogs.BackgroundSyncPermissionsBottomSheetDialog.Companion.manufacturerWarning
import com.infomaniak.drive.ui.home.RootFileTreeCategory
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.Utils

class UiSettings(context: Context) : SharedValues {

    override val sharedPreferences = context.getSharedPreferences(SHARED_PREFS_NAME, Context.MODE_PRIVATE)!!

    fun removeUiSettings() = sharedPreferences.transaction { clear() }

    //region Save External
    fun getSaveExternalFilesPref() = SaveExternalFilesData(
        userId = saveExternalFilesUserId,
        driveId = saveExternalFilesDriveId,
        folderId = if (saveExternalFilesFolderId >= Utils.ROOT_ID) saveExternalFilesFolderId else null,
    )

    fun setSaveExternalFilesPref(userId: Int, driveId: Int, folderId: Int) {
        saveExternalFilesUserId = userId
        saveExternalFilesDriveId = driveId
        saveExternalFilesFolderId = folderId
    }

    private var saveExternalFilesUserId by sharedValue(SAVE_EXTERNAL_FILES_USER_ID_KEY, -1)
    private var saveExternalFilesDriveId by sharedValue(SAVE_EXTERNAL_FILES_DRIVE_ID_KEY, -1)
    private var saveExternalFilesFolderId by sharedValue(SAVE_EXTERNAL_FILES_FOLDER_ID_KEY, -1)

    fun readSaveExternalPref(): SaveExternalPrefV2? {
        return if (sharedPreferences.contains(SAVE_EXTERNAL_FILES_PREF_V2_KEY)) {
            SaveExternalPrefV2Codec.decode(sharedPreferences.getString(SAVE_EXTERNAL_FILES_PREF_V2_KEY, null))
        } else {
            migrateLegacyPref()
        }
    }

    fun writeSaveExternalPref(pref: SaveExternalPrefV2) {
        val encoded = SaveExternalPrefV2Codec.encode(pref)
        sharedPreferences.transaction {
            putString(SAVE_EXTERNAL_FILES_PREF_V2_KEY, encoded)
            remove(SAVE_EXTERNAL_FILES_USER_ID_KEY)
            remove(SAVE_EXTERNAL_FILES_DRIVE_ID_KEY)
            remove(SAVE_EXTERNAL_FILES_FOLDER_ID_KEY)
        }
    }

    fun migrateLegacyPref(): SaveExternalPrefV2? = migrateLegacyPref(
        userId = saveExternalFilesUserId,
        driveId = saveExternalFilesDriveId,
        folderId = saveExternalFilesFolderId,
        isUserConnected = { userId -> AccountUtils.getAllUsersSync().any { it.id == userId } },
        getMemberDriveName = { userId, driveId ->
            DriveInfosController.getDrive(userId = userId, driveId = driveId, sharedWithMe = false)?.name
        },
        getFolderName = { userId, driveId, folderId ->
            FileController.getFileByUid(
                fileId = folderId,
                userDrive = UserDrive(userId, driveId, sharedWithMe = false),
            )?.name
        },
    )
    //endregion

    var bottomNavigationSelectedItem by sharedValue("bottomNavigationSelectedItem", R.id.hostFragment)
    var lastVisitedRootFileTreeCategory by sharedValueWithOrdinal<RootFileTreeCategory>("lastVisitedRootFileTreeCategory", null)
    var hasDisplayedSyncDialog by sharedValue("hasDisplayedSyncDialog", false)
    var listMode by sharedValue("listMode", true)
    var mustDisplayBatteryDialog by sharedValue("mustDisplayBatteryDialog", manufacturerWarning)
    var nightMode by sharedValue("nightMode", MODE_NIGHT_FOLLOW_SYSTEM)
    var recentSearches by sharedValue("recentSearches", emptyList())
    var sortType by sharedValue("sortType", SortType.NAME_AZ)
    var searchSortType by sharedValue("searchSortType", SortType.RECENT)
    var accessTokenApiCallRecord by sharedValue<ApiCallRecord>("accessTokenApiCallRecord", null)
    var syncSettingsDate by sharedValue("syncSettingsDate", SavePicturesDate.SINCE_NOW)
    var isMatomoTrackingEnabled by sharedValue("isMatomoTrackingEnabled", true)
    var isSentryTrackingEnabled by sharedValue("isSentryTrackingEnabled", true)

    fun getSortType(usage: SortTypeUsage): SortType {
        val savedSortType = when (usage) {
            SortTypeUsage.FILE_LIST -> sortType
            SortTypeUsage.SEARCH -> searchSortType
            SortTypeUsage.TRASH -> return usage.defaultSortType()
        }
        return savedSortType.takeIf(usage::accepts) ?: usage.defaultSortType().also { saveSortType(usage, it) }
    }

    fun saveSortType(usage: SortTypeUsage, sortType: SortType) {
        val validSortType = sortType.takeIf(usage::accepts) ?: usage.defaultSortType()
        when (usage) {
            SortTypeUsage.FILE_LIST -> this.sortType = validSortType
            SortTypeUsage.SEARCH -> searchSortType = validSortType
            SortTypeUsage.TRASH -> Unit
        }
    }

    data class SaveExternalFilesData(
        val userId: Int,
        val driveId: Int,
        val folderId: Int?,
    )

    companion object {

        const val SAVE_EXTERNAL_FILES_PREF_V2_KEY = "saveExternalFilesPref_v2"
        private const val SAVE_EXTERNAL_FILES_USER_ID_KEY = "saveExternalFilesPref_userId"
        private const val SAVE_EXTERNAL_FILES_DRIVE_ID_KEY = "saveExternalFilesPref_driveId"
        private const val SAVE_EXTERNAL_FILES_FOLDER_ID_KEY = "saveExternalFilesPref_folderId"
        private const val SHARED_PREFS_NAME = "UISettings"
    }
}
