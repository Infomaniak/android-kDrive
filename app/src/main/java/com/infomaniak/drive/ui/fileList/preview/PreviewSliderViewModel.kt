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
package com.infomaniak.drive.ui.fileList.preview

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.utils.Utils

internal fun previewItemId(fileId: Int, driveId: Int): Long =
    (driveId.toLong() shl 32) or (fileId.toLong() and 0xffffffffL)

internal fun Long.toPreviewFileKey(): Pair<Int, Int> = toInt() to (this shr 32).toInt()

internal fun previewPositionAfterRemoval(removedPosition: Int, selectedPosition: Int, remainingCount: Int): Int {
    require(remainingCount > 0)
    return selectedPosition.takeIf { it >= 0 } ?: removedPosition.coerceAtMost(remainingCount - 1)
}

class PreviewSliderViewModel(private val savedStateHandle: SavedStateHandle) : ViewModel() {

    val pdfIsDownloading = MutableLiveData<Boolean>()
    var currentFileId: Int
        get() = savedStateHandle[CURRENT_FILE_ID] ?: requireNotNull(savedStateHandle["fileId"])
        set(value) { savedStateHandle[CURRENT_FILE_ID] = value }

    var currentDriveId: Int?
        get() = savedStateHandle[CURRENT_DRIVE_ID] ?: savedStateHandle["driveId"]
        set(value) { savedStateHandle[CURRENT_DRIVE_ID] = value }

    var fileIds: IntArray?
        get() = savedStateHandle["fileIds"]
        set(value) { savedStateHandle["fileIds"] = value }

    var fileDriveIds: IntArray?
        get() = savedStateHandle["fileDriveIds"]
        set(value) { savedStateHandle["fileDriveIds"] = value }

    val previewListToken: String?
        get() = savedStateHandle["previewListToken"]

    fun fileKeys(defaultFileId: Int, defaultDriveId: Int): List<Pair<Int, Int>> {
        val ids = fileIds ?: intArrayOf(defaultFileId)
        val drives = fileDriveIds ?: IntArray(ids.size) { defaultDriveId }
        require(ids.size == drives.size) { "Preview file and drive lists have different sizes" }
        return ids.indices.map { ids[it] to drives[it] }
    }

    fun removeFile(fileId: Int, driveId: Int) {
        val ids = fileIds ?: return
        val drives = fileDriveIds
        if (drives == null) {
            fileIds = ids.filterNot { it == fileId }.toIntArray()
        } else {
            require(ids.size == drives.size) { "Preview file and drive lists have different sizes" }
            val retained = ids.indices.filterNot { ids[it] == fileId && drives[it] == driveId }
            fileIds = retained.map { ids[it] }.toIntArray()
            fileDriveIds = retained.map { drives[it] }.toIntArray()
        }
    }

    val parentFolderId: Int
        get() = savedStateHandle["parentFolderId"] ?: Utils.NO_PARENT_FOLDER_ID

    val addedFileKeys: List<Pair<Int, Int>>
        get() = changes(ADDED_FILES).map(Long::toPreviewFileKey)

    val removedFileKeys: Set<Pair<Int, Int>>
        get() = changes(REMOVED_FILES).mapTo(mutableSetOf(), Long::toPreviewFileKey)

    fun recordFileAdded(fileId: Int, driveId: Int) {
        val key = previewItemId(fileId, driveId)
        savedStateHandle[REMOVED_FILES] = changes(REMOVED_FILES).filterNot { it == key }.toLongArray()
        savedStateHandle[ADDED_FILES] = changes(ADDED_FILES) + key
    }

    fun recordFileRemoved(fileId: Int, driveId: Int) {
        val key = previewItemId(fileId, driveId)
        savedStateHandle[ADDED_FILES] = changes(ADDED_FILES).filterNot { it == key }.toLongArray()
        savedStateHandle[REMOVED_FILES] = changes(REMOVED_FILES) + key
    }

    private fun changes(key: String): LongArray = savedStateHandle[key] ?: longArrayOf()

    lateinit var userDrive: UserDrive
    var publicShareCanDownload = true
    var onPreviewClosed: (() -> Unit)? = null

    override fun onCleared() {
        onPreviewClosed?.invoke()
        super.onCleared()
    }

    private companion object {
        const val CURRENT_FILE_ID = "currentPreviewFileId"
        const val CURRENT_DRIVE_ID = "currentPreviewDriveId"
        const val ADDED_FILES = "addedPreviewFileKeys"
        const val REMOVED_FILES = "removedPreviewFileKeys"
    }
}
