/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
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
package com.infomaniak.drive.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.core.graphics.toColorInt
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.navArgs
import com.infomaniak.core.common.extensions.isNightModeEnabled
import com.infomaniak.core.ui.view.utils.SnackbarUtils.showSnackbar
import com.infomaniak.drive.R
import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.databinding.ActivityCopyFileToDriveBinding
import com.infomaniak.drive.extensions.enableEdgeToEdge
import com.infomaniak.drive.extensions.whenResultIsOk
import com.infomaniak.drive.ui.CopyFileToDriveViewModel.CopyDestination
import com.infomaniak.drive.ui.fileList.SelectFolderActivity
import com.infomaniak.drive.ui.fileList.SelectFolderActivityArgs
import com.infomaniak.drive.ui.menu.settings.SelectDriveDialog
import com.infomaniak.drive.ui.menu.settings.SelectDriveViewModel
import com.infomaniak.drive.utils.SingleOperation
import com.infomaniak.drive.views.FileInfoActionsView.Companion.SINGLE_OPERATION_CUSTOM_TAG
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

@AndroidEntryPoint
class CopyFileToDriveActivity : BaseActivity() {

    private val binding by lazy { ActivityCopyFileToDriveBinding.inflate(layoutInflater) }
    private val navArgs: CopyFileToDriveActivityArgs by navArgs()

    private val selectDriveViewModel: SelectDriveViewModel by viewModels()
    private val copyFileToDriveViewModel: CopyFileToDriveViewModel by viewModels()

    private val selectFolderResultLauncher = registerForActivityResult(StartActivityForResult()) {
        it.whenResultIsOk { data ->
            data?.extras?.let { bundle ->
                val args = SelectFolderActivityArgs.fromBundle(bundle)
                val accepted = copyFileToDriveViewModel.onFolderSelected(
                    destinationUserDrive = args.destinationUserDrive,
                    folderId = args.folderId,
                    folderName = args.folderName,
                )
                if (!accepted) showSnackbar(R.string.anErrorHasOccurred)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        addTwoFactorAuthOverlay(isDarkTheme = isNightModeEnabled())

        binding.root.enableEdgeToEdge(withBottom = false)

        binding.toolbar.setNavigationOnClickListener { finish() }

        lifecycleScope.launch {
            combine(copyFileToDriveViewModel.sourceFile, copyFileToDriveViewModel.selectedDrive) { sourceFile, drive ->
                sourceFile to drive
            }.collect { (sourceFile, drive) ->
                if (sourceFile == null) {
                    finish()
                    return@collect
                }
                if (drive != null) binding.filePreview.adapter = CopyFilePreviewAdapter(listOf(sourceFile))
            }
        }

        lifecycleScope.launch {
            copyFileToDriveViewModel.pickerResultRejected.collect {
                showSnackbar(R.string.anErrorHasOccurred)
            }
        }

        lifecycleScope.launch {
            copyFileToDriveViewModel.hasMultipleDrives.collect { hasMultipleDrives ->
                if (hasMultipleDrives) setupDriveSwitch()
            }
        }

        selectDriveViewModel.apply {
            excludedDriveId = navArgs.sourceDriveId
            showUserSelection = false
            selectedUserId.value = navArgs.userId
        }

        setupClickListeners()
        observeData()
        observeDriveDialogSelection()
    }

    private fun setupClickListeners() = with(binding) {
        selectPath.setOnClickListener { openFolderSelection() }
        copyButton.setOnClickListener { copyFileToDriveViewModel.getCopyDestination()?.let(::finishWithResult) }
    }

    private fun observeData() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { copyFileToDriveViewModel.selectedDrive.filterNotNull().collect(::displaySelectedDrive) }
                launch {
                    copyFileToDriveViewModel.selectedFolderName.collect { folderName ->
                        binding.pathName.text = folderName ?: getString(R.string.selectFolderTitle)
                    }
                }
                launch {
                    copyFileToDriveViewModel.canCopy.collect { canCopy -> binding.copyButton.isEnabled = canCopy }
                }
            }
        }
    }

    private fun observeDriveDialogSelection() {
        selectDriveViewModel.selectedDrive.observe(this) { drive ->
            drive?.let(copyFileToDriveViewModel::onDriveSelected)
        }
    }

    private fun displaySelectedDrive(drive: Drive) = with(binding) {
        driveIcon.imageTintList = ColorStateList.valueOf(drive.preferences.color.toColorInt())
        driveName.text = drive.name
        pathTitle.isVisible = true
        selectPath.isVisible = true
    }

    private fun setupDriveSwitch() = with(binding) {
        switchDrive.isVisible = true
        selectDrive.setOnClickListener {
            SelectDriveDialog().show(supportFragmentManager, "CopyFileToDriveSelectDriveDialog")
        }
    }

    private fun openFolderSelection() {
        val drive = copyFileToDriveViewModel.selectedDrive.value ?: return
        copyFileToDriveViewModel.onFolderSelectionOpened(drive)
        Intent(this, SelectFolderActivity::class.java).apply {
            putExtras(
                SelectFolderActivityArgs(
                    userId = navArgs.userId,
                    fromSaveExternal = true,
                    driveId = drive.id,
                ).toBundle()
            )
            selectFolderResultLauncher.launch(this)
        }
    }

    private fun finishWithResult(destination: CopyDestination) {
        Intent().apply {
            putExtras(
                SelectFolderActivityArgs(
                    folderId = destination.folderId,
                    folderName = destination.folderName ?: getString(R.string.selectFolderTitle),
                    customArgs = bundleOf(
                        SINGLE_OPERATION_CUSTOM_TAG to SingleOperation.COPY_TO_DRIVE.name,
                        TARGET_DRIVE_ID_TAG to destination.driveId,
                    )
                ).toBundle()
            )
            setResult(RESULT_OK, this)
        }
        finish()
    }

    companion object {
        const val TARGET_DRIVE_ID_TAG = "target_drive_id"
    }
}
