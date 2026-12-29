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
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.infomaniak.core.fragmentnavigation.safelyNavigate
import com.infomaniak.drive.R
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.file.SpecialFolder.MyShares
import com.infomaniak.drive.ui.fileList.SelectFolderActivity
import com.infomaniak.drive.ui.fileList.SelectFolderViewModel
import com.infomaniak.drive.ui.fileList.multiSelect.MultiSelectActionsBottomSheetDialog
import com.infomaniak.drive.ui.fileList.multiSelect.MySharesMultiSelectActionsBottomSheetDialog
import com.infomaniak.drive.utils.Utils
import com.infomaniak.drive.utils.Utils.OTHER_ROOT_ID
import com.infomaniak.drive.utils.Utils.ROOT_ID

class MySharesFragment : FileSubTypeListFragment() {

    override var enabledMultiSelectMode: Boolean = true
    override var hideBackButtonWhenRoot: Boolean = false
    override var allowCancellation: Boolean = false

    override val noItemsRootIcon = R.drawable.ic_share
    override val noItemsRootTitle = R.string.mySharesNoFile

    private val navigationArgs: MySharesFragmentArgs by navArgs()
    private val selectFolderViewModel: SelectFolderViewModel by activityViewModels()
    override val fileIdToPreview: Int get() = navigationArgs.previewFileId

    override val selectionUserDrive: UserDrive?
        get() = if (folderId == OTHER_ROOT_ID) null else navigationArgs.userDrive

    override fun initSwipeRefreshLayout(): SwipeRefreshLayout = binding.swipeRefreshLayout

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        userDrive = navigationArgs.userDrive
        initParams()
        super.onViewCreated(view, savedInstanceState)
        setToolbarTitle(R.string.mySharesTitle)
        setupAdapter()
        setupSaveButton()
    }

    private fun initParams() {
        if (folderId == ROOT_ID) {
            downloadFiles = DownloadFiles()
            folderId = OTHER_ROOT_ID
        }
    }

    private fun setupAdapter() {
        fileAdapter.onFileClicked = { file ->
            fileListViewModel.cancelDownloadFiles()
            if (file.isFolder()) safelyNavigate(
                MySharesFragmentDirections.actionMySharesFragmentSelf(
                    userDrive = navigationArgs.userDrive,
                    folderId = file.id,
                    folderName = file.name
                )
            ) else {
                val fileList = fileAdapter.getFiles()
                Utils.displayFile(
                    findNavController(),
                    file,
                    fileList,
                    parentFolderId = if (folderId == OTHER_ROOT_ID) MyShares.id else folderId,
                    sortType = fileListViewModel.sortType,
                )
            }
        }
        fileAdapter.isSelectingFolder = requireActivity() is SelectFolderActivity
        fileAdapter.navigationRestrictions = selectFolderViewModel.navigationRestrictions
    }

    override fun onMenuButtonClicked(
        multiSelectBottomSheet: MultiSelectActionsBottomSheetDialog,
        areAllFromTheSameFolder: Boolean,
    ) {
        super.onMenuButtonClicked(
            multiSelectBottomSheet = MySharesMultiSelectActionsBottomSheetDialog(),
            areAllFromTheSameFolder = false,
        )
    }

    private inner class DownloadFiles : (Boolean, Boolean) -> Unit {
        override fun invoke(ignoreCache: Boolean, isNewSort: Boolean) {
            showLoadingTimer.start()
            fileAdapter.isComplete = false

            fileListViewModel.getMySharedFiles(fileListViewModel.sortType, navigationArgs.userDrive)
                .observe(viewLifecycleOwner) {
                    // The ViewModel emits all pages loaded so far.
                    populateFileList(
                        files = it?.first ?: ArrayList(),
                        folderId = MyShares.id,
                        forceClean = true,
                        isComplete = true,
                        realm = mainViewModel.realm,
                        isNewSort = isNewSort
                    )
                }
        }
    }
}
