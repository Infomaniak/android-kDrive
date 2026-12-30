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
package com.infomaniak.drive.data.cache

import android.content.Context
import com.infomaniak.core.auth.networking.AuthHttpClientProvider
import com.infomaniak.core.common.extensions.removeAccents
import com.infomaniak.core.network.models.ApiResponse
import com.infomaniak.core.network.models.exceptions.NetworkException
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.BuildConfig
import com.infomaniak.drive.data.api.ApiRepository
import com.infomaniak.drive.data.api.CursorApiResponse
import com.infomaniak.drive.data.models.CancellableAction
import com.infomaniak.drive.data.models.DropBox
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.File.Companion.IS_PRIVATE_SPACE
import com.infomaniak.drive.data.models.File.SortType
import com.infomaniak.drive.data.models.File.Type
import com.infomaniak.drive.data.models.FileActivity
import com.infomaniak.drive.data.models.FileCategory
import com.infomaniak.drive.data.models.MqttAction
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.file.FileExternalImport
import com.infomaniak.drive.data.models.file.FileExternalImport.FileExternalImportStatus
import com.infomaniak.drive.data.models.file.SpecialFolder.Favorites
import com.infomaniak.drive.data.models.file.SpecialFolder.Gallery
import com.infomaniak.drive.data.models.file.SpecialFolder.MyShares
import com.infomaniak.drive.data.models.file.SpecialFolder.RecentChanges
import com.infomaniak.drive.data.models.file.SpecialFolder.Search
import com.infomaniak.drive.data.models.file.SpecialFolder.SharedWithMe
import com.infomaniak.drive.data.services.MqttClientWrapper
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.RealmModules
import com.infomaniak.drive.utils.Utils.ROOT_ID
import io.realm.Realm
import io.realm.RealmConfiguration
import io.realm.RealmList
import io.realm.RealmQuery
import io.realm.RealmResults
import io.realm.Sort
import io.realm.exceptions.RealmPrimaryKeyConstraintException
import io.realm.kotlin.oneOf
import io.realm.kotlin.toFlow
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.invoke
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

object FileController {

    private const val REALM_DB_FILE = "kDrive-%d-%d.realm"
    private const val REALM_DB_SHARES_WITH_ME = "kDrive-%d-shares.realm"

    // Bound query size for large previews; 500 follows the existing storage repository batching.
    private const val OFFLINE_STATE_UID_QUERY_BATCH_SIZE = 500

    private val minDateToIgnoreCache = Calendar.getInstance().apply { add(Calendar.MONTH, -2) }.timeInMillis / 1000 // 3 month

    fun getFileById(realm: Realm, fileId: Int): File? {
        return realm.where(File::class.java).equalTo(File::id.name, fileId).findFirst()
    }

    fun refreshOfflineStates(realm: Realm, files: List<File>) {
        val detachedFiles = files.filterNot { it.isManaged }
        val filesByUid = detachedFiles.groupBy { "${it.id}_${it.driveId}" }
        filesByUid.keys.chunked(OFFLINE_STATE_UID_QUERY_BATCH_SIZE).forEach { uids ->
            realm.where(File::class.java).`in`(File::uid.name, uids.toTypedArray()).findAll().forEach { persistedFile ->
                filesByUid[persistedFile.uid]?.forEach { file ->
                    file.isOffline = persistedFile.isOffline
                    file.isMarkedAsOffline = persistedFile.isMarkedAsOffline
                }
            }
        }
    }

    fun getSharedDrive(userId: Int, fileId: Int): File? {
        getRealmInstance(UserDrive(userId = userId, sharedWithMe = true)).use { realm ->
            return realm.where(File::class.java).equalTo(File::id.name, fileId).findFirst()?.let {
                realm.copyFromRealm(it, 1)
            }
        }
    }

    // https://github.com/realm/realm-java/issues/1862
    fun emptyList(realm: Realm): RealmResults<File> = realm.where(File::class.java).alwaysFalse().findAll()

    fun getParentFileProxy(fileId: Int, userDrive: UserDrive? = null, realm: Realm? = null): File? {
        val block: (Realm) -> File? = { currentRealm ->
            getFileById(currentRealm, fileId)?.localParent?.let { parents ->
                parents.firstOrNull { it.id > 0 }
            }
        }

        return realm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    fun getParentFile(fileId: Int, userDrive: UserDrive? = null, realm: Realm? = null): File? {
        val block: (Realm) -> File? = { currentRealm ->
            getParentFileProxy(fileId, userDrive, currentRealm)?.let { parent ->
                currentRealm.copyFromRealm(parent, 0)
            }
        }
        return realm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    fun getParentFileByUid(fileId: Int, userDrive: UserDrive): File? {
        return getRealmInstance(userDrive).use { realm ->
            val parents = realm.where(File::class.java).equalTo(File::uid.name, "${fileId}_${userDrive.driveId}").findFirst()
                ?.localParent
            val parent = parents?.firstOrNull { it.id > 0 }
                ?: parents?.firstOrNull { userDrive.sharedWithMe && it.id == SharedWithMe.id }
            parent?.let { realm.copyFromRealm(it, 0) }
        }
    }

    fun getIdOfChildrenFileWithName(folderId: Int, name: String): List<Int> {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java)
                .equalTo(File::parentId.name, folderId)
                .equalTo(File::name.name, name)
                .equalTo(File::type.name, Type.DIRECTORY.value)
                .findAll()
                .map { it.id }
        }
    }

    fun generateAndSavePath(fileId: Int, driveId: Int, userDrive: UserDrive): String {
        return getRealmInstance(userDrive).use { realm ->
            getFileProxyByUid(realm, fileId, driveId)?.let { file ->
                file.path.ifEmpty {
                    val generatedPath = generatePath(file)
                    if (generatedPath.isNotBlank()) {
                        CoroutineScope(Dispatchers.IO).launch { savePath(userDrive, fileId, driveId) }
                    }
                    generatedPath
                }
            } ?: ""
        }
    }

    private fun savePath(userDrive: UserDrive, fileId: Int, driveId: Int) {
        getRealmInstance(userDrive).use { realm ->
            getFileProxyByUid(realm, fileId, driveId)?.let { file ->
                realm.executeTransaction {
                    // A concurrent move may have blanked the path and re-anchored this row's
                    // ancestry since the first generation: regenerate inside the write
                    // transaction, never write a pre-move path back over a blanked one.
                    if (file.isValid && file.path.isBlank()) file.path = generatePath(file)
                }
            }
        }
    }

    private tailrec fun generatePath(file: File, recPath: StringBuilder = StringBuilder()): String {
        // Only trust a parent that actually owns the row: matching by id alone is ambiguous in
        // multi-drive realms (ids collide across drives) and virtual collections also link rows
        // through children without being filesystem ancestors. When no such parent resolves,
        // refuse to invent a path ("") rather than guessing an unrelated ancestry.
        val folder = file.localParent?.createSnapshot()?.firstOrNull {
            it.id > 0 && it.id == file.parentId && it.driveId == file.driveId
        }
        return when {
            folder == null -> ""
            folder.id == ROOT_ID -> recPath.insert(0, "/${file.name}").toString()
            else -> generatePath(folder, recPath.insert(0, "/${file.name}"))
        }
    }

    fun getFileProxyById(fileId: Int, userDrive: UserDrive? = null, customRealm: Realm? = null): File? {
        val block: (Realm) -> File? = { realm ->
            realm.where(File::class.java).equalTo(File::id.name, fileId).findFirst()
        }
        return customRealm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    /**
     * Returns the managed [File] matching [fileId] in the given [driveId], or null.
     *
     * Unlike [getFileProxyById], matching on the uid is unambiguous in realms holding files
     * from several drives (e.g. the shared-with-me cache) where file ids alone can collide.
     * The row stays managed by [realm] so callers can read and mutate it in place.
     */
    fun getFileProxyByUid(realm: Realm, fileId: Int, driveId: Int): File? {
        return getFileByUid(realm, fileId, driveId)
    }

    fun getFileByUidOrId(fileId: Int, userDrive: UserDrive? = null): File? {
        return userDrive?.let { getFileByUid(fileId, userDrive = it) } ?: getFileById(fileId)
    }

    fun getFileCategories(fileId: Int, userDrive: UserDrive): RealmList<FileCategory>? {
        return getRealmInstance(userDrive).use { realm ->
            realm.where(File::class.java)
                .equalTo(File::uid.name, "${fileId}_${userDrive.driveId}")
                .findFirst()
                ?.let { RealmList(*realm.copyFromRealm(it.categories, 0).toTypedArray()) }
        }
    }

    private fun getFileById(fileId: Int): File? {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java).equalTo(File::id.name, fileId).findFirst()?.let {
                realm.copyFromRealm(it, 1)
            }
        }
    }

    fun getFileByUid(fileId: Int, userDrive: UserDrive): File? {
        return getRealmInstance(userDrive).use { realm ->
            getFileByUid(realm, fileId, userDrive.driveId)?.let { realm.copyFromRealm(it, 1) }
        }
    }

    private fun getFileByUid(realm: Realm, fileId: Int, driveId: Int): File? {
        return realm.where(File::class.java)
            .equalTo(File::uid.name, "${fileId}_$driveId")
            .findFirst()
    }

    suspend fun hasFile(fileId: Int, userDrive: UserDrive? = null): Boolean = forRealm(userDrive) {
        where(File::class.java)
            .equalTo(File::id.name, fileId)
            .count() > 0
    }

    fun hasFile(realm: Realm, fileId: Int): Boolean {
        return realm.where(File::class.java)
            .equalTo(File::id.name, fileId)
            .count() > 0
    }

    private suspend fun <R> forRealm(userDrive: UserDrive?, block: Realm.() -> R): R = Dispatchers.IO {
        getRealmInstance(userDrive).use(block)
    }

    fun getFolderOfflineFilesCount(folderId: Int): Long {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java)
                .equalTo(File::parentId.name, folderId)
                .equalTo(File::isOffline.name, true)
                .count()
        }
    }

    fun getFolderFilesFlow(realm: Realm, folderId: Int): Flow<RealmResults<File>> {
        return realm.where(File::class.java)
            .equalTo(File::parentId.name, folderId)
            .findAllAsync()
            .toFlow()
    }

    fun getRecentFolders(realm: Realm, recentFolderNumber: Int): Flow<List<File>> {
        return realm.where(File::class.java)
            .equalTo(File::type.name, Type.DIRECTORY.value)
            .greaterThan(File::id.name, ROOT_ID)
            .greaterThan(File::parentId.name, ROOT_ID)
            .sort(File::lastModifiedAt.name, Sort.DESCENDING)
            .limit(recentFolderNumber.toLong())
            .sort(File::lastModifiedAt.name, Sort.ASCENDING)
            .findAllAsync()
            .toFlow()
    }

    //region isMarkedAsOffline
    fun hasFilesMarkedAsOffline(folderId: Int): Boolean {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java)
                .equalTo(File::parentId.name, folderId)
                .equalTo(File::isMarkedAsOffline.name, true)
                .notEqualTo(File::type.name, Type.DIRECTORY.value)
                .count() > 0
        }
    }

    fun getFolderOfflineFilesId(folderId: Int, sortType: SortType): List<Int> {
        return getRealmInstance().use { realm ->
            val realmFiles = realm.where(File::class.java)
                .equalTo(File::parentId.name, folderId)
                .equalTo(File::isMarkedAsOffline.name, true)
                .getSortQueryByOrder(sortType)
                .findAll()
            realmFiles.filter { !it.isFolder() }.map { it.id }
        }
    }

    private fun markFileAsOfflineQuery(realm: Realm, fileId: Int, isMarkedAsOffline: Boolean) {
        realm.where(File::class.java)
            .equalTo(File::id.name, fileId)
            .findFirst()?.let { file ->
                file.isMarkedAsOffline = isMarkedAsOffline
            }
    }

    fun markFilesAsOffline(customRealm: Realm? = null, filesId: List<Int>, isMarkedAsOffline: Boolean) {
        val block: (Realm) -> Unit? = { realm ->
            realm.executeTransaction {
                filesId.forEach { fileId -> markFileAsOfflineQuery(realm, fileId, isMarkedAsOffline) }
            }
        }

        customRealm?.let(block) ?: getRealmInstance().use(block)
    }

    fun markFileAsOffline(customRealm: Realm? = null, fileId: Int, isMarkedAsOffline: Boolean) {
        val block: (Realm) -> Unit? = { realm ->
            realm.executeTransaction {
                markFileAsOfflineQuery(realm, fileId, isMarkedAsOffline)
            }
        }
        customRealm?.let(block) ?: getRealmInstance().use(block)
    }
    //endregion

    fun removeFile(
        fileId: Int,
        keepFileCaches: ArrayList<Int> = arrayListOf(),
        keepFiles: ArrayList<Int> = arrayListOf(),
        customRealm: Realm? = null,
        recursive: Boolean = true,
    ) {
        val block: (Realm) -> Unit? = { realm ->
            getFileById(realm, fileId)?.let { file ->
                if (recursive) {
                    file.children.createSnapshot().forEach {
                        if (!keepFiles.contains(it.id)) removeFile(it.id, keepFileCaches, keepFiles, realm)
                    }
                }
                runCatching {
                    if (!keepFileCaches.contains(fileId)) file.deleteCaches(Realm.getApplicationContext()!!)
                    if (!keepFiles.contains(fileId)) realm.executeTransaction { if (file.isValid) file.deleteFromRealm() }
                }.onFailure { exception ->
                    Sentry.captureException(exception) { scope ->
                        scope.setExtra("with custom realm", "${customRealm != null}")
                        scope.setExtra("recursive", "$recursive")
                    }
                }
                Unit
            }
        }
        customRealm?.let(block) ?: getRealmInstance().use(block)
    }

    fun renameFile(file: File, newName: String, realm: Realm? = null): ApiResponse<CancellableAction> {
        val apiResponse = ApiRepository.renameFile(file, newName)
        if (apiResponse.isSuccess()) {
            // Update the uid-selected row: reselecting by bare id can rename another drive's
            // colliding row and leave the renamed one stale in multi-drive realms.
            val block: (Realm) -> Unit = { currentRealm ->
                currentRealm.where(File::class.java)
                    .equalTo(File::uid.name, file.uid)
                    .findFirst()?.let { localFile ->
                        currentRealm.executeTransaction {
                            if (localFile.isValid) localFile.name = newName
                        }
                    }
            }
            try {
                realm?.let(block) ?: getRealmInstance().use(block)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                exception.printStackTrace()
                Sentry.captureException(exception) { scope -> scope.setExtra("custom realm", "${realm != null}") }
            }
        }
        return apiResponse
    }

    fun updateFolderColor(file: File, color: String, userDrive: UserDrive): ApiResponse<Boolean> {
        return ApiRepository.updateFolderColor(file, color).also {
            if (it.isSuccess()) updateFile(file.id, userDrive = userDrive) { localFile -> localFile.color = color }
        }
    }

    tailrec fun deleteFileAndChildrenRec(
        filesToDelete: MutableList<File>,
        realm: Realm? = null,
        userDrive: UserDrive? = null,
        context: Context,
    ) {
        if (filesToDelete.isEmpty()) return

        val file = filesToDelete.removeAt(0)
        val fileUserDrive = userDrive?.copy(driveId = file.driveId)
        val children = getFileByUidOrId(file.id, fileUserDrive)?.children ?: emptyList()

        filesToDelete.addAll(children)
        file.deleteCaches(context, fileUserDrive ?: UserDrive())
        if (fileUserDrive == null) {
            updateFile(file.id, realm) { localFile -> localFile.deleteFromRealm() }
        } else {
            val remove: (Realm) -> Unit = { currentRealm ->
                currentRealm.executeTransaction {
                    currentRealm.where(File::class.java).equalTo(File::uid.name, "${file.id}_${file.driveId}")
                        .findFirst()?.deleteFromRealm()
                }
            }
            if (realm != null) remove(realm) else getRealmInstance(fileUserDrive).use(remove)
        }

        deleteFileAndChildrenRec(filesToDelete, realm, userDrive, context)
    }

    fun deleteFile(
        file: File,
        realm: Realm? = null,
        userDrive: UserDrive? = null,
        context: Context,
        onSuccess: ((fileId: Int) -> Unit)? = null,
    ): ApiResponse<CancellableAction> = ApiRepository.deleteFile(file).also { apiResponse ->
        if (apiResponse.isSuccess()) {
            runCatching {
                deleteFileAndChildrenRec(filesToDelete = mutableListOf(file), realm, userDrive, context)
                onSuccess?.invoke(file.id)
            }.onFailure(Sentry::captureException)
        }
    }

    fun updateIsOfflineForFiles(
        fileIds: List<Int>,
        customRealm: Realm? = null,
        userDrive: UserDrive? = null,
        isOffline: Boolean,
    ) {
        val block: (Realm) -> Unit? = { currentRealm ->
            fileIds.forEach { fileId ->
                currentRealm.executeTransaction {
                    getFileById(currentRealm, fileId)?.let { file ->
                        file.isOffline = isOffline
                    }
                }
            }
        }
        customRealm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    fun updateFile(fileId: Int, realm: Realm? = null, userDrive: UserDrive? = null, transaction: (file: File) -> Unit) {
        try {
            val block: (Realm) -> Unit? = { currentRealm ->
                getFileById(currentRealm, fileId)?.let { file ->
                    currentRealm.executeTransaction {
                        if (file.isValid) transaction(file)
                    }
                }
            }
            realm?.let(block) ?: getRealmInstance(userDrive).use(block)
        } catch (exception: Exception) {
            exception.printStackTrace()
            Sentry.captureException(exception) { scope -> scope.setExtra("custom realm", "${realm != null}") }
        }
    }

    fun upsertActionFile(realm: Realm, folderId: Int, actionFile: File) {
        realm.where(File::class.java).equalTo(File::id.name, folderId).findFirst()?.let { realmFolder ->
            if (!realmFolder.children.contains(actionFile)) {
                realm.executeTransaction { realmFolder.children.add(actionFile) }
            } else {
                updateFileFromActivity(realm, actionFile, realmFolder.id)
            }
        }
    }

    fun updateShareLinkWithRemote(fileId: Int) {
        getRealmInstance().use { realm ->
            getFileProxyById(fileId, customRealm = realm)?.let { fileProxy ->
                ApiRepository.getShareLink(fileProxy).data?.let { shareLink ->
                    realm.executeTransaction { fileProxy.shareLink = shareLink }
                }
            }
        }
    }

    fun updateDropBox(fileId: Int, newDropBox: DropBox?) {
        updateFile(fileId) { fileProxy ->
            fileProxy.dropbox = newDropBox
        }
    }

    fun updateOfflineStatus(fileId: Int, isOffline: Boolean) {
        updateFile(fileId) { file ->
            file.isOffline = isOffline
        }
    }

    fun updateExistingFile(
        newFile: File,
        realm: Realm
    ) {
        getFileById(realm, newFile.id)?.let { localFile ->
            insertOrUpdateFile(realm, newFile, localFile)
        }
    }

    private fun insertOrUpdateFile(
        realm: Realm,
        newFile: File,
        oldFile: File? = null,
        moreTransaction: (() -> Unit)? = null
    ) {
        realm.executeTransaction {
            if (oldFile?.isUsable() == true) newFile.keepOldLocalFilesData(oldFile)
            moreTransaction?.invoke()
            it.insertOrUpdate(newFile)
        }
    }

    fun addChild(localFolderId: Int, newFile: File, realm: Realm) {
        getFileById(realm, localFolderId)?.let { localFolder ->
            if (!localFolder.children.contains(newFile)) {
                realm.executeTransaction { runCatching { localFolder.children.add(newFile) } }
            }
        }
    }

    fun createSharedWithMeFolderIfNeeded(userDrive: UserDrive?) {
        getRealmInstance(userDrive ?: UserDrive(sharedWithMe = true)).use {
            getFileById(realm = it, SharedWithMe.id) ?: saveFiles(SharedWithMe.file, emptyList(), realm = it)
        }
    }

    fun saveFavoritesFiles(files: List<File>, replaceOldData: Boolean = false, realm: Realm? = null) {
        saveFiles(Favorites.file, files, replaceOldData, realm)
    }

    private val searchCacheOwners = ConcurrentHashMap<UserDrive, Any>()

    fun cacheSearchFiles(
        files: List<File>,
        userDrive: UserDrive,
        owner: Any,
        isFirstPage: Boolean,
        fromRealm: Boolean = false,
        shouldWrite: () -> Boolean,
    ) {
        getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                if (!shouldWrite()) return@executeTransaction
                val searchFolder = getFileById(realm, Search.id) ?: realm.copyToRealm(Search.file)
                if (isFirstPage) searchFolder.children.clear()
                val cachedIds = searchFolder.children.mapTo(mutableSetOf()) { it.uid }
                files.filterNot(File::isFolder).forEach { file ->
                    val uid = "${file.id}_${file.driveId}"
                    val existing = realm.where(File::class.java).equalTo(File::uid.name, uid).findFirst()
                    val cached = if (fromRealm) {
                        existing ?: return@forEach
                    } else {
                        existing?.let {
                            val snapshot = realm.copyFromRealm(it, 1)
                            file.keepOldLocalFilesData(snapshot)
                            file.users = snapshot.users
                            file.version = snapshot.version
                        }
                        file.sortedName = file.sortedName.lowercase().removeAccents()
                        realm.copyToRealmOrUpdate(file)
                    }
                    if (cachedIds.add(uid)) searchFolder.children.add(cached)
                }
                if (!shouldWrite()) throw CancellationException("Search was cancelled while caching")
                searchCacheOwners[userDrive] = owner
            }
        }
    }

    fun clearSearchFiles(userDrive: UserDrive, owner: Any) {
        getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                if (!searchCacheOwners.remove(userDrive, owner)) return@executeTransaction
                getFileById(realm, Search.id)?.children?.clear()
            }
        }
    }

    private fun saveMySharesFiles(userDrive: UserDrive, files: ArrayList<File>, replaceOldData: Boolean) {
        val keepCaches = arrayListOf<Int>()
        val keepFiles = arrayListOf<Int>()
        getRealmInstance(userDrive).use { realm ->
            files.forEachIndexed { index, file ->
                val offlineFile = file.getOfflineFile(Realm.getApplicationContext()!!)

                realm.where(File::class.java).equalTo(File::id.name, file.id).findFirst()?.let { oldFile ->
                    realm.executeTransaction {
                        file.children = oldFile.children
                        keepFiles.add(file.id)
                    }
                }

                if (offlineFile != null && file.isOfflineAndIntact(offlineFile)) {
                    files[index].isOffline = true
                    keepCaches.add(file.id)
                } else offlineFile?.delete()
            }

            if (replaceOldData) removeFile(MyShares.id, keepCaches, keepFiles, realm)
            saveFiles(MyShares.file, files, replaceOldData, realm)
        }
    }

    private fun saveFiles(
        folder: File,
        files: List<File>,
        replaceOldData: Boolean = false,
        realm: Realm? = null
    ) {
        val block: (Realm) -> Unit = { currentRealm ->
            currentRealm.executeTransaction { realm ->
                val newMySharesFolder = if (replaceOldData) {
                    realm.copyToRealmOrUpdate(folder)
                } else {
                    currentRealm.where(File::class.java).equalTo(File::id.name, folder.id).findFirst()
                        ?: realm.copyToRealmOrUpdate(folder)
                }
                newMySharesFolder?.children?.addAll(realm, files)
            }
        }

        realm?.let(block) ?: getRealmInstance().use(block)
    }

    private fun getDriveFileName(userDrive: UserDrive): String {
        val realmDb = if (userDrive.sharedWithMe) REALM_DB_SHARES_WITH_ME else REALM_DB_FILE
        return realmDb.run {
            if (userDrive.sharedWithMe) format(userDrive.userId) else format(userDrive.userId, userDrive.driveId)
        }
    }

    fun getRealmConfiguration(userDrive: UserDrive?) = getRealmConfiguration(getDriveFileName(userDrive ?: UserDrive()))

    fun getRealmInstance(userDrive: UserDrive? = null): Realm = Realm.getInstance(getRealmConfiguration(userDrive))

    private fun getRealmConfiguration(dbName: String): RealmConfiguration {
        return RealmConfiguration.Builder()
            .schemaVersion(FileMigration.DB_VERSION) // Must be bumped when the schema changes
            .migration(FileMigration())
            .modules(RealmModules.LocalFilesModule())
            .name(dbName)
            .build()
    }

    /**
     * Delete all drive data cache for ne user
     * @param userId User Id
     * @param driveId Drive Id (null if all user drive)
     */
    fun deleteUserDriveFiles(userId: Int, driveId: Int? = null) {
        val filesDir = Realm.getApplicationContext()!!.filesDir
        filesDir.listFiles()?.forEach { file ->
            val match = Regex("(\\d+)-(\\d+)").find(file.name)
            match?.destructured?.let {
                val (fileUserId, fileDriveId) = it
                if (fileUserId.toInt() == userId && (driveId == null || fileDriveId.toInt() == driveId)) {
                    if (file.isDirectory) file.deleteRecursively() else file.delete()
                }
            }
        }
        DriveInfosController.deleteDrives(userId)
    }

    fun getFilesFromCache(folderId: Int, userDrive: UserDrive? = null, order: SortType = SortType.NAME_AZ): ArrayList<File> {
        return getRealmInstance(userDrive).use { currentRealm ->
            currentRealm
                .where(File::class.java)
                .equalTo(File::id.name, folderId)
                .findFirst()?.children?.where()?.getSortQueryByOrder(order)?.findAll()?.let { children ->
                    val files = ArrayList(currentRealm.copyFromRealm(children, 0))
                    // Depth 0 does not follow links, and File.rights is an embedded object:
                    // restore each row's rights so writable shared folders keep
                    // hasCreationRight() (SAF rows need it for FLAG_DIR_SUPPORTS_CREATE).
                    children.zip(files).forEach { (managed, copy) ->
                        copy.rights = managed.rights?.let { currentRealm.copyFromRealm(it, 0) }
                    }
                    files
                }
        } ?: ArrayList()
    }

    fun getFileDetails(fileId: Int, userDrive: UserDrive = UserDrive()): File? {
        fun getRemoteParentDetails(remoteFile: File, userDrive: UserDrive, realm: Realm) {
            ApiRepository.getFileDetails(File(id = remoteFile.parentId, driveId = userDrive.driveId)).data?.let {
                it.children = RealmList(remoteFile)
                insertOrUpdateFile(realm, it)
            }
        }

        val apiResponse = ApiRepository.getFileDetails(File(id = fileId, driveId = userDrive.driveId))
        return if (apiResponse.isSuccess()) {
            apiResponse.data?.let { remoteFile ->
                getRealmInstance(userDrive).use { realm ->
                    val localParentProxy = getParentFile(fileId, realm = realm)
                    if (localParentProxy == null) {
                        getRemoteParentDetails(remoteFile, userDrive, realm)
                    } else {
                        insertOrUpdateFile(realm, remoteFile, getFileProxyById(fileId, customRealm = realm))
                    }
                }
                remoteFile
            }
        } else {
            null
        }
    }

    @Throws(NetworkException::class)
    fun getRemoteFile(fileId: Int, driveId: Int, okHttpClient: OkHttpClient): File? {
        val apiResponse = ApiRepository.getFileDetails(File(id = fileId, driveId = driveId), okHttpClient)
        (apiResponse.error?.exception as? NetworkException)?.let { throw it }
        return apiResponse.data?.takeIf { apiResponse.isSuccess() }
    }

    tailrec suspend fun getMySharedFiles(
        userDrive: UserDrive,
        sortType: SortType,
        cursor: String? = null,
        onlyLocal: Boolean = false,
        transaction: (files: ArrayList<File>, isComplete: Boolean) -> Unit,
        isFirstPage: Boolean = true,
    ) {
        if (onlyLocal) {
            transaction(getFilesFromCache(MyShares.id, userDrive, sortType), true)
        } else {
            val apiResponse = ApiRepository.getMySharedFiles(
                AccountUtils.getHttpClient(userDrive.userId), userDrive.driveId, sortType, cursor
            )
            if (apiResponse.isSuccess()) {
                val apiResponseData = apiResponse.data
                when {
                    apiResponseData.isNullOrEmpty() -> transaction(arrayListOf(), true)
                    apiResponse.hasMoreAndCursorExists -> {
                        saveMySharesFiles(userDrive, apiResponseData, isFirstPage)
                        transaction(apiResponseData, false)
                        getMySharedFiles(userDrive, sortType, apiResponse.cursor, false, transaction, isFirstPage = false)
                    }
                    else -> {
                        saveMySharesFiles(userDrive, apiResponseData, isFirstPage)
                        transaction(apiResponseData, true)
                    }
                }
            } else if (isFirstPage) {
                val files = getRealmInstance(userDrive).use { realm ->
                    var sortedFiles = arrayListOf<File>()
                    realm.executeTransaction {
                        val folder = getFileById(realm, MyShares.id) ?: return@executeTransaction
                        val sorted = folder.children.where().getSortQueryByOrder(sortType).findAll().toList()
                        folder.children.clear()
                        folder.children.addAll(sorted)
                        sortedFiles = ArrayList(realm.copyFromRealm(sorted, 0))
                    }
                    sortedFiles
                }
                transaction(files, true)
            }
        }
    }

    tailrec suspend fun cloudStorageSearch(
        userDrive: UserDrive,
        query: String,
        onResponse: (files: ArrayList<File>) -> Unit,
        onOfflineFallback: () -> Unit = {},
        cursor: String? = null,
    ) {
        val order = SortType.NAME_AZ
        val apiResponse = ApiRepository.searchFiles(
            driveId = userDrive.driveId,
            query = query,
            sortType = order,
            cursor = cursor,
            okHttpClient = AccountUtils.getHttpClient(userDrive.userId)
        )

        if (apiResponse.isSuccess()) {
            val apiResponseData = apiResponse.data
            when {
                apiResponseData.isNullOrEmpty() -> onResponse(arrayListOf())
                apiResponse.hasMoreAndCursorExists -> {
                    onResponse(apiResponseData)
                    cloudStorageSearch(userDrive, query, onResponse, onOfflineFallback, apiResponse.cursor)
                }
                else -> {
                    onResponse(apiResponseData)
                }
            }
        } else if (cursor == null) {
            // The API failed on the first page: the cached rows below are an incomplete
            // fallback, not the search's real result. Reported so the provider serves the
            // failure instead of a fake final result.
            onOfflineFallback()
            onResponse(searchFiles(query, order, userDrive))
        } else {
            // A failed page in the middle of the pagination must not silently end the listing:
            // its already emitted rows would be served as a complete result. Fail the listing
            // instead (the provider drops its cached partial result on that failure).
            error("kDrive cloud storage listing failed: search page failed")
        }
    }

    fun getActivities(userDrive: UserDrive): ArrayList<FileActivity> {
        val activityResults = arrayListOf<FileActivity>()
        getRealmInstance(userDrive).use { realm ->
            realm.where(FileActivity::class.java)
                .sort(FileActivity::createdAt.name, Sort.DESCENDING)
                .findAll()?.forEach { fileActivity ->
                    fileActivity.userId?.let { userId ->
                        activityResults.add(realm.copyFromRealm(fileActivity, 1).apply {
                            user = DriveInfosController.getUsers(arrayListOf(userId)).firstOrNull()
                        })
                    }
                }
        }
        return activityResults
    }

    fun getGalleryDrive(customRealm: Realm? = null): ArrayList<File> {
        val operation: (Realm) -> ArrayList<File> = { realm ->
            realm.where(File::class.java).equalTo(File::id.name, Gallery.id).findFirst()?.let { galleryFolder ->
                realm.copyFromRealm(galleryFolder.children, 1) as ArrayList<File>
            } ?: arrayListOf()
        }
        return customRealm?.let(operation) ?: getRealmInstance().use(operation)
    }

    fun getRecentChanges(): ArrayList<File> {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java).equalTo(File::id.name, RecentChanges.id).findFirst()?.let { folder ->
                ArrayList(realm.copyFromRealm(folder.children, 0))
            } ?: arrayListOf()
        }
    }

    fun storeRecentChanges(files: ArrayList<File>, isFirstPage: Boolean = false) {
        getRealmInstance().use {
            it.executeTransaction { realm ->
                val folder = realm.where(File::class.java).equalTo(File::id.name, RecentChanges.id).findFirst()
                    ?: realm.copyToRealm(RecentChanges.file)
                if (isFirstPage) {
                    folder.children = RealmList()
                }
                files.forEach { file ->
                    realm.where(File::class.java).equalTo(File::id.name, file.id).findFirst()?.let { realmFile ->
                        file.keepOldLocalFilesData(realmFile)
                    }
                    folder.children.add(file)
                }
            }
        }
    }

    fun storeFileActivities(fileActivities: ArrayList<FileActivity>, userDrive: UserDrive) {
        getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                fileActivities.forEach { activity ->
                    activity.userId = activity.user?.id
                    activity.file?.let { file ->
                        if (file.driveId <= 0) file.driveId = userDrive.driveId
                        file.initUid()
                        realm.where(File::class.java).equalTo(File::uid.name, file.uid).findFirst()?.let { localFile ->
                            file.keepOldLocalFilesData(localFile)
                        }
                    }
                    realm.insertOrUpdate(activity)
                }
            }
        }
    }

    fun storeGalleryDrive(mediaList: List<File>, isFirstPage: Boolean = false, customRealm: Realm? = null) {
        val block: (Realm) -> Unit = {
            it.executeTransaction { realm ->
                val galleryFolder = realm.where(File::class.java).equalTo(File::id.name, Gallery.id).findFirst()
                    ?: realm.copyToRealm(Gallery.file)
                if (isFirstPage) galleryFolder.children = RealmList()
                galleryFolder.children.addAll(realm, mediaList)
            }
        }
        customRealm?.let(block) ?: getRealmInstance().use(block)
    }

    fun prependGalleryCopies(files: List<File>, userDrive: UserDrive) {
        getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                val gallery = getFileById(realm, Gallery.id) ?: realm.copyToRealm(Gallery.file)
                files.forEach { file -> gallery.children.add(0, realm.copyToRealmOrUpdate(file)) }
            }
        }
    }

    private fun RealmList<File>.addAll(realm: Realm, files: List<File>) {
        files.forEach { file ->
            realm.where(File::class.java).equalTo(File::id.name, file.id).findFirst()?.also { managedFile ->
                file.keepOldLocalFilesData(managedFile)
            }
            add(file)
        }
    }

    fun removeOrphanAndActivityFiles(customRealm: Realm? = null) {
        val block: (Realm) -> Unit = { realm ->
            realm.executeTransaction {
                realm.where(FileActivity::class.java).findAll().deleteAllFromRealm()
            }
            removeOrphanFiles(realm)
        }
        customRealm?.let(block) ?: getRealmInstance().use(block)
    }

    fun removeOrphanFiles(customRealm: Realm? = null) {
        val block: (Realm) -> Unit = { realm ->
            realm.executeTransaction {
                val activityFileUids = realm.where(FileActivity::class.java).findAll()
                    .mapNotNullTo(mutableSetOf()) { it.file?.uid }
                realm.where(File::class.java)
                    .greaterThan(File::id.name, ROOT_ID)
                    .isEmpty(File::localParent.name)
                    .apply { if (activityFileUids.isNotEmpty()) not().oneOf(File::uid.name, activityFileUids.toTypedArray()) }
                    .findAll().deleteAllFromRealm()
            }
        }
        customRealm?.let(block) ?: getRealmInstance().use(block)
    }

    fun getRealmLiveFiles(
        parentId: Int,
        realm: Realm,
        order: SortType?,
        withVisibilitySort: Boolean = true,
        isFavorite: Boolean = false,
        distinctByDrive: Boolean = false,
    ): RealmResults<File> {
        realm.refresh()
        return getRealmLiveSortedFiles(
            getFileById(realm, parentId), order, withVisibilitySort, isFavorite = isFavorite, distinctByDrive = distinctByDrive,
        )
            ?: emptyList(realm)
    }

    fun getFilesFromIdList(realm: Realm, idList: Array<Int>, order: SortType = SortType.NAME_AZ): RealmResults<File>? {
        return realm.where(File::class.java)
            .oneOf(File::id.name, idList)
            .getSortQueryByOrder(order)
            .findAll()
    }

    fun saveRemoteFiles(
        realm: Realm,
        localFolderProxy: File?,
        remoteFolder: File?,
        apiResponse: CursorApiResponse<List<File>>,
        isFirstPage: Boolean,
        isCompleteFolder: Boolean,
    ) {
        val remoteFiles = apiResponse.data ?: return

        // Save remote folder if it doesn't exist locally
        var newLocalFolderProxy: File? = null
        if (localFolderProxy == null && remoteFolder != null) {
            runCatching {
                realm.executeTransaction { newLocalFolderProxy = it.copyToRealm(remoteFolder) }
            }.onFailure { exception ->
                if (exception is RealmPrimaryKeyConstraintException) {
                    SentryLog.i("FileController", "Exception while adding a folder to Realm", exception)
                } else {
                    throw exception
                }
            }
        }
        realm.executeTransaction {
            // Restore same children data
            keepSubFolderChildren(realm, localFolderProxy?.children, remoteFiles)
            // Save to realm
            (localFolderProxy ?: newLocalFolderProxy)?.let { folderProxy ->
                // Remove old children
                if (isFirstPage) folderProxy.children.clear()
                // Add children
                folderProxy.children.addAll(remoteFiles)
                // Update folder properties
                folderProxy.isComplete = isCompleteFolder
                folderProxy.responseAt = apiResponse.responseAt
                folderProxy.cursor = apiResponse.cursor
                folderProxy.versionCode = BuildConfig.VERSION_CODE
            }
        }
    }

    private fun keepSubFolderChildren(realm: Realm, localFolderChildren: List<File>?, remoteFolderChildren: List<File>) {
        val oldChildren = localFolderChildren?.associateBy { it.id }
        remoteFolderChildren.forEach { newFile ->
            newFile.sortedName = newFile.sortedName.lowercase().removeAccents()

            val oldChild = oldChildren?.get(newFile.id) ?: getFileById(realm, newFile.id)
            oldChild?.let { oldFile ->
                newFile.keepOldLocalFilesData(oldFile)
            }

            // If the new file is an external import, start MQTT listening to receive its status updates.
            if (newFile.isImporting()) MqttClientWrapper.start(newFile.externalImport?.id)
        }
    }

    private fun getRealmLiveSortedFiles(
        localFolder: File?,
        order: SortType?,
        withVisibilitySort: Boolean = true,
        localChildren: RealmResults<File>? = null,
        isFavorite: Boolean = false,
        distinctByDrive: Boolean = false,
    ): RealmResults<File>? {
        val children = localChildren ?: localFolder?.children
        return children?.where()
            ?.apply {
                order?.let {
                    getSortQueryByOrder(it)
                    if (isFavorite) equalTo(File::isFavorite.name, true)
                    if (withVisibilitySort) sort(File::visibility.name, Sort.DESCENDING)
                    sort(File::type.name, Sort.ASCENDING)
                    distinct(if (distinctByDrive) File::uid.name else File::id.name)
                }
            }?.findAll()
    }

    fun getLocalSortedFolderFiles(
        localFolder: File?,
        order: SortType?,
        localChildren: RealmResults<File>? = null,
        currentRealm: Realm? = null,
        withVisibilitySort: Boolean = true,
        isFavorite: Boolean = false,
        distinctByDrive: Boolean = false,
    ): ArrayList<File> {
        val files = getRealmLiveSortedFiles(
            localFolder, order, withVisibilitySort, localChildren, isFavorite, distinctByDrive,
        )?.let { realmFiles ->
            localFolder?.realm?.copyFromRealm(realmFiles, 1) ?: currentRealm?.copyFromRealm(realmFiles, 1)
        }
        return files?.let { ArrayList(it) } ?: arrayListOf()
    }

    fun getOfflineFiles(
        order: SortType?,
        userDrive: UserDrive = UserDrive(),
        customRealm: Realm? = null
    ): RealmResults<File> {
        val block: (Realm) -> RealmResults<File> = { realm ->
            realm.where(File::class.java)
                .equalTo(File::isOffline.name, true)
                .notEqualTo(File::type.name, Type.DIRECTORY.value)
                .findAll()?.let { files ->
                    if (order == null) files
                    else getRealmLiveSortedFiles(localFolder = null, order = order, localChildren = files)
                } ?: emptyList(realm)
        }
        return customRealm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    fun searchFiles(
        query: String,
        order: SortType,
        userDrive: UserDrive = UserDrive(),
        customRealm: Realm? = null
    ): ArrayList<File> {
        val block: (Realm) -> ArrayList<File> = { currentRealm ->
            currentRealm.where(File::class.java).greaterThan(File::id.name, 0).like(File::name.name, "*$query*").findAll()?.let { files ->
                getLocalSortedFolderFiles(null, order, files, currentRealm)
            } ?: arrayListOf()
        }
        return customRealm?.let(block) ?: getRealmInstance(userDrive).use(block)
    }

    private fun updateFileFromActivity(realm: Realm, remoteFile: File, folderId: Int) {
        getFileProxyById(remoteFile.id, customRealm = realm)?.let { localFile ->
            insertOrUpdateFile(realm, remoteFile, localFile)
        } ?: also {
            realm.executeTransaction {
                realm.where(File::class.java).equalTo(File::id.name, folderId).findFirst()?.children?.add(remoteFile)
            }
        }
    }

    fun addFileTo(parentFolderId: Int, file: File, userDrive: UserDrive? = null) {
        getRealmInstance(userDrive).use { realm ->
            val localFolder = realm.where(File::class.java).equalTo(File::id.name, parentFolderId).findFirst()
            if (localFolder != null) {
                realm.executeTransaction {
                    localFolder.children.add(file)
                }
            }
        }
    }

    suspend fun saveRemoteFileToDb(
        remoteFile: File,
        userDrive: UserDrive,
        okHttpClient: OkHttpClient = AuthHttpClientProvider.authOkHttpClient,
    ) = Dispatchers.IO {
        getRealmInstance(userDrive).use { realm ->
            val localFile = getFileByUid(realm, remoteFile.id, userDrive.driveId)
            insertOrUpdateFile(realm, remoteFile, localFile)

            val driveId = userDrive.driveId
            resolveAndLinkFileAncestorsChain(realm, remoteFile.parentId, remoteFile.id, driveId, okHttpClient)
        }
    }

    private tailrec fun resolveAndLinkFileAncestorsChain(
        realm: Realm,
        parentId: Int,
        childId: Int,
        driveId: Int,
        okHttpClient: OkHttpClient,
    ) {
        if (parentId == 0) return
        if (tryLinkToExistingParent(realm, parentId, childId, driveId)) return

        val remoteParent = saveRemoteFileAncestorToDb(realm, parentId, childId, driveId, okHttpClient) ?: return
        resolveAndLinkFileAncestorsChain(realm, remoteParent.parentId, parentId, driveId, okHttpClient)
    }

    private fun saveRemoteFileAncestorToDb(
        realm: Realm,
        parentId: Int,
        childId: Int,
        driveId: Int,
        okHttpClient: OkHttpClient,
    ): File? {
        val remoteParent = getRemoteFile(fileId = parentId, driveId = driveId, okHttpClient = okHttpClient) ?: return null
        insertOrUpdateFile(realm, remoteParent)
        linkChildToParent(realm, parentId = parentId, childId = childId, driveId = driveId)
        return remoteParent
    }

    private fun tryLinkToExistingParent(realm: Realm, parentId: Int, childId: Int, driveId: Int): Boolean {
        if (getFileByUid(realm, parentId, driveId) == null) return false
        linkChildToParent(realm, parentId, childId, driveId)
        return true
    }

    private fun linkChildToParent(realm: Realm, parentId: Int, childId: Int, driveId: Int) {
        val parent = getFileByUid(realm, parentId, driveId)
        val child = getFileByUid(realm, childId, driveId)
        if (parent != null && child != null && !parent.children.contains(child)) {
            realm.executeTransaction { parent.children.add(child) }
        }
    }

    suspend fun createFolder(name: String, parentId: Int, onlyForMe: Boolean, userDrive: UserDrive?): ApiResponse<File> {
        val okHttpClient =
            userDrive?.userId?.let { AccountUtils.getHttpClient(it) } ?: AuthHttpClientProvider.authOkHttpClient
        val driveId = userDrive?.driveId ?: AccountUtils.currentDriveId
        return ApiRepository.createFolder(okHttpClient, driveId, parentId, name, onlyForMe)
    }

    suspend fun createCommonFolder(name: String, forAllUsers: Boolean, userDrive: UserDrive?): ApiResponse<File> {
        val okHttpClient =
            userDrive?.userId?.let { AccountUtils.getHttpClient(it) } ?: AuthHttpClientProvider.authOkHttpClient
        val driveId = userDrive?.driveId ?: AccountUtils.currentDriveId
        return ApiRepository.createTeamFolder(okHttpClient, driveId, name, forAllUsers)
    }

    private fun File.keepOldLocalFilesData(oldFile: File) {
        // We update the children here, as this method is called from different places in the app.
        oldFile.children.forEach { it.sortedName = it.sortedName.lowercase().removeAccents() }
        children = oldFile.children
        cursor = oldFile.cursor
        isComplete = oldFile.isComplete
        isOffline = oldFile.isOffline
        responseAt = oldFile.responseAt
        if (path.isEmpty() && oldFile.path.isNotEmpty()) path = oldFile.path
        if (oldFile.revisedAt > revisedAt) revisedAt = oldFile.revisedAt
        if (oldFile.lastActionAt > lastActionAt) lastActionAt = oldFile.lastActionAt
        if (oldFile.updatedAt > updatedAt) updatedAt = oldFile.updatedAt
        versionCode = oldFile.versionCode
        isMarkedAsOffline = oldFile.isMarkedAsOffline
    }

    private fun RealmQuery<File>.getSortQueryByOrder(order: SortType): RealmQuery<File> {
        return when (order) {
            SortType.NAME_AZ -> sort(File::sortedName.name, Sort.ASCENDING)
            SortType.NAME_ZA -> sort(File::sortedName.name, Sort.DESCENDING)
            SortType.OLDER -> sort(File::lastModifiedAt.name, Sort.ASCENDING)
            SortType.RECENT -> sort(File::lastModifiedAt.name, Sort.DESCENDING)
            SortType.OLDEST_ADDED -> sort(File::addedAt.name, Sort.ASCENDING)
            SortType.MOST_RECENT_ADDED -> sort(File::addedAt.name, Sort.DESCENDING)
            SortType.OLDER_TRASHED -> sort(File::deletedAt.name, Sort.ASCENDING)
            SortType.RECENT_TRASHED -> sort(File::deletedAt.name, Sort.DESCENDING)
            SortType.SMALLER -> sort(File::size.name, Sort.ASCENDING)
            SortType.BIGGER -> sort(File::size.name, Sort.DESCENDING)
            // Because we don't know how to compute relevance here, we fallback
            // on the 'last modified' sorting for this pretty unusual case.
            SortType.LEAST_RELEVANT -> sort(File::lastModifiedAt.name, Sort.ASCENDING)
            SortType.MOST_RELEVANT -> sort(File::lastModifiedAt.name, Sort.DESCENDING)
            // SortType.EXTENSION -> sort(File::convertedType.name, Sort.ASCENDING) // TODO: Implement
        }
    }

    fun updateExternalImport(driveId: Int, importId: Int, action: MqttAction) {
        when (action) {
            MqttAction.EXTERNAL_IMPORT_FINISHED -> FileExternalImportStatus.DONE
            MqttAction.EXTERNAL_IMPORT_CANCELED -> FileExternalImportStatus.CANCELED
            MqttAction.EXTERNAL_IMPORT_ERROR -> FileExternalImportStatus.FAILED
            else -> null
        }?.let { status -> updateExternalImportStatus(driveId, importId, status) }
    }

    fun updateExternalImportStatus(driveId: Int, importId: Int, newStatus: FileExternalImportStatus) {
        getRealmInstance(UserDrive(driveId = driveId)).use { realm ->
            realm.where(File::class.java)
                .equalTo("${File::externalImport.name}.${FileExternalImport::id.name}", importId)
                .findFirst()?.let { file -> realm.executeTransaction { file.externalImport?.status = newStatus.value } }
        }
    }

    fun getPrivateFolder(): File? {
        return getRealmInstance().use { realm ->
            realm.where(File::class.java)
                .equalTo(File::visibility.name, IS_PRIVATE_SPACE)
                .findFirst()
                ?.let {
                    realm.copyFromRealm(it, Int.MAX_VALUE)
                }
        }
    }
}
