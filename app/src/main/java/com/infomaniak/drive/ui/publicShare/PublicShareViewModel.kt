/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2024-2026 Infomaniak Network SA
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
package com.infomaniak.drive.ui.publicShare

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.infomaniak.core.livedata.SingleLiveEvent
import com.infomaniak.core.network.models.ApiResponse
import com.infomaniak.core.network.utils.ApiErrorCode.Companion.translateError
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.MainApplication
import com.infomaniak.drive.R
import com.infomaniak.drive.SHARE_URL_V1
import com.infomaniak.drive.data.api.CursorApiResponse
import com.infomaniak.drive.data.api.publicshare.PublicShareApiRepository
import com.infomaniak.drive.data.api.publicshare.PublicShareToken
import com.infomaniak.drive.data.cache.FolderFilesProvider.FolderFilesProviderArgs
import com.infomaniak.drive.data.cache.FolderFilesProvider.FolderFilesProviderResult
import com.infomaniak.drive.data.models.ArchiveUUID
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.File.SortType
import com.infomaniak.drive.data.models.ShareLink
import com.infomaniak.drive.ui.fileList.BaseDownloadProgressDialog.DownloadAction
import com.infomaniak.drive.ui.publicShare.PublicShareListFragment.Companion.PUBLIC_SHARE_DEFAULT_ID
import com.infomaniak.drive.utils.IOFile
import io.sentry.Sentry
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.io.IOException

internal fun ApiResponse<PublicShareToken>.acceptedAuthToken(): String? = data?.token?.takeIf { isSuccess() && it.isNotBlank() }

class PublicShareViewModel(application: Application, val savedStateHandle: SavedStateHandle) : AndroidViewModel(application) {

    private val appContext = getApplication<MainApplication>()

    var rootSharedFile = SingleLiveEvent<File?>()
    val childrenLiveData = SingleLiveEvent<PublicShareFilesResult>()
    var fileClicked: File? = null
    val downloadProgressLiveData = MutableLiveData(0)
    val buildArchiveResult = SingleLiveEvent<Pair<Int?, ArchiveUUID?>>()
    val initPublicShareResult = SingleLiveEvent<ApiResponse<ShareLink>>()
    val importPublicShareResult = SingleLiveEvent<PublicShareImportResult>()
    val submitPasswordResult = SingleLiveEvent<PublicShareSubmitPasswordResult>()
    val hasBeenAuthenticated: Boolean
        get() = publicShareAuthToken != null
    var publicShareAuthToken: String?
        get() = savedStateHandle.get<String>("publicShareAuthToken:$driveId:$publicShareUuid")?.takeIf(String::isNotBlank)
        private set(value) {
            savedStateHandle["publicShareAuthToken:$driveId:$publicShareUuid"] = value
        }
    var canDownloadFiles: Boolean
        get() = if (savedStateHandle.get<String>(CAPABILITIES_SHARE_UUID) == publicShareUuid) {
            savedStateHandle.get<Boolean>(CAN_DOWNLOAD_FILES) ?: canDownload
        } else {
            canDownload
        }
        set(value) {
            savedStateHandle[CAPABILITIES_SHARE_UUID] = publicShareUuid
            savedStateHandle[CAN_DOWNLOAD_FILES] = value
        }
    var rootFileId = PUBLIC_SHARE_DEFAULT_ID

    private val _fetchCacheFileForActionResult = MutableSharedFlow<Pair<IOFile?, DownloadAction>>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val fetchCacheFileForActionResult: SharedFlow<Pair<IOFile?, DownloadAction>> = _fetchCacheFileForActionResult

    val driveId: Int
        inline get() = savedStateHandle[PublicShareActivityArgs::driveId.name] ?: ROOT_SHARED_FILE_ID

    val publicShareUuid: String
        inline get() = savedStateHandle[PublicShareActivityArgs::publicShareUuid.name] ?: ""

    val isPasswordNeeded: Boolean
        inline get() = savedStateHandle[PublicShareActivityArgs::isPasswordNeeded.name] ?: false

    val isExpired: Boolean
        inline get() = savedStateHandle[PublicShareActivityArgs::isExpired.name] ?: false

    private val canDownload: Boolean
        inline get() = savedStateHandle[PublicShareActivityArgs::canDownload.name] ?: false

    private var getPublicShareFilesJob: Job? = null
    private var loadedFolderId: Int? = null
    private var loadedFolderFiles = false
    private var currentCursor: String? = null

    override fun onCleared() {
        cancelDownload()
        super.onCleared()
    }

    fun initPublicShare() = viewModelScope.launch {
        val apiResponse = PublicShareApiRepository.getPublicShareInfo(driveId, publicShareUuid, publicShareAuthToken)
        initPublicShareResult.postValue(apiResponse)
    }

    fun submitPublicSharePassword(password: String) = viewModelScope.launch {
        val apiResponse = PublicShareApiRepository.submitPublicSharePassword(
            driveId = driveId,
            linkUuid = publicShareUuid,
            password = password,
        )

        val authToken = apiResponse.acceptedAuthToken()
        if (authToken != null) publicShareAuthToken = authToken

        val result = when {
            !apiResponse.isSuccess() -> PublicShareSubmitPasswordResult.Error.ApiError(apiResponse.translateError())
            authToken == null -> PublicShareSubmitPasswordResult.Error.Unknown
            else -> PublicShareSubmitPasswordResult.ValidPassword
        }

        submitPasswordResult.postValue(result)
    }

    fun cancelDownload() {
        getPublicShareFilesJob?.cancel()
        getPublicShareFilesJob?.cancelChildren()
        currentCursor = null
    }

    fun importFilesToDrive(
        destinationUserId: Int,
        destinationDriveId: Int,
        destinationFolderId: Int,
        fileIds: List<Int>,
        exceptedFileIds: List<Int>,
    ) = viewModelScope.launch {

        val apiResponse = PublicShareApiRepository.importPublicShareFiles(
            sourceDriveId = driveId,
            linkUuid = publicShareUuid,
            destinationUserId = destinationUserId,
            destinationDriveId = destinationDriveId,
            destinationFolderId = destinationFolderId,
            fileIds = fileIds,
            exceptedFileIds = exceptedFileIds,
            authToken = publicShareAuthToken,
        )
        val error = if (apiResponse.isSuccess()) null else apiResponse.translateError()
        val destinationPath = "$SHARE_URL_V1/drive/$destinationDriveId/files/$destinationFolderId"
        val result = PublicShareImportResult(
            userId = destinationUserId,
            destinationPath = destinationPath,
            errorRes = error,
        )
        importPublicShareResult.postValue(result)
    }

    fun buildArchive(archiveBody: ArchiveUUID.ArchiveBody) = viewModelScope.launch {
        val apiResponse = PublicShareApiRepository.buildPublicShareArchive(
            driveId = driveId,
            linkUuid = publicShareUuid,
            archiveBody = archiveBody,
            authToken = publicShareAuthToken,
        )
        val result = apiResponse.data?.let { archiveUuid -> null to archiveUuid } ?: (apiResponse.translateError() to null)

        buildArchiveResult.postValue(result)
    }

    fun setSingleRootFile(file: File?) {
        val fileList = file?.let(::listOf) ?: listOf()
        childrenLiveData.postValue(
            PublicShareFilesResult(fileList, shouldUpdate = true, isNewSort = false)
        )
    }

    fun fetchCacheFileForAction(file: File?, action: DownloadAction, navigateToDownloadDialog: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching {
                _fetchCacheFileForActionResult.emit(
                    file!!.convertToIOFile(
                        context = appContext,
                        onProgress = downloadProgressLiveData::postValue,
                        navigateToDownloadDialog = navigateToDownloadDialog,
                    ) to action
                )
            }.onFailure { exception ->
                _fetchCacheFileForActionResult.emit(null to action)
                downloadProgressLiveData.postValue(null)
                exception.printStackTrace()
            }
        }
    }

    fun downloadPublicShareFiles(folderId: Int, sortType: SortType, isNewSort: Boolean) {
        val emptyFilesResult = PublicShareFilesResult(files = emptyList(), shouldUpdate = false, isNewSort = false)
        childrenLiveData.value = emptyFilesResult
        cancelDownload()
        loadedFolderId = folderId
        loadedFolderFiles = false

        if (folderId == ROOT_SHARED_FILE_ID || rootSharedFile.value?.isFolder() != true) {
            getPublicShareFilesJob = downloadPublicShareRootFile()
        } else {
            getFiles(folderId, sortType, isNewSort)
        }
    }

    suspend fun getPreviewFolderFiles(folderId: Int, sortType: SortType): List<File> {
        if (loadedFolderId == folderId) {
            getPublicShareFilesJob?.join()
            if (loadedFolderFiles) return childrenLiveData.value?.files.orEmpty()
        }

        var cursor: String? = null
        val files = mutableListOf<File>()
        do {
            val response = PublicShareApiRepository.getPublicShareChildrenFiles(
                driveId = driveId,
                linkUuid = publicShareUuid,
                folderId = folderId,
                sortType = sortType,
                cursor = cursor,
                authToken = publicShareAuthToken,
            )
            val responseData = response.data
            if (!response.isSuccess() || responseData == null) {
                Sentry.captureMessage("Unable to load public preview folder $folderId")
                throw IOException("Unable to load public preview folder $folderId")
            }
            files += responseData.addPublicShareInfo()
            if (response.hasMore && response.cursor == null) {
                Sentry.captureMessage("Public preview folder $folderId has more files without a cursor")
                throw IOException("Unable to load all files in public preview folder $folderId")
            }
            cursor = response.cursor
        } while (response.hasMoreAndCursorExists)
        return files
    }

    private fun getFiles(folderId: Int, sortType: SortType, isNewSort: Boolean) {
        getPublicShareFilesJob = viewModelScope.launch {

            tailrec suspend fun recursiveDownload(folderId: Int, isFirstPage: Boolean) {

                val folderFilesProviderResult = loadFromRemote(
                    FolderFilesProviderArgs(folderId = folderId, isFirstPage = isFirstPage, order = sortType),
                )

                if (folderFilesProviderResult == null) return

                ensureActive()

                val newFiles = mutableListOf<File>().apply {
                    childrenLiveData.value?.files?.let(::addAll)
                    addAll(folderFilesProviderResult.folderFiles.addPublicShareInfo())
                    if (any(File::isFolder)) sortByDescending(File::isFolder)
                }

                childrenLiveData.postValue(PublicShareFilesResult(files = newFiles, shouldUpdate = true, isNewSort = isNewSort))
                currentCursor = folderFilesProviderResult.cursor
                if (!folderFilesProviderResult.isComplete) recursiveDownload(folderId, isFirstPage = false)
            }

            recursiveDownload(folderId, isFirstPage = true)
            loadedFolderFiles = true
        }
    }

    private fun downloadPublicShareRootFile() = viewModelScope.launch {
        val file = if (rootFileId == ROOT_SHARED_FILE_ID) {
            rootSharedFile.value
        } else {
            val apiResponse = PublicShareApiRepository.getPublicShareRootFile(
                driveId = driveId,
                linkUuid = publicShareUuid,
                fileId = rootFileId,
                authToken = publicShareAuthToken,
            )
            if (!apiResponse.isSuccess()) SentryLog.w(TAG, "downloadSharedFile: ${apiResponse.error?.code}")
            apiResponse.data
        }

        val publicShareFile = file?.apply {
            publicShareUuid = this@PublicShareViewModel.publicShareUuid
            publicShareAuthToken = this@PublicShareViewModel.publicShareAuthToken
        }
        rootSharedFile.postValue(publicShareFile)
    }

    private suspend fun loadFromRemote(folderFilesProviderArgs: FolderFilesProviderArgs): FolderFilesProviderResult? {
        val apiResponse = PublicShareApiRepository.getPublicShareChildrenFiles(
            driveId = driveId,
            linkUuid = publicShareUuid,
            folderId = folderFilesProviderArgs.folderId,
            sortType = folderFilesProviderArgs.order,
            cursor = currentCursor,
            authToken = publicShareAuthToken,
        ).let {
            CursorApiResponse(
                result = it.result,
                data = it.data,
                error = it.error,
                responseAt = it.responseAt,
                cursor = it.cursor,
                hasMore = it.hasMore,
            )
        }

        return handleRemoteFiles(apiResponse)
    }

    private fun handleRemoteFiles(apiResponse: CursorApiResponse<List<File>>) = apiResponse.data?.let { remoteFiles ->
        rootSharedFile.value?.let { parentFolder ->
            FolderFilesProviderResult(
                folder = parentFolder,
                folderFiles = ArrayList(remoteFiles),
                isComplete = !apiResponse.hasMore,
                cursor = apiResponse.cursor,
            )
        } ?: run {
            Sentry.captureMessage("Root folder is null in HandleRemoteFiles, that should not happen") { scope ->
                scope.setExtra("publicShareUuid", publicShareUuid)
                scope.setTag("isPasswordNeeded", isPasswordNeeded.toString())
                scope.setTag("isExpired", isExpired.toString())
                scope.setTag("canDownload", canDownload.toString())
            }
            null
        }
    }

    private fun List<File>.addPublicShareInfo() = map {
        it.apply {
            publicShareUuid = this@PublicShareViewModel.publicShareUuid
            publicShareAuthToken = this@PublicShareViewModel.publicShareAuthToken
        }
    }

    data class PublicShareFilesResult(
        val files: List<File>,
        val shouldUpdate: Boolean,
        val isNewSort: Boolean,
    )

    data class PublicShareImportResult(
        val userId: Int,
        val destinationPath: String,
        val errorRes: Int?,
    )

    sealed interface PublicShareSubmitPasswordResult {

        data object ValidPassword : PublicShareSubmitPasswordResult

        sealed class Error(@StringRes open val errorRes: Int) : PublicShareSubmitPasswordResult {
            data class ApiError(override val errorRes: Int) : Error(errorRes)
            data object Unknown : Error(R.string.anErrorHasOccurred)
        }
    }

    companion object {
        const val TAG = "publicShareViewModel"
        const val ROOT_SHARED_FILE_ID = 1
        private const val CAN_DOWNLOAD_FILES = "publicShareCanDownloadFiles"
        private const val CAPABILITIES_SHARE_UUID = "publicShareCapabilitiesUuid"
    }
}
