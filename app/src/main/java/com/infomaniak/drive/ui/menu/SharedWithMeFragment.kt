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
package com.infomaniak.drive.ui.menu

import android.os.Bundle
import android.view.View
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.infomaniak.core.fragmentnavigation.safelyNavigate
import com.infomaniak.drive.R
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.Rights
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.deeplink.DeeplinkExternalFilePath
import com.infomaniak.drive.data.models.file.SpecialFolder.SharedWithMe
import com.infomaniak.drive.ui.bottomSheetDialogs.DriveMaintenanceBottomSheetDialogArgs
import com.infomaniak.drive.ui.fileList.SelectFolderActivity
import com.infomaniak.drive.ui.fileList.SelectFolderViewModel
import com.infomaniak.drive.ui.fileList.SharedWithMeViewModel
import com.infomaniak.drive.ui.fileList.multiSelect.MultiSelectActionsBottomSheetDialog
import com.infomaniak.drive.ui.fileList.multiSelect.SharedWithMeMultiSelectActionsBottomSheetDialog
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.Utils.ROOT_ID

class SharedWithMeFragment : FileSubTypeListFragment() {

    private val navigationArgs: SharedWithMeFragmentArgs by navArgs()
    private val sharedWithMeViewModel: SharedWithMeViewModel by viewModels()

    override var enabledMultiSelectMode: Boolean = true
    override var hideBackButtonWhenRoot: Boolean = false

    override val noItemsRootIcon = R.drawable.ic_share
    override val noItemsRootTitle = R.string.sharedWithMeNoFile

    override val fileIdToPreview: Int get() = navigationArgs.externalFilePath?.getFileOrFolderId() ?: 0
    private val selectFolderViewModel: SelectFolderViewModel by activityViewModels()

    override val selectionUserDrive: UserDrive?
        get() = if (folderId == ROOT_ID || navigationArgs.driveId <= 0) {
            null
        } else {
            UserDrive(
                userId = navigationArgs.userDrive.userId,
                driveId = navigationArgs.driveId,
                sharedWithMe = true,
            )
        }

    override fun initSwipeRefreshLayout(): SwipeRefreshLayout = binding.swipeRefreshLayout

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val isRoot = folderId == ROOT_ID
        mainViewModel.setCurrentFolder(null)
        userDrive = UserDrive(
            userId = navigationArgs.userDrive.userId,
            driveId = navigationArgs.driveId,
            sharedWithMe = true
        ).also {
            mainViewModel.loadCurrentFolder(
                folderId = if (isRoot) SharedWithMe.id else folderId,
                userDrive = it,
            )
        }

        sharedWithMeViewModel.sharedWithMeRealm = FileController.getRealmInstance(userDrive)

        downloadFiles = DownloadFiles()

        fileListViewModel.isSharedWithMe = true
        super.onViewCreated(view, savedInstanceState)

        binding.collapsingToolbarLayout.title = if (isRoot) {
            getString(R.string.sharedWithMeTitle)
        } else {
            navigationArgs.folderName
        }

        if (requireActivity() is SelectFolderActivity) {
            lifecycleScope.launchWhenResumed {
                with(requireActivity() as SelectFolderActivity) {
                    showSaveButton()
                    enableSaveButton(canShowButton())
                }
            }
        }

        fileAdapter.apply {
            isSelectingFolder = requireActivity() is SelectFolderActivity
            initAsyncListDiffer()
            onFileClicked = { file ->
                fileListViewModel.cancelDownloadFiles()
                openFileOrFolder(file)
            }
        }

        sharedWithMeViewModel.sharedWithMeFiles.observe(viewLifecycleOwner) { files ->
            populateFileList(
                files = ArrayList(files),
                isComplete = true,
                isNewSort = true
            )
        }

        setupBasicMultiSelectLayout()
    }

    private fun DeeplinkExternalFilePath.getFileOrFolderId(): Int = when (this) {
        is DeeplinkExternalFilePath.FilePreview -> fileId
        is DeeplinkExternalFilePath.FilePreviewInFolder -> fileId
        is DeeplinkExternalFilePath.Folder -> folderId
    }

    override fun previewFile(fileId: Int) {
        FileController.getFileByUidOrId(fileId, userDrive)?.let { file ->
            openFileOrFolder(file)
            fileListViewModel.isPreviewManaged = true
        }
    }

    private fun openFileOrFolder(file: File) {
        when {
            // Before APIv3, we could have a File with a type drive. Now, a File cannot have a type drive. We moved the
            // maintenance check on the folder type but we don't know if this is necessary
            file.isFolder() -> {
                DriveInfosController.getDrive(navigationArgs.userDrive.userId, file.driveId)?.let { currentDrive ->
                    if (currentDrive.maintenance) openMaintenanceDialog(currentDrive.name) else file.openSharedWithMeFolder()
                }
            }
            else -> {
                val fileList = fileAdapter.getFiles().ifEmpty { listOf(file) }
                Utils.displayFile(
                    findNavController(),
                    file,
                    fileList,
                    isSharedWithMe = true,
                    parentFolderId = if (folderId == ROOT_ID) SharedWithMe.id else folderId,
                    sortType = fileListViewModel.sortType,
                )
            }
        }
    }

    private fun canShowButton(): Boolean {
        if ((userDrive?.driveId ?: 0) <= 0) return false

        val currentFolderRights = FileController.getFileByUidOrId(folderId, userDrive)?.rights ?: Rights()

        val isFromExternalOrCurrentDrive = navigationArgs.fromSaveExternal || userDrive?.driveId == AccountUtils.currentDriveId
        return folderId != selectFolderViewModel.disableSelectedFolderId
                && (currentFolderRights.canMoveInto || currentFolderRights.canCreateFile)
                && isFromExternalOrCurrentDrive
    }

    private fun openMaintenanceDialog(driveName: String) {
        safelyNavigate(
            R.id.driveMaintenanceBottomSheetFragment,
            DriveMaintenanceBottomSheetDialogArgs(driveName).toBundle()
        )
    }

    private fun File.openSharedWithMeFolder() {
        safelyNavigate(
            SharedWithMeFragmentDirections.actionSharedWithMeFragmentSelf(
                folderId = id,
                folderName = name,
                driveId = driveId,
                fromSaveExternal = navigationArgs.fromSaveExternal,
                userDrive = userDrive ?: UserDrive(),
            )
        )
    }

    override fun onMenuButtonClicked(
        multiSelectBottomSheet: MultiSelectActionsBottomSheetDialog,
        areAllFromTheSameFolder: Boolean,
    ) {
        super.onMenuButtonClicked(
            multiSelectBottomSheet = SharedWithMeMultiSelectActionsBottomSheetDialog(),
            areAllFromTheSameFolder = false,
        )
    }

    private inner class DownloadFiles : (Boolean, Boolean) -> Unit {

        override fun invoke(ignoreCache: Boolean, isNewSort: Boolean) {
            if (ignoreCache && !fileAdapter.fileList.isManaged) fileAdapter.setFiles(arrayListOf())
            showLoadingTimer.start()
            fileAdapter.isComplete = false

            sharedWithMeViewModel.loadSharedWithMeFiles(
                parentId = folderId,
                order = fileListViewModel.sortType,
                userDrive = userDrive ?: UserDrive(sharedWithMe = true),
                isNewSort = isNewSort,
            )
        }
    }
}
