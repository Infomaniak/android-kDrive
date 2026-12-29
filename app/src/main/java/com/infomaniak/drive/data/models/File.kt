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
package com.infomaniak.drive.data.models

import android.content.Context
import android.net.Uri
import android.os.Parcelable
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.infomaniak.core.filetypes.FileType
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.R
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.documentprovider.CloudStorageProvider
import com.infomaniak.drive.data.models.drive.Category
import com.infomaniak.drive.data.models.file.FileConversion
import com.infomaniak.drive.data.models.file.FileExternalImport
import com.infomaniak.drive.data.models.file.FileExternalImport.FileExternalImportStatus
import com.infomaniak.drive.data.models.file.FileVersion
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.CacheFileLocks
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.RealmListParceler.FileCategoryRealmListParceler
import com.infomaniak.drive.utils.RealmListParceler.FileRealmListParceler
import com.infomaniak.drive.utils.RealmListParceler.IntRealmListParceler
import com.infomaniak.drive.utils.RealmListParceler.StringRealmListParceler
import com.infomaniak.drive.utils.Utils.INDETERMINATE_PROGRESS
import com.infomaniak.drive.utils.Utils.ROOT_ID
import com.infomaniak.drive.utils.downloadFile
import com.infomaniak.drive.utils.isUrlFile
import com.infomaniak.drive.utils.isWeblocFile
import com.infomaniak.drive.utils.publicShareCachePath
import com.infomaniak.drive.utils.resolveContainedFile
import com.infomaniak.drive.utils.resolveContainedPath
import com.infomaniak.drive.utils.serialization.FileSerializer
import io.realm.RealmList
import io.realm.RealmObject
import io.realm.RealmResults
import io.realm.annotations.Ignore
import io.realm.annotations.LinkingObjects
import io.realm.annotations.PrimaryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.invoke
import kotlinx.coroutines.withContext
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.io.IOException
import java.util.Date

/** Decoded through [FileSerializer], which only reads the API properties and derives [uid] once the payload is read. */
@Serializable(with = FileSerializer::class)
@Parcelize
open class File(
    @PrimaryKey
    var uid: String = "", // Need migration for any update
    var id: Int = 0,
    var parentId: Int = 0,
    var driveId: Int = 0,
    var name: String = "",
    var sortedName: String = name,
    var path: String = "", // remote path or Uri for uploadFile
    var type: String = "file",
    var status: String? = null,
    var visibility: String = "",
    var createdBy: Int = 0,
    var createdAt: Long = 0,
    var addedAt: Long = 0,
    var lastModifiedAt: Long = 0,
    var deletedBy: Int = 0,
    var deletedAt: Long = 0,
    var users: @WriteWith<IntRealmListParceler> RealmList<Int> = RealmList(),
    var isFavorite: Boolean = false,
    var shareLink: ShareLink? = null,
    var rights: Rights? = null,
    var categories: @WriteWith<FileCategoryRealmListParceler> RealmList<FileCategory> = RealmList(),
    var cursor: String? = null,

    /**
     * DIRECTORY ONLY
     */
    var color: String? = null,
    var dropbox: DropBox? = null,
    var externalImport: FileExternalImport? = null,

    /**
     * FILE ONLY
     */
    var size: Long? = null,
    var supportedBy: @WriteWith<StringRealmListParceler> RealmList<String>? = null,
    var extensionType: String = "",
    var version: FileVersion? = null,
    var conversion: FileConversion? = null,

    /**
     * OFFLINE
     */
    var revisedAt: Long = 0,
    var updatedAt: Long = 0,

    /**
     * LOCAL
     */
    var children: @WriteWith<FileRealmListParceler> RealmList<File> = RealmList(),
    var isComplete: Boolean = false,
    var isFromUploads: Boolean = false,
    var isMarkedAsOffline: Boolean = false,
    var isOffline: Boolean = false,
    var responseAt: Long = 0,
    var versionCode: Int = 0,
    var lastActionAt: Long = 0,

    ) : RealmObject(), Parcelable {

    val hasThumbnail inline get() = supportedBy?.contains(SupportedByType.THUMBNAIL.apiValue) ?: false
    val hasOnlyoffice inline get() = supportedBy?.contains(SupportedByType.ONLYOFFICE.apiValue) ?: false

    @LinkingObjects("children")
    @Transient
    val localParent: RealmResults<File>? = null

    @Ignore
    @Transient
    var driveColor: String = "#5C89F7"

    @Ignore
    @Transient
    var currentProgress: Int = INDETERMINATE_PROGRESS

    @IgnoredOnParcel
    @Ignore
    @Transient
    var publicShareUuid: String = ""

    @IgnoredOnParcel
    @Ignore
    @Transient
    var publicShareAuthToken: String? = null

    val revisedAtInMillis: Long inline get() = revisedAt * 1000

    fun initUid() {
        this.uid = "${id}_$driveId"
    }

    fun isManagedAndValidByRealm() = isManaged && isValid

    fun isNotManagedByRealm() = !isManaged

    fun isUsable() = isManagedAndValidByRealm() || isNotManagedByRealm()

    fun isFolder(): Boolean {
        return type == "dir"
    }

    fun isOnlyOfficePreview(): Boolean {
        return hasOnlyoffice || conversion?.whenOnlyoffice == true
    }

    fun isDropBox() = hasVisibilities(VisibilityType.IS_DROPBOX)

    fun isTrashed(): Boolean {
        return status?.contains("trash") == true
    }

    fun isPublicShared() = publicShareUuid.isNotBlank()

    fun isSharedWithMe(): Boolean {
        return hasVisibilities(VisibilityType.IS_SHARED_SPACE, VisibilityType.IS_IN_SHARED_SPACE)
    }

    fun isPDF() = getFileType() == ExtensionType.PDF
    fun isVideo() = getFileType() == ExtensionType.VIDEO

    fun getFileType(): ExtensionType {
        return if (isFromUploads) getFileTypeFromExtension() else when (extensionType) {
            ExtensionType.ARCHIVE.value -> ExtensionType.ARCHIVE
            ExtensionType.AUDIO.value -> ExtensionType.AUDIO
            ExtensionType.CODE.value -> if (isBookmark()) ExtensionType.URL else ExtensionType.CODE
            ExtensionType.FONT.value -> ExtensionType.FONT
            ExtensionType.IMAGE.value -> ExtensionType.IMAGE
            ExtensionType.PDF.value -> ExtensionType.PDF
            ExtensionType.PRESENTATION.value -> ExtensionType.PRESENTATION
            ExtensionType.SPREADSHEET.value -> ExtensionType.SPREADSHEET
            ExtensionType.TEXT.value -> ExtensionType.TEXT
            ExtensionType.VIDEO.value -> ExtensionType.VIDEO
            ExtensionType.FORM.value -> ExtensionType.FORM
            else -> when {
                isFolder() -> ExtensionType.FOLDER
                isBookmark() -> ExtensionType.URL
                else -> ExtensionType.UNKNOWN
            }
        }
    }

    fun getLastModifiedAt(): Date {
        return Date(getLastModifiedInMilliSecond())
    }

    fun getLastModifiedInMilliSecond() = lastModifiedAt * 1000

    fun getAddedAt(): Date {
        return Date(addedAt * 1000)
    }

    fun getFileCreatedAt(): Date {
        return Date(createdAt * 1000)
    }

    fun getDeletedAt(): Date {
        return Date(deletedAt * 1000)
    }

    fun getFileName(): String {
        val fileExtension = getFileExtension() ?: ""
        return when {
            fileExtension.isBlank() || isFolder() -> name
            else -> name.substringBeforeLast(fileExtension)
        }
    }

    fun getRemotePath(userDrive: UserDrive = UserDrive()): String {
        return if (path.isBlank() && id != ROOT_ID) FileController.generateAndSavePath(id, userDrive) else path
    }

    fun getFileExtension(): String? {
        val extension = name.substringAfterLast('.')
        return if (extension == name) null else ".$extension"
    }

    fun isBookmark() = name.isUrlFile() || name.isWeblocFile()

    fun isPendingUploadFolder() = isFromUploads && isFolder()

    fun isObsolete(dataFile: IOFile): Boolean {
        return !dataFile.isFile || (dataFile.lastModified() / 1000) < lastModifiedAt
    }

    fun isIntactFile(dataFile: IOFile): Boolean {
        return dataFile.isFile && dataFile.length() == size
    }

    fun isObsoleteOrNotIntact(dataFile: IOFile): Boolean {
        return isObsolete(dataFile) || !isIntactFile(dataFile)
    }

    fun getStoredFile(context: Context, userDrive: UserDrive = UserDrive()): IOFile? {
        return if (isOffline) getOfflineFile(context, userDrive.userId) else getCacheFile(context, userDrive)
    }

    fun canUseStoredFile(context: Context, userDrive: UserDrive = UserDrive()): Boolean {
        return getStoredFile(context, userDrive)?.let(::isObsoleteOrNotIntact) == false
    }

    fun isOfflineFile(context: Context, userId: Int = AccountUtils.currentUserId, checkLocalFile: Boolean = true): Boolean {
        return isOffline || (checkLocalFile && !isFolder() && getOfflineFile(context, userId)?.isFile == true)
    }

    /**
     * File is offline and local file is the same as in the server (same modification date and size)
     */
    fun isOfflineAndIntact(offlineFile: IOFile): Boolean {
        return isOffline && offlineFile.isFile &&
                (offlineFile.lastModified() / 1_000L) == lastModifiedAt && isIntactFile(offlineFile)
    }

    fun getConvertedPdfCache(context: Context, userDrive: UserDrive): IOFile {
        val folder = IOFile(context.cacheDir, "$PREVIEW_CACHE_DIRECTORY/${userDrive.userId}/${userDrive.driveId}")
        if (!folder.exists()) folder.mkdirs()
        return IOFile(folder, id.toString())
    }

    fun getOfflineFile(context: Context, userId: Int = AccountUtils.currentUserId): IOFile? {
        val userDrive = UserDrive(userId, driveId)
        val path = getRemotePath(userDrive)
        val isRootFolder = id == ROOT_ID && isFolder() && (path.isEmpty() || path == "/")
        if (!isRootFolder && (path.isBlank() || path == "/")) return null

        val storageFolder = context.externalMediaDirs?.firstOrNull() ?: context.filesDir
        val offlineDirectory = context.getString(R.string.EXPOSED_OFFLINE_DIR)
        val rootFolder = storageFolder.resolveContainedPath("$offlineDirectory/$userId/$driveId") ?: return null
        if (!isRootFolder) rootFolder.resolveContainedPath(path) ?: return null

        val child = if (isFolder()) path else path.substringBeforeLast("/", missingDelimiterValue = "")
        val folder = when {
            isRootFolder || child.isEmpty() -> rootFolder
            else -> rootFolder.resolveContainedPath(child) ?: return null
        }
        val outputFile = if (isFolder()) folder else folder.resolveContainedFile(name) ?: return null

        if (!folder.exists()) folder.mkdirs()
        return outputFile
    }

    fun getCacheFile(context: Context, userDrive: UserDrive = UserDrive()): IOFile {
        val folder = IOFile(context.cacheDir, "$DOWNLOAD_CACHE_DIRECTORY/${userDrive.userId}/${userDrive.driveId}")
        if (!folder.exists()) folder.mkdirs()
        return IOFile(folder, id.toString())
    }

    fun deleteCaches(context: Context, userDrive: UserDrive = UserDrive()) {
        if (isOffline) getOfflineFile(context, userDrive.userId)?.apply { if (exists()) delete() }
        else getCacheFile(context, userDrive).apply { if (exists()) delete() }
    }

    private fun getPublicShareCache(context: Context): IOFile {
        val folder = context.filesDir.resolveContainedPath(context.getString(R.string.EXPOSED_PUBLIC_SHARE_DIR))
            ?: throw IOException("Invalid public share cache folder")
        if (!folder.exists()) folder.mkdirs()

        val relativePath = publicShareCachePath(driveId, publicShareUuid, id, name)
        val cacheFile = folder.resolveContainedPath(relativePath) ?: throw IOException("Invalid public share cache path")
        if (!cacheFile.parentFile.exists()) cacheFile.parentFile.mkdirs()
        return folder.resolveContainedPath(relativePath) ?: throw IOException("Invalid public share cache path")
    }

    fun isDisabled(): Boolean {
        return rights?.canRead == false && rights?.canShow == false
    }

    fun isImporting(): Boolean {
        return externalImport?.let {
            it.status == FileExternalImportStatus.IN_PROGRESS.value
                    || it.status == FileExternalImportStatus.WAITING.value
                    || isCancelingImport()
        } ?: false
    }

    fun isCancelingImport() = externalImport?.status == FileExternalImportStatus.CANCELING.value

    fun isChildOfCommonDirectory(): Boolean {
        return hasVisibilities(VisibilityType.IS_IN_TEAM_SPACE_FOLDER, VisibilityType.IS_TEAM_SPACE_FOLDER)
    }

    fun hasVisibilities(vararg types: VisibilityType) = getVisibilityType() in types

    fun getWorkerTag() = "${id}_$driveId"

    fun getMimeType(): String = FileType.guessMimeTypeFromFileName(name) ?: "*/*"

    enum class Type(val value: String) {
        FILE("file"),
        DIRECTORY("dir"),
    }

    fun getVisibilityType(): VisibilityType {
        if (dropbox != null) return VisibilityType.IS_DROPBOX
        return when (visibility) {
            "is_root" -> VisibilityType.ROOT
            "is_team_space" -> VisibilityType.IS_TEAM_SPACE
            "is_team_space_folder" -> VisibilityType.IS_TEAM_SPACE_FOLDER
            "is_in_team_space_folder" -> VisibilityType.IS_IN_TEAM_SPACE_FOLDER
            "is_shared_space" -> VisibilityType.IS_SHARED_SPACE
            "is_in_shared_space" -> VisibilityType.IS_IN_SHARED_SPACE
            "is_in_private_space" -> VisibilityType.IS_IN_PRIVATE_SPACE
            IS_PRIVATE_SPACE -> VisibilityType.IS_PRIVATE
            else -> VisibilityType.UNKNOWN
        }
    }

    fun getDisplayName(context: Context): String {
        return when (getVisibilityType()) {
            VisibilityType.IS_PRIVATE -> context.getString(R.string.localizedFilenamePrivateTeamSpace)
            VisibilityType.IS_TEAM_SPACE -> context.getString(R.string.localizedFilenameTeamSpace)
            else -> name
        }
    }

    // TODO This function is called in the FileAdapter, for each File, and is getting the RealmInstance each time. This is not very efficient.
    fun getCategories(): List<Category> {
        val fileCategoriesIds = getSortedCategoriesIds()
        return DriveInfosController.getCategoriesFromIds(driveId, fileCategoriesIds.toTypedArray())
    }

    private fun getSortedCategoriesIds(): List<Int> {
        return if (isManaged) {
            categories.sort(FileCategory::addedAt.name).map { it.categoryId }
        } else {
            runCatching {
                // Because RealmList.sort will crash in case objects are not managed.
                categories.sortedBy { it.addedAt }.map { it.categoryId }
            }.onFailure { exception ->
                SentryLog.e("getSortedCategoriesIds", "Failed to do sortBy on unmanaged RealmList??", exception) { scope ->
                    scope.setExtra("categories", categories.joinToString { "id: ${it.categoryId} addedAt: ${it.addedAt}" })
                }
            }.getOrDefault(emptyList())
        }
    }

    fun isAllowedToBeColored() = rights?.colorable ?: false

    fun hasCreationRight() = isFolder() && rights?.canCreateFile == true

    fun createdByCurrentUser() = createdBy == AccountUtils.currentUserId

    // For applyFileActivity in FileController
    override fun equals(other: Any?): Boolean {
        if (other is File) {
            return isUsable() && other.isUsable() && other.id == id
        }
        return super.equals(other)
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + driveId
        return result
    }

    enum class VisibilityType {
        ROOT,
        IS_PRIVATE,
        IS_DROPBOX,
        IS_SHARED_SPACE,
        IS_TEAM_SPACE,
        IS_TEAM_SPACE_FOLDER,
        IS_IN_TEAM_SPACE_FOLDER,
        IS_IN_SHARED_SPACE,
        IS_IN_PRIVATE_SPACE,
        UNKNOWN,
    }

    enum class Office(val extensionType: ExtensionType, val extension: String) {
        DOCS(ExtensionType.TEXT, "docx"),
        POINTS(ExtensionType.PRESENTATION, "pptx"),
        GRIDS(ExtensionType.SPREADSHEET, "xlsx"),
        FORM(ExtensionType.FORM, "docxf"),
        TXT(ExtensionType.TEXT, "txt")
    }

    enum class SortType(val order: String, val orderBy: String, val translation: Int) {
        NAME_AZ("asc", "name", R.string.sortNameAZ),
        NAME_ZA("desc", "name", R.string.sortNameZA),
        OLDER("asc", "last_modified_at", R.string.sortOlder),
        RECENT("desc", "last_modified_at", R.string.sortRecent),
        OLDER_TRASHED("asc", "deleted_at", R.string.sortOlder),
        RECENT_TRASHED("desc", "deleted_at", R.string.sortRecent),
        OLDEST_ADDED("asc", "added_at", R.string.sortOldestAdded),
        MOST_RECENT_ADDED("desc", "added_at", R.string.sortMostRecentAdded),
        SMALLER("asc", "size", R.string.sortSmaller),
        BIGGER("desc", "size", R.string.sortBigger),
        LEAST_RELEVANT("asc", "relevance", R.string.sortLeastRelevant),
        MOST_RELEVANT("desc", "relevance", R.string.sortMostRelevant),
        // EXTENSION("asc", "extension", R.string.sortExtension), // TODO: Awaiting API
    }

    enum class SortTypeUsage {
        FILE_LIST,
        TRASH,
        SEARCH;

        fun sortTypes(): List<SortType> = when (this) {
            FILE_LIST -> SortType.entries.filterNot {
                it in setOf(
                    SortType.OLDER_TRASHED,
                    SortType.RECENT_TRASHED,
                    SortType.LEAST_RELEVANT,
                    SortType.MOST_RELEVANT,
                )
            }
            TRASH -> SortType.entries.filterNot {
                it in setOf(SortType.OLDER, SortType.RECENT, SortType.LEAST_RELEVANT, SortType.MOST_RELEVANT)
            }
            SEARCH -> listOf(SortType.OLDER, SortType.RECENT, SortType.MOST_RELEVANT, SortType.LEAST_RELEVANT)
        }

        fun defaultSortType(): SortType = when (this) {
            FILE_LIST -> SortType.NAME_AZ
            SEARCH -> SortType.RECENT
            TRASH -> SortType.RECENT_TRASHED
        }

        fun accepts(sortType: SortType): Boolean = sortType in sortTypes()
    }

    @Parcelize
    enum class FolderPermission(
        override val icon: Int,
        override val translation: Int,
        override val description: Int
    ) : Permission {
        ONLY_ME(
            R.drawable.ic_account,
            R.string.createFolderMeOnly,
            R.string.createFolderMeOnly
        ),
        INHERIT(
            R.drawable.ic_users,
            R.string.createFolderKeepParentsRightTitle,
            R.string.createFolderKeepParentsRightDescription
        ),
        SPECIFIC_USERS(
            R.drawable.ic_users,
            R.string.createFolderSomeUsersTitle,
            R.string.createFolderSomeUsersDescription
        ),
        ALL_DRIVE_USERS(
            R.drawable.ic_drive,
            R.string.allAllDriveUsers,
            R.string.createCommonFolderAllUsersDescription
        )
    }

    enum class SupportedByType(val apiValue: String) {
        THUMBNAIL("thumbnail"),
        ONLYOFFICE("onlyoffice"),
        KMAIL("kmail")
    }

    suspend fun convertToIOFile(
        context: Context,
        userDrive: UserDrive = UserDrive(),
        shouldBePdf: Boolean = false,
        onProgress: (progress: Int) -> Unit,
        navigateToDownloadDialog: (suspend () -> Unit)? = null,
    ): IOFile {
        val isPublicShared = isPublicShared()
        val cacheFile = withContext(Dispatchers.IO) {
            when {
                isPublicShared -> getPublicShareCache(context)
                isOnlyOfficePreview() -> getConvertedPdfCache(context, userDrive)
                isOffline -> getOfflineFile(context, userDrive.userId) ?: getCacheFile(context, userDrive)
                else -> getCacheFile(context, userDrive)
            }
        }

        CacheFileLocks.withLock(cacheFile) {
            val fileNeedDownload = withContext(Dispatchers.IO) {
                if (isOnlyOfficePreview()) isObsolete(cacheFile) else isObsoleteOrNotIntact(cacheFile)
            }
            if (fileNeedDownload) {
                navigateToDownloadDialog?.invoke()
                downloadFile(cacheFile, file = this, shouldBePdf, onProgress, isPublicShared)
                Dispatchers.IO { cacheFile.setLastModified(getLastModifiedInMilliSecond()) }
            }
        }

        return cacheFile
    }

    companion object {
        const val IS_PRIVATE_SPACE = "is_private_space"
        const val DOWNLOAD_CACHE_DIRECTORY = "cloud_storage"
        const val PREVIEW_CACHE_DIRECTORY = "converted_pdf"

        /**
         * This method is here, and not directly a class method in the File class, because of a supposed Realm bug.
         * When we try to put it in the File class, the app doesn't build anymore, because of a "broken method".
         * This is not the only method in this case, search this comment in the project, and you'll see.
         * Realm's Github issue: https://github.com/realm/realm-java/issues/7637
         */
        fun File.getCloudAndFileUris(context: Context, userDrive: UserDrive = UserDrive()): Pair<Uri, Uri> {
            val cloudUri = CloudStorageProvider.createShareFileUri(context, this, userDrive)!!
            val offlineFile = getOfflineFile(context, userDrive.userId)

            return cloudUri to if (isOffline && offlineFile != null) {
                // We use the uri with scheme file because Microsoft Office don't support modifications from a content uri
                if (isOnlyOfficePreview()) {
                    offlineFile.toUri()
                } else {
                    FileProvider.getUriForFile(context, context.getString(R.string.FILE_AUTHORITY), offlineFile)
                }
            } else {
                cloudUri
            }
        }

        /**
         * This method is here, and not directly a class method in the File class, because of a supposed Realm bug.
         * When we try to put it in the File class, the app doesn't build anymore, because of a "broken method".
         * This is not the only method in this case, search this comment in the project, and you'll see.
         * Realm's Github issue: https://github.com/realm/realm-java/issues/7637
         */
        fun getOfflineFolder(context: Context): IOFile {
            val mediaFolder = context.externalMediaDirs?.firstOrNull() ?: context.filesDir
            return IOFile(mediaFolder, context.getString(R.string.EXPOSED_OFFLINE_DIR))
        }

        /**
         * This method is here, and not directly a class method in the File class, because of a supposed Realm bug.
         * When we try to put it in the File class, the app doesn't build anymore, because of a "broken method".
         * This is not the only method in this case, search this comment in the project, and you'll see.
         * Realm's Github issue: https://github.com/realm/realm-java/issues/7637
         */
        fun File.getFileTypeFromExtension(): ExtensionType {
            val mimeType = getMimeType()
            return when {
                Regex("application/(zip|rar|x-tar|.*compressed|.*archive)").containsMatchIn(mimeType) -> ExtensionType.ARCHIVE
                Regex("audio/").containsMatchIn(mimeType) -> ExtensionType.AUDIO
                Regex("image/").containsMatchIn(mimeType) -> ExtensionType.IMAGE
                Regex("/pdf").containsMatchIn(mimeType) -> ExtensionType.PDF
                Regex("presentation").containsMatchIn(mimeType) -> ExtensionType.PRESENTATION
                Regex("spreadsheet|excel|comma-separated-values").containsMatchIn(mimeType) -> ExtensionType.SPREADSHEET
                Regex("document|text/plain|msword").containsMatchIn(mimeType) -> ExtensionType.TEXT
                Regex("video/").containsMatchIn(mimeType) -> ExtensionType.VIDEO
                Regex("text/|application/").containsMatchIn(mimeType) -> ExtensionType.CODE
                else -> if (getFileExtension() == ".${Office.FORM.extension}") ExtensionType.FORM else ExtensionType.UNKNOWN
            }
        }
    }
}
