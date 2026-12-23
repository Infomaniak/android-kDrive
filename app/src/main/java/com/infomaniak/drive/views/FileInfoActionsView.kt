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
package com.infomaniak.drive.views

import android.content.Context
import android.content.Intent
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.CallSuper
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.work.WorkInfo
import com.google.android.material.switchmaterial.SwitchMaterial
import com.infomaniak.core.common.utils.DownloadManagerUtils
import com.infomaniak.core.fragmentnavigation.safelyNavigate
import com.infomaniak.core.network.networking.HttpUtils
import com.infomaniak.core.network.networking.ManualAuthorizationRequired
import com.infomaniak.core.network.utils.ApiErrorCode.Companion.translateError
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.core.ui.showToast
import com.infomaniak.drive.MatomoDrive.MatomoCategory
import com.infomaniak.drive.MatomoDrive.MatomoName
import com.infomaniak.drive.MatomoDrive.trackEvent
import com.infomaniak.drive.MatomoDrive.trackFileActionEvent
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRoutes
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.documentprovider.CloudStorageProvider
import com.infomaniak.drive.data.models.CancellableAction
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.File.VisibilityType.IS_SHARED_SPACE
import com.infomaniak.drive.data.models.File.VisibilityType.IS_TEAM_SPACE
import com.infomaniak.drive.data.models.Rights
import com.infomaniak.drive.data.models.ShareLink
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.data.services.BaseDownloadWorker
import com.infomaniak.drive.databinding.ViewFileInfoActionsBinding
import com.infomaniak.drive.ui.CopyFileToDriveActivity
import com.infomaniak.drive.ui.CopyFileToDriveActivityArgs
import com.infomaniak.drive.ui.MainViewModel
import com.infomaniak.drive.ui.fileList.FolderNavigationRestrictions
import com.infomaniak.drive.ui.fileList.SelectFolderActivityArgs
import com.infomaniak.drive.ui.fileList.ShareLinkViewModel
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.CacheFileLocks
import com.infomaniak.drive.utils.DrivePermissions
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.SingleOperation
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.Utils.duplicateFilesClicked
import com.infomaniak.drive.utils.Utils.moveFileClicked
import com.infomaniak.drive.utils.activeOfflineWorkForTag
import com.infomaniak.drive.utils.openOnlyOfficeDocument
import com.infomaniak.drive.utils.resolveFileParent
import com.infomaniak.drive.utils.setFileItem
import com.infomaniak.drive.utils.setupFileProgress
import com.infomaniak.drive.utils.shareFile
import com.infomaniak.drive.utils.showSnackbar
import io.sentry.Sentry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

class FileInfoActionsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding by lazy { ViewFileInfoActionsBinding.inflate(LayoutInflater.from(context), this, true) }

    private var observeDownloadOffline: LiveData<List<WorkInfo>>? = null
    private var offlineWorkInfos: List<WorkInfo> = emptyList()
    private val startingOfflineWork = mutableMapOf<String, UUID?>()
    private val observedOfflineWork = mutableMapOf<UUID, Int>()
    private val removingOfflineFiles = mutableSetOf<String>()
    private lateinit var currentFile: File
    private lateinit var mainViewModel: MainViewModel
    private lateinit var shareLinkViewModel: ShareLinkViewModel

    private lateinit var ownerFragment: Fragment
    private lateinit var onItemClickListener: OnItemClickListener
    private lateinit var selectFolderResultLauncher: ActivityResultLauncher<Intent>
    private var isSharedWithMe = false
    private var hasNetwork = true

    private val canCreateDropbox by lazy { AccountUtils.getCurrentDrive(forceRefresh = true)?.canCreateDropbox == true }

    val openWith get() = binding.openWith

    private var hideActions: Boolean = false

    fun init(
        ownerFragment: Fragment,
        mainViewModel: MainViewModel,
        shareLinkViewModel: ShareLinkViewModel,
        onItemClickListener: OnItemClickListener,
        selectFolderResultLauncher: ActivityResultLauncher<Intent>,
        isSharedWithMe: Boolean = false,
        hideActions: Boolean,
    ) {
        this.isSharedWithMe = isSharedWithMe
        this.mainViewModel = mainViewModel
        this.hasNetwork = mainViewModel.hasNetwork
        this.shareLinkViewModel = shareLinkViewModel
        this.onItemClickListener = onItemClickListener
        this.ownerFragment = ownerFragment
        this.selectFolderResultLauncher = selectFolderResultLauncher
        this.hideActions = hideActions
        initOnClickListeners()
    }

    // TODO - Enhanceable code : Replace these let by an autonomous view with "enabled/disabled" method ?
    private fun computeFileRights(file: File, rights: Rights, hasOtherDrivesAvailable: Boolean) = with(binding) {
        applyNetworkDependentState(file, rights)

        if (!file.dropbox?.url.isNullOrBlank()) {
            sharePublicLinkText.text = context.getString(R.string.buttonShareDropboxLink)
        }

        addFavorites.isVisible = rights.canUseFavorite == true && !isSharedWithMe
        availableOffline.isGone = isSharedWithMe // Is it still needed to add `|| currentFile.getOfflineFile(context) == null`
        deleteFile.isVisible =
            rights.canDelete == true && !file.isImporting() && (!isSharedWithMe || currentFile.createdByCurrentUser())
        downloadFile.isVisible = rights.canRead == true
        duplicateFile.isGone = rights.canRead == false
                || isSharedWithMe
                || currentFile.getVisibilityType() == IS_TEAM_SPACE
                || currentFile.getVisibilityType() == IS_SHARED_SPACE
        editDocument.isVisible = (currentFile.hasOnlyoffice && rights.canWrite)
                || (currentFile.conversion?.whenOnlyoffice == true)
        leaveShare.isVisible = rights.canLeave == true
        cancelExternalImport.isVisible = file.isImporting()
        moveFile.isVisible = rights.canMove == true && !isSharedWithMe && !file.isImporting()
        copyToDrive.isVisible = isCopyToDriveVisible(file, rights, hasOtherDrivesAvailable)
        renameFile.isVisible = rights.canRename == true && !file.isImporting()
    }

    private fun applyNetworkDependentState(file: File, rights: Rights) = with(binding) {
        displayInfo.isEnabled = true
        disabledInfo.isGone = true

        (rights.canShare && hasNetwork).let { rightsEnabled ->
            fileRights.isEnabled = rightsEnabled
            disabledFileRights.isGone = rightsEnabled
        }

        val isPublicLinkEnabled = rights.canBecomeShareLink && hasNetwork
                || file.shareLink != null
                || !file.dropbox?.url.isNullOrBlank()

        sharePublicLink.isEnabled = isPublicLinkEnabled
        disabledPublicLink.isGone = isPublicLinkEnabled

        val sendCopyEnabledByRights = (file.isFolder() && rights.canCreateFile && rights.canCreateDirectory) || !file.isFolder()
        val canSendCopyOffline = !file.isFolder() && file.canUseStoredFile(
            context,
            UserDrive(driveId = file.driveId, sharedWithMe = isSharedWithMe)
        )
        val canSendCopy = sendCopyEnabledByRights && (hasNetwork || file.isFolder() || canSendCopyOffline)
        sendCopy.isEnabled = canSendCopy
        disabledSendCopy.isGone = canSendCopy

        val isOfflineToggleInteractable =
            file.getWorkerTag() !in removingOfflineFiles && (!isOfflinePending(file) || file.isOffline)
        setOfflineControlsEnabled(isOfflineToggleInteractable && (hasNetwork || file.isOffline))

        editDocument.isEnabled = hasNetwork
        manageCategories.isEnabled = hasNetwork
        addFavorites.isEnabled = hasNetwork
        coloredFolder.isEnabled = hasNetwork
        dropBox.isEnabled = hasNetwork
        downloadFile.isEnabled = hasNetwork
        moveFile.isEnabled = hasNetwork
        duplicateFile.isEnabled = hasNetwork
        copyToDrive.isEnabled = hasNetwork
        renameFile.isEnabled = hasNetwork
        leaveShare.isEnabled = hasNetwork
        deleteFile.isEnabled = hasNetwork
    }

    fun updateNetworkAvailability(hasNetwork: Boolean) {
        this.hasNetwork = hasNetwork
        if (!::currentFile.isInitialized) return
        currentFile.rights?.let { applyNetworkDependentState(currentFile, it) }
    }

    fun updateCurrentFile(file: File, hasOtherDrivesAvailable: Boolean) = with(binding) {
        currentFile = file
        val workInfo = activeOfflineWork(file)
        workInfo?.let { observedOfflineWork[it.id] = file.id }
        file.currentProgress = workInfo?.progress?.getInt(BaseDownloadWorker.PROGRESS, Utils.INDETERMINATE_PROGRESS)
            ?: Utils.INDETERMINATE_PROGRESS
        refreshBottomSheetUi(currentFile)
        manageCategories.isVisible = DriveInfosController.getCategoryRights(file.driveId).canPutOnFile
                && !file.isDisabled()
                && !isSharedWithMe

        if (hideActions) {
            quickActionsLayout.isGone = true
            actionListLayout.isGone = true

            return@with
        }

        quickActionsLayout.isVisible = true
        actionListLayout.isVisible = true

        currentFile.rights?.let { rights ->
            computeFileRights(file, rights, hasOtherDrivesAvailable)
        }
        goToFolder.isVisible = isGoToFolderVisible()

        val drive = AccountUtils.getCurrentDrive() ?: return@with

        setupDropboxItem(drive)

        if (currentFile.isFolder()) {
            sendCopyIcon.setImageResource(R.drawable.ic_add)
            sendCopyText.setText(R.string.buttonAdd)
            availableOffline.isGone = true
            openWith.isGone = true
            setupColoredFolderVisibility(drive)
        }
    }

    fun setPrintVisibility(isGone: Boolean) {
        binding.print.isGone = isGone
    }

    fun scrollToTop() {
        binding.scrollView.fullScroll(FOCUS_UP)
    }

    fun setupActions(isVisible: Boolean) = with(binding) {
        actionListLayout.isVisible = isVisible
        quickActionsLayout.isVisible = isVisible
    }

    private fun isCopyToDriveVisible(file: File, rights: Rights, hasOtherDrivesAvailable: Boolean): Boolean {
        return rights.canRead && !isSharedWithMe && !file.isImporting() && hasOtherDrivesAvailable
    }

    private fun isGoToFolderVisible(): Boolean {
        val previousDestinationId = ownerFragment.findNavController().previousBackStackEntry?.destination?.id
        val userDrive = UserDrive(driveId = currentFile.driveId, sharedWithMe = isSharedWithMe)
        val isOpenedFromFolderList = previousDestinationId == R.id.fileListFragment
                || previousDestinationId == R.id.sharedWithMeFragment
        val hasParent = if (isSharedWithMe) {
            resolveFileParent(currentFile, userDrive) != null
        } else {
            currentFile.parentId > 0
        }
        return !isOpenedFromFolderList && hasParent
    }

    private fun openAddFileBottom() {
        mainViewModel.currentFolderOpenAddFileBottom.value = currentFile
        ownerFragment.safelyNavigate(R.id.addFileBottomSheetDialog)
    }

    private fun setupDropboxItem(drive: Drive) = with(binding.dropBox) {
        if (currentFile.isDropBox() || currentFile.rights?.canBecomeDropbox == true) {
            text = context.getString(
                if (currentFile.isDropBox()) R.string.buttonManageDropBox else R.string.buttonConvertToDropBox
            )
            setOnClickListener { onItemClickListener.dropBoxClicked(currentFile.isDropBox(), canCreateDropbox, drive) }
            isVisible = true
            shouldShowMyKSuiteChip = drive.isKSuitePersoFree && !canCreateDropbox && !currentFile.isDropBox()
            shouldShowKSuiteProChip = drive.isKSuiteProUpgradable && !canCreateDropbox && !currentFile.isDropBox()
        } else {
            isGone = true
        }
    }

    private fun setupColoredFolderVisibility(drive: Drive) = with(binding.coloredFolder) {
        // Displays the item to change folder color for all folder if the user is in free tier to display My kSuite Ad.
        // But only displays it for the folder that can really be colored if it's a paid drive.
        isVisible = (drive.isKSuiteFreeTier || currentFile.isAllowedToBeColored()) && !isSharedWithMe
        shouldShowMyKSuiteChip = drive.isKSuitePersoFree
        shouldShowKSuiteProChip = drive.isKSuiteProFree
    }

    private fun initOnClickListeners() = with(binding) {
        editDocument.setOnClickListener { onItemClickListener.editDocumentClicked(mainViewModel) }
        displayInfo.setOnClickListener { onItemClickListener.displayInfoClicked() }
        fileRights.setOnClickListener { onItemClickListener.fileRightsClicked() }
        sendCopy.setOnClickListener { shareFile() }
        sharePublicLink.setOnClickListener { view ->
            view.isClickable = false
            onItemClickListener.sharePublicLink { view.isClickable = true }
        }
        openWith.setOnClickListener { onItemClickListener.openWith() }
        manageCategories.setOnClickListener { onItemClickListener.manageCategoriesClicked(currentFile.id) }
        coloredFolder.setOnClickListener { onItemClickListener.colorFolderClicked(currentFile.color) }
        addFavorites.setOnClickListener {
            addFavorites.isEnabled = false
            onItemClickListener.addFavoritesClicked()
        }
        leaveShare.setOnClickListener { onItemClickListener.leaveShare() }
        cancelExternalImport.setOnClickListener { onItemClickListener.cancelExternalImportClicked() }
        // Use OnClickListener instead of OnCheckedChangeListener because the latter is unnecessarily called on every
        // refreshBottomSheetUI calls
        availableOfflineSwitch.setOnClickListener { view ->
            if (!(view as SwitchMaterial).isChecked && currentFile.isOfflineFile(context)) {
                removingOfflineFiles.add(currentFile.getWorkerTag())
                setOfflineControlsEnabled(false)
            }
            val downloadError = !onItemClickListener.availableOfflineSwitched(
                fileInfoActionsView = this@FileInfoActionsView,
                isChecked = view.isChecked,
            )

            with(ownerFragment) {
                val isBottomSheetFragmentView =
                    findNavController().currentBackStackEntry?.destination?.id == R.id.fileInfoActionsBottomSheetDialog
                if (downloadError) {
                    availableOfflineSwitch.isChecked = false
                    val fileName = currentFile.name
                    showSnackbar(
                        getString(R.string.snackBarInvalidFileNameError, Utils.getInvalidFileNameCharacter(fileName), fileName),
                        showAboveFab = isBottomSheetFragmentView,
                    )
                }
                if (isBottomSheetFragmentView) findNavController().popBackStack()
            }
        }
        availableOffline.setOnClickListener { availableOfflineSwitch.performClick() }
        print.setOnClickListener { onItemClickListener.printClicked() }
        downloadFile.setOnClickListener { onItemClickListener.downloadFileClicked() }
        moveFile.setOnClickListener {
            onItemClickListener.moveFileClicked(currentFile.parentId, selectFolderResultLauncher, mainViewModel)
        }
        duplicateFile.setOnClickListener { onItemClickListener.duplicateFileClicked(selectFolderResultLauncher, mainViewModel) }
        copyToDrive.setOnClickListener { onItemClickListener.copyFileToAnotherDriveClicked(selectFolderResultLauncher) }
        renameFile.setOnClickListener { onItemClickListener.renameFileClicked() }
        deleteFile.setOnClickListener { onItemClickListener.deleteFileClicked() }
        goToFolder.setOnClickListener { onItemClickListener.goToFolder() }
    }

    private fun shareFile() {
        if (currentFile.isFolder()) {
            openAddFileBottom()
        } else {
            ownerFragment.requireContext().apply {
                trackFileActionEvent(MatomoName.SendFileCopy, category = onItemClickListener.matomoCategory)
                val userDrive = UserDrive(sharedWithMe = isSharedWithMe)
                shareFile { CloudStorageProvider.createShareFileUri(context, currentFile, userDrive) }
            }
        }
    }

    /**
     * Download [currentFile] to put it offline
     *
     * @return true if the file has been successfully downloaded, false if its name contains forbidden characters
     */
    fun downloadAsOfflineFile(): Boolean = with(currentFile) {

        if (Utils.getInvalidFileNameCharacter(name) != null) return@with false

        val original = this
        val snapshot = File(
            id = id, driveId = driveId, name = name, path = path, type = type,
            lastModifiedAt = lastModifiedAt, size = size, isMarkedAsOffline = isMarkedAsOffline,
        )
        val userDrive = UserDrive(driveId = driveId)
        val appContext = context.applicationContext
        val fileTag = original.getWorkerTag()
        startingOfflineWork[fileTag] = null
        setOfflineControlsEnabled(false)
        refreshBottomSheetUi(original, isOfflineProgress = true)
        mainViewModel.viewModelScope.launch {
            val moved = try {
                withContext(Dispatchers.IO) {
                    val cacheFile = snapshot.getCacheFile(appContext, userDrive)
                    CacheFileLocks.tryWithLock(cacheFile) {
                        if (cacheFile.exists() && snapshot.path.isNotEmpty() && !snapshot.isObsoleteOrNotIntact(cacheFile)) {
                            val offlineFile = snapshot.getOfflineFile(appContext, userDrive.userId) ?: return@tryWithLock false
                            Utils.moveCacheFileToOffline(snapshot, cacheFile, offlineFile)
                            FileController.updateFile(snapshot.id, userDrive = userDrive) { it.isOffline = true }
                            true
                        } else {
                            false
                        }
                    }
                }
            } catch (exception: IOException) {
                SentryLog.e("FileInfoActionsView", "Could not move cached file offline", exception)
                appContext.showToast(title = appContext.getString(R.string.errorMove))
                startingOfflineWork.remove(fileTag)
                if (isAttachedToWindow && currentFile === original) refreshBottomSheetUi(original)
                return@launch
            }
            if (moved) {
                startingOfflineWork.remove(fileTag)
                if (isAttachedToWindow && currentFile === original) {
                    original.isOffline = true
                    onItemClickListener.onCacheAddedToOffline()
                } else {
                    mainViewModel.updateOfflineFile.value = snapshot.id
                }
            } else {
                val workId = Utils.downloadAsOfflineFile(appContext, snapshot, userDrive)
                observedOfflineWork[workId] = snapshot.id
                startingOfflineWork[fileTag] = workId
            }
            if (isAttachedToWindow && currentFile === original) refreshBottomSheetUi(original, isOfflineProgress = !moved)
        }
        return@with true
    }

    fun createPublicShareLink(
        onSuccess: ((shareLinkUrl: String) -> Unit)? = null,
        onError: ((translatedError: String) -> Unit)? = null
    ) {
        when {
            currentFile.dropbox != null -> onSuccess?.invoke(currentFile.dropbox?.url!!)
            currentFile.shareLink != null -> onSuccess?.invoke(currentFile.shareLink?.url!!)
            else -> {
                showCopyPublicLinkLoader(true)
                shareLinkViewModel.createShareLink(currentFile).observe(ownerFragment) { postShareResponse ->
                    when {
                        postShareResponse?.isSuccess() == true -> {
                            postShareResponse.data?.let { shareLink ->
                                updateFilePublicLink(shareLink)
                                onSuccess?.invoke(shareLink.url)
                            }
                        }
                        else -> {
                            onError?.invoke(context.getString(postShareResponse.translateError()))
                        }
                    }
                    showCopyPublicLinkLoader(false)
                }
            }
        }
    }

    private fun updateFilePublicLink(shareLink: ShareLink) {
        CoroutineScope(Dispatchers.IO).launch {
            FileController.updateFile(currentFile.id) { it.shareLink = shareLink }
        }
        currentFile.shareLink = shareLink
        refreshBottomSheetUi(currentFile)
    }

    private fun showCopyPublicLinkLoader(show: Boolean) = with(binding) {
        sharePublicLinkLayout.isGone = show
        copyPublicLinkLoader.isVisible = show
    }

    /**
     * This allows you to update when necessary, each time you return to the application.
     * To be called only in the [Lifecycle.Event.ON_RESUME].
     */
    fun updateAvailableOfflineItem() {
        refreshBottomSheetUi(currentFile)
    }

    private fun setOfflineControlsEnabled(isEnabled: Boolean) = with(binding) {
        availableOfflineSwitch.isEnabled = isEnabled
        availableOffline.isEnabled = isEnabled
        availableOffline.alpha = if (isEnabled) ENABLED_ALPHA else DISABLED_ALPHA
    }

    fun onOfflineRemovalFinished(file: File) {
        removingOfflineFiles.remove(file.getWorkerTag())
        if (currentFile.id == file.id && currentFile.driveId == file.driveId) refreshBottomSheetUi(currentFile)
    }

    fun observeOfflineProgression(lifecycleOwner: LifecycleOwner, updateFile: ((fileId: Int) -> Unit)? = null) {
        observeDownloadOffline = mainViewModel.observeDownloadOffline(context.applicationContext)
        observeDownloadOffline?.observe(lifecycleOwner) { workInfoList ->
            offlineWorkInfos = workInfoList
            workInfoList.filter { !it.state.isFinished && currentFile.getWorkerTag() in it.tags }.forEach {
                observedOfflineWork[it.id] = currentFile.id
            }
            startingOfflineWork.entries.removeAll { (_, workId) -> workId != null && workInfoList.any { it.id == workId } }
            workInfoList.filter { it.state.isFinished }.forEach { workInfo ->
                val fileId = observedOfflineWork.remove(workInfo.id) ?: return@forEach
                if (workInfo.state == WorkInfo.State.SUCCEEDED) {
                    updateFile?.invoke(fileId)
                    if (currentFile.id == fileId) {
                        currentFile.isOffline = true
                        currentFile.isMarkedAsOffline = false
                    }
                } else if (workInfo.state == WorkInfo.State.FAILED) {
                    context.applicationContext.showToast(title = context.getString(R.string.errorDownload))
                }
            }
            val workInfo = activeOfflineWork(currentFile)
            currentFile.currentProgress = workInfo?.progress?.getInt(BaseDownloadWorker.PROGRESS, Utils.INDETERMINATE_PROGRESS)
                ?: Utils.INDETERMINATE_PROGRESS
            refreshBottomSheetUi(currentFile, isOfflineProgress = isOfflinePending(currentFile))
        }

        mainViewModel.updateVisibleFiles.observe(lifecycleOwner) {
            currentFile.currentProgress = Utils.INDETERMINATE_PROGRESS
            refreshBottomSheetUi(currentFile)
        }
    }

    fun removeOfflineObservations(lifecycleOwner: LifecycleOwner) {
        observeDownloadOffline?.removeObservers(lifecycleOwner)
    }

    fun refreshBottomSheetUi(file: File, isOfflineProgress: Boolean = false): Unit = with(binding) {
        addFavorites.apply {
            isEnabled = hasNetwork
            isActivated = file.isFavorite
            text = context.getString(if (file.isFavorite) R.string.buttonRemoveFavorites else R.string.buttonAddFavorites)
        }
        sharePublicLinkText.setText(if (file.shareLink == null) R.string.buttonCreatePublicLink else R.string.buttonSharePublicLink)

        setOfflineItemUi(file, isOfflineProgress)
    }

    private val fileToShowFlow = MutableSharedFlow<File>(extraBufferCapacity = 1)

    private var viewAddedCoroutine: Job? = null

    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        val scope = findViewTreeLifecycleOwner()!!.lifecycleScope
        viewAddedCoroutine = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileToShowFlow.collectLatest { file ->
                coroutineScope {
                    launch(start = CoroutineStart.UNDISPATCHED) { binding.fileView.setFileItem(file) }
                    if (isOfflinePending(file)) showOfflineFileProgress(file)
                }
            }
        }
    }

    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        viewAddedCoroutine?.cancel()
        viewAddedCoroutine = null
    }

    private fun setOfflineItemUi(file: File, isOfflineProgress: Boolean): Unit = with(binding) {
        // Update file item progress
        if (isOfflineProgress) {
            showOfflineFileProgress(file)
        } else {
            fileToShowFlow.tryEmit(file)
        }

        val isPendingOffline = isOfflinePending(file)
        val isRemovingOffline = file.getWorkerTag() in removingOfflineFiles
        val isItemInteractable = !isRemovingOffline && (!isPendingOffline || file.isOffline)
        val isItemAvailable = hasNetwork || file.isOffline
        setOfflineControlsEnabled(isItemInteractable && isItemAvailable)

        val isOfflineFile = file.isOfflineFile(context)
        availableOfflineSwitch.isChecked = !isRemovingOffline && (isPendingOffline || isOfflineFile)

        when {
            isPendingOffline -> {
                availableOfflineComplete.isGone = true
                availableOfflineIcon.isGone = true

                availableOfflineProgress.apply {
                    isGone = true // We need to hide the view before updating its `isIndeterminate`
                    if (file.currentProgress in 0..99) {
                        isIndeterminate = false
                        progress = file.currentProgress
                    } else {
                        isIndeterminate = true
                    }
                    isVisible = true
                }
            }

            else -> {
                availableOfflineComplete.isVisible = isOfflineFile
                availableOfflineIcon.isGone = isOfflineFile

                availableOfflineProgress.isGone = true
            }
        }
    }

    private fun showOfflineFileProgress(file: File) = with(binding.fileView.progressLayout) {
        if (file.currentProgress in 0..99) {
            setupFileProgress(file, containsProgress = true)
        } else {
            setIndeterminateProgress()
            isVisible = true
        }
    }

    private fun activeOfflineWork(file: File): WorkInfo? =
        offlineWorkInfos.activeOfflineWorkForTag(file.getWorkerTag())

    private fun isOfflinePending(file: File): Boolean =
        file.isMarkedAsOffline || file.getWorkerTag() in startingOfflineWork || activeOfflineWork(file) != null

    fun onRenameFile(
        newName: String,
        onSuccess: ((action: CancellableAction) -> Unit)? = null,
        onError: ((translatedError: String) -> Unit)? = null
    ) {
        mainViewModel.renameFile(currentFile, newName).observe(ownerFragment) { apiResponse ->
            if (apiResponse.isSuccess()) {
                apiResponse?.data?.let { action ->
                    action.driveId = currentFile.driveId
                    onSuccess?.invoke(action)
                }
            } else {
                onError?.invoke(context.getString(R.string.errorRename))
            }
        }
    }

    interface OnItemClickListener {

        val ownerFragment: Fragment?
        val currentContext: Context
        val currentFile: File?
        val matomoCategory: MatomoCategory get() = MatomoCategory.FileAction

        fun shareFile()
        fun saveToKDrive()
        fun openWith()
        fun printClicked()

        @CallSuper
        fun addFavoritesClicked() = trackFileActionEvent(MatomoName.Favorite, currentFile?.isFavorite == false, matomoCategory)

        @CallSuper
        fun cancelExternalImportClicked() = trackFileActionEvent(MatomoName.CancelExternalImport, category = matomoCategory)

        @CallSuper
        fun colorFolderClicked(color: String?) = trackEvent(MatomoCategory.ColorFolder, MatomoName.Switch)

        fun displayInfoClicked()

        fun downloadFileClicked() = trackFileActionEvent(MatomoName.Download, category = matomoCategory)

        @CallSuper
        fun dropBoxClicked(isDropBox: Boolean, canCreateDropbox: Boolean, drive: Drive) {
            trackFileActionEvent(MatomoName.ConvertToDropbox, isDropBox, matomoCategory)
        }

        fun fileRightsClicked()
        fun goToFolder()
        fun manageCategoriesClicked(fileId: Int)
        fun onCacheAddedToOffline()
        fun onDeleteFile(onApiResponse: () -> Unit)
        fun onLeaveShare(onApiResponse: () -> Unit)
        fun onCopyFileToDrive(destinationFolder: File)
        fun onDuplicateFile(destinationFolder: File)
        fun onMoveFile(destinationFolder: File, isSharedWithMe: Boolean = false)
        fun onRenameFile(newName: String, onApiResponse: () -> Unit)
        fun removeOfflineFile(offlineLocalPath: IOFile?, cacheFile: IOFile)

        @CallSuper
        fun sharePublicLink(onActionFinished: () -> Unit) = trackFileActionEvent(MatomoName.ShareLink, category = matomoCategory)

        @CallSuper
        fun editDocumentClicked(mainViewModel: MainViewModel) {
            trackFileActionEvent(MatomoName.Edit, category = matomoCategory)
            currentFile?.let { file ->
                ownerFragment?.openOnlyOfficeDocument(file, mainViewModel.hasNetwork)
            }
        }

        fun onSelectFolderResult(data: Intent?) {
            data?.extras?.let { bundle ->
                SelectFolderActivityArgs.fromBundle(bundle).apply {
                    val file = File(id = folderId, name = folderName, driveId = AccountUtils.currentDriveId)
                    when (customArgs?.getString(SINGLE_OPERATION_CUSTOM_TAG)) {
                        SingleOperation.COPY.name -> onDuplicateFile(file)
                        SingleOperation.MOVE.name -> onMoveFile(file, isSharedWithMe)
                        SingleOperation.COPY_TO_DRIVE.name -> {
                            val targetDriveId = customArgs.getInt(CopyFileToDriveActivity.TARGET_DRIVE_ID_TAG, -1)
                            if (targetDriveId != -1) {
                                onCopyFileToDrive(File(id = folderId, name = folderName, driveId = targetDriveId))
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        @CallSuper
        fun availableOfflineSwitched(fileInfoActionsView: FileInfoActionsView, isChecked: Boolean): Boolean {
            currentFile?.apply {
                val isAvailableOffline = isOfflineFile(currentContext)
                when {
                    isAvailableOffline && isChecked -> Unit
                    !isAvailableOffline && !isChecked -> Unit
                    isChecked -> {
                        trackFileActionEvent(MatomoName.Offline, true, matomoCategory)
                        return fileInfoActionsView.downloadAsOfflineFile()
                    }
                    else -> {
                        trackFileActionEvent(MatomoName.Offline, false, matomoCategory)
                        val offlineLocalPath = getOfflineFile(currentContext)
                        val cacheFile = getCacheFile(currentContext, UserDrive(driveId = driveId))
                        removeOfflineFile(offlineLocalPath, cacheFile)
                    }
                }
            }

            return true
        }

        @CallSuper
        fun moveFileClicked(
            folderId: Int?,
            selectFolderResultLauncher: ActivityResultLauncher<Intent>,
            mainViewModel: MainViewModel
        ) {
            trackFileActionEvent(MatomoName.Move, category = matomoCategory)
            currentContext.moveFileClicked(
                disabledDestinationFolderId = folderId,
                selectFolderResultLauncher = selectFolderResultLauncher,
                mainViewModel = mainViewModel,
                navigationRestrictions = FolderNavigationRestrictions(
                    disabledFolderIds = setOfNotNull(currentFile?.takeIf(File::isFolder)?.id)
                ),
            )
        }

        @CallSuper
        fun duplicateFileClicked(selectFolderResultLauncher: ActivityResultLauncher<Intent>, mainViewModel: MainViewModel) {
            trackFileActionEvent(MatomoName.Copy, category = matomoCategory)
            mainViewModel.ignoreSyncOffline = true
            currentContext.duplicateFilesClicked(selectFolderResultLauncher, mainViewModel)
        }

        fun copyFileToAnotherDriveClicked(selectFolderResultLauncher: ActivityResultLauncher<Intent>) {
            currentFile?.let { file ->
                val userId = DriveInfosController.getDrive(driveId = file.driveId)?.userId ?: AccountUtils.currentUserId
                if (!DriveInfosController.hasEligibleDestinationDrives(userId)) return
                val intent = Intent(currentContext, CopyFileToDriveActivity::class.java).apply {
                    putExtras(
                        CopyFileToDriveActivityArgs(
                            fileId = file.id,
                            sourceDriveId = file.driveId,
                            userId = userId,
                        ).toBundle()
                    )
                }
                selectFolderResultLauncher.launch(intent)
            }
        }

        @CallSuper
        fun leaveShare() = currentFile?.apply {
            Utils.createConfirmation(
                context = currentContext,
                title = currentContext.getString(R.string.modalLeaveShareTitle),
                message = currentContext.getString(R.string.modalLeaveShareDescription, name),
                autoDismiss = false
            ) { dialog ->
                onLeaveShare {
                    trackFileActionEvent(MatomoName.StopShare, category = matomoCategory)
                    dialog.dismiss()
                }
            }
        }

        @CallSuper
        fun renameFileClicked() = currentFile?.apply {
            Utils.createPromptNameDialog(
                context = currentContext,
                title = R.string.buttonRename,
                fieldName = if (isFolder()) R.string.hintInputDirName else R.string.hintInputFileName,
                positiveButton = R.string.buttonSave,
                fieldValue = name,
                selectedRange = getFileName().length
            ) { dialog, name ->
                onRenameFile(name) {
                    trackFileActionEvent(MatomoName.Rename, category = matomoCategory)
                    dialog.dismiss()
                }
            }
        }

        @CallSuper
        fun deleteFileClicked() = currentFile?.let {
            Utils.confirmFileDeletion(currentContext, fileName = it.name) { dialog ->
                onDeleteFile {
                    trackFileActionEvent(MatomoName.PutInTrash, category = matomoCategory)
                    dialog.dismiss()
                }
            }
        }

        companion object {
            @OptIn(ManualAuthorizationRequired::class)
            fun Context.downloadFile(downloadPermissions: DrivePermissions, file: File, onSuccess: (() -> Unit)? = null) {
                if (downloadPermissions.hasNeededPermissions(requestIfNotGranted = true)) {
                    val fileName = if (file.isFolder()) "${file.name}.zip" else file.name
                    val userBearerToken = AccountUtils.currentUser?.apiToken?.accessToken
                    DownloadManagerUtils.launchDownload(
                        url = ApiRoutes.getDownloadFileUrl(file),
                        name = fileName,
                        userAgent = HttpUtils.getUserAgent,
                        userBearerToken = userBearerToken,
                        onError = { showToast(title = it) },
                        onSentryLog = { reason ->
                            Sentry.captureMessage("DownloadManager Error") { scope ->
                                scope.setTag("reason", reason)
                                scope.setExtra("name", fileName)
                                scope.setExtra("fileId", file.id.toString())
                                scope.setExtra("driveId", file.driveId.toString())
                            }
                        }
                    )
                    onSuccess?.invoke()
                }
            }
        }
    }

    companion object {
        const val SINGLE_OPERATION_CUSTOM_TAG = "single_operation"

        private const val ENABLED_ALPHA = 1f
        private const val DISABLED_ALPHA = 0.5f
    }
}
