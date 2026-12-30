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

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.StrictMode
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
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
import com.infomaniak.drive.data.models.file.SpecialFolder.MyShares
import com.infomaniak.drive.data.models.file.SpecialFolder.SharedWithMe
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.CacheFileLocks
import com.infomaniak.drive.utils.DownloadOfflineFileManager
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.NotificationUtils.buildGeneralNotification
import com.infomaniak.drive.utils.SyncUtils.syncImmediately
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.copyToCancellable
import io.realm.Realm
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.protocol.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.init.appCtx
import java.io.IOException
import java.net.URLEncoder
import java.util.Date
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class CloudStorageProvider : DocumentsProvider() {

    private lateinit var cacheDir: IOFile
    private val cloudScope = CoroutineScope(
        CoroutineName("CloudStorage") + Executors.newSingleThreadExecutor().asCoroutineDispatcher() +
            CoroutineExceptionHandler { _, throwable ->
                // Without this handler a failure thrown in an asynchronous listing (or any other
                // background work of this scope) is delivered to the default uncaught exception
                // handler and kills the app. Cancellation is never reported through this handler.
                SentryLog.e(TAG, "Asynchronous SAF work failed", throwable)
            }
    )

    // Searches run on their own bounded scope instead of [cloudScope]: its single thread is
    // shared with the folder listings and the queryRoots refresh, and a new search must not
    // queue behind a folder listing or behind a superseded search's in-flight page.
    private val searchScope = CoroutineScope(
        CoroutineName("CloudStorageSearch") + Dispatchers.IO.limitedParallelism(MAX_SEARCH_THREADS) +
            CoroutineExceptionHandler { _, throwable ->
                // Searches record their own failures on the slot; this handler is the last
                // resort for a Throwable escaping the coroutine (e.g. an Error), so the app is
                // not killed. Cancellation is never reported through this handler.
                SentryLog.e(TAG, "Asynchronous SAF search crashed", throwable)
            }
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
     * This flag is used to adapt execution behavior in [launchListing] and [shouldListSynchronously].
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
                        FileController.getFileProxyByUid(realm, fileId, userDrive.driveId)?.let { file ->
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
        val synchronous = shouldListSynchronously()

        // Slots always hold the full default projection so that any requested projection can be
        // served again afterwards (e.g. a client requerying a folder with more columns).
        val slotCursor = DocumentCursor(DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false)
        val cursor = DocumentCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false)

        if (isProviderDisabled()) {
            cursor.extras = bundleOf(DocumentsContract.EXTRA_ERROR to (context?.getString(R.string.fileProviderExtensionError)))
            return cursor
        }

        val notificationUri = buildChildDocumentNotificationUri(parentDocumentId)

        SentryLog.d(TAG, "queryChildDocuments(), parentDocumentId=$parentDocumentId, sort=$sortOrder, synchronous=$synchronous")

        // Whatever the slot state (fresh, still loading or already completed), this client is now
        // looking at this folder: searches and default mutation refreshes must always target it.
        currentParentDocumentId = parentDocumentId

        // A mutation only invalidates the folder it touched: drop this folder's slot if it was
        // invalidated, and leave unrelated in-flight listings (other folders) running.
        notificationUri?.let { dropInvalidatedChildDocumentSlot(parentDocumentId) }

        // Parsed before the slot handling: deciding what a synchronous caller gets from an
        // in-flight slot depends on the kind of folder being listed.
        val listingContext = parseFolderListingContext(parentDocumentId, sortOrder)

        val servedCursor = existingChildDocumentSlotCursor(
            notificationUri = notificationUri,
            slotCursor = slotCursor,
            cursor = cursor,
            synchronous = synchronous,
            listingContext = listingContext,
            parentDocumentId = parentDocumentId,
        )
        if (servedCursor != null) return servedCursor

        try {
            startChildDocumentListing(slotCursor, listingContext, synchronous, parentDocumentId)

            // A synchronous client reads the returned cursor once: a partial listing would look
            // like an empty or truncated folder forever. Fail explicitly instead.
            if (synchronous) requireListingIsCompleteForSynchronousCaller(listingContext, slotCursor)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: IllegalStateException) {
            // Do not leave a failed listing behind: the next query must rebuild it.
            removeChildDocumentSlotIf(slotCursor)
            throw exception
        }

        // Never expose the slot's own cursor to clients: a shared cursor cannot be iterated
        // concurrently by the listing job, other queries' restore copies and the client without
        // corrupting its position. Serve a snapshot projected on the requested columns instead.
        restoreSlotSnapshot(cursor, slotCursor, notificationUri, parentDocumentId)
        registerSnapshotCloseHandler(cursor, slotCursor)
        return cursor
    }

    private data class FolderListingContext(
        val fileFolderId: Int,
        val isRootFolder: Boolean,
        val isSharedWithMeFolder: Boolean,
        val isMySharesDrive: Boolean,
        val isMySharesRoot: Boolean,
        val isRegularFolder: Boolean,
        val userId: Int,
        val driveId: Int,
        val sortType: File.SortType,
        val userDrive: UserDrive,
    )

    private fun parseFolderListingContext(parentDocumentId: String, sortOrder: String?): FolderListingContext {
        val fileFolderId = getFileIdFromDocumentId(parentDocumentId)
        val isRootFolder = parentDocumentId == getUserId(parentDocumentId)
        val isSharedWithMeFolder = fileFolderId == SHARED_WITHME_FOLDER_ID
        val isMySharesDrive = fileFolderId == MY_SHARES_FOLDER_ID
        val userId = getUserId(parentDocumentId).toInt()
        val driveId = getDriveFromDocId(parentDocumentId).id
        val sortType = getSortType(sortOrder)
        val userDrive = UserDrive(userId, driveId, sharedWithMe = comeFromSharedWithMe(parentDocumentId))
        val isMySharesRoot = isSharedUri(parentDocumentId)
                && fileFolderId == Utils.ROOT_ID
                && parentDocumentId.split(SEPARATOR).getOrNull(1) == MY_SHARES_FOLDER_ID.toString()
        val isRegularFolder = !isRootFolder && !isSharedWithMeFolder && !isMySharesDrive && !isMySharesRoot

        return FolderListingContext(
            fileFolderId = fileFolderId,
            isRootFolder = isRootFolder,
            isSharedWithMeFolder = isSharedWithMeFolder,
            isMySharesDrive = isMySharesDrive,
            isMySharesRoot = isMySharesRoot,
            isRegularFolder = isRegularFolder,
            userId = userId,
            driveId = driveId,
            sortType = sortType,
            userDrive = userDrive,
        )
    }

    /**
     * Serves an already registered slot for [parentDocumentId]: returns the cursor to answer the
     * caller with, or null when no usable slot exists and a fresh listing must be started (a new
     * slot cursor is then registered under [notificationUri] for that listing).
     */
    private fun existingChildDocumentSlotCursor(
        notificationUri: Uri?,
        slotCursor: DocumentCursor,
        cursor: DocumentCursor,
        synchronous: Boolean,
        listingContext: FolderListingContext,
        parentDocumentId: String,
    ): Cursor? {
        // Slots only ever exist under a non-null notification URI: without one there is nothing
        // to claim and no way to register a fresh listing.
        var slot = notificationUri?.let {
            claimChildDocumentSlot(it, slotCursor, listingContext.sortType, parentDocumentId) { notifyChildDocumentsChanged(parentDocumentId) }
        } ?: return null
        while (true) {
            when {
                slot.cursor.job.isActive -> return inFlightChildDocumentSlotCursor(
                    slot = slot,
                    notificationUri = notificationUri,
                    cursor = cursor,
                    synchronous = synchronous,
                    listingContext = listingContext,
                    parentDocumentId = parentDocumentId,
                )
                slot.cursor.job.isCancelled || !slot.cursor.isListingComplete -> {
                    // A finished job does not guarantee a complete listing: a cancelled or failed
                    // listing (timeout, later-page error, invalidated slot) leaves partial rows
                    // behind. Discard such slots so both synchronous and asynchronous callers
                    // rebuild the folder instead of receiving incomplete rows as final results.
                    slot = replaceFailedChildDocumentSlot(
                        notificationUri,
                        slot.cursor,
                        slotCursor,
                        listingContext.sortType,
                        parentDocumentId,
                    ) { notifyChildDocumentsChanged(parentDocumentId) } ?: return null
                }
                else -> return completedChildDocumentSlotCursor(
                    slot = slot,
                    notificationUri = notificationUri,
                    cursor = cursor,
                    synchronous = synchronous,
                    listingContext = listingContext,
                )
            }
        }
    }

    /**
     * Serves a snapshot of [slotCursor]'s rows projected on [cursor]'s columns and registers the
     * notification uri, keeping the snapshot's loading state in sync with the listing that fills
     * it. The listing can finish while the snapshot is being taken and the observer registered:
     * its completion notification was then emitted before this client could observe it, so it is
     * re-emitted here and the client re-queries the final rows instead of waiting forever.
     */
    private fun restoreSlotSnapshot(
        cursor: DocumentCursor,
        slotCursor: DocumentCursor,
        notificationUri: Uri?,
        parentDocumentId: String,
    ) {
        // Rows and loading state must be captured atomically: the listing appends its final rows
        // and completes right after. Reading the state first, under the same monitor the listing
        // writer holds for its row writes (restore() takes it again, re-entrantly), guarantees
        // that a snapshot marked complete actually contains the final successful result. The
        // listing outcome travels with the snapshot: a cancelled or failed listing (timeout,
        // later-page error) must never be exposed as a completed result, even when its job
        // already finished, so the rows are served as loading and the client re-queries.
        val (isListingComplete, jobWasActive) = synchronized(slotCursor) {
            val isListingComplete = !slotCursor.job.isCancelled && slotCursor.isListingComplete
            val wasActive = slotCursor.job.isActive
            cursor.restore(slotCursor)
            isListingComplete to wasActive
        }
        cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to !isListingComplete)
        if (notificationUri == null) return
        cursor.setNotificationUri(context?.contentResolver, notificationUri)
        if (jobWasActive && !slotCursor.job.isActive) notifyChildDocumentsChanged(parentDocumentId)
    }

    private fun inFlightChildDocumentSlotCursor(
        slot: ChildDocumentSlot,
        notificationUri: Uri,
        cursor: DocumentCursor,
        synchronous: Boolean,
        listingContext: FolderListingContext,
        parentDocumentId: String,
    ): Cursor {
        val slotCursor = slot.cursor
        if (synchronous) {
            // A synchronous client must not walk away from an in-flight listing with an
            // empty folder: it waits for the running listing to finish, then serves its
            // rows or fails explicitly.
            SentryLog.i(TAG, "Synchronous query waiting for an in-flight listing")
            try {
                runBlocking {
                    withTimeoutOrNull(SYNC_LISTING_TIMEOUT_SECONDS * 1000L) { slotCursor.job.join() }
                        ?: throwCloudListingFailed("listing still in progress after $SYNC_LISTING_TIMEOUT_SECONDS seconds")
                }
                // join() also returns normally when the listing was cancelled (invalidated or
                // superseded by another query), not only when it finished: its rows must never
                // be served as complete.
                if (slotCursor.job.isCancelled) throwCloudListingFailed("listing was cancelled")

                // The waited listing may be an asynchronous one (DocumentsUI's listing of this
                // folder): a partial result cannot be served as complete to a sync client.
                requireListingIsCompleteForSynchronousCaller(listingContext, slotCursor)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IllegalStateException) {
                // A slot whose listing is still running must stay claimed: removing it would
                // let the next query start a second listing racing the first one while both
                // fill the folder. Only finished slots (failed, cancelled or incomplete) are
                // dropped so the next query rebuilds them.
                if (!slotCursor.job.isActive) removeChildDocumentSlotIf(slotCursor)
                throw exception
            }

            SentryLog.i(TAG, "Restore cursor of the waited listing")
            restoreSlotSnapshot(cursor, slotCursor, notificationUri, parentDocumentId)
            registerSnapshotCloseHandler(cursor, slotCursor)
            return cursor
        }

        // A listing is still filling this folder's slot: serve the rows already stored (if any)
        // as a progressive snapshot, so large folders show their first pages while the rest
        // loads, and never answer "complete" with an empty cursor.
        SentryLog.i(TAG, "Query on a still loading slot")
        restoreSlotSnapshot(cursor, slotCursor, notificationUri, parentDocumentId)
        registerSnapshotCloseHandler(cursor, slotCursor)
        return cursor
    }

    private fun completedChildDocumentSlotCursor(
        slot: ChildDocumentSlot,
        notificationUri: Uri,
        cursor: DocumentCursor,
        synchronous: Boolean,
        listingContext: FolderListingContext,
    ): Cursor {
        // A finished job does not guarantee a complete listing: a later page can fail, leaving
        // partial rows and an incomplete folder. Cancelled and failed slots are discarded by
        // the caller before reaching here; a synchronous caller must additionally not receive
        // a Realm-side incomplete listing as complete: validate it and discard it on failure
        // so a retry rebuilds it.
        if (synchronous) {
            try {
                requireListingIsCompleteForSynchronousCaller(listingContext, slot.cursor)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IllegalStateException) {
                removeChildDocumentSlotIf(slot.cursor)
                throw exception
            }
        }
        SentryLog.i(TAG, "Restore old cursor")
        cursor.restore(slot.cursor)
        cursor.extras = bundleOf(DocumentsContract.EXTRA_LOADING to false)
        cursor.setNotificationUri(context?.contentResolver, notificationUri)
        registerSnapshotCloseHandler(cursor, slot.cursor)
        return cursor
    }

    private fun startChildDocumentListing(
        slotCursor: DocumentCursor,
        listingContext: FolderListingContext,
        synchronous: Boolean,
        parentDocumentId: String,
    ) {
        with(listingContext) {
            when {
                isRootFolder -> {
                    slotCursor.addRootDrives(userId, isRootFolder = true)

                    // Show MyShares folder
                    var documentId = parentDocumentId + SEPARATOR + MY_SHARES_FOLDER_ID
                    var name = context?.getString(R.string.mySharesTitle) ?: "My Shares"
                    slotCursor.addFile(null, documentId, name)

                    // Show SharedWithMe folder
                    documentId = parentDocumentId + SEPARATOR + SHARED_WITHME_FOLDER_ID
                    name = context?.getString(R.string.sharedWithMeTitle) ?: "Shared with me"
                    slotCursor.addFile(null, documentId, name)
                    slotCursor.isListingComplete = true
                    slotCursor.job.complete()
                }
                isSharedWithMeFolder -> slotCursor.launchListing(synchronous) {
                    // The realm must belong to the user of the document id: the listing uses
                    // that same account, not the currently selected one.
                    val sharedWithMeUserDrive = UserDrive(userId, driveId, sharedWithMe = true)
                    // This container has no drive: anchor the listing on the dedicated
                    // shared-with-me root (SharedWithMe.id), like the SharedWithMe app screen's
                    // loadSharedWithMeFiles does. A bare id=1 anchor would collide with a real
                    // drive root cached in this multi-drive realm and re-parent shared entries
                    // onto it, corrupting the cached relationships.
                    FileController.createSharedWithMeFolderIfNeeded(sharedWithMeUserDrive)
                    FolderFilesProvider.loadSharedWithMeFiles(
                        FolderFilesProvider.FolderFilesProviderArgs(
                            folderId = Utils.ROOT_ID,
                            order = sortType,
                            userDrive = sharedWithMeUserDrive,
                        )
                    )
                    FileController.getRealmInstance(sharedWithMeUserDrive).use { realm ->
                        // loadSharedWithMeFiles does not surface its pagination outcome; the
                        // cached root row records it instead (isComplete is written on the
                        // final save of a complete listing), and it doubles as the complete
                        // local-fallback signal when the remote listing fails.
                        slotCursor.isListingComplete = FileController.getFileById(realm, SharedWithMe.id)?.isComplete == true
                    }
                    slotCursor.addFiles(parentDocumentId, isSharedWithMeFolder = true)(
                        FileController.getFilesFromCache(SharedWithMe.id, sharedWithMeUserDrive, sortType)
                    )
                }
                isMySharesDrive -> {
                    slotCursor.addRootDrives(userId, MY_SHARES_FOLDER_ID)
                    slotCursor.isListingComplete = true
                    slotCursor.job.complete()
                }
                isMySharesRoot -> slotCursor.launchListing(synchronous) {
                    FileController.getMySharedFiles(
                        userDrive = UserDrive(userId, driveId),
                        sortType = sortType,
                        // The callback is invoked once per page, in order: the last value is the
                        // listing's final outcome. A later-page failure invokes nothing, leaving
                        // the previous (false) value in place.
                        transaction = { files, isComplete ->
                            slotCursor.isListingComplete = isComplete
                            slotCursor.addFiles(parentDocumentId)(files)
                        })
                }
                else -> slotCursor.launchListing(synchronous) {
                    FileController.getRealmInstance(userDrive).use { realm ->
                        FolderFilesProvider.getCloudStorageFiles(
                            realm = realm,
                            folderId = fileFolderId,
                            userDrive = userDrive,
                            sortType = sortType,
                            transaction = { files, isComplete ->
                                slotCursor.isListingComplete = isComplete
                                slotCursor.addFiles(parentDocumentId)(files)
                            },
                        )
                    }
                }
            }
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        // Roots and other virtual containers must only match documents that are actually
        // inside their subtree; otherwise SAF relationship checks can be bypassed.
        val parentDocumentType = computeDocumentType(parentDocumentId)
        if (parentDocumentType !is CloudDocumentType.FileOrFolder) {
            if (!DocumentIds.isChildOfVirtualContainer(parentDocumentId, documentId)) return false
            // A prefix match alone would let a My Shares tree grant serve every file of the
            // drive, shared or not: the target must belong to the shared tree cached in the
            // drive's realm.
            return when (parentDocumentType) {
                is CloudDocumentType.MySharesFolder, is CloudDocumentType.DriveFromMySharesFolder ->
                    isDescendantOfMySharesTree(documentId)
                else -> true
            }
        }

        // Folder from a Drive
        return when (val documentType = computeDocumentType(documentId)) {
            is CloudDocumentType.FileOrFolder -> isChildDocument(parentDocumentType, documentType)
            else -> false
        }
    }

    private fun isChildDocument(
        parentDocumentType: CloudDocumentType.FileOrFolder,
        documentType: CloudDocumentType.FileOrFolder,
    ): Boolean {
        val userDrive = parentDocumentType.userDrive
        if (userDrive != documentType.userDrive) return false

        return FileController.getRealmInstance(userDrive).use { realm ->
            val parentFolderProxy = FileController.getFileProxyByUid(realm, parentDocumentType.fileId, userDrive.driveId)
                ?: return@use false
            val folderProxy = FileController.getFileProxyByUid(realm, documentType.fileId, userDrive.driveId)
                ?: return@use false

            // Parent and child must belong to the same drive: file ids alone are ambiguous in
            // multi-drive realms (e.g. the shared-with-me cache).
            if (folderProxy.driveId != parentFolderProxy.driveId) return@use false

            // Ancestry is verified by walking up parent links instead of comparing cached
            // remote paths: renames, in-app moves and listing refreshes can leave cached paths
            // stale, and generated paths can be polluted by drive-less virtual roots. Parent
            // links are uid-scoped lookups (file id + drive id) and stay within one drive, so
            // an ancestry that cannot be fully resolved is refused instead of guessed.
            fun isAncestorOf(): Boolean {
                var ancestorId = folderProxy.parentId
                val visited = mutableSetOf(folderProxy.id)
                repeat(MAX_ANCESTRY_DEPTH) {
                    if (ancestorId == parentFolderProxy.id) return true
                    if (ancestorId <= 0 || !visited.add(ancestorId)) return false
                    val ancestor = FileController.getFileProxyByUid(realm, ancestorId, folderProxy.driveId)
                        ?: return false
                    ancestorId = ancestor.parentId
                }
                return false
            }

            return@use isAncestorOf()
        }
    }

    /**
     * A My Shares tree grant must only serve documents that belong to the shared tree: the
     * container's prefix checks accept any file of the drive, shared or not. Shared entries
     * are cached per drive and re-parented onto the My Shares virtual root
     * (SpecialFolder.MyShares.id), so membership is verified by walking the target's parent
     * links up to a direct child of that root. Drive roots listed under the container are
     * granted entries themselves. Unresolvable targets are refused instead of guessed.
     */
    private fun isDescendantOfMySharesTree(documentId: String): Boolean {
        val fileId = try {
            getFileIdFromDocumentId(documentId)
        } catch (_: NumberFormatException) {
            return false
        }
        val driveId = try {
            getDriveFromDocId(documentId).id
        } catch (_: NumberFormatException) {
            return false
        }
        // Shared entries are cached per drive: a malformed or drive-less target cannot
        // belong to the shared tree.
        if (driveId <= 0) return false
        // Drive roots are listed under the My Shares container itself.
        if (fileId == Utils.ROOT_ID) return true

        val userId = getUserId(documentId).toIntOrNull() ?: return false
        return FileController.getRealmInstance(UserDrive(userId, driveId)).use { realm ->
            val sharedRoot = FileController.getFileById(realm, MyShares.id) ?: return@use false
            var current = FileController.getFileProxyByUid(realm, fileId, driveId) ?: return@use false
            val visited = mutableSetOf(current.id)
            repeat(MAX_ANCESTRY_DEPTH) {
                // The backlink under the shared root is required: shared rows keep their real
                // remote parentId even though they are listed by the shared root.
                if (sharedRoot.children.where().equalTo(File::uid.name, current.uid).findFirst() != null) {
                    return@use true
                }
                val parentId = current.parentId
                if (parentId <= 0 || !visited.add(parentId)) return@use false
                current = FileController.getFileProxyByUid(realm, parentId, driveId) ?: return@use false
            }
            false
        }
    }

    private fun DocumentCursor.addFiles(
        parentDocumentId: String,
        isSharedWithMeFolder: Boolean = false,
    ): (files: ArrayList<File>) -> Unit = { files ->
        job.ensureActive()
        // Row writes must not interleave with a concurrent restore() copy of this cursor.
        synchronized(this) {
            files.forEach { file ->
                val documentId = if (isSharedWithMeFolder) {
                    // Reuse the share-flow construction so the listing and the share URI can never
                    // diverge on the shared-with-me document ID format.
                    createSharedWithMeFileDocumentId(getUserId(parentDocumentId).toInt(), file)
                } else {
                    createFileDocumentId(parentDocumentId, file.id)
                }
                if (documentId != null) this.addFile(file, documentId)
                job.ensureActive()
            }
        }
        notifyChildDocumentsChanged(parentDocumentId)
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
                getDataFile(context, updatedFile, userDrive, accessMode)
            }
        }
    }

    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<out String>?
    ): Cursor = withLaxStrictMode {
        SentryLog.d(TAG, "querySearchDocuments(), rootId=$rootId, projectionSize=${projection?.size}, $currentParentDocumentId")

        // Clients always receive snapshot copies of the slot; the slot's own cursor keeps the
        // full default projection so any requested projection can be served again afterwards.
        val cursor = DocumentCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false)

        // The global is mutated by concurrent folder listings: read it once, so the key, the
        // notification uri and the launched search all describe the same folder.
        val parentDocumentId = currentParentDocumentId
        if (parentDocumentId == null || searchParentIsNotSearchable(parentDocumentId)) {
            val errorText = context?.getString(R.string.cloudStorageQuerySearchImpossibleSelectDrive)
            cursor.extras = bundleOf(DocumentsContract.EXTRA_ERROR to errorText)
            return cursor
        }

        val synchronous = shouldListSynchronously()
        val requestKey = SafSearchSlotPolicy.SearchSlotKey(
            rootId = rootId,
            query = query,
            userId = getUserId(parentDocumentId).toInt(),
            driveId = getDriveFromDocId(parentDocumentId).id,
            sharedWithMe = comeFromSharedWithMe(parentDocumentId),
        )
        val uri = DocumentCursor.createUri(context, "$rootId/search/$query")

        // Decide and install under the registry lock, so two concurrent queries cannot both
        // observe the same stale slot and both start a search for the same request.
        var startedHere = false
        var awaitCompletion = false
        val slot: SearchSlot = synchronized(searchSlotLock) {
            val decision = SafSearchSlotPolicy.decide(
                slot = searchSlot?.let { current -> synchronized(current.cursor) { current.toInfo() } },
                requestKey = requestKey,
                nowMillis = SystemClock.elapsedRealtime(),
                synchronous = synchronous,
            )
            when (decision) {
                SafSearchSlotPolicy.SearchDecision.StartNew -> {
                    startedHere = true
                    awaitCompletion = synchronous
                    startSearchSlot(uri, query, requestKey, parentDocumentId)
                }
                SafSearchSlotPolicy.SearchDecision.AwaitThenServe -> {
                    awaitCompletion = true
                    searchSlot!!
                }
                SafSearchSlotPolicy.SearchDecision.ServeError -> {
                    val current = searchSlot!!
                    // A synchronous caller must not receive a failed search as a cursor: fail
                    // explicitly instead. An offline fallback keeps serving its cached rows.
                    if (synchronous) {
                        synchronized(current.cursor) {
                            if (current.state != SafSearchSlotPolicy.SearchSlotState.OfflineFallback) {
                                throwCloudListingFailed("search failed")
                            }
                        }
                    }
                    current
                }
                SafSearchSlotPolicy.SearchDecision.ServeLoading,
                SafSearchSlotPolicy.SearchDecision.ServeFinal,
                -> searchSlot!!
            }
        }

        if (awaitCompletion) {
            awaitSearchCompletionForSynchronousCaller(slot)
        } else if (startedHere) {
            // DocumentsUI renders an empty cursor as "No matches" even while it is still
            // loading, and it fires a search after every 750 ms typing pause: wait a bounded
            // moment for the first page (or the search's outcome) so a fast response is not
            // rendered as an empty result. This runs on this query's binder thread.
            runBlocking {
                withTimeoutOrNull(SEARCH_FIRST_PAGE_WAIT_MILLIS) { slot.firstPageArrived.await() }
            }
        }

        if (restoreSearchSlotSnapshot(cursor, slot, uri)) notifySearchChanged(uri)
        return cursor
    }

    /** Root, user id, and shared-with-me / my-shares entries are not searchable folders. */
    private fun searchParentIsNotSearchable(parentDocumentId: String): Boolean =
        parentDocumentId == getUserId(parentDocumentId) ||
            getFileIdFromDocumentId(parentDocumentId) == SHARED_WITHME_FOLDER_ID ||
            getFileIdFromDocumentId(parentDocumentId) == MY_SHARES_FOLDER_ID

    /**
     * Installs a fresh slot for a new search and launches it. The search it replaces is
     * cancelled: its pages stop at the next [DocumentCursor.job.ensureActive] check instead of
     * paging through the whole drive on the search scope.
     */
    private fun startSearchSlot(
        uri: Uri,
        query: String,
        requestKey: SafSearchSlotPolicy.SearchSlotKey,
        parentDocumentId: String,
    ): SearchSlot {
        searchSlot?.let { previous ->
            // A superseded search has no client left on its old uri: mark it before cancelling
            // so its completion never notifies that uri. Such a notification would re-trigger a
            // stale query of the old text, which would restart the old search and cancel the
            // newer one the user is actually waiting for.
            previous.superseded = true
            previous.cursor.cancelJob()
        }
        val slot = SearchSlot(DocumentCursor(DEFAULT_DOCUMENT_PROJECTION, isAutoCloseableJob = false), requestKey)
        searchSlot = slot
        launchSearchListing(slot, uri, query, parentDocumentId)
        return slot
    }

    /**
     * Runs the search on the dedicated [searchScope] — never on the caller's thread, and never
     * on the folder listings' single-threaded scope, where it would queue behind them — filling
     * the slot's cursor page by page. The asynchronous body never throws: failures are recorded
     * on the slot and served as an error to the next query. Only a synchronous caller observes
     * the failure explicitly (see [awaitSearchCompletionForSynchronousCaller]).
     */
    private fun launchSearchListing(slot: SearchSlot, uri: Uri, query: String, parentDocumentId: String) {
        val slotCursor = slot.cursor
        val userDrive = UserDrive(
            userId = getUserId(parentDocumentId).toInt(),
            driveId = getDriveFromDocId(parentDocumentId).id,
            sharedWithMe = comeFromSharedWithMe(parentDocumentId),
        )

        val listing = searchScope.launch(slotCursor.job) {
            var offlineFallback = false
            try {
                FileController.cloudStorageSearch(
                    userDrive = userDrive,
                    query = query,
                    onResponse = { files -> onSearchPageReceived(slot, uri, parentDocumentId, files) },
                    onOfflineFallback = { offlineFallback = true },
                )
                // The final state transitions under the same monitor as the row writes, so a
                // snapshot reader always captures rows and outcome atomically. A cancelled slot
                // keeps the Cancelled outcome its completion handler writes: it must never be
                // served as a success it can no longer notify.
                synchronized(slotCursor) {
                    if (slotCursor.job.isActive) {
                        slot.state = if (offlineFallback) {
                            SafSearchSlotPolicy.SearchSlotState.OfflineFallback
                        } else {
                            SafSearchSlotPolicy.SearchSlotState.Succeeded
                        }
                        slot.finishedAtMillis = SystemClock.elapsedRealtime()
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                synchronized(slotCursor) {
                    slot.state = SafSearchSlotPolicy.SearchSlotState.Failed
                    slot.finishedAtMillis = SystemClock.elapsedRealtime()
                }
                SentryLog.e(TAG, "Asynchronous SAF search failed", exception)
            }
        }
        listing.invokeOnCompletion { cause -> onSearchCompleted(slot, uri, cause) }
    }

    /** Writes one page of search rows under the slot's monitor, then notifies the search uri. */
    private fun onSearchPageReceived(slot: SearchSlot, uri: Uri, parentDocumentId: String, files: ArrayList<File>) {
        val slotCursor = slot.cursor
        synchronized(slotCursor) {
            slotCursor.job.ensureActive()
            files.forEach { file ->
                slotCursor.addFile(file, createFileDocumentId(parentDocumentId, file.id))
                slotCursor.job.ensureActive()
            }
        }
        // Releases the bounded first-page wait of the query that launched this search, even for
        // an empty first page.
        slot.firstPageArrived.complete(Unit)
        if (slot.superseded) return
        // Notify even for an empty result set so that observing clients are always updated.
        notifySearchChanged(uri)
    }

    /**
     * Runs for every outcome of the search (success with zero rows, failure, crash,
     * cancellation): records the outcome on a slot still marked running, then notifies the
     * search uri so an observing client re-queries the final rows instead of waiting forever.
     * A superseded search stays quiet: its uri has no client anymore, and notifying it would
     * re-trigger a stale query of the old text, which would restart the old search and cancel
     * the current one.
     */
    private fun onSearchCompleted(slot: SearchSlot, uri: Uri, cause: Throwable?) {
        val notify: Boolean = synchronized(slot.cursor) {
            if (slot.state == SafSearchSlotPolicy.SearchSlotState.Running) {
                slot.state = when (cause) {
                    null -> SafSearchSlotPolicy.SearchSlotState.Succeeded
                    is CancellationException -> SafSearchSlotPolicy.SearchSlotState.Cancelled
                    else -> SafSearchSlotPolicy.SearchSlotState.Failed
                }
                slot.finishedAtMillis = SystemClock.elapsedRealtime()
            }
            !slot.superseded
        }
        // Also releases the bounded first-page wait of a search that ended before its first page.
        slot.firstPageArrived.complete(Unit)
        if (notify) notifySearchChanged(uri)
    }

    /**
     * A synchronous caller reads the returned cursor once: a partial search would look like
     * "No matches" or a truncated result forever. It waits for the running search (or the one
     * it just started) to finish, then is served its rows, or fails explicitly.
     */
    private fun awaitSearchCompletionForSynchronousCaller(slot: SearchSlot) {
        runBlocking {
            withTimeoutOrNull(SYNC_LISTING_TIMEOUT_SECONDS * 1000L) { slot.cursor.job.join() }
                ?: throwCloudListingFailed("search still in progress after $SYNC_LISTING_TIMEOUT_SECONDS seconds")
        }
        // join() also returns normally when the search was cancelled (superseded by a newer
        // query), not only when it finished: its rows must never be served as complete.
        if (slot.cursor.job.isCancelled) throwCloudListingFailed("search was cancelled")
        synchronized(slot.cursor) {
            when (slot.state) {
                SafSearchSlotPolicy.SearchSlotState.Succeeded,
                SafSearchSlotPolicy.SearchSlotState.OfflineFallback,
                -> Unit // served below, with the offline fallback's error extras when applicable
                else -> throwCloudListingFailed("search failed")
            }
        }
    }

    /**
     * Serves a snapshot of [slot]'s rows projected on [cursor]'s columns and registers the
     * search notification uri, with the loading or error extras of the search's current state.
     * Rows and state must be captured atomically: the search appends its final rows and
     * transitions right after, under the same monitor the snapshot reads. The outcome travels
     * with the snapshot: a cancelled or failed search is never exposed as a complete result.
     *
     * The search can also complete while the snapshot is being taken and the client registers
     * its observer: its completion notification was then emitted before this client could
     * observe it, so it is re-emitted here (returns true) and the client re-queries the final
     * rows instead of waiting forever.
     */
    private fun restoreSearchSlotSnapshot(cursor: DocumentCursor, slot: SearchSlot, uri: Uri): Boolean {
        val (extras, jobWasActive) = synchronized(slot.cursor) {
            val extras = searchExtrasFor(slot.state)
            cursor.restore(slot.cursor)
            extras to slot.cursor.job.isActive
        }
        cursor.extras = extras
        cursor.setNotificationUri(context?.contentResolver, uri)
        return jobWasActive && !slot.cursor.job.isActive && !slot.superseded
    }

    private fun notifySearchChanged(uri: Uri) {
        context?.contentResolver?.notifyChange(uri, null)
    }

    /**
     * The extras of a search snapshot for [state]: loading only while the search is still
     * running, the error text once it failed or fell back to cached rows. A SAF client shows
     * the error instead of "No matches" for an empty (or partial) result.
     */
    private fun searchExtrasFor(state: SafSearchSlotPolicy.SearchSlotState): Bundle = when (state) {
        SafSearchSlotPolicy.SearchSlotState.Running,
        SafSearchSlotPolicy.SearchSlotState.Cancelled,
        -> bundleOf(DocumentsContract.EXTRA_LOADING to true)
        SafSearchSlotPolicy.SearchSlotState.Succeeded -> bundleOf(DocumentsContract.EXTRA_LOADING to false)
        SafSearchSlotPolicy.SearchSlotState.Failed,
        SafSearchSlotPolicy.SearchSlotState.OfflineFallback,
        -> bundleOf(DocumentsContract.EXTRA_ERROR to searchErrorText)
    }

    /**
     * Single point wiring the search error text into [DocumentsContract.EXTRA_ERROR], so
     * swapping the wording is a one-line change. Reuses the existing "Results may be
     * incomplete" string: the search either failed or fell back to cached rows.
     */
    private val searchErrorText: String
        get() = context?.getString(R.string.errorNetworkDescription) ?: ""

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point?,
        signal: CancellationSignal?
    ): AssetFileDescriptor = withLaxStrictMode {
        SentryLog.d(TAG, "openDocumentThumbnail(), id=$documentId, signalIsCancelled: ${signal?.isCanceled}")

        val fileId = getFileIdFromDocumentId(documentId)
        val userId = getUserId(documentId)
        val userDrive = createUserDrive(documentId)

        return FileController.getRealmInstance(userDrive).use { realm ->

            FileController.getFileProxyByUid(realm, fileId, userDrive.driveId)?.let { file ->

                generateThumbnail(fileId, file, userId, signal)?.let { parcel ->
                    AssetFileDescriptor(parcel, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
                }

            } ?: super.openDocumentThumbnail(documentId, sizeHint, signal)
        }
    }

    private fun generateThumbnail(fileId: Int, file: File, userId: String, signal: CancellationSignal?): ParcelFileDescriptor? {
        val outputFolder = IOFile(context?.cacheDir, THUMBNAIL_CACHE_DIRECTORY).apply { if (!exists()) mkdirs() }
        val name = "${fileId}_${file.name}"
        val outputFile = IOFile(outputFolder, name)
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
                        } else if (outputFile.exists()) {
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

        val userDrive = createUserDrive(documentId)

        FileController.getRealmInstance(userDrive).use { realm ->
            FileController.getFileProxyByUid(realm, getFileIdFromDocumentId(documentId), userDrive.driveId)?.let { file ->

                // Resolve the parent before deleting: deleteFile() and removeOrphanAndActivityFiles()
                // can invalidate the managed Realm object, and reading file.parentId afterwards
                // would throw even though the remote deletion succeeded.
                val parentDocumentId = mutatedParentDocumentId(documentId, file) ?: currentParentDocumentId

                // Delete. Pass this document's user drive: without it deleteFileAndChildrenRec
                // falls back to bare-id cache lookups in the current account's realm, where
                // colliding ids in the shared-with-me cache can delete the wrong drive's row.
                val apiResponse = FileController.deleteFile(file, realm, userDrive = userDrive, context = context)

                if (apiResponse.isSuccess()) {

                    // Delete orphans
                    FileController.removeOrphanAndActivityFiles(realm)

                    // Refresh
                    scheduleRefresh(parentDocumentId)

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
            FileController.getFileProxyByUid(
                realm,
                getFileIdFromDocumentId(documentId),
                createUserDrive(documentId).driveId,
            )?.let { file ->

                // Rename
                val apiResponse = FileController.renameFile(file, displayName, realm)

                if (apiResponse.isSuccess()) {
                    // Refresh
                    scheduleRefresh(mutatedParentDocumentId(documentId, file) ?: currentParentDocumentId)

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

            val userDrive = createUserDrive(sourceDocumentId)
            val fileId = getFileIdFromDocumentId(sourceDocumentId)
            val file =
                FileController.getFileProxyByUid(realm, fileId, userDrive.driveId)
                    ?: throw IllegalStateException("File not found")
            val targetParentFileId = getFileIdFromDocumentId(targetParentDocumentId)

            // duplicateFile only sends the destination's numeric id under the source drive: a
            // target cached under another user or drive could collide with an unrelated same-id
            // folder, and a cross-drive copy would silently land in the source drive. Refuse the
            // copy before calling the API, as moveDocument does.
            check(DocumentIds.isSameUserAndDrive(userDrive, createUserDrive(targetParentDocumentId))) {
                "Copy target outside the source user and drive"
            }

            val apiResponse = ApiRepository.duplicateFile(file, targetParentFileId)

            if (apiResponse.isSuccess()) {

                // Refresh the destination: the copy only touched the target folder.
                scheduleRefresh(targetParentDocumentId)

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

            val userDrive = createUserDrive(sourceDocumentId)
            val fileId = getFileIdFromDocumentId(sourceDocumentId)
            val file = FileController.getFileProxyByUid(realm, fileId, userDrive.driveId) ?: throw fileNotFoundException

            val targetParentFileId = getFileIdFromDocumentId(targetParentDocumentId)
            val targetParentUserDrive = createUserDrive(targetParentDocumentId)

            // moveFile only sends the destination's numeric id under the source drive: a target
            // cached under another user or drive could collide with an unrelated same-id folder.
            // Refuse the move before resolving the target or calling the API.
            if (!DocumentIds.isSameUserAndDrive(userDrive, targetParentUserDrive)) {
                throw fileNotFoundException
            }
            val targetParentFile =
                FileController.getFileProxyByUid(realm, targetParentFileId, targetParentUserDrive.driveId)
                    ?: throw fileNotFoundException

            val apiResponse = ApiRepository.moveFile(file, targetParentFile)

            if (apiResponse.isSuccess()) {
                // Update the local entry instead of deleting it: removing the file would break
                // SAF relationship checks (isChildDocument) until the next listing refresh.
                moveFileLocally(realm, file, targetParentFile, userDrive)

                // Refresh both folders: the file left the source and appeared in the target.
                scheduleRefresh(sourceParentDocumentId)
                scheduleRefresh(targetParentDocumentId)

                return@use sourceDocumentId

            } else {
                throw RuntimeException("Move document failed")
            }
        }
    }

    private fun moveFileLocally(realm: Realm, file: File, newParent: File, userDrive: UserDrive) {
        val context = context ?: return

        // Capture the on-disk location before the transaction updates the cached path: an
        // offline file's copy lives in a folder derived from its old remote path and must
        // follow the move. The target folder's path is resolved after the transaction so it
        // reflects the new location, like the in-app move flow does.
        val storedFile = file.getStoredFile(context, userDrive)
        val offlineDescendants = collectOfflineDescendantCopies(realm, file, context, userDrive)

        realm.executeTransaction { moveFileToNewParent(realm, file, newParent) }

        // Keep the download cache of a non-offline file: getCacheFile() keys it on
        // userId/driveId/file id, none of which a move changes. Deleting it here would race
        // with getDataFile(), which holds CacheFileLocks over the same file while downloading,
        // and would only force a re-download.
        if (file.isOffline && !relocateOfflineCopy(context, file, storedFile, newParent, userDrive)) {
            reconcileFailedOfflineRelocation(realm, listOf(file), userDrive)
            return
        }
        relocateOfflineDescendantCopies(realm, context, offlineDescendants, userDrive)
    }

    // Collects the offline leaves of [file]'s subtree and their on-disk location: a directory
    // move must also relocate the offline copies of its descendants, since folders are never
    // offline themselves (bulk downloads skip directories). Descendants unreachable through
    // cached children links (an interrupted paginated refresh clears the parent's children
    // without deleting the omitted rows) are still caught by their cached path.
    private fun collectOfflineDescendantCopies(
        realm: Realm,
        file: File,
        context: Context,
        userDrive: UserDrive,
    ): MutableList<Pair<File, IOFile?>> {
        val offlineDescendants = mutableListOf<Pair<File, IOFile?>>()
        if (!file.isFolder()) return offlineDescendants

        val visited = mutableSetOf(file.uid)
        forEachDescendant(file, visited) { descendant ->
            if (descendant.isOffline) {
                offlineDescendants.add(descendant to descendant.getOfflineFile(context, userDrive.userId))
            }
        }
        file.path.takeIf { it.isNotBlank() }?.let { oldPath ->
            realm.where(File::class.java)
                .equalTo(File::driveId.name, file.driveId)
                .beginsWith(File::path.name, "$oldPath/")
                .equalTo(File::isOffline.name, true)
                .findAll()
                .forEach { descendant ->
                    if (visited.add(descendant.uid)) {
                        offlineDescendants.add(descendant to descendant.getOfflineFile(context, userDrive.userId))
                    }
                }
        }
        return offlineDescendants
    }

    // Detach only the previous filesystem parent: other backlinks are virtual
    // collections (Favorites, My Shares) whose membership is stored in children but
    // does not change with a filesystem move.
    private fun moveFileToNewParent(realm: Realm, file: File, newParent: File) {
        if (!file.isValid || !newParent.isValid) return

        file.localParent?.toList()?.firstOrNull { it.id == file.parentId && it.driveId == file.driveId }
            ?.let { previousParent -> previousParent.children.remove(file) }
        val oldPath = file.path
        file.parentId = newParent.id
        // The remote path changed: reset it so it is regenerated from the new ancestors.
        file.path = ""
        // Moving a directory also changes every descendant's remote path: blank the whole
        // moved subtree's cached paths by walking drive-scoped children links, so it works
        // even when the moved row itself has no cached path (a folder's path can be blank
        // while a descendant still caches /Old/Folder/Sub/file). The old-path sweep below
        // stays as a safety net for descendants that are not reachable through cached
        // children links.
        blankSubtreePaths(file, mutableSetOf(file.uid))
        // The sweep must stay scoped to directory descendants and include the trailing
        // separator: /A2/... shares a prefix with /A but is not inside the moved subtree,
        // and a moved file has no subtree at all.
        if (oldPath.isNotBlank() && file.isFolder()) {
            realm.where(File::class.java)
                .equalTo(File::driveId.name, file.driveId)
                .beginsWith(File::path.name, "$oldPath/")
                .findAll()
                .forEach { descendant -> descendant.path = "" }
        }
        if (!newParent.children.contains(file)) newParent.children.add(file)
    }

    // Relocate the on-disk copy after the cached location changed, otherwise an offline
    // file would be looked up under its new path while its data still sits at the old one.
    // Renaming a moved directory's offline folder relocates its whole subtree on disk;
    // nothing is relocated when the old copy cannot be resolved (blank cached path), like
    // the in-app move flow (moveIfOfflineFileOrDelete). Returns false when the destination
    // folder cannot be resolved, so the caller stops the whole relocation.
    private fun relocateOfflineCopy(
        context: Context,
        file: File,
        storedFile: IOFile?,
        newParent: File,
        userDrive: UserDrive,
    ): Boolean {
        // A drive root's cached path can be blank and getRemotePath() skips generation for
        // ROOT_ID, so newParent.getOfflineFile() would return null even though the target
        // directory is well defined: the drive's offline directory itself.
        val destinationFolder = if (newParent.id == Utils.ROOT_ID) {
            IOFile(File.getOfflineFolder(context), "${userDrive.userId}/${newParent.driveId}")
        } else {
            newParent.getOfflineFile(context, userDrive.userId)
        } ?: return false
        // A failed rename would leave the cached row pointing at a path whose data never
        // moved: report the failure so the caller reconciles the offline state instead of
        // claiming success. A null storedFile means there was no old copy to relocate.
        return relocateStoredFile(storedFile, destinationFolder, file.name)
    }

    // A failed on-disk relocation leaves the cached row claiming an offline copy under its
    // new path while the data still sits at the old one, making the copy inaccessible in
    // offline mode. Clear the rows' offline flag so the cached state matches what is on
    // disk; a later sync restores the offline copy when the remote still holds one. Rows are
    // looked back up by uid: an id-only lookup is ambiguous in multi-drive realms.
    private fun reconcileFailedOfflineRelocation(realm: Realm, files: List<File>, userDrive: UserDrive) {
        realm.executeTransaction {
            files.forEach { file ->
                FileController.getFileProxyByUid(realm, file.id, userDrive.driveId)?.let { row ->
                    if (row.isValid) row.isOffline = false
                }
            }
        }
    }

    // Move the directory's offline descendants to their new location: the copies would
    // otherwise be stranded under the old remote path, orphaned on disk and invisible in
    // offline mode. Copies whose old location or new path cannot be resolved are left in
    // place (fail-safe: they stay readable at the old location rather than disappearing).
    // A failed rename is reconciled row by row instead of being reported as a success.
    private fun relocateOfflineDescendantCopies(
        realm: Realm,
        context: Context,
        offlineDescendants: List<Pair<File, IOFile?>>,
        userDrive: UserDrive,
    ) {
        offlineDescendants.forEach { (descendant, oldStoredFile) ->
            val oldFile = oldStoredFile?.takeIf { it.exists() } ?: return@forEach
            val newRemotePath = FileController.generateAndSavePath(descendant.id, descendant.driveId, userDrive)
            if (newRemotePath.isBlank()) return@forEach
            val offlineFolder = IOFile(File.getOfflineFolder(context), "${userDrive.userId}/${descendant.driveId}")
            val destinationFolder = IOFile(offlineFolder, newRemotePath.substringBeforeLast("/"))
            if (!destinationFolder.exists()) destinationFolder.mkdirs()
            if (!relocateStoredFile(oldFile, destinationFolder, descendant.name)) {
                reconcileFailedOfflineRelocation(realm, listOf(descendant), userDrive)
            }
        }
    }

    private fun blankSubtreePaths(file: File, visited: MutableSet<String>) {
        forEachDescendant(file, visited) { descendant -> descendant.path = "" }
    }

    private fun createNewFolder(parentDocumentId: String, displayName: String): String {

        val userDrive = createUserDrive(parentDocumentId)
        val parentId = getFileIdFromDocumentId(parentDocumentId)

        val apiResponse = runBlocking { FileController.createFolder(displayName, parentId, true, userDrive) }
        val file = apiResponse.data

        if (apiResponse.isSuccess() && file != null) {

            FileController.addFileTo(parentId, file, userDrive)

            // Refresh the folder the new folder was created into.
            scheduleRefresh(parentDocumentId)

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

            // Refresh the folder the new file was created into.
            scheduleRefresh(parentDocumentId)

            createTempFile(getFileIdFromDocumentId(parentDocumentId), displayName)

            return createFileDocumentId(parentDocumentId, file.id)
        }

        throw RuntimeException("Copy file failed")
    }

    private fun createTempFile(parentFileId: Int, displayName: String): IOFile {
        val tempFileFolder = IOFile(cacheDir, "$parentFileId").apply { if (!exists()) mkdirs() }
        return IOFile(tempFileFolder, displayName).apply { if (!exists()) createNewFile() }
    }

    private fun writeDataFile(context: Context, file: File, userDrive: UserDrive, accessMode: Int): ParcelFileDescriptor? {
        val tempFile = createTempFile(file.parentId, file.name)
        val cacheFile = file.getCacheFile(context, userDrive)
        val handler = Handler(context.mainLooper)

        return ParcelFileDescriptor.open(tempFile, accessMode, handler) { exception: IOException? ->
            if (exception == null) {
                cloudScope.launch {
                    UploadFile(
                        uri = tempFile.toUri().toString(),
                        driveId = userDrive.driveId,
                        fileCreatedAt = Date(),
                        fileName = file.name,
                        fileSize = tempFile.length(),
                        remoteFolder = file.parentId,
                        type = UploadFile.Type.CLOUD_STORAGE.name,
                        userId = userDrive.userId,
                    ).store()
                    context.syncImmediately(isAutomaticTrigger = false)
                    CacheFileLocks.withLock(cacheFile) { cacheFile.delete() }
                }
            } else {
                exception.printStackTrace()
                Sentry.captureException(exception) { scope -> scope.level = SentryLevel.INFO }
            }
        }
    }

    private fun getDataFile(
        context: Context,
        file: File,
        userDrive: UserDrive,
        accessMode: Int,
    ): ParcelFileDescriptor? {
        val cacheFile = file.getCacheFile(context, userDrive)
        val offlineFile = file.getOfflineFile(context, userDrive.userId)

        return runBlocking {
            CacheFileLocks.withLock(cacheFile) {
                try {
                    // Get offline file if it's intact
                    if (offlineFile != null && file.isOfflineAndIntact(offlineFile)) {
                        return@withLock ParcelFileDescriptor.open(offlineFile, accessMode)
                    }

                    // Get cache file if it's exists and if the file is updated
                    if (!file.isObsolete(cacheFile) && file.size == cacheFile.length()) {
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

    /**
     * Builds the document id of the folder [file] was persisted into, so mutations refresh the
     * folder they actually touched instead of the last browsed one. Returns null when [file]
     * carries no usable parent id.
     */
    private fun mutatedParentDocumentId(documentId: String, file: File): String? {
        if (file.parentId <= 0) return null
        return documentId.substringBeforeLast(SEPARATOR) + SEPARATOR + file.parentId
    }

    private fun scheduleRefresh(parentDocumentId: String? = currentParentDocumentId) {
        parentDocumentId?.let {
            synchronized(childDocumentSlotsLock) {
                // Only this folder's slot must be dropped by the next query on it: unrelated
                // in-flight listings keep running.
                invalidatedParents.add(it)
            }
            // Mutation refreshes must reach every cursor shape a client may observe: cursors now
            // observe tree-rooted children URIs, not only the plain one notified before.
            notifyChildDocumentsChanged(it)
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

    /**
     * Copies [cursor]'s rows into this cursor, projected on this cursor's own columns. Columns
     * missing from the source cursor (clients may requery with a different projection) are served
     * with a default value instead of crashing on an invalid column index.
     */
    private fun DocumentCursor.restore(cursor: DocumentCursor) {
        var position = 0
        // The slot cursor is written by the listing job and copied by concurrent queries: both
        // iterate it, so serialize them on the source cursor's monitor.
        synchronized(cursor) {
            while (cursor.moveToPosition(position)) {
                newRow().apply {
                    SafCursorProjector.projectRow(cursor, columnNames.toList()).forEach { value ->
                        add(value)
                    }
                }
                position++
            }
        }
        job = cursor.job
    }

    private fun computeDocumentType(documentId: String): CloudDocumentType = DocumentIds.computeDocumentType(documentId)

    /**
     * Third-party SAF clients (which do not hold android.permission.MANAGE_DOCUMENTS) read the
     * returned cursor once and expect a complete listing right away: list synchronously for them.
     * DocumentsUI holds the permission and keeps the asynchronous progressive behavior.
     * Chrome OS also requires synchronous listings (its file explorer does not refresh reliably
     * on asynchronous notifications).
     */
    private fun shouldListSynchronously(): Boolean {
        if (isChromeOs) return true
        val permission = context?.checkCallingPermission(Manifest.permission.MANAGE_DOCUMENTS)
        return permission != PackageManager.PERMISSION_GRANTED
    }

    /**
     * The tree children Uri a client querying [parentDocumentId]'s children would observe.
     * The queried Uri never reaches a DocumentsProvider, so this derivable tree Uri is both the
     * cursor's notification Uri and the primary notified Uri.
     */
    private fun buildChildDocumentNotificationUri(parentDocumentId: String): Uri? {
        val authority = context?.getString(R.string.CLOUD_STORAGE_AUTHORITY) ?: return null
        return DocumentsContract.buildChildDocumentsUriUsingTree(
            DocumentsContract.buildTreeDocumentUri(authority, parentDocumentId),
            parentDocumentId,
        )
    }

    /**
     * Notifies every canonical form a SAF client could have queried or observed for
     * [parentDocumentId]'s children: the tree rooted on the folder itself, the plain children Uri
     * (AOSP canonical), the trees rooted on each ancestor of the folder, and the trees rooted on
     * each real ancestor of the folder (see [collectAncestorNotificationUris]).
     */
    private fun notifyChildDocumentsChanged(parentDocumentId: String) {
        val resolver = context?.contentResolver ?: return
        val authority = context?.getString(R.string.CLOUD_STORAGE_AUTHORITY) ?: return

        val notificationUris = buildList {
            add(DocumentsContract.buildChildDocumentsUri(authority, parentDocumentId))
            var separatorIndex = parentDocumentId.indexOf(SEPARATOR)
            while (separatorIndex != -1) {
                val treeRoot = parentDocumentId.substring(0, separatorIndex)
                add(
                    DocumentsContract.buildChildDocumentsUriUsingTree(
                        DocumentsContract.buildTreeDocumentUri(authority, treeRoot),
                        parentDocumentId,
                    )
                )
                separatorIndex = parentDocumentId.indexOf(SEPARATOR, separatorIndex + 1)
            }
            add(
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    DocumentsContract.buildTreeDocumentUri(authority, parentDocumentId),
                    parentDocumentId,
                )
            )
            collectAncestorNotificationUris(authority, parentDocumentId)?.let { addAll(it) }
        }
        notificationUris.forEach { resolver.notifyChange(it, null) }
    }

    /**
     * A documentId only encodes the user and the drive, not the folder's ancestry, so the trees a
     * client could have rooted on an intermediate ancestor folder (e.g. a mounted vault) cannot be
     * derived from [parentDocumentId]'s string alone. Walks the folder's real ancestor chain in
     * Realm and emits one children Uri per tree rooted on an ancestor. Returns null when the
     * documentId does not reference a file (root, shared roots) or cannot be resolved.
     */
    private fun collectAncestorNotificationUris(authority: String, parentDocumentId: String): List<Uri>? {
        val fileId = parentDocumentId.substringAfterLast(SEPARATOR).toIntOrNull() ?: return null
        val userId = getUserId(parentDocumentId).toIntOrNull() ?: return null
        val drive = getDriveFromDocId(parentDocumentId)
        if (drive.id == -1) return null
        val userDrive = UserDrive(userId, drive.id, comeFromSharedWithMe(parentDocumentId))
        val ancestorPrefix = parentDocumentId.substringBeforeLast(SEPARATOR)

        return FileController.getRealmInstance(userDrive).use { realm ->
            // The shared-with-me Realm holds files from every connected drive, where plain id
            // lookups collide: resolve the starting file by its {fileId}_{driveId} uid, then
            // walk the persisted parent links, which reference the right objects unlike an id
            // lookup repeated at every level.
            val start = realm.where(File::class.java)
                .equalTo(File::uid.name, "${fileId}_${drive.id}")
                .findFirst()
                ?: FileController.getFileProxyById(fileId, customRealm = realm)
                ?: return@use emptyList()

            buildList {
                var ancestor: File? = start.localParent?.firstOrNull { it.id > 0 }
                var depth = 0
                while (ancestor != null && depth < MAX_ANCESTOR_NOTIFICATION_DEPTH) {
                    val node = ancestor
                    add(
                        DocumentsContract.buildChildDocumentsUriUsingTree(
                            DocumentsContract.buildTreeDocumentUri(authority, ancestorPrefix + SEPARATOR + node.id),
                            parentDocumentId,
                        )
                    )
                    if (node.id == Utils.ROOT_ID) break
                    ancestor = node.localParent?.firstOrNull { it.id > 0 }
                    depth++
                }
            }
        }
    }

    /**
     * Executes a folder listing either synchronously (blocking until complete, with a timeout) or
     * asynchronously in [cloudScope], depending on [synchronous]. Completes the cursor's job when
     * the listing ends so that later queries know the slot can be restored.
     *
     * In both modes the listing runs with the cursor's job as its parent: invalidating or evicting
     * the slot (which cancels the job) then cancels the running listing instead of leaving it
     * filling a cursor no query will read. The job is completed only once the listing actually
     * terminated.
     */
    private fun DocumentCursor.launchListing(synchronous: Boolean, block: suspend () -> Unit) {
        if (synchronous) {
            runSynchronousListing(this) { runBlocking { withContext(job) { block() } } }
        } else {
            cloudScope.launch(job) { block() }.invokeOnCompletion { job.complete() }
        }
    }

    private fun runSynchronousListing(cursor: DocumentCursor, block: () -> Unit) {
        // The executor bounds both the number of concurrently running listings and the backlog;
        // a saturated queue rejects the task instead of growing the pool without limit.
        val future = try {
            syncListingExecutor.submit(block)
        } catch (exception: RejectedExecutionException) {
            cursor.job.cancel()
            throwCloudListingFailed("listing queue saturated")
        }
        try {
            // Wall-clock from submission, so it covers both the wait in the queue and the
            // listing itself.
            future.get(SYNC_LISTING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (exception: TimeoutException) {
            future.cancel(true)
            cursor.job.cancel()
            throwCloudListingFailed("listing timed out after $SYNC_LISTING_TIMEOUT_SECONDS seconds")
        } catch (exception: ExecutionException) {
            throwCloudListingFailed("listing failed", exception.cause)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            cursor.job.cancel()
            throwCloudListingFailed("listing interrupted")
        } finally {
            cursor.job.complete()
        }
    }

    private fun throwCloudListingFailed(reason: String, cause: Throwable? = null): Nothing {
        SentryLog.e(TAG, "Synchronous SAF listing failed: $reason", cause)
        // Deliberately omits the underlying cause: some SAF clients (e.g. Cryptomator) map a
        // "FileNotFoundException" message to NoSuchCloudFileException and stop browsing.
        throw IllegalStateException("kDrive cloud storage listing failed: $reason")
    }

    /**
     * A synchronous client receives the cursor once: the listing must be complete, never partial
     * (which would look like an empty or truncated folder forever). Fails explicitly otherwise.
     *
     * [failIfMissing] must be false for containers that are only persisted once something was
     * actually listed under them (like the Shared with me root): a missing entry there proves
     * nothing was listed yet, not that the listing failed.
     */
    private fun requireListingIsComplete(fileFolderId: Int, userDrive: UserDrive, failIfMissing: Boolean = true) {
        var folderPresent = false
        val isComplete = FileController.getRealmInstance(userDrive).use { realm ->
            val folder = if (userDrive.sharedWithMe) {
                // The shared-with-me Realm holds files from every connected drive, where plain
                // id lookups can collide: match the {fileId}_{driveId} uid, which is the Realm
                // primary key. Fall back to the id lookup for entries that never got a uid.
                realm.where(File::class.java)
                    .equalTo(File::uid.name, "${fileFolderId}_${userDrive.driveId}")
                    .findFirst()
                    ?: FileController.getFileProxyById(fileFolderId, customRealm = realm)
            } else {
                FileController.getFileProxyById(fileFolderId, customRealm = realm)
            }
            // The proxy is only valid while the realm is open: read isComplete inside the block.
            folderPresent = folder != null
            folder?.isComplete == true
        }
        if (!isComplete && (failIfMissing || folderPresent)) {
            throwCloudListingFailed("listing of folder $fileFolderId is incomplete")
        }
    }

    /**
     * A synchronous one-shot client must never receive rows presented as complete when the
     * listing was partial or failed. Containers whose listing is driven differently (My Shares
     * root tracks its outcome on the cursor) keep their historical tolerance.
     */
    private fun requireListingIsCompleteForSynchronousCaller(listingContext: FolderListingContext, listingCursor: DocumentCursor) {
        when {
            listingContext.isRegularFolder -> requireListingIsComplete(listingContext.fileFolderId, listingContext.userDrive)
            listingContext.isSharedWithMeFolder -> requireListingIsComplete(
                SharedWithMe.id,
                UserDrive(listingContext.userId, listingContext.driveId, sharedWithMe = true),
                failIfMissing = false,
            )
            listingContext.isMySharesRoot && !listingCursor.isListingComplete ->
                throwCloudListingFailed("My Shares listing is incomplete")
        }
    }

    companion object {

        // Renames [storedFile] into [destinationFolder]. Visible for tests: the rename outcome
        // drives the offline-state reconciliation on failed relocations.
        internal fun relocateStoredFile(storedFile: IOFile?, destinationFolder: IOFile, fileName: String): Boolean {
            return storedFile == null || storedFile.renameTo(IOFile(destinationFolder.path, fileName))
        }

        // Walks a cached subtree through drive-scoped children links and visits each descendant,
        // guarding against parent/child cycles. A child is only followed when it actually owns
        // the parent link (matching id and drive), like the parent validation in generatePath:
        // same-drive rows linked through virtual collections are not filesystem ancestors.
        // Visible for tests: the ancestry rules drive offline relocation and path invalidation.
        internal fun forEachDescendant(
            file: File,
            visited: MutableSet<String> = mutableSetOf(file.uid),
            action: (File) -> Unit,
        ) {
            file.children.toList().forEach { child ->
                if (
                    child.driveId == file.driveId &&
                    child.parentId == file.id &&
                    visited.add(child.uid)
                ) {
                    action(child)
                    forEachDescendant(child, visited, action)
                }
            }
        }

        const val THUMBNAIL_CACHE_DIRECTORY = "thumbnails"
        private val mutex = Mutex()

        private const val TAG = "CloudStorageProvider"
        private const val SEPARATOR = DocumentIds.SEPARATOR
        private const val DRIVE_SEPARATOR = DocumentIds.DRIVE_SEPARATOR
        private const val MY_SHARES_FOLDER_ID = DocumentIds.MY_SHARES_FOLDER_ID
        private const val SHARED_WITHME_FOLDER_ID = DocumentIds.SHARED_WITHME_FOLDER_ID
        private const val PREFS_NAME = "cloud_storage_provider"
        private const val KEY_PROVIDER_DISABLED = "provider_disabled"

        // Bound for the parent-link walk in isChildDocument: a real ancestry is far shorter,
        // so exceeding it (or a cycle) refuses the check instead of looping forever.
        private const val MAX_ANCESTRY_DEPTH = 64

        private var currentParentDocumentId: String? = null

        // Completed or in-flight folder listings, keyed by the derivable tree children Uri plus
        // the effective sort type: a cached listing's row order comes from its sortType, so a
        // requery with a different sort order must not receive another sort's cached rows. A
        // client requerying a folder (possibly with a different projection) is served from its
        // slot without restarting a listing or cancelling another folder's in-flight job.
        private const val MAX_CHILD_DOCUMENT_SLOTS = 8
        private const val SYNC_LISTING_TIMEOUT_SECONDS = 30L
        private const val MAX_ANCESTOR_NOTIFICATION_DEPTH = 20
        private const val MAX_SYNC_LISTING_THREADS = 4
        private const val MAX_SYNC_LISTING_QUEUE = 8
        private val childDocumentSlots = LinkedHashMap<ChildDocumentSlotKey, ChildDocumentSlot>()
        private val childDocumentSlotsLock = Any()

        // Bounds the synchronous listings: MAX_CHILD_DOCUMENT_SLOTS limits the cached slots, not
        // how many listings may run at once, and an unbounded executor would let a burst of
        // synchronous clients grow the thread pool without limit. A saturated queue rejects the
        // task, failing the listing explicitly instead of queueing it forever (the listing
        // timeout covers both the wait in the queue and the listing itself).
        private val syncListingExecutor = ThreadPoolExecutor(
            MAX_SYNC_LISTING_THREADS,
            MAX_SYNC_LISTING_THREADS,
            0L,
            TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(MAX_SYNC_LISTING_QUEUE),
        ) { runnable ->
            Thread(runnable, "CloudStorageProvider-sync-listing").apply { isDaemon = true }
        }

        /** A folder listing slot: its serving cursor and the folder it lists (for targeted invalidation). */
        private data class ChildDocumentSlot(
            val cursor: DocumentCursor,
            val parentDocumentId: String,
        )

        /** Identifies a cached listing: which folder it lists and in which order its rows are sorted. */
        private data class ChildDocumentSlotKey(
            val uri: Uri,
            val sortType: File.SortType,
        )

        /**
         * Registers the invalidation policy every returned snapshot follows: closing the snapshot
         * drops the slot it was served from (so the next listing starts fresh instead of serving
         * stale rows) unless its listing is still running — that listing still fills the slot for
         * the client's following requeries, and closing the snapshot must not restart the listing
         * over and over. Only the served slot's own cursor is closed: a newer slot registered for
         * the same folder is never invalidated by an older snapshot being closed.
         */
        private fun registerSnapshotCloseHandler(cursor: DocumentCursor, slotCursor: DocumentCursor) {
            cursor.onClosed = { if (!slotCursor.job.isActive) slotCursor.close() }
        }

        /**
         * Atomically looks up an existing, non-closed slot for [key] or registers [slotCursor] as
         * the new slot for a fresh listing, so two simultaneous cold queries cannot both claim
         * the same folder and launch listings. Returns the existing slot, or null when
         * [slotCursor] was registered and the caller must start the listing.
         */
        private fun claimChildDocumentSlot(
            uri: Uri,
            slotCursor: DocumentCursor,
            sortType: File.SortType,
            parentDocumentId: String,
            onListingCompleted: () -> Unit,
        ): ChildDocumentSlot? {
            val existing = synchronized(childDocumentSlotsLock) {
                childDocumentSlots[ChildDocumentSlotKey(uri, sortType)]?.takeUnless { it.cursor.isClosed } ?: run {
                    childDocumentSlots[ChildDocumentSlotKey(uri, sortType)] = ChildDocumentSlot(slotCursor, parentDocumentId)
                    evictOldestChildDocumentSlotIfNeeded()
                    null
                }
            }
            if (existing == null) {
                // addFiles notifies while the listing is still running, so an observer that
                // re-queries right after may see an empty loading cursor without ever being
                // told the listing finished. Notify once when the listing completes, including
                // for empty results.
                slotCursor.job.invokeOnCompletion { onListingCompleted() }
            }
            return existing
        }

        /**
         * Atomically replaces [failedCursor]'s slot with a fresh [slotCursor], or returns the
         * slot another query already registered in its place: two concurrent queries can both
         * observe the same failed slot, but only the caller whose registration wins must start
         * a new listing for the folder — the others reuse the registered slot. Returns null
         * when [slotCursor] was registered and the caller must start the listing.
         */
        private fun replaceFailedChildDocumentSlot(
            uri: Uri,
            failedCursor: DocumentCursor,
            slotCursor: DocumentCursor,
            sortType: File.SortType,
            parentDocumentId: String,
            onListingCompleted: () -> Unit,
        ): ChildDocumentSlot? {
            val existing = synchronized(childDocumentSlotsLock) {
                childDocumentSlots[ChildDocumentSlotKey(uri, sortType)]
                    ?.takeUnless { it.cursor === failedCursor || it.cursor.isClosed }
                    ?: run {
                        childDocumentSlots[ChildDocumentSlotKey(uri, sortType)] = ChildDocumentSlot(slotCursor, parentDocumentId)
                        evictOldestChildDocumentSlotIfNeeded()
                        null
                    }
            }
            if (existing == null) {
                // Mirror claimChildDocumentSlot: emit the completion notification for the
                // listing that will fill this replacement cursor.
                slotCursor.job.invokeOnCompletion { onListingCompleted() }
            }
            return existing
        }

        /** Must be called under [childDocumentSlotsLock]. */
        private fun evictOldestChildDocumentSlotIfNeeded() {
            if (childDocumentSlots.size <= MAX_CHILD_DOCUMENT_SLOTS) return
            // Evict the oldest completed listing first; fall back to the oldest slot otherwise.
            val slotToEvict = childDocumentSlots.entries.firstOrNull { !it.value.cursor.job.isActive }
                ?: childDocumentSlots.entries.first()
            childDocumentSlots.remove(slotToEvict.key)?.cursor?.cancelJob()
        }

        /** Only removes the slot when it still serves [expected]'s listing, so a failed query cannot drop another query's slot. */
        private fun removeChildDocumentSlotIf(expected: DocumentCursor): Boolean =
            synchronized(childDocumentSlotsLock) {
                childDocumentSlots.entries.removeAll { it.value.cursor === expected }
            }

        /**
         * Drops the slots of [parentDocumentId] if a mutation invalidated them since the last
         * query on this folder. Invalidation is tracked per folder, so unrelated in-flight
         * listings (other folders) keep running. Every sort variant of the folder is dropped:
         * their rows are stale alike.
         */
        private fun dropInvalidatedChildDocumentSlot(parentDocumentId: String) {
            synchronized(childDocumentSlotsLock) {
                if (invalidatedParents.remove(parentDocumentId)) {
                    childDocumentSlots.entries
                        .filter { it.value.parentDocumentId == parentDocumentId }
                        .forEach { entry ->
                            childDocumentSlots.remove(entry.key)
                            entry.value.cursor.cancelJob()
                        }
                }
            }
        }

        // The search slot: the live cursor and state of the currently running (or last
        // finished) search, behind [searchSlotLock]. Clients only ever receive snapshot copies,
        // so the slot cursor is never exposed to a client close() or concurrent iteration. Its
        // lifetime is governed by the [SafSearchSlotPolicy] decisions alone: a newer search
        // cancels it, and a stale reuse window makes the next query rebuild it.
        private var searchSlot: SearchSlot? = null
        private val searchSlotLock = Any()

        // Bounded wait for the first page of a freshly launched search: DocumentsUI renders an
        // empty cursor as "No matches" even while it is still loading, and fires a search after
        // every 750 ms typing pause (SearchViewManager.SEARCH_DELAY_MS), so a fast response must
        // be awaited before answering instead of flashing an empty result.
        private const val SEARCH_FIRST_PAGE_WAIT_MILLIS = 1_500L
        private const val MAX_SEARCH_THREADS = 2

        /** A search slot: its live cursor, the search it fills it for, and that search's state. */
        private class SearchSlot(
            val cursor: DocumentCursor,
            val requestKey: SafSearchSlotPolicy.SearchSlotKey,
        ) {
            /** Signals the first page of rows (possibly empty) arrived, for the first-page wait. */
            val firstPageArrived = CompletableDeferred<Unit>()

            var state = SafSearchSlotPolicy.SearchSlotState.Running
            var finishedAtMillis = 0L

            /** True once a newer search replaced this slot: its stale uri must not be notified. */
            @Volatile
            var superseded = false

            fun toInfo() = SafSearchSlotPolicy.SearchSlotInfo(requestKey, state, finishedAtMillis)
        }

        // Folder document ids whose slots must be dropped by the next query on them, guarded by
        // [childDocumentSlotsLock].
        private val invalidatedParents = mutableSetOf<String>()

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

        private fun getUserId(documentId: String) = DocumentIds.getUserId(documentId)

        private fun getFileIdFromDocumentId(documentId: String) = DocumentIds.getFileIdFromDocumentId(documentId)

        private fun createFileDocumentId(parentDocumentId: String, fileId: Int, parent: String? = null): String =
            DocumentIds.createFileDocumentId(parentDocumentId, fileId, parent)

        private fun isSharedUri(documentId: String) = DocumentIds.isSharedUri(documentId)

        private fun getDriveFromDocId(documentId: String): DriveDocument = DocumentIds.getDriveFromDocId(documentId)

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
            val content = createShareDocumentId(file, userDrive) ?: return null

            val baseContentUri = "content://${context.getString(R.string.CLOUD_STORAGE_AUTHORITY)}/document/"
            return "$baseContentUri${URLEncoder.encode(content, "UTF-8")}".toUri()
        }

        internal fun createSharedWithMeFileDocumentId(userId: Int, file: File): String? {
            // A "Shared with me" file lives in its source Drive, and file IDs are scoped per Drive: the
            // document ID must reference file.driveId, never the user's current Drive, otherwise it can
            // resolve to a different private file with the same numeric ID.
            if (file.id <= 0 || file.driveId <= 0) return null
            return "$userId$SEPARATOR$SHARED_WITHME_FOLDER_ID$SEPARATOR${file.name}$DRIVE_SEPARATOR${file.driveId}$SEPARATOR${file.id}"
        }

        internal fun createShareDocumentId(file: File, userDrive: UserDrive): String? {
            // Fail safely on an incomplete file identity: File defaults id and driveId to 0, and a
            // document ID built from them could resolve to another drive's file with the same ID.
            if (file.id <= 0 || file.driveId <= 0) return null

            return if (userDrive.sharedWithMe) {
                createSharedWithMeFileDocumentId(userDrive.userId, file)
            } else {
                // The drive identity has a single source of truth (the file row): reject an
                // identity whose UserDrive points at another drive than the file's own.
                if (file.driveId != userDrive.driveId) return null
                val driveName = DriveInfosController.getDrive(userDrive.userId, userDrive.driveId)?.name ?: return null
                "${userDrive.userId}$SEPARATOR$driveName$DRIVE_SEPARATOR${userDrive.driveId}$SEPARATOR${file.id}"
            }
        }

        private fun comeFromSharedWithMe(documentId: String): Boolean = DocumentIds.comeFromSharedWithMe(documentId)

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
