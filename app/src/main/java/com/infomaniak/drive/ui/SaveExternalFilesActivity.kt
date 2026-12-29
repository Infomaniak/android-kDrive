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
package com.infomaniak.drive.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.MediaStore.Files.FileColumns
import android.text.InputFilter
import android.text.Spanned
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.navigation.navArgs
import com.google.android.material.textfield.TextInputEditText
import com.infomaniak.core.applock.AppLockManager
import com.infomaniak.core.applock.view.AppLockViewActivity
import com.infomaniak.core.common.extensions.isNightModeEnabled
import com.infomaniak.core.common.extensions.parcelableArrayListExtra
import com.infomaniak.core.common.extensions.parcelableExtra
import com.infomaniak.core.common.utils.FORMAT_NEW_FILE
import com.infomaniak.core.common.utils.format
import com.infomaniak.core.file.fileNameFor
import com.infomaniak.core.file.getFileDatesWithFallback
import com.infomaniak.core.ui.view.extension.hideProgressCatching
import com.infomaniak.core.ui.view.extension.initProgress
import com.infomaniak.core.ui.view.extension.showProgressCatching
import com.infomaniak.core.ui.view.utils.SnackbarUtils.showSnackbar
import com.infomaniak.drive.MatomoDrive.MatomoName
import com.infomaniak.drive.MatomoDrive.trackMyKSuiteEvent
import com.infomaniak.drive.MatomoDrive.trackUserId
import com.infomaniak.drive.R
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.AppSettings
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UiSettings
import com.infomaniak.drive.data.models.UiSettings.SaveExternalFilesData
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.databinding.ActivitySaveExternalFileBinding
import com.infomaniak.drive.extensions.whenResultIsOk
import com.infomaniak.drive.ui.fileList.SelectFolderActivity
import com.infomaniak.drive.ui.fileList.SelectFolderActivityArgs
import com.infomaniak.drive.ui.menu.settings.SelectDriveDialog
import com.infomaniak.drive.ui.menu.settings.SelectDriveViewModel
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.DrivePermissions
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.SyncUtils.syncImmediately
import com.infomaniak.drive.utils.Utils.OTHER_ROOT_ID
import com.infomaniak.drive.utils.createUniqueTempFile
import com.infomaniak.drive.utils.isUrlFile
import com.infomaniak.drive.utils.isValidUrl
import com.infomaniak.drive.utils.resolveContainedPath
import com.infomaniak.drive.utils.showOrHideEmptyError
import com.infomaniak.drive.utils.toSafeFileName
import dagger.hilt.android.AndroidEntryPoint
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Date

@AndroidEntryPoint
class SaveExternalFilesActivity : BaseActivity() {

    private val binding by lazy { ActivitySaveExternalFileBinding.inflate(layoutInflater) }

    private val selectDriveViewModel: SelectDriveViewModel by viewModels()
    private val saveExternalFilesViewModel: SaveExternalFilesViewModel by viewModels()
    private val navigationArgs: SaveExternalFilesActivityArgs by navArgs()

    private lateinit var saveExternalUriAdapter: SaveExternalUriAdapter

    private val sharedFolder: IOFile by lazy {
        cacheDir.resolveContainedPath(SHARED_FILE_FOLDER)?.apply { if (!exists()) mkdirs() }
            ?: throw IOException("Invalid shared files folder")
    }

    private val uiSettings by lazy { UiSettings(context = this) }

    private lateinit var backgroundUploadPermissions: DrivePermissions
    private var currentUri: Uri? = null
    private var isMultiple = false

    private var driveIdSharedWithMe: Int? = null

    private val selectFolderResultLauncher = registerForActivityResult(StartActivityForResult()) {
        it.whenResultIsOk { data ->
            data?.extras?.let { bundle ->
                saveExternalFilesViewModel.folderId.value = SelectFolderActivityArgs.fromBundle(bundle).folderId
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) = with(binding) {
        super.onCreate(savedInstanceState)
        setContentView(root)
        addTwoFactorAuthOverlay(isDarkTheme = isNightModeEnabled())

        if (!isAuth() || isExtrasNull()) {
            finish()
            return
        }

        setupDrivePermissions()
        activeDefaultUser()
        trackUserId(AccountUtils.currentUserId)
        fetchSelectedDrive()
        fetchFolder()
        setupSaveButton()

        fileNameEdit.selectAllButFileExtension()

        AppLockManager.scheduleLockIfNeeded(
            targetActivity = this@SaveExternalFilesActivity,
            lockActivityCls = AppLockViewActivity::class,
            isAppLockEnabled = { AppSettings.appSecurityLock }
        )
    }

    private fun TextInputEditText.selectAllButFileExtension() {
        setOnFocusChangeListener { _, hasFocus ->
            if (saveExternalFilesViewModel.firstFocus.value == true && hasFocus) {
                saveExternalFilesViewModel.firstFocus.value = false
                val fileName = (text ?: "").toString()
                val endIndex = File(name = fileName).getFileName().length
                post { setSelection(0, endIndex) }
            }
        }
    }

    private fun isAuth(): Boolean {
        if (AccountUtils.currentUserId == -1) {
            startActivity(Intent(this, LaunchActivity::class.java))
            return false
        }
        return true
    }

    private fun isExtrasNull(): Boolean {
        if (intent?.extras == null) {
            Sentry.captureException(IllegalStateException("Activity $this has null extras in $intent")) { scope ->
                scope.level = SentryLevel.WARNING
            }
            return true
        }
        return false
    }

    private fun setupDrivePermissions() {
        backgroundUploadPermissions = DrivePermissions(DrivePermissions.Type.UploadInTheBackground).apply {
            registerPermissions(
                activity = this@SaveExternalFilesActivity,
                onPermissionResult = { authorized -> if (authorized) getFiles() },
            )
            hasNeededPermissions(requestIfNotGranted = true)
        }
    }

    private fun activeDefaultUser() {
        AccountUtils.getAllUsers().observe(this) { users ->
            if (users.size > 1) activeSelectDrive()
        }
        val currentUserDrives = DriveInfosController.getDrives(AccountUtils.currentUserId)
        if (currentUserDrives.size > 1) activeSelectDrive()
        var (userId, driveId) = getSelectedFolder()
        var drive = DriveInfosController.getDrive(userId, driveId)
        if (drive == null) {
            userId = AccountUtils.currentUserId
            drive = AccountUtils.getCurrentDrive()
        }

        selectDriveViewModel.apply {
            selectedUserId.value = userId
            selectedDrive.value = drive
        }
    }

    private fun fetchSelectedDrive() = with(selectDriveViewModel) {
        selectedDrive.observe(this@SaveExternalFilesActivity) {
            it?.let { drive ->
                displaySelectedDrive(drive)
                binding.saveButton.isEnabled = false
                binding.pathTitle.isVisible = true
                setupSelectPath()
                with(getSelectedFolder()) {
                    saveExternalFilesViewModel.folderId.value = if (userId == selectedUserId.value && driveId == drive.id) {
                        folderId
                    } else {
                        null
                    }
                }
            } ?: run {
                displayDriveSelection()
            }
        }
    }

    private fun getSelectedFolder(): SaveExternalFilesData {
        return if (canUseExternalFilesPref()) {
            uiSettings.getSaveExternalFilesPref()
        } else {
            val folderId = if (navigationArgs.folderId == -1) {
                uiSettings.getSaveExternalFilesPref().folderId
            } else {
                navigationArgs.folderId
            }

            SaveExternalFilesData(navigationArgs.userId, navigationArgs.driveId, folderId)
        }
    }

    private fun canUseExternalFilesPref() = navigationArgs.userId == -1

    private fun canSaveFilesPref() = canUseExternalFilesPref() || navigationArgs.folderId == -1

    private fun displaySelectedDrive(drive: Drive) = with(binding) {
        driveIcon.imageTintList = ColorStateList.valueOf(drive.preferences.color.toColorInt())
        driveName.text = drive.name
    }

    private fun displayDriveSelection() = with(binding) {
        driveIcon.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this@SaveExternalFilesActivity, R.color.iconColor),
        )
        driveName.setText(R.string.selectDriveTitle)
    }

    private fun setupSelectPath() {
        binding.selectPath.apply {
            isVisible = true
            setOnClickListener {
                Intent(this@SaveExternalFilesActivity, SelectFolderActivity::class.java).apply {
                    putExtras(
                        SelectFolderActivityArgs(
                            userId = selectDriveViewModel.selectedUserId.value!!,
                            fromSaveExternal = true,
                            driveId = selectDriveViewModel.selectedDrive.value?.id!!,
                        ).toBundle()
                    )
                    selectFolderResultLauncher.launch(this)
                }
            }
        }
    }

    private fun fetchFolder() = with(selectDriveViewModel) {
        saveExternalFilesViewModel.folderId.observe(this@SaveExternalFilesActivity) { folderId ->

            val folder = if (selectedUserId.value == null || selectedDrive.value?.id == null || folderId == null) {
                null
            } else {
                val userDrive = UserDrive(
                    userId = selectedUserId.value!!,
                    driveId = selectedDrive.value!!.id,
                    sharedWithMe = selectedDrive.value!!.sharedWithMe,
                )
                driveIdSharedWithMe = FileController.getSharedDrive(userDrive.userId, folderId)?.driveId

                FileController.getFileByUidOrId(folderId, userDrive) ?: FileController.getFileByUidOrId(
                    fileId = folderId,
                    userDrive = UserDrive(
                        userId = selectedUserId.value!!,
                        sharedWithMe = true,
                    )
                )
            }

            folder?.let {
                binding.pathName.text = folder.name
                checkEnabledSaveButton()
            } ?: run {
                binding.pathName.setText(R.string.selectFolderTitle)
            }
        }
    }

    private fun setupSaveButton() = with(selectDriveViewModel) {
        binding.saveButton.apply {
            initProgress(this@SaveExternalFilesActivity)
            setOnClickListener {
                if (getDestinationDrive()?.isDriveFull == true) {
                    trackMyKSuiteEvent(MatomoName.TryAddingFileWithDriveFull.value)
                    showSnackbar(R.string.errorQuotaExceeded)
                    return@setOnClickListener
                }

                if (navigationArgs.isPublicShare) {
                    Intent().apply {
                        putExtra(DESTINATION_DRIVE_ID_KEY, selectDriveViewModel.selectedDrive.value?.id)
                        putExtra(DESTINATION_FOLDER_ID_KEY, saveExternalFilesViewModel.folderId.value)
                        putExtra(DESTINATION_USER_ID_KEY, selectedUserId.value)
                        setResult(RESULT_OK, this)
                    }
                    finish()
                    return@setOnClickListener
                }

                showProgressCatching()
                if (backgroundUploadPermissions.hasNeededPermissions(requestIfNotGranted = true)) {
                    val userId = selectedUserId.value!!
                    val driveId = selectedDrive.value?.id!!
                    val folderId = saveExternalFilesViewModel.folderId.value!!

                    if (canSaveFilesPref()) uiSettings.setSaveExternalFilesPref(userId, driveId, folderId)

                    lifecycleScope.launch(Dispatchers.IO) {
                        if (storeFiles(userId, driveIdSharedWithMe ?: driveId, folderId)) {
                            syncImmediately(isAutomaticTrigger = false)
                            finish()
                        } else {
                            withContext(Dispatchers.Main) {
                                hideProgressCatching(R.string.buttonSave)
                                showSnackbar(R.string.errorSave)
                            }
                        }
                    }
                }
            }
        }
    }
    
    private fun getDestinationDrive(): Drive? = with(selectDriveViewModel) {
        val sharedDriveId = driveIdSharedWithMe ?: return selectedDrive.value
        return DriveInfosController.getDrive(userId = selectedUserId.value, driveId = sharedDriveId)
    }

    override fun onResume() {
        super.onResume()
        getFiles()
    }

    private fun getFiles() {
        if (currentUri == null && !isMultiple) {
            try {
                when (intent?.action) {
                    Intent.ACTION_SEND -> handleSendSingle()
                    Intent.ACTION_SEND_MULTIPLE -> handleSendMultiple()
                }
            } catch (exception: Exception) {
                exception.printStackTrace()
                showSnackbar(R.string.anErrorHasOccurred)
                Sentry.captureException(exception) { scope -> scope.level = SentryLevel.WARNING }
                finish()
            }
        }
    }

    private fun handleSendSingle() = with(binding) {

        fun getExtraTextFileName(): String {
            val extension = if (intent.getStringExtra(Intent.EXTRA_TEXT)?.isValidUrl() == true) ".url" else ".txt"
            val name = (intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "").let {
                it.ifEmpty { Date().format(FORMAT_NEW_FILE) }
            } + extension
            return name.toSafeFileName() ?: (Date().format(FORMAT_NEW_FILE) + extension)
        }

        suspend fun getExtraStreamFileName(): String? {
            return (intent.parcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri)?.let { uri ->
                currentUri = uri
                uri.fileName()
            }
        }

        fileNameEdit.addTextChangedListener {
            fileNameEdit.showOrHideEmptyError()
            checkEnabledSaveButton()
        }

        fileNameEdit.filters = arrayOf(
            object : InputFilter {
                override fun filter(
                    source: CharSequence?,
                    start: Int,
                    end: Int,
                    dest: Spanned?,
                    dstart: Int,
                    dend: Int
                ): CharSequence? = source?.replace(Regex("/"), "")
            },
            *fileNameEdit.filters
        )
        lifecycleScope.launch {
            val fileName = when {
                intent.hasExtra(Intent.EXTRA_STREAM) -> getExtraStreamFileName() ?: return@launch
                intent.hasExtra(Intent.EXTRA_TEXT) -> getExtraTextFileName()
                else -> return@launch
            }
            withContext(Dispatchers.Main) {
                fileNameEdit.setText(fileName)
                fileNameEditLayout.isVisible = true
            }
        }

    }

    private fun handleSendMultiple() = with(binding) {
        lifecycleScope.launch {
            val uris = intent.extras?.parcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
                ?.filterIsInstance<Uri>()
                ?.map { it to it.fileName() }
                ?: emptyList()

            saveExternalUriAdapter = SaveExternalUriAdapter(uris.toMutableList())

            fileNames.adapter = saveExternalUriAdapter
            fileNames.isVisible = true
            isMultiple = true
            checkEnabledSaveButton()
        }
    }

    private fun checkEnabledSaveButton() {
        binding.saveButton.isEnabled = isValidFields()
    }

    private fun isValidFields(): Boolean {
        return (isMultiple || !binding.fileNameEdit.showOrHideEmptyError() || navigationArgs.isPublicShare) &&
                selectDriveViewModel.selectedUserId.value != null &&
                selectDriveViewModel.selectedDrive.value != null &&
                saveExternalFilesViewModel.folderId.value != null &&
                saveExternalFilesViewModel.folderId.value != OTHER_ROOT_ID
    }

    private fun activeSelectDrive() = with(binding) {
        switchDrive.isVisible = true
        selectDrive.setOnClickListener { SelectDriveDialog().show(supportFragmentManager, "SyncSettingsSelectDriveDialog") }
    }

    private data class StagedUpload(
        val outputFile: IOFile,
        val uploadFile: UploadFile,
    )

    private fun storeFiles(userId: Int, driveId: Int, folderId: Int): Boolean = with(binding) {
        return try {
            when {
                isMultiple -> {
                    val adapter = fileNames.adapter as SaveExternalUriAdapter
                    val stagedFiles = stageFiles(adapter.uris, userId, driveId, folderId)
                    storeStagedFiles(stagedFiles)
                    true
                }
                intent.hasExtra(Intent.EXTRA_STREAM) -> {
                    store(currentUri!!, fileNameEdit.text.toString().trim(), userId, driveId, folderId)
                }
                intent.hasExtra(Intent.EXTRA_TEXT) -> {
                    storeText(userId, driveId, folderId)
                }
                else -> false

            }
        } catch (exception: Exception) {
            exception.printStackTrace()
            showSnackbar(R.string.anErrorHasOccurred)
            Sentry.captureException(exception) { scope ->
                scope.setExtra("lifecycleState", lifecycle.currentState.name)
                scope.setExtra("sharedFolderExists", sharedFolder.exists().toString())
                scope.level = SentryLevel.WARNING
            }
            false
        }
    }

    private fun storeText(userId: Int, driveId: Int, folderId: Int): Boolean {
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
            val fileName = binding.fileNameEdit.text.toString().trim()
            val lastModified = Date()
            val outputFile = getOutputFile()

            outputFile.deleteOnFailure {
                outputFile.setLastModified(lastModified.time)

                if (fileName.isUrlFile()) { // Create url file
                    // See URL format http://www.lyberty.com/encyc/articles/tech/dot_url_format_-_an_unofficial_guide.html
                    outputFile.outputStream().use { output ->
                        output.write("[InternetShortcut]".toByteArray())
                        output.write("URL=$text".toByteArray())
                    }
                } else { // Create text file
                    outputFile.writeText(text)
                }

                UploadFile(
                    uri = outputFile.toUri().toString(),
                    userId = userId,
                    driveId = driveId,
                    remoteFolder = folderId,
                    type = UploadFile.Type.SHARED_FILE.name,
                    fileSize = outputFile.length(),
                    fileName = fileName,
                    fileCreatedAt = lastModified,
                    fileModifiedAt = lastModified
                ).store()
            }

            return true
        }
        return false
    }

    private fun getOutputFile(): IOFile = sharedFolder.createUniqueTempFile()

    private inline fun IOFile.deleteOnFailure(block: () -> Unit) {
        try {
            block()
        } catch (exception: Exception) {
            delete()
            throw exception
        }
    }

    private fun stageFiles(uris: List<Pair<Uri, String>>, userId: Int, driveId: Int, folderId: Int): List<StagedUpload> {
        val stagedFiles = mutableListOf<StagedUpload>()
        try {
            uris.forEach { (uri, name) ->
                stagedFiles += stage(uri, name, userId, driveId, folderId)
            }
        } catch (exception: Exception) {
            stagedFiles.forEach { it.outputFile.delete() }
            throw exception
        }
        return stagedFiles
    }

    private fun storeStagedFiles(stagedFiles: List<StagedUpload>) {
        if (stagedFiles.isEmpty()) return

        var committed = false
        try {
            UploadFile.getRealmInstance().use { realm ->
                realm.executeTransaction { mutableRealm ->
                    stagedFiles.forEach { mutableRealm.insertOrUpdate(it.uploadFile) }
                }
                committed = true
            }
        } catch (exception: Exception) {
            if (!committed) stagedFiles.forEach { it.outputFile.delete() }
            throw exception
        }
    }

    private fun stage(uri: Uri, fileName: String?, userId: Int, driveId: Int, folderId: Int): StagedUpload {
        val cursor = contentResolver.query(uri, null, null, null, null)
            ?: throw IOException("Unable to query shared file")
        return cursor.use { metadata ->
            if (!metadata.moveToFirst()) throw IOException("Shared file metadata is unavailable")

            val fallbackDate = getLastModifiedDateFromIntent()
            val (fileCreatedAt, fileModifiedAt) = metadata.getFileDatesWithFallback(fallbackDate)
            val displayName = fileName ?: throw IOException("Shared file name is unavailable")
            val outputFile = getOutputFile()

            try {
                outputFile.setLastModified(fileModifiedAt.time)
                val input = contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open shared file")
                input.use { inputStream ->
                    outputFile.outputStream().use { output -> inputStream.copyTo(output) }
                }

                StagedUpload(
                    outputFile = outputFile,
                    uploadFile = UploadFile(
                        uri = outputFile.toUri().toString(),
                        userId = userId,
                        driveId = driveId,
                        remoteFolder = folderId,
                        type = UploadFile.Type.SHARED_FILE.name,
                        fileSize = outputFile.length(),
                        fileName = displayName,
                        fileCreatedAt = fileCreatedAt,
                        fileModifiedAt = fileModifiedAt
                    ),
                )
            } catch (exception: Exception) {
                outputFile.delete()
                throw exception
            }
        }
    }

    private fun store(uri: Uri, fileName: String?, userId: Int, driveId: Int, folderId: Int): Boolean {
        return try {
            storeStagedFiles(listOf(stage(uri, fileName, userId, driveId, folderId)))
            true
        } catch (exception: Exception) {
            exception.printStackTrace()
            false
        }
    }

    private fun getLastModifiedDateFromIntent(): Date? {
        return intent.getLongExtra(FileColumns.DATE_MODIFIED, -1L).takeUnless { it == -1L }?.let(::Date)
    }

    private suspend fun Uri.fileName(): String {
        return fileNameFor(uri = this)?.toSafeFileName() ?: Date().format(FORMAT_NEW_FILE)
    }

    class SaveExternalFilesViewModel : ViewModel() {
        val folderId = MutableLiveData<Int?>()
        val firstFocus = MutableLiveData(true)
    }

    companion object {
        const val SHARED_FILE_FOLDER = "shared_files"
        const val DESTINATION_DRIVE_ID_KEY = "destination_drive_id"
        const val DESTINATION_FOLDER_ID_KEY = "destination_folder_id"
        const val DESTINATION_USER_ID_KEY = "destination_user_id"
    }
}
