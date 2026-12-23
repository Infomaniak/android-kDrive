/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2022-2026 Infomaniak Network SA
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
package com.infomaniak.drive.ui.fileList

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.provider.OpenableColumns
import android.util.ArrayMap
import androidx.core.net.toFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.liveData
import com.infomaniak.core.common.flowOnNewHandlerThread
import com.infomaniak.core.file.getEstimatedFileSize
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRepository
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.utils.AccountUtils
import io.realm.Realm
import io.realm.RealmResults
import io.realm.kotlin.toFlow
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

class UploadInProgressViewModel(application: Application) : AndroidViewModel(application) {

    val realmUpload: Realm by lazy { UploadFile.getRealmInstance() }

    private inline val context: Context get() = getApplication<Application>().applicationContext
    private val getFolderJob = Job()

    fun getFolderName(folderId: Int, userDrive: UserDrive) = liveData(getFolderJob + Dispatchers.IO) {
        val localFolder = FileController.getFileByUidOrId(folderId, userDrive)
        var remoteFolder: File? = null

        if (localFolder == null) {
            with(ApiRepository.getFileDetails(File(id = folderId, driveId = userDrive.driveId))) {
                remoteFolder = data
            }
        }

        emit(
            localFolder?.getDisplayName(context) ?: remoteFolder?.getDisplayName(context) ?: getMissingFolderName(
                folderId,
                userDrive.driveId
            )
        )
    }

    fun getPendingFolders(): LiveData<List<File>> = liveData(Dispatchers.IO) {
        val list = UploadFile.getRealmInstance().use { realm ->
            UploadFile.getAllPendingFolders(realm)?.let { pendingFolders ->
                generateFolderFiles(pendingFolders)
            } ?: emptyList()
        }
        emit(list)
    }

    fun getPendingFiles(folderId: Int): Flow<PendingFiles> = flow {
        UploadFile.getRealmInstance().use { realm ->
            val pendingFiles = UploadFile.getCurrentUserPendingUploads(realm, folderId)
                .toFlow()
                .map { pendingUploads ->
                    val uploadFiles = realm.copyFromRealm(pendingUploads, 0)
                    PendingFiles(generateUploadFiles(uploadFiles), uploadFiles)
                }
            emitAll(pendingFiles)
        }
    }.flowOnNewHandlerThread(name = "Realm-pendingUploads")

    private fun getMissingFolderName(folderId: Int, driveId: Int): String {
        val isUnavailable = UploadFile.isDestinationUnavailable(folderId, driveId)
        return context.getString(if (isUnavailable) R.string.uploadFolderNotFoundError else R.string.allFolder)
    }

    private fun generateFolderFiles(pendingFolders: RealmResults<UploadFile>): ArrayList<File> {
        val files = arrayListOf<File>()
        val drivesNames = ArrayMap<Int, String>()

        pendingFolders.forEach { uploadFile ->
            val driveId = uploadFile.driveId
            val isSharedWithMe = driveId != AccountUtils.currentDriveId

            val driveName = if (isSharedWithMe && drivesNames[driveId] == null) {
                val drive = DriveInfosController.getDrive(AccountUtils.currentUserId, driveId)!!
                drivesNames[driveId] = drive.name
                drive.name
            } else {
                drivesNames[driveId]
            }

            val userDrive = UserDrive(driveId = driveId, sharedWithMe = isSharedWithMe, driveName = driveName)
            files.add(
                createFolderFile(uploadFile.remoteFolder, userDrive) ?: File(
                    id = uploadFile.remoteFolder,
                    name = getMissingFolderName(uploadFile.remoteFolder, driveId),
                    type = File.Type.DIRECTORY.value,
                    isFromUploads = true,
                )
            )
        }
        return files
    }

    private suspend fun generateUploadFiles(uploadFiles: List<UploadFile>): ArrayList<File> {
        val files = arrayListOf<File>()

        uploadFiles.forEach { uploadFile ->
            val uri = uploadFile.getUriObject()

            if (uri.scheme.equals(ContentResolver.SCHEME_CONTENT)) {
                try {
                    val size = context.contentResolver?.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getEstimatedFileSize(uri) else uploadFile.fileSize
                        } ?: uploadFile.fileSize
                    files.add(
                        File(
                            id = uploadFile.uri.hashCode(),
                            name = uploadFile.fileName,
                            path = uploadFile.uri,
                            size = size,
                            isFromUploads = true,
                        ).apply { uploadError = uploadFile.uploadError }
                    )
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    exception.printStackTrace()
                    files.add(
                        File(
                            id = uploadFile.uri.hashCode(),
                            name = uploadFile.fileName,
                            path = uploadFile.uri,
                            size = uploadFile.fileSize,
                            isFromUploads = true,
                        ).apply { uploadError = uploadFile.uploadError }
                    )

                    Sentry.captureException(exception) { scope -> scope.level = SentryLevel.WARNING }
                }
            } else {
                files.add(
                    File(
                        id = uploadFile.uri.hashCode(),
                        name = uploadFile.fileName,
                        path = uploadFile.uri,
                        size = uri.toFile().length(),
                        isFromUploads = true,
                    ).apply { uploadError = uploadFile.uploadError }
                )
            }
        }

        return files
    }

    private fun createFolderFile(fileId: Int, userDrive: UserDrive): File? {
        val folder = FileController.getFileByUidOrId(fileId, userDrive)
            ?: FileController.getFileDetails(fileId, userDrive)
            ?: return null

        return File(
            id = fileId,
            name = folder.name,
            path = userDrive.driveName.orEmpty() + folder.getRemotePath(userDrive), // The driveName is only useful for sharedWithMe
            type = folder.type,
            visibility = folder.visibility,
            isFromUploads = true
        )
    }

    override fun onCleared() {
        super.onCleared()
        realmUpload.close()
    }

    class PendingFiles(val files: List<File>, val uploadFiles: List<UploadFile>)
}
