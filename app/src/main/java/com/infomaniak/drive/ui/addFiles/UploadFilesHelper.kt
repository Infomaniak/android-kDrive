/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2023-2024 Infomaniak Network SA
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

import android.content.Context
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavController
import com.infomaniak.drive.R
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.utils.DrivePermissions
import com.infomaniak.drive.utils.Utils.Shortcuts

class UploadFilesHelper private constructor(
    private val context: Context,
    private val navController: NavController,
    private val onOpeningPicker: (() -> Unit)?,
) {

    private lateinit var filePicker: ActivityResultLauncher<String>
    private lateinit var uploadFilesPermissions: DrivePermissions
    private lateinit var parentFolder: File

    constructor(
        activity: FragmentActivity,
        navController: NavController,
        onOpeningPicker: (() -> Unit)? = null,
    ) : this(context = activity, navController, onOpeningPicker = onOpeningPicker) {
        filePicker = activity.registerForActivityResult(GetMultipleContents(), ::onSelectFilesResult)

        uploadFilesPermissions = DrivePermissions(DrivePermissions.Type.UploadInTheBackground).apply {
            registerPermissions(activity) { authorized -> if (authorized) uploadFiles() }
        }
    }

    fun setParentFolder(folder: File) {
        parentFolder = folder
    }

    fun uploadFiles() {
        ShortcutManagerCompat.reportShortcutUsed(context, Shortcuts.UPLOAD.name)
        if (uploadFilesPermissions.hasNeededPermissions(requestIfNotGranted = true)) {
            onOpeningPicker?.invoke()
            filePicker.launch("*/*")
        }
    }

    private fun onSelectFilesResult(uris: List<Uri>) = with(parentFolder) {
        if (uris.isNotEmpty()) {
            navController.navigate(
                resId = R.id.importFileDialog,
                args = ImportFilesDialogArgs(
                    folderId = parentFolder.id,
                    folderName = parentFolder.name,
                    driveId = parentFolder.driveId,
                    uris = uris.toTypedArray()
                ).toBundle(),
            )
        }
    }
}
