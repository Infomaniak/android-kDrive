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
package com.infomaniak.drive.ui.addFiles

import android.os.Bundle
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.navigation.navGraphViewModels
import com.infomaniak.core.network.utils.ApiErrorCode.Companion.translateError
import com.infomaniak.core.ui.view.extension.hideKeyboard
import com.infomaniak.core.ui.view.extension.hideProgressCatching
import com.infomaniak.core.ui.view.extension.initProgress
import com.infomaniak.core.ui.view.extension.showProgressCatching
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ErrorCode
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.File.FolderPermission.SPECIFIC_USERS
import com.infomaniak.drive.data.models.Permission
import com.infomaniak.drive.data.models.Share
import com.infomaniak.drive.databinding.FragmentCreateFolderBinding
import com.infomaniak.drive.extensions.enableEdgeToEdge
import com.infomaniak.drive.ui.MainViewModel
import com.infomaniak.drive.ui.fileList.fileShare.PermissionsAdapter
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.showSnackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

abstract class CreateFolderFragment : Fragment() {

    private var _binding: FragmentCreateFolderBinding? = null
    protected val binding get() = _binding!! // This property is only valid between onCreateView and onDestroyView

    protected val newFolderViewModel: NewFolderViewModel by navGraphViewModels(R.id.newFolderFragment)
    protected val mainViewModel: MainViewModel by activityViewModels()

    val adapter: PermissionsAdapter
        get() = binding.permissionsRecyclerView.adapter as PermissionsAdapter
    private var folderNameTextWatcher: TextWatcher? = null
    open val permissionDependOnShare: Boolean = true

    abstract fun buildPermissionList(share: Share?): List<Permission>

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentCreateFolderBinding.inflate(inflater, container, false).also { _binding = it }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?): Unit = with(binding) {
        super.onViewCreated(view, savedInstanceState)

        createFolderButton.initProgress(viewLifecycleOwner)

        setupAdapter()

        toolbar.setNavigationOnClickListener {
            findNavController().popBackStack()
        }

        folderNameTextWatcher = folderNameValueInput.doOnTextChanged { _, _, _, _ ->
            toggleCreateFolderButton()
        }

        binding.root.enableEdgeToEdge()
    }

    override fun onDestroyView() {
        binding.folderNameValueInput.removeTextChangedListener(folderNameTextWatcher)
        super.onDestroyView()
        _binding = null
    }

    protected fun canInherit(share: Share?): Boolean {
        return share?.run { users.size > 1 || teams.isNotEmpty() } ?: false
    }

    protected fun saveNewFolder(newFolder: File) {
        mainViewModel.currentFolder.value?.id?.let { parentFolderId ->
            runBlocking(Dispatchers.IO) {
                newFolderViewModel.saveNewFolder(parentFolderId, newFolder)
            }
        }
        mainViewModel.setCurrentFolder(newFolder)
    }

    private fun setupAdapter() {
        binding.permissionsRecyclerView.adapter = PermissionsAdapter(
            currentUser = AccountUtils.currentUser,
            onPermissionChanged = { toggleCreateFolderButton() },
        )
        if (permissionDependOnShare) {
            getShare(
                onSuccess = { share ->
                    adapter.updateData(buildPermissionList(share), share.users)
                },
                onError = {
                    adapter.updateData(buildPermissionList(null))
                }
            )
        } else {
            adapter.updateData(buildPermissionList(null))
        }
    }


    protected open fun toggleCreateFolderButton() = with(binding) {
        createFolderButton.isEnabled = adapter.currentPermission != null && !folderNameValueInput.text.isNullOrBlank()
    }

    protected fun getShare(onSuccess: (share: Share) -> Unit, onError: () -> Unit) {
        newFolderViewModel.currentFolderId.value?.let { currentFolderId ->
            mainViewModel.getFileShare(currentFolderId, userDrive = newFolderViewModel.userDrive)
                .observe(viewLifecycleOwner) { apiResponse ->
                    val share = apiResponse.data
                    when {
                        share != null -> onSuccess(share)
                        else -> onError()
                    }
                }
        }
    }

    protected fun createFolder(
        onlyForMe: Boolean,
        onFolderCreated: (file: File?, redirectToShareDetails: Boolean) -> Unit,
    ) = with(binding) {
        folderNameValueInput.hideKeyboard()
        createFolderButton.showProgressCatching()
        newFolderViewModel.currentFolderId.value?.let { parentId ->
            newFolderViewModel.createFolder(
                folderNameValueInput.text.toString().trim(),
                parentId,
                onlyForMe = onlyForMe
            ).observe(viewLifecycleOwner) { apiResponse ->
                if (apiResponse.isSuccess()) {
                    val redirectToShareDetails = adapter.currentPermission == SPECIFIC_USERS
                    onFolderCreated(apiResponse.data, redirectToShareDetails)
                } else {
                    if (apiResponse.error?.code == ErrorCode.DESTINATION_ALREADY_EXISTS) {
                        folderNameValueLayout.error = getString(apiResponse.translateError())
                    }
                    showSnackbar(apiResponse.translateError())
                }
                createFolderButton.hideProgressCatching(R.string.createFolderTitle)
            }
        }
    }
}
