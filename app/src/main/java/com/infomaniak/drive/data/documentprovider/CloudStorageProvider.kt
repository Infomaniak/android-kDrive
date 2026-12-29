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
package com.infomaniak.drive.data.documentprovider

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.StrictMode
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import com.infomaniak.core.common.cancellable
import com.infomaniak.core.network.api.ApiController
import com.infomaniak.core.network.models.ApiResponse
import com.infomaniak.core.notifications.PENDING_INTENT_FLAGS
import com.infomaniak.core.notifications.cancelNotification
import com.infomaniak.core.notifications.notifyCompat
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRepository
import com.infomaniak.drive.data.api.ApiRoutes
import com.infomaniak.drive.data.api.ApiRoutes.uploadFileDirectlyUrl
import com.infomaniak.drive.data.api.UploadTask.Companion.ConflictOption
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.cache.FolderFilesProvider
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.CacheFileLocks
import com.infomaniak.drive.utils.CloudStorageWriteLocks
import com.infomaniak.drive.utils.DownloadOfflineFileManager
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.NotificationUtils.buildGeneralNotification
import com.infomaniak.drive.utils.SyncUtils.syncImmediately
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.copyToCancellable
import com.infomaniak.drive.utils.createUniqueTempFile
import com.infomaniak.drive.utils.cloudStorageWriteKey
import com.infomaniak.drive.utils.idPrefixedFileName
import com.infomaniak.drive.utils.resolveContainedFile
import com.infomaniak.drive.utils.resolveContainedPath
import io.realm.Realm
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.protocol.Message
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.init.appCtx
import java.io.IOException
import java.net.URLEncoder
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

class CloudStorageProvider : DocumentsProvider() {

    private lateinit var cacheDir: IOFile
    private val cloudScope = CoroutineScope(
        CoroutineName("CloudStorage") + Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    )

    private fun isProviderDisabled(): Boolean {
        val ctx = context ?: return true
        return isDisabled(ctx)
    }

    /**
     * Indicates whether the current platform is Chrome OS.
     *
     * ### Why this matters:
     * There is a known issue on Chrome OS :
     * Where the file explorer **does not reliably refresh its view** when file content changes are notified **asynchronously**.
     * As a result, file listings must be **loaded synchronously** on Chrome OS to ensure the UI reflects the latest state.
     *
     * This flag is used to adapt execution behavior in [runOnPlatformAdaptively] and [runSuspendOnPlatformAdaptively].
     */
    private var isChromeOs = false

    override fun onCreate(): Boolean {
        SentryLog.d(TAG, "onCreate")

        var result = false
        runBlocking {
            context?.let {
                cacheDir = IOFile(it.filesDir, "cloud_storage_temp_files")
                it.initRealm()
                result = true
                // As describe here: https://developer.android.com/games/playgames/pg-chromeos#detect_the_platform
                isChromeOs = context?.packageManager?.hasSystemFeature("org.chromium.arc") == true
            }
        }
        return result
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = withLaxStrictMode {
        SentryLog.d(TAG, "queryRoots")
        val cursor = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)

        AccountUtils.getAllUsersSync().forEach { user ->
            cursor.addRoot(user.id.toString(), user.id.toString(), user.email)

            if (!isProviderDisabled()) {
                cloudScope.launch {
                    context?.let {
                        val okHttpClient = AccountUtils.getHttpClient(user.id)
                        AccountUtils.updateCurrentUserAndDrives(it, fromCloudStorage = true, okHttpClient = okHttpClient)
                    }
                }
            }
        }
        return cursor
    }

    override fun queryDocument(
        documentId: String,
        projection: Array<out String>?
    ): Cursor = withLaxStrictMode {
        SentryLog.d(TAG, "queryDocument(), documentId=$documentId")

        return MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
            val userId = getUserId(documentId)
            val driveDocument = getDriveFromDocId(documentId)
            val isDriveFolder = getFileIdFromDocumentId(documentId) == 1
            val isRootFolder = documentId == userId
            val isSharedWithMeFolder = getFileIdFromDocumentId(documentId) == SHARED_WITHME_FOLDER_ID
            val isMySharesFolder = getFileIdFromDocumentId(documentId) == MY_SHARES_FOLDER_ID
            val fromSharedWithMe = comeFromSharedWithMe(documentId)

            when {
                isRootFolder || isDriveFolder -> addFile(null, documentId, driveDocument.name)
                isSharedWithMeFolder -> addFile(
                    null,
                    documentId,
                    context?.getString(R.string.sharedWithMeTitle) ?: "Shared with me"
                )
                isMySharesFolder -> addFile(
                    null,
                    documentId,
                    context?.getString(R.string.mySharesTitle) ?: "My Shares"
                )
                else -> { // isFile
                    val fileId = getFileIdFromDocumentId(documentId)
                    val userDrive = UserDrive(userId.toInt(), driveDocument.id, fromSharedWithMe)
                    FileController.getRealmInstance(userDrive).use { realm ->
                        FileController.getFileProxyById(fileId, customRealm = realm)?.let { file ->
                            addFile(file, documentId)
                        }
                    }
                }
            }
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = withLaxStrictMode {
        val cursor = DocumentCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false)

        if (isProviderDisabled()) {
            cursor.extras = bundleOf(DocumentsContract.EXTRA_ERROR to (context?.getString(R.string.fileProviderExtensionError)))
            return cursor
        }

        val uri = DocumentCursor.createUri(context, parentDocumentId)
        val isNewJob = uri != oldQueryChildUri || needRefresh

        SentryLog.d(TAG, "queryChildDocuments(), parentDocumentId=$parentDocumentId, sort=$sortOrder, isNew=$isNewJob")

        if (isNewJob || oldQueryChildCursor == null) {
            oldQueryChildCursor?.cancelJob()
            oldQueryChildUri = uri
            oldQueryChildCursor = cursor
            currentParentDocumentId = parentDocumentId
            needRefresh = false
        } else {
            SentryLog.i(TAG, "Restore old cursor")
            cursor.restore(oldQueryChildCursor!!)
            cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to false)
            cursor.setNotificationUri(context?.contentResolver, uri)
            return cursor
        }

        val fileFolderId = getFileIdFromDocumentId(parentDocumentId)
        val isRootFolder = parentDocumentId == getUserId(parentDocumentId)
        val isSharedWithMeFolder = fileFolderId == SHARED_WITHME_FOLDER_ID
        val isMySharesDrive = fileFolderId == MY_SHARES_FOLDER_ID

        val userId = getUserId(parentDocumentId).toInt()
        val driveId = getDriveFromDocId(parentDocumentId).id
        val sortType = getSortType(sortOrder)

        val userDrive = UserDrive(userId, driveId, sharedWithMe = parentDocumentId.contains("$SHARED_WITHME_FOLDER_ID"))

        val isMySharesRoot = isSharedUri(parentDocumentId)
                && fileFolderId == Utils.ROOT_ID
                && parentDocumentId.contains("$MY_SHARES_FOLDER_ID")

        when {
            isRootFolder -> {
                cursor.addRootDrives(userId, isRootFolder = true)

                // Show MyShares folder
                var documentId = parentDocumentId + SEPARATOR + MY_SHARES_FOLDER_ID
                var name = context?.getString(R.string.mySharesTitle) ?: "My Shares"
                cursor.addFile(null, documentId, name)

                // Show SharedWithMe folder
                documentId = parentDocumentId + SEPARATOR + SHARED_WITHME_FOLDER_ID
                name = context?.getString(R.string.sharedWithMeTitle) ?: "Shared with me"
                cursor.addFile(null, documentId, name)
            }
            isSharedWithMeFolder -> {
                runOnPlatformAdaptively(cursor.job) {
                    FileController.getRealmInstance(userDrive).use { realm ->
                        FolderFilesProvider.getCloudStorageFiles(
                            realm = realm,
                            folderId = Utils.ROOT_ID,
                            userDrive = UserDrive(AccountUtils.currentUserId, AccountUtils.currentDriveId, sharedWithMe = true),
                            sortType = sortType,
                            transaction = cursor.addFiles(parentDocumentId, uri, isSharedWithMeFolder = true)
                        )
                    }
                }
            }
            isMySharesDrive -> cursor.addRootDrives(userId, MY_SHARES_FOLDER_ID)
            isMySharesRoot -> {
                runSuspendOnPlatformAdaptively(cursor.job) {
                    FileController.getMySharedFiles(
                        userDrive = UserDrive(userId, driveId),
                        sortType = sortType,
                        transaction = { files, _ -> cursor.addFiles(parentDocumentId, uri)(files) })
                }
            }
            else -> {
                runOnPlatformAdaptively(cursor.job) {
                    FileController.getRealmInstance(userDrive).use { realm ->
                        FolderFilesProvider.getCloudStorageFiles(
                            realm = realm,
                            folderId = fileFolderId,
                            userDrive = userDrive,
                            sortType = sortType,
                            transaction = cursor.addFiles(parentDocumentId, uri)
                        )
                    }
                }
            }
        }

        cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to true)
        cursor.setNotificationUri(context?.contentResolver, uri)
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        // Roots and other virtual containers must only match documents that are actually
        // inside their subtree; otherwise SAF relationship checks can be bypassed.
        val parentDocumentType = computeDocumentType(parentDocumentId)
        if (parentDocumentType !is CloudDocumentType.FileOrFolder) {
            return isDocumentIdDescendantOf(parentDocumentId, documentId)
        }

        // Folder from a Drive
        return when (val documentType = computeDocumentType(documentId)) {
            is CloudDocumentType.FileOrFolder -> isChildDocument(parentDocumentType, documentType)
            else -> super.isChildDocument(parentDocumentId, documentId)
        }
    }

    private fun isChildDocument(
        parentDocumentType: CloudDocumentType.FileOrFolder,
        documentType: CloudDocumentType.FileOrFolder,
    ): Boolean = when {
        parentDocumentType.userDrive == documentType.userDrive -> {
            val userDrive = documentType.userDrive
            FileController.getRealmInstance(userDrive).use { realm ->
                val parentFolderProxy = FileController.getFileProxyById(parentDocumentType.fileId, customRealm = realm)
                    ?: return@use false
                val folderProxy = FileController.getFileProxyById(documentType.fileId, customRealm = realm)
                    ?: return@use false

                fun isDirectChild() = folderProxy.parentId == parentDocumentType.fileId
                fun isGrandChild() = folderProxy.getRemotePath(userDrive).startsWith(parentFolderProxy.getRemotePath(userDrive))

                return@use isDirectChild() || isGrandChild()
            }
        }
        else -> false
    }

    private fun DocumentCursor.addFiles(
        parentDocumentId: String,
        uri: Uri,
        isSharedWithMeFolder: Boolean = false,
    ): (files: ArrayList<File>) -> Unit = { files ->
        job.ensureActive()
        files.forEach { file ->
            val sharedWithMePath = StringBuilder(SHARED_WITHME_FOLDER_ID.toString())
                .append(SEPARATOR)
                .append("${file.name}$DRIVE_SEPARATOR${file.driveId}")
            val drivePath = if (isSharedWithMeFolder) sharedWithMePath.toString() else null
            this.addFile(file, createFileDocumentId(parentDocumentId, file.id, parent = drivePath))
            job.ensureActive()
        }
        context?.contentResolver?.notifyChange(uri, null)
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor? = withLaxStrictMode {
        SentryLog.d(TAG, "openDocument(), id=$documentId, mode=$mode, signalIsCancelled: ${signal?.isCanceled}")
        if (isProviderDisabled()) {
            throw SecurityException(context?.getString(R.string.fileProviderExtensionError))
        }
        val context = context ?: return null

        fun getRemoteFile(localFile: File?, fileId: Int, driveId: Int): File? {
            val okHttpClient = runBlocking { AccountUtils.getHttpClient(getUserId(documentId).toInt()) }
            return ApiRepository.getFileDetails(localFile ?: File(id = fileId, driveId = driveId), okHttpClient).data
        }

        val isWrite = mode.indexOf('w') != -1
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        val fileId = getFileIdFromDocumentId(documentId)
        val userDrive = createUserDrive(documentId)
        val localFile = FileController.getFileByUidOrId(fileId, userDrive)

        val updatedFile = runCatching {
            getRemoteFile(localFile, fileId, userDrive.driveId)
        }.getOrNull() ?: localFile

        return updatedFile?.let {
            if (isWrite) {
                writeDataFile(context, updatedFile, userDrive, accessMode)
            } else {
                runBlocking { getDataFile(context, updatedFile, userDrive, accessMode) }
            }
        }
    }

    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<out String>?
    ): Cursor = withLaxStrictMode {
        SentryLog.d(TAG, "querySearchDocuments(), rootId=$rootId, projectionSize=${projection?.size}, $currentParentDocumentId")

        val cursor = DocumentCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false)

        if (currentParentDocumentId == null ||
            currentParentDocumentId == getUserId(currentParentDocumentId!!) ||
            getFileIdFromDocumentId(currentParentDocumentId!!) == SHARED_WITHME_FOLDER_ID ||
            getFileIdFromDocumentId(currentParentDocumentId!!) == MY_SHARES_FOLDER_ID
        ) {
            val errorText = context?.getString(R.string.cloudStorageQuerySearchImpossibleSelectDrive)
            cursor.extras = bundleOf(DocumentsContract.EXTRA_ERROR to errorText)
            return cursor
        }

        val parentDocumentId = currentParentDocumentId!!

        val uri = DocumentCursor.createUri(context, "$rootId/search/$query")
        val isNewSearch = uri != oldSearchUri

        if (isNewSearch) {
            oldSearchCursor?.close()
            oldSearchUri = uri
            oldSearchCursor = cursor
        } else {
            cursor.restore(oldSearchCursor!!)
            cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to false)
            cursor.setNotificationUri(context?.contentResolver, uri)
            return cursor
        }

        val driveId = getDriveFromDocId(parentDocumentId).id
        val userId = getUserId(parentDocumentId)
        val userDrive = UserDrive(userId.toInt(), driveId, comeFromSharedWithMe(parentDocumentId))

        runSuspendOnPlatformAdaptively(cursor.job) {
            FileController.cloudStorageSearch(userDrive, query, onResponse = { files ->
                cursor.job.ensureActive()
                files.forEach { file ->
                    cursor.addFile(file, createFileDocumentId(parentDocumentId, file.id))
                    cursor.job.ensureActive()
                }
                if (files.isNotEmpty()) context?.contentResolver?.notifyChange(uri, null)
            })
        }

        cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to true)
        cursor.setNotificationUri(context?.contentResolver, uri)
        return cursor
    }

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point?,
        signal: CancellationSignal?
    ): AssetFileDescriptor = withLaxStrictMode {
        SentryLog.d(TAG, "openDocumentThumbnail(), id=$documentId, signalIsCancelled: ${signal?.isCanceled}")

        val fileId = getFileIdFromDocumentId(documentId)
        val userId = getUserId(documentId)

        return FileController.getRealmInstance(createUserDrive(documentId)).use { realm ->

            FileController.getFileProxyById(fileId, customRealm = realm)?.let { file ->

                generateThumbnail(fileId, file, userId, signal)?.let { parcel ->
                    AssetFileDescriptor(parcel, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
                }

            } ?: super.openDocumentThumbnail(documentId, sizeHint, signal)
        }
    }

    private fun generateThumbnail(fileId: Int, file: File, userId: String, signal: CancellationSignal?): ParcelFileDescriptor? {
        val outputFolder = context?.cacheDir?.resolveContainedPath(
            "$THUMBNAIL_CACHE_DIRECTORY/$userId/${file.driveId}"
        )?.apply { if (!exists()) mkdirs() } ?: return null
        val outputFile = outputFolder.resolveContainedFile(idPrefixedFileName(fileId, file.name)) ?: return null
        val thumbnailUrl = ApiRoutes.getThumbnailUrl(file)

        val (readPipe, writePipe) = ParcelFileDescriptor.createReliablePipe()

        val job = cloudScope.launch(Dispatchers.IO) {
            ParcelFileDescriptor.AutoCloseOutputStream(writePipe).use { writeStream ->
                runCatching {
                    CacheFileLocks.withLock(outputFile) {
                        val okHttpClient = AccountUtils.getHttpClient(userId.toInt())
                        val response = DownloadOfflineFileManager.downloadFileResponseAsync(thumbnailUrl, okHttpClient)

                        if (response.isSuccessful && DownloadOfflineFileManager.saveRemoteData(TAG, response, outputFile)) {
                            writeStream.loadFromFile(outputFile)
                        } else if (outputFile.isFile) {
                            writeStream.loadFromFile(outputFile)
                        } else {
                            writePipe.closeWithError("No thumbnail available")
                        }
                    }
                }.cancellable().onFailure { exception ->
                    val event = SentryEvent(exception).apply {
                        message = Message().apply { message = "An error has occurred on generateThumbnail" }
                    }
                    if (exception !is IOException) Sentry.captureEvent(event)
                    writePipe.closeWithError(exception.message)
                }
            }
        }

        signal?.setOnCancelListener { job.cancel() }

        return readPipe
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String = withLaxStrictMode {
        SentryLog.d(TAG, "createDocument(), parentId=$parentDocumentId, mimeType=$mimeType")

        return if (mimeType.equals(DocumentsContract.Document.MIME_TYPE_DIR, true)) {
            createNewFolder(parentDocumentId, displayName) // If we want to create a new folder
        } else {
            createNewFile(parentDocumentId, displayName) // If another provider copies or moves a file into kDrive
        }
    }

    override fun deleteDocument(documentId: String): Unit = withLaxStrictMode {
        SentryLog.d(TAG, "deleteDocument(), id=$documentId")

        val context = context ?: throw IllegalStateException("Delete document failed: missing Android Context")

        FileController.getRealmInstance(createUserDrive(documentId)).use { realm ->
            FileController.getFileProxyById(getFileIdFromDocumentId(documentId), customRealm = realm)?.let { file ->

                // Delete
                val apiResponse = FileController.deleteFile(file, realm, context = context)

                if (apiResponse.isSuccess()) {

                    // Delete orphans
                    FileController.removeOrphanAndActivityFiles(realm)

                    // Refresh
                    scheduleRefresh()

                } else {
                    throw RuntimeException("Delete document failed")
                }
            }
        }
    }

    override fun renameDocument(
        documentId: String,
        displayName: String
    ): String? = withLaxStrictMode {
        SentryLog.d(TAG, "renameDocument(), id=$documentId")

        FileController.getRealmInstance(createUserDrive(documentId)).use { realm ->
            FileController.getFileProxyById(getFileIdFromDocumentId(documentId), customRealm = realm)?.let { file ->

                // Rename
                val apiResponse = FileController.renameFile(file, displayName, realm)

                if (apiResponse.isSuccess()) {
                    // Refresh
                    scheduleRefresh()

                } else {
                    throw RuntimeException("Rename document failed")
                }
            }
        }

        return null
    }

    override fun copyDocument(
        sourceDocumentId: String,
        targetParentDocumentId: String
    ): String = withLaxStrictMode {
        SentryLog.d(TAG, "copyDocument(), sourceId=$sourceDocumentId, targetParentId=$targetParentDocumentId")

        return FileController.getRealmInstance(createUserDrive(sourceDocumentId)).use { realm ->

            val fileId = getFileIdFromDocumentId(sourceDocumentId)
            val file =
                FileController.getFileProxyById(fileId, customRealm = realm) ?: throw IllegalStateException("File not found")
            val targetParentFileId = getFileIdFromDocumentId(targetParentDocumentId)

            val apiResponse = ApiRepository.duplicateFile(file, targetParentFileId)

            if (apiResponse.isSuccess()) {

                // Refresh
                scheduleRefresh()

                return@use sourceDocumentId
            } else {
                throw RuntimeException("Copy document failed")
            }
        }
    }

    override fun moveDocument(
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String
    ): String = withLaxStrictMode {
        SentryLog.d(
            TAG, "moveDocument(), " +
                    "sourceId=$sourceDocumentId, " +
                    "sourceParentId=$sourceParentDocumentId, " +
                    "targetParentId=$targetParentDocumentId"
        )

        return FileController.getRealmInstance(createUserDrive(sourceDocumentId)).use { realm ->

            val fileNotFoundException = IllegalStateException("File not found")

            val fileId = getFileIdFromDocumentId(sourceDocumentId)
            val file = FileController.getFileProxyById(fileId, customRealm = realm) ?: throw fileNotFoundException

            val targetParentFileId = getFileIdFromDocumentId(targetParentDocumentId)
            val targetParentFile =
                FileController.getFileProxyById(targetParentFileId, customRealm = realm) ?: throw fileNotFoundException

            val apiResponse = ApiRepository.moveFile(file, targetParentFile)

            if (apiResponse.isSuccess()) {
                realm.executeTransaction { file.deleteFromRealm() }

                // Refresh
                scheduleRefresh(sourceParentDocumentId)

                return@use sourceDocumentId

            } else {
                throw RuntimeException("Move document failed")
            }
        }
    }

    private fun createNewFolder(parentDocumentId: String, displayName: String): String {

        val userDrive = createUserDrive(parentDocumentId)
        val parentId = getFileIdFromDocumentId(parentDocumentId)

        val apiResponse = runBlocking { FileController.createFolder(displayName, parentId, true, userDrive) }
        val file = apiResponse.data

        if (apiResponse.isSuccess() && file != null) {

            FileController.addFileTo(parentId, file, userDrive)

            // Refresh
            scheduleRefresh()

            return createFileDocumentId(parentDocumentId, file.id)
        }

        throw RuntimeException("Create folder failed")
    }

    private fun createNewFile(parentDocumentId: String, displayName: String): String {

        // If we don't have the permissions, notify the user
        showSyncPermissionNotification()

        val driveId = getDriveFromDocId(parentDocumentId).id
        val parentFolderId = getFileIdFromDocumentId(parentDocumentId)
        val userDrive = createUserDrive(parentDocumentId)

        val newDate = Date()
        val uploadUrl = uploadFileDirectlyUrl(
            driveId = driveId,
            directoryId = parentFolderId,
            fileName = displayName,
            fileSize = 0L,
            conflictOption = ConflictOption.RENAME,
            createdAt = newDate,
            lastModifiedAt = newDate,
        )

        val apiResponse = ApiController.callApiBlocking<ApiResponse<File>>(
            uploadUrl,
            ApiController.ApiMethod.POST,
            okHttpClient = runBlocking { AccountUtils.getHttpClient(userDrive.userId, 120) },
        )
        val file = apiResponse.data

        if (apiResponse.isSuccess() && file != null) {
            FileController.addFileTo(parentFolderId, file, userDrive)

            return createFileDocumentId(parentDocumentId, file.id)
        }

        throw RuntimeException("Copy file failed")
    }

    private fun createTempFile(): IOFile {
        if (!cacheDir.isDirectory && !cacheDir.mkdirs() && !cacheDir.isDirectory) {
            throw IOException("Invalid document provider cache folder")
        }
        return cacheDir.createUniqueTempFile()
    }

    private fun prepareTempFile(
        context: Context,
        file: File,
        userDrive: UserDrive,
        accessMode: Int,
    ): IOFile {
        val tempFile = createTempFile()
        if (accessMode and ParcelFileDescriptor.MODE_TRUNCATE != 0) return tempFile

        return runBlocking {
            try {
                val pendingWrites = UploadFile.getCloudStorageWrites(
                    userId = userDrive.userId,
                    driveId = userDrive.driveId,
                    fileId = file.id,
                    remoteFolder = file.parentId,
                    fileName = file.name,
                )
                val lockKeys = pendingWrites.mapTo(mutableSetOf()) { it.cloudStorageWriteKey() }.apply {
                    add(cloudStorageWriteKey(userDrive.userId, userDrive.driveId, file.id))
                }

                CloudStorageWriteLocks.withLocks(lockKeys) {
                    val pendingWrite = UploadFile.getLatestPendingCloudStorageWrite(
                        userId = userDrive.userId,
                        driveId = userDrive.driveId,
                        fileId = file.id,
                        remoteFolder = file.parentId,
                        fileName = file.name,
                    )
                    if (pendingWrite != null) {
                        if (!pendingWrite.isSchemeFile()) throw IOException("Pending document content is not a local file")
                        val sourceFile = pendingWrite.getUriObject().toFile()
                        if (!sourceFile.isFile) throw IOException("Pending document content is unavailable")
                        sourceFile.inputStream().use { input ->
                            tempFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    } else {
                        val latestFile = runCatching {
                            ApiRepository.getFileDetails(file, AccountUtils.getHttpClient(userDrive.userId)).data
                        }.getOrNull() ?: file
                        val descriptor = getDataFile(context, latestFile, userDrive, ParcelFileDescriptor.MODE_READ_ONLY)
                            ?: throw IOException("Document content is unavailable")
                        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                            tempFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
                tempFile
            } catch (exception: Exception) {
                tempFile.delete()
                throw exception
            }
        }
    }

    private fun writeDataFile(context: Context, file: File, userDrive: UserDrive, accessMode: Int): ParcelFileDescriptor? {
        val tempFile = prepareTempFile(context, file, userDrive, accessMode)
        val cacheFile = file.getCacheFile(context, userDrive)
        val handler = Handler(context.mainLooper)

        return ParcelFileDescriptor.open(tempFile, accessMode, handler) { exception: IOException? ->
            if (exception == null) {
                cloudScope.launch {
                    try {
                        storeCloudStorageUpload(tempFile, file, userDrive)
                    } catch (exception: Exception) {
                        tempFile.delete()
                        Sentry.captureException(exception) { scope -> scope.level = SentryLevel.WARNING }
                        return@launch
                    }
                    context.syncImmediately(isAutomaticTrigger = false)
                    CacheFileLocks.withLock(cacheFile) { cacheFile.delete() }
                }
            } else {
                tempFile.delete()
                exception.printStackTrace()
                Sentry.captureException(exception) { scope -> scope.level = SentryLevel.INFO }
            }
        }
    }

    private suspend fun storeCloudStorageUpload(tempFile: IOFile, file: File, userDrive: UserDrive) {
        val now = Date()
        val uploadFile = UploadFile(
            uri = tempFile.toUri().toString(),
            driveId = userDrive.driveId,
            fileCreatedAt = now,
            fileModifiedAt = now,
            fileName = file.name,
            fileSize = tempFile.length(),
            remoteFolder = file.parentId,
            remoteFileId = file.id,
            type = UploadFile.Type.CLOUD_STORAGE.name,
            userId = userDrive.userId,
        )
        val pendingWrites = UploadFile.getCloudStorageWrites(
            userId = userDrive.userId,
            driveId = userDrive.driveId,
            fileId = file.id,
            remoteFolder = file.parentId,
            fileName = file.name,
        )
        val lockKeys = pendingWrites.mapTo(mutableSetOf()) { it.cloudStorageWriteKey() }.apply {
            add(cloudStorageWriteKey(userDrive.userId, userDrive.driveId, file.id))
        }

        CloudStorageWriteLocks.withLocks(lockKeys) {
            UploadFile.replaceCloudStorageWrite(uploadFile)
        }
    }

    private suspend fun getDataFile(
        context: Context,
        file: File,
        userDrive: UserDrive,
        accessMode: Int,
    ): ParcelFileDescriptor? {
        val cacheFile = file.getCacheFile(context, userDrive)
        val offlineFile = file.getOfflineFile(context, userDrive.userId)

        return CacheFileLocks.withLock(cacheFile) {
            try {
                // Get offline file if it's intact
                if (offlineFile != null && file.isOfflineAndIntact(offlineFile)) {
                    return@withLock ParcelFileDescriptor.open(offlineFile, accessMode)
                }

                // Get cache file if it exists as a regular file and is updated
                if (cacheFile.isFile && !file.isObsolete(cacheFile) && file.size == cacheFile.length()) {
                    return@withLock ParcelFileDescriptor.open(cacheFile, accessMode)
                }

                // Download data file
                val okHttpClient = AccountUtils.getHttpClient(userDrive.userId)
                val response = DownloadOfflineFileManager.downloadFileResponse(
                    fileUrl = ApiRoutes.downloadFile(file),
                    okHttpClient = okHttpClient,
                    downloadInterceptor = DownloadOfflineFileManager.downloadProgressInterceptor(onProgress = { progress ->
                        SentryLog.i(TAG, "open currentProgress: $progress")
                    })
                )

                if (response.isSuccessful) {
                    DownloadOfflineFileManager.saveRemoteData(TAG, response, cacheFile)
                    cacheFile.setLastModified(file.getLastModifiedInMilliSecond())
                    return@withLock ParcelFileDescriptor.open(cacheFile, accessMode)
                }
            } catch (exception: Exception) {
                SentryLog.e(TAG, "An error has occurred on getDataFile", exception)
            }
            null
        }
    }

    private suspend fun ParcelFileDescriptor.AutoCloseOutputStream.loadCachedData(
        remoteDataHasBeenSaved: Boolean,
        cacheFile: IOFile,
        file: File,
        writePipe: ParcelFileDescriptor,
    ) {
        if (remoteDataHasBeenSaved) {
            cacheFile.setLastModified(file.getLastModifiedInMilliSecond())
            cacheFile.inputStream().use { it.copyToCancellable(this) }
        } else {
            writePipe.closeWithError("Error occurred when download remote data")
        }
    }

    private suspend fun ParcelFileDescriptor.AutoCloseOutputStream.loadFromFile(outputFile: IOFile) {
        outputFile.inputStream().use { inputStream ->
            inputStream.copyToCancellable(this)
        }
    }

    private fun scheduleRefresh(sourceParentDocumentId: String? = currentParentDocumentId) {
        sourceParentDocumentId?.let {
            needRefresh = true
            context?.contentResolver?.notifyChange(DocumentCursor.createUri(context, it), null)
        }
    }

    @SuppressLint("BatteryLife")
    private fun showSyncPermissionNotification() {
        context?.let { context ->

            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager?

            if (powerManager?.isIgnoringBatteryOptimizations(context.packageName) == false) {

                // Cancel previous notification
                context.cancelNotification(syncPermissionNotifId)

                // Display new notification
                context.buildGeneralNotification(context.getString(R.string.uploadPermissionError)).apply {
                    setContentText(context.getString(R.string.cloudStorageMissingPermissionNotifDescription))
                    setContentIntent(
                        PendingIntent.getActivity(
                            context,
                            syncPermissionNotifId,
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                "package:${context.packageName}".toUri(),
                            ),
                            PENDING_INTENT_FLAGS,
                        ),
                    )
                    NotificationManagerCompat.from(context).notifyCompat(syncPermissionNotifId, this)
                }
            }
        }
    }

    private fun MatrixCursor.addRoot(rootId: String, documentId: String, summary: String) {
        val flags = DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                DocumentsContract.Root.FLAG_SUPPORTS_RECENTS or
                DocumentsContract.Root.FLAG_SUPPORTS_SEARCH or
                DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD

        newRow().apply {
            add(DocumentsContract.Root.COLUMN_ROOT_ID, rootId)
            add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, documentId)
            add(DocumentsContract.Root.COLUMN_TITLE, context?.getString(R.string.app_name))
            add(DocumentsContract.Root.COLUMN_SUMMARY, summary)
            add(DocumentsContract.Root.COLUMN_FLAGS, flags)
            add(DocumentsContract.Root.COLUMN_ICON, R.mipmap.ic_launcher)
        }
    }

    private fun MatrixCursor.addRootDrives(
        userId: Int,
        shareFolderId: Int? = null,
        shareWithMe: Boolean = false,
        isRootFolder: Boolean = false
    ) {
        runBlocking {
            DriveInfosController.getDrives(userId, sharedWithMe = shareWithMe).forEach { drive ->
                val driveDocument = "${drive.name}$DRIVE_SEPARATOR${drive.id}"
                val documentId =
                    if (shareFolderId == null) "$userId$SEPARATOR$driveDocument$SEPARATOR${Utils.ROOT_ID}"
                    else "$userId$SEPARATOR$shareFolderId$SEPARATOR$driveDocument$SEPARATOR${Utils.ROOT_ID}"
                addFile(null, documentId, drive.name, isRootFolder)
            }
        }
    }

    private fun MatrixCursor.addFile(file: File?, documentId: String, name: String = "", isRootFolder: Boolean = false) {

        if (context == null && file != null) return

        var flags = 0

        if (file?.hasCreationRight() == true || isRootFolder) {
            flags = flags or DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
        }

        val mimetype = if (file == null || file.isFolder()) {
            DocumentsContract.Document.MIME_TYPE_DIR
        } else {
            file.getMimeType()
        }

        if (file?.isFolder() == false && file.hasThumbnail) {
            flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL
        }

        if (file != null) {
            flags = flags or
                    DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME or
                    DocumentsContract.Document.FLAG_SUPPORTS_COPY or
                    DocumentsContract.Document.FLAG_SUPPORTS_MOVE or
                    DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                    DocumentsContract.Document.FLAG_SUPPORTS_REMOVE
        }

        val fileName = context?.let { file?.getDisplayName(it) } ?: ""

        newRow().apply {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, documentId)
            add(DocumentsContract.Document.COLUMN_MIME_TYPE, mimetype)
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, file?.let { fileName } ?: name)
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file?.lastModifiedAt?.times(1000))
            add(DocumentsContract.Document.COLUMN_SIZE, file?.size)
            add(DocumentsContract.Document.COLUMN_FLAGS, flags)
        }
    }

    private fun DocumentCursor.restore(cursor: DocumentCursor) {
        var position = 0
        while (cursor.moveToPosition(position)) {
            newRow().apply {
                val docId = cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
                val mimetype = cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE))
                val displayName = cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
                val lastModified = cursor.getLong(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED))
                val size = cursor.getLong(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE))
                val flags = cursor.getInt(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS))
                add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId)
                add(DocumentsContract.Document.COLUMN_MIME_TYPE, mimetype)
                add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, displayName)
                add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, lastModified)
                add(DocumentsContract.Document.COLUMN_SIZE, size)
                add(DocumentsContract.Document.COLUMN_FLAGS, flags)
            }
            position++
        }
        job = cursor.job
    }

    private fun isDocumentIdDescendantOf(parentDocumentId: String, documentId: String): Boolean {
        if (parentDocumentId == documentId) return false
        return documentId.startsWith(parentDocumentId + SEPARATOR)
    }

    private fun computeDocumentType(documentId: String): CloudDocumentType {
        val userId = getUserId(documentId)
        if (documentId == userId) return CloudDocumentType.RootFolder

        val fileFolderId = getFileIdFromDocumentId(documentId)
        val isMySharesRoot = isSharedUri(documentId)
                && fileFolderId == Utils.ROOT_ID
                && documentId.split("/").getOrNull(1) == MY_SHARES_FOLDER_ID.toString()

        if (isMySharesRoot) return CloudDocumentType.DriveFromMySharesFolder

        return when (fileFolderId) {
            SHARED_WITHME_FOLDER_ID -> CloudDocumentType.SharedWithMeFolder
            MY_SHARES_FOLDER_ID -> CloudDocumentType.MySharesFolder
            Utils.ROOT_ID -> CloudDocumentType.DriveFolder
            else -> {
                val userDrive = UserDrive(
                    userId = userId.toInt(),
                    driveId = getDriveFromDocId(documentId).id,
                    sharedWithMe = comeFromSharedWithMe(documentId)
                )
                CloudDocumentType.FileOrFolder(fileFolderId, userDrive = userDrive)
            }
        }
    }

    /**
     * Executes the given block either synchronously on the current thread (if on Chrome OS)
     * or asynchronously in [cloudScope] otherwise.
     */
    private fun runOnPlatformAdaptively(context: CoroutineContext = EmptyCoroutineContext, block: () -> Unit) {
        if (isChromeOs) {
            block()
        } else {
            cloudScope.launch(context) { block() }
        }
    }

    /**
     * Executes the given suspend block adaptively:
     * - On Chrome OS: runs it synchronously (blocking the current thread) using [runBlocking].
     * - Otherwise: launches it asynchronously in [cloudScope].
     */
    private fun runSuspendOnPlatformAdaptively(context: CoroutineContext = EmptyCoroutineContext, block: suspend () -> Unit) {
        if (isChromeOs) {
            runBlocking { block() }
        } else {
            cloudScope.launch(context) { block() }
        }
    }

    private data class DriveDocument(val name: String, val id: Int)

    companion object {

        const val THUMBNAIL_CACHE_DIRECTORY = "thumbnails"
        private val mutex = Mutex()

        private const val TAG = "CloudStorageProvider"
        private const val SEPARATOR = "/"
        private const val DRIVE_SEPARATOR = "@"
        private const val MY_SHARES_FOLDER_ID = -1
        private const val SHARED_WITHME_FOLDER_ID = -2
        private const val PREFS_NAME = "cloud_storage_provider"
        private const val KEY_PROVIDER_DISABLED = "provider_disabled"

        private val SHARED_URI_REGEX = Regex("\\d+/-\\d+/.+$DRIVE_SEPARATOR\\d+/\\d+")

        private var currentParentDocumentId: String? = null

        private var oldQueryChildUri: Uri? = null
        private var oldQueryChildCursor: DocumentCursor? = null

        private var oldSearchUri: Uri? = null
        private var oldSearchCursor: DocumentCursor? = null

        private var needRefresh: Boolean = false

        private val syncPermissionNotifId = UUID.randomUUID().hashCode()

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_ICON
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE
        )

        suspend fun Context.initRealm() {
            mutex.withLock {
                try {
                    Realm.getDefaultInstance()
                } catch (_: Exception) {
                    Realm.init(this)
                    AccountUtils.init()
                }
            }
        }

        private fun getUserId(documentId: String) = documentId.substringBefore(SEPARATOR)

        private fun getFileIdFromDocumentId(documentId: String) = documentId.substringAfterLast(SEPARATOR).toInt()

        private fun createFileDocumentId(parentDocumentId: String, fileId: Int, parent: String? = null): String {
            val parentPath = if (parent == null) "" else "$parent$SEPARATOR"
            return parentDocumentId.substringBeforeLast(SEPARATOR) + SEPARATOR + parentPath + fileId.toString()
        }

        private fun isSharedUri(documentId: String) = documentId.matches(SHARED_URI_REGEX)

        private fun getDriveFromDocId(documentId: String): DriveDocument {
            val parentDocumentId = documentId.substringBeforeLast(SEPARATOR)
            return if (documentId.contains(DRIVE_SEPARATOR)) {
                val drivePath = parentDocumentId.substringAfter(SEPARATOR)
                val driveName = drivePath.substringBeforeLast(DRIVE_SEPARATOR)
                val driveId = drivePath.substringAfterLast(DRIVE_SEPARATOR).toInt()
                DriveDocument(name = driveName, id = driveId)
            } else DriveDocument(name = "", id = -1)
        }

        private fun getSortType(sortOrder: String?): File.SortType {
            return when (sortOrder) {
                "_display_name ASC" -> File.SortType.NAME_AZ
                "_display_name DESC" -> File.SortType.NAME_ZA
                "last_modified ASC" -> File.SortType.OLDER
                "last_modified DESC" -> File.SortType.RECENT
                "_size ASC" -> File.SortType.SMALLER
                "_size DESC" -> File.SortType.BIGGER
                else -> File.SortType.NAME_AZ
            }
        }

        fun createShareFileUri(context: Context, file: File, userDrive: UserDrive): Uri? {
            val currentUserId = userDrive.userId
            val currentDriveId = userDrive.driveId

            DriveInfosController.getDrive(currentUserId, currentDriveId)?.let { drive ->
                val baseContentUri = "content://${context.getString(R.string.CLOUD_STORAGE_AUTHORITY)}/document/"
                val sharedId = if (userDrive.sharedWithMe) "${SHARED_WITHME_FOLDER_ID}$SEPARATOR" else ""
                val content = "$currentUserId$SEPARATOR$sharedId${drive.name}$DRIVE_SEPARATOR$currentDriveId/${file.id}"
                return "$baseContentUri${URLEncoder.encode(content, "UTF-8")}".toUri()
            }

            return null
        }

        private fun comeFromSharedWithMe(documentId: String): Boolean =
            documentId.split("/").getOrNull(1) == SHARED_WITHME_FOLDER_ID.toString()

        private fun createUserDrive(documentId: String): UserDrive =
            UserDrive(
                getUserId(documentId).toInt(),
                getDriveFromDocId(documentId).id,
                comeFromSharedWithMe(documentId)
            )

        fun isDisabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_PROVIDER_DISABLED, false)
        }

        fun setDisabled(context: Context, disabled: Boolean) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val old = prefs.getBoolean(KEY_PROVIDER_DISABLED, false)
            if (old == disabled) return

            prefs.edit { putBoolean(KEY_PROVIDER_DISABLED, disabled) }
            notifyProviderChanged()
        }

        fun notifyProviderChanged() {
            val authority = appCtx.getString(R.string.CLOUD_STORAGE_AUTHORITY)
            val docBase = "content://$authority/document".toUri()
            val rootsUri = DocumentsContract.buildRootsUri(authority)
            appCtx.contentResolver.notifyChange(docBase, null)
            appCtx.contentResolver.notifyChange(rootsUri, null)
        }

        fun notifyRootsChanged() {
            val authority = appCtx.getString(R.string.CLOUD_STORAGE_AUTHORITY)
            val rootsUri = DocumentsContract.buildRootsUri(authority)
            appCtx.contentResolver.notifyChange(rootsUri, null)
        }
    }
}

private inline fun <R> withLaxStrictMode(block: () -> R): R {
    val currentPolicy = StrictMode.getThreadPolicy()
    try {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
        return block()
    } finally {
        StrictMode.setThreadPolicy(currentPolicy)
    }
}
