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
package com.infomaniak.drive.data.models.upload

import androidx.annotation.StringRes
import com.infomaniak.core.network.isNetworkException
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.FileChunkSizeManager.AllowedFileSizeExceededException
import com.infomaniak.drive.data.api.UploadTask
import java.io.FileNotFoundException
import java.io.IOException

enum class UploadError(@StringRes val messageRes: Int, val isRetriedAutomatically: Boolean = false) {
    UNKNOWN(R.string.uploadErrorTitle),
    SOURCE_UNAVAILABLE(R.string.uploadSourceUnavailableError),
    DESTINATION_UNAVAILABLE(R.string.uploadFolderNotFoundError),
    QUOTA_EXCEEDED(R.string.errorQuotaExceeded),
    FILE_TOO_LARGE(R.string.uploadFileSizeExceeded),
    FILE_LIMIT_EXCEEDED(R.string.errorFilesLimitExceeded),

    NETWORK(R.string.uploadNetworkErrorDescription, isRetriedAutomatically = true),
    LOCKED(R.string.errorFileLocked, isRetriedAutomatically = true),
    TEMPORARY(R.string.uploadErrorTitle, isRetriedAutomatically = true);

    companion object {

        private val TEMPORARY_EXCEPTIONS = setOf(
            UploadTask.NotAuthorizedException::class,
            UploadTask.ProductBlockedException::class,
            UploadTask.ProductMaintenanceException::class,
            UploadTask.UploadErrorException::class,
            UploadTask.UploadNotTerminated::class,
            UploadTask.WrittenBytesExceededException::class,
            IOException::class,
        )

        fun fromException(exception: Exception): UploadError = when {
            exception is FileNotFoundException || exception is SecurityException -> SOURCE_UNAVAILABLE
            exception is UploadTask.FolderNotFoundException -> DESTINATION_UNAVAILABLE
            exception is UploadTask.QuotaExceededException -> QUOTA_EXCEEDED
            exception is AllowedFileSizeExceededException -> FILE_TOO_LARGE
            exception is UploadTask.LockErrorException -> LOCKED
            exception is UploadTask.LimitExceededException -> FILE_LIMIT_EXCEEDED
            exception.isNetworkException() || exception is UploadTask.NetworkException -> NETWORK
            TEMPORARY_EXCEPTIONS.any { it.isInstance(exception) } -> TEMPORARY
            else -> UNKNOWN
        }
    }
}
