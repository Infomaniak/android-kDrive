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

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isGone
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.work.Data
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.core.ui.view.utils.SnackbarUtils.showSnackbar
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRepository
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.services.UploadWorker
import com.infomaniak.drive.data.services.UploadWorker.Companion.trackUploadWorkerProgress
import com.infomaniak.drive.data.services.UploadWorker.Companion.trackUploadWorkerSucceeded
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.SyncUtils.syncImmediately
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.navigateToUploadView
import io.realm.RealmResults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.invoke
import kotlinx.coroutines.launch

class UploadInProgressFragment : FileListFragment() {

    private val uploadInProgressViewModel: UploadInProgressViewModel by viewModels()

    override var enabledMultiSelectMode: Boolean = false
    override var hideBackButtonWhenRoot: Boolean = false
    override val showPendingFiles = false

    override val noItemsIcon = R.drawable.ic_upload
    override val noItemsTitle = R.string.uploadInProgressNoFile

    private var pendingUploadFiles = listOf<UploadFile>()
    private var isCancellingUploads = false
    private var isLeavingScreen = false
    private var cancellationConfirmationDialog: AlertDialog? = null
    private val cancellationProgressDialog by lazy {
        Utils.createProgressDialog(requireContext(), R.string.allCancellationInProgress)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        downloadFiles = DownloadFiles()
        pendingUploadFiles = emptyList()
        isCancellingUploads = false
        isLeavingScreen = false

        super.onViewCreated(view, savedInstanceState)

        setupCollapsingToolbarLayout()
        observeTrackUploadWorkerProgress()
        observeTrackUploadWorkerSucceeded()
        observeIndexUploadToDelete()
        mainViewModel.refreshActivities.removeObservers(super.getViewLifecycleOwner())
        setupOnStopUploadButtonClicked()
        binding.toolbar.menu.apply {
            findItem(R.id.restartItem).isVisible = true
            findItem(R.id.closeItem).isVisible = true
        }

        if (isPendingFolders()) {
            fileAdapter.onFileClicked = { navigateToUploadView(it.id, it.name) }
        } else {
            binding.toolbar.apply {
                setNavigationOnClickListener { popBackStack() }
            }
            requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { popBackStack() }
        }

        binding.sortLayout.isGone = true
    }

    private fun setupCollapsingToolbarLayout() {
        val fromPendingFolders = findNavController().previousBackStackEntry?.destination?.id == R.id.uploadInProgressFragment
        binding.collapsingToolbarLayout.title = if (folderId > 0 && fromPendingFolders) {
            folderName
        } else {
            getString(R.string.uploadInProgressTitle)
        }
    }

    private fun observeTrackUploadWorkerProgress() {
        requireContext().trackUploadWorkerProgress().observe(viewLifecycleOwner) {
            val workInfo = it.firstOrNull() ?: return@observe
            val fileName = workInfo.progress.getString(UploadWorker.FILENAME) ?: return@observe
            val progress = workInfo.progress.getInt(UploadWorker.PROGRESS, 0)
            val isUploaded = workInfo.progress.getBoolean(UploadWorker.IS_UPLOADED, false)
            val remoteFolderId = workInfo.progress.getInt(UploadWorker.REMOTE_FOLDER_ID, 0)
            val position = fileAdapter.indexOf(fileName)

            if (folderId == remoteFolderId && position >= 0 || isPendingFolders()) {
                if (isUploaded) {
                    if (!isPendingFolders()) whenAnUploadIsDone(position, fileAdapter.fileList[position].id)
                    fileListViewModel.currentAdapterPendingFiles.value = fileAdapter.getFileObjectsList(null)
                } else {
                    fileAdapter.updateFileProgress(position, progress)
                }
            }

            SentryLog.d("uploadInProgress", "$progress%")
        }
    }

    private fun observeTrackUploadWorkerSucceeded() {
        requireContext().trackUploadWorkerSucceeded().observe(viewLifecycleOwner) {
            fileListViewModel.currentAdapterPendingFiles.value = fileAdapter.getFileObjectsList(null)
        }
    }

    private fun observeIndexUploadToDelete() {
        fileListViewModel.indexUploadToDelete.observe(viewLifecycleOwner) { list ->
            list?.forEach { (position, fileId) ->
                whenAnUploadIsDone(position, fileId)
            }
        }
    }

    private fun setupOnStopUploadButtonClicked() {
        fileAdapter.onStopUploadButtonClicked = { file ->
            pendingUploadFiles.find { it.uri == file.path }?.let { syncFile ->
                val title = getString(R.string.uploadInProgressCancelFileUploadTitle, syncFile.fileName)

                cancellationConfirmationDialog = createCancellationConfirmationDialog(requireContext(), title) {
                    closeItemClicked(uploadFile = syncFile)
                }.also(AlertDialog::show)
            }
        }
    }

    override fun setupFileAdapter() {
        super.setupFileAdapter()
        fileAdapter.onFileClicked = null
        fileAdapter.uploadInProgress = true
        fileAdapter.checkIsPendingWifi(requireContext())
    }

    override fun onResume() {
        super.onResume()
        if (fileAdapter.fileList.isNotEmpty()) {
            fileListViewModel.currentAdapterPendingFiles.value = fileAdapter.getFileObjectsList(null)
        }
    }

    override fun onDestroyView() {
        dismissDialogs()
        super.onDestroyView()
    }

    private fun whenAnUploadIsDone(position: Int, fileId: Int) {
        if (fileAdapter.fileList.getOrNull(position)?.id == fileId) {
            fileAdapter.deleteAt(position)
        }

        if (fileAdapter.fileList.isEmpty()) {
            if (isResumed) binding.noFilesLayout.toggleVisibility(true)
            if (isLeavingScreen || isCancellingUploads) return
            activity?.showSnackbar(R.string.allUploadFinishedTitle)
            popBackStack()
        }
    }

    override fun onRestartItemsClicked() {
        val title = getString(R.string.uploadInProgressRestartUploadTitle)
        val context = requireContext()
        cancellationConfirmationDialog = createCancellationConfirmationDialog(context, title) {
            if (fileAdapter.getFiles().isNotEmpty()) {
                viewLifecycleOwner.lifecycleScope.launch {
                    Dispatchers.IO { UploadFile.clearCurrentUserUploadErrors(folderId.takeUnless { isPendingFolders() }) }
                    context.syncImmediately(isAutomaticTrigger = false)
                }
            }
        }.also(AlertDialog::show)
    }

    override fun onCloseItemsClicked() {
        val title = getString(R.string.uploadInProgressCancelAllUploadTitle)
        cancellationConfirmationDialog = createCancellationConfirmationDialog(requireContext(), title) {
            closeItemClicked(folderId = folderId)
        }.also(AlertDialog::show)
    }

    private fun closeItemClicked(uploadFile: UploadFile? = null, folderId: Int? = null) {
        if (!isVisible) return

        isCancellingUploads = true
        cancellationProgressDialog.show()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val pendingFolderId = folderId?.takeUnless { isPendingFolders() }
            val uploadsToCancel = if (uploadFile != null) {
                listOf(uploadFile)
            } else {
                UploadFile.getRealmInstance().use { realm ->
                    realm.copyFromRealm(UploadFile.getCurrentUserPendingUploads(realm, pendingFolderId), 0)
                }
            }
            uploadsToCancel.forEach { file ->
                file.uploadToken?.let { token ->
                    ApiRepository.cancelSession(file.driveId, token, file.okHttpClient)
                }
            }
            UploadFile.deleteAll(uploadsToCancel)
            val needPopBackStack = UploadFile.getCurrentUserPendingUploadsCount(
                folderId = uploadFile?.remoteFolder ?: pendingFolderId
            ) == 0

            Dispatchers.Main {
                val cancelledUris = uploadsToCancel.map { it.uri }.toSet()
                pendingUploadFiles = pendingUploadFiles.filterNot { it.uri in cancelledUris }
                fileAdapter.setFiles(
                    if (isPendingFolders()) emptyList()
                    else fileAdapter.getFiles().filterNot { it.path in cancelledUris }
                )
                binding.noFilesLayout.toggleVisibility(fileAdapter.fileList.isEmpty())
                cancellationProgressDialog.dismiss()
                isCancellingUploads = needPopBackStack
                if (isResumed && needPopBackStack) {
                    val data = Data.Builder().putBoolean(UploadWorker.CANCELLED_BY_USER, true).build()
                    requireContext().syncImmediately(data = data, isAutomaticTrigger = false)
                    popBackStack()
                }
            }
        }
    }

    private fun isPendingFolders() = folderId == Utils.OTHER_ROOT_ID

    private fun popBackStack() = with(findNavController()) {
        if (isLeavingScreen) return@with
        isLeavingScreen = true

        mainViewModel.refreshActivities.value = true

        fun notIgnorePendingFoldersIfNeeded(): Boolean {
            val isFromPendingFolders = previousBackStackEntry?.destination?.id == R.id.uploadInProgressFragment

            return if (UploadFile.getAllPendingFoldersCount(uploadInProgressViewModel.realmUpload) in 0..1 && isFromPendingFolders) {
                // TODO: Need refactor
                popBackStack()
                popBackStack()
                false
            } else true
        }

        if (notIgnorePendingFoldersIfNeeded()) findNavController().popBackStack()
    }

    private inner class DownloadFiles : (Boolean, Boolean) -> Unit {
        private var pendingFilesJob: Job? = null

        override fun invoke(ignoreCache: Boolean, isNewSort: Boolean) {
            if (ignoreCache) fileAdapter.setFiles(listOf())

            showLoadingTimer.start()
            fileAdapter.isComplete = false

            if (isPendingFolders()) {
                downloadPendingFolders()
            } else {
                downloadPendingFilesByFolderId()
            }
        }

        private fun downloadPendingFolders() {
            UploadFile.getAllPendingFolders(uploadInProgressViewModel.realmUpload)?.let { pendingFolders ->
                if (pendingFolders.count() == 1) navigateToFirstFolder(pendingFolders) else showPendingFolders()
            } ?: binding.noFilesLayout.toggleVisibility(true)
        }

        private fun navigateToFirstFolder(pendingFolders: RealmResults<UploadFile>) = with(binding) {
            val uploadFile = pendingFolders.first()!!
            val remoteFolderId = uploadFile.remoteFolder
            val isSharedWithMe = AccountUtils.currentDriveId != uploadFile.driveId
            val userDrive = UserDrive(driveId = uploadFile.driveId, sharedWithMe = isSharedWithMe)

            swipeRefreshLayout.isRefreshing = true
            uploadInProgressViewModel.getFolderName(remoteFolderId, userDrive).observe(viewLifecycleOwner) { folderName ->
                swipeRefreshLayout.isRefreshing = false
                navigateToUploadView(remoteFolderId, folderName)
            }
        }

        private fun showPendingFolders() = with(binding) {
            swipeRefreshLayout.isRefreshing = true
            uploadInProgressViewModel.getPendingFolders().observe(viewLifecycleOwner) { uploadFolders ->
                if (uploadFolders == null) return@observe
                fileAdapter.isComplete = true
                fileAdapter.setFiles(uploadFolders)
                noFilesLayout.toggleVisibility(uploadFolders.isEmpty())
                showLoadingTimer.cancel()
                swipeRefreshLayout.isRefreshing = false
            }
        }

        private fun downloadPendingFilesByFolderId() = with(binding) {
            swipeRefreshLayout.isRefreshing = true
            pendingFilesJob?.cancel()
            pendingFilesJob = viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    uploadInProgressViewModel.getPendingFiles(folderId).collect { pendingFiles ->
                        val files = pendingFiles.files
                        val areAllUploadsDone =
                            pendingFiles.uploadFiles.isEmpty() && pendingUploadFiles.isNotEmpty() && !isCancellingUploads
                        pendingUploadFiles = pendingFiles.uploadFiles

                        keepCurrentProgress(files)
                        fileAdapter.setFiles(files)
                        fileAdapter.isComplete = true
                        showLoadingTimer.cancel()
                        swipeRefreshLayout.isRefreshing = false
                        noFilesLayout.toggleVisibility(files.isEmpty())

                        if (areAllUploadsDone && !isLeavingScreen) {
                            activity?.showSnackbar(R.string.allUploadFinishedTitle)
                            popBackStack()
                        }
                    }
                }
            }
        }

        private fun keepCurrentProgress(newFiles: List<File>) {
            val progressByFileId = fileAdapter.getFiles().associate { it.id to it.currentProgress }
            newFiles.forEach { file ->
                if (file.uploadError == null) progressByFileId[file.id]?.let { file.currentProgress = it }
            }
        }
    }

    private fun createCancellationConfirmationDialog(
        context: Context,
        title: String,
        onConfirmation: () -> Unit,
    ) = MaterialAlertDialogBuilder(context, R.style.DialogStyle)
        .setTitle(title)
        .setPositiveButton(context.getString(R.string.buttonConfirm)) { _, _ -> onConfirmation() }
        .setNegativeButton(R.string.buttonCancel) { _, _ -> }
        .setCancelable(false)
        .create()

    private fun dismissDialogs() {
        cancellationProgressDialog.dismiss()
        cancellationConfirmationDialog?.dismiss()
    }
}
