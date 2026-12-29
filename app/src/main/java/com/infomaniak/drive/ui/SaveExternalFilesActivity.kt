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
import com.infomaniak.drive.data.models.DriveIdentity
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.SaveBlocker
import com.infomaniak.drive.data.models.SaveExternalDriveInfo
import com.infomaniak.drive.data.models.SaveExternalEffect
import com.infomaniak.drive.data.models.SaveExternalEnvironment
import com.infomaniak.drive.data.models.SaveExternalEvent
import com.infomaniak.drive.data.models.SaveExternalPrefV2
import com.infomaniak.drive.data.models.SaveExternalSource
import com.infomaniak.drive.data.models.SaveExternalState
import com.infomaniak.drive.data.models.UiSettings
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.data.models.drive.Drive
import com.infomaniak.drive.data.models.isValidFor
import com.infomaniak.drive.data.models.saveBlocker
import com.infomaniak.drive.data.models.uploadTarget
import com.infomaniak.drive.databinding.ActivitySaveExternalFileBinding
import com.infomaniak.drive.ui.fileList.SelectFolderActivity
import com.infomaniak.drive.ui.fileList.SelectFolderActivityArgs
import com.infomaniak.drive.ui.menu.settings.SelectDriveDialog
import com.infomaniak.drive.ui.menu.settings.SelectDriveViewModel
import com.infomaniak.drive.utils.AccountUtils
import com.infomaniak.drive.utils.DrivePermissions
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.SyncUtils.syncImmediately
import com.infomaniak.drive.utils.isUrlFile
import com.infomaniak.drive.utils.isValidUrl
import com.infomaniak.drive.utils.showOrHideEmptyError
import dagger.hilt.android.AndroidEntryPoint
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@AndroidEntryPoint
class SaveExternalFilesActivity : BaseActivity() {

    private val binding by lazy { ActivitySaveExternalFileBinding.inflate(layoutInflater) }

    private val selectDriveViewModel: SelectDriveViewModel by viewModels()
    private val saveExternalFilesViewModel: SaveExternalFilesViewModel by viewModels()
    private val navigationArgs: SaveExternalFilesActivityArgs by navArgs()

    private lateinit var saveExternalUriAdapter: SaveExternalUriAdapter

    private val sharedFolder: IOFile by lazy {
        IOFile(cacheDir, SHARED_FILE_FOLDER).apply { if (!exists()) mkdirs() }
    }

    private val uiSettings by lazy { UiSettings(context = this) }

    private lateinit var backgroundUploadPermissions: DrivePermissions
    private var currentUri: Uri? = null
    private var isMultiple = false
    private var isApplyingInitialization = false

    private val selectFolderResultLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) {
            dispatch(SaveExternalEvent.PickerCanceled)
            return@registerForActivityResult
        }

        val args = result.data?.extras?.let { bundle ->
            runCatching { SelectFolderActivityArgs.fromBundle(bundle) }.getOrNull()
        }
        if (args == null) {
            dispatch(SaveExternalEvent.PickerMalformed)
        } else {
            dispatch(
                SaveExternalEvent.PickerOk(
                    destinationUserDrive = args.destinationUserDrive?.toDriveIdentity(),
                    folderId = args.folderId,
                    folderName = args.folderName,
                )
            )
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
        trackUserId(AccountUtils.currentUserId)
        setupDriveSelection()
        fetchSelectedDrive()
        fetchDestination()
        setupSelectPath()
        setupSaveButton()
        initializeDestination()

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

    private fun setupDriveSelection() {
        AccountUtils.getAllUsers().observe(this) { users ->
            if (users.size > 1) activeSelectDrive()
        }
        lifecycleScope.launch {
            val hasMultipleDrives = withContext(Dispatchers.IO) {
                DriveInfosController.getDrives(AccountUtils.currentUserId).size > 1
            }
            if (hasMultipleDrives) activeSelectDrive()
        }
    }

    private fun initializeDestination(forceInit: Boolean = false) {
        if (!forceInit && saveExternalFilesViewModel.isInitialized) return

        saveExternalFilesViewModel.startInitialization()
        binding.saveButton.isEnabled = false
        binding.selectPath.isEnabled = false
        binding.selectDrive.isEnabled = false
        lifecycleScope.launch {
            val initialization = withContext(Dispatchers.IO) {
                val source = createSaveExternalSource()
                val environment = createSaveExternalEnvironment()
                val state = saveExternalFilesViewModel.prepareInitialization(
                    source = source,
                    environment = environment,
                    isPublicShare = navigationArgs.isPublicShare,
                    forceInit = forceInit,
                )
                val pickerDrive = state.pickerDrive?.let {
                    DriveInfosController.getDrive(it.userId, it.driveId, sharedWithMe = false)
                }
                DestinationInitialization(state, source, environment, pickerDrive)
            }

            isApplyingInitialization = true
            try {
                selectDriveViewModel.selectedUserId.value = initialization.state.pickerDrive?.userId
                selectDriveViewModel.selectedDrive.value = initialization.pickerDrive
            } finally {
                isApplyingInitialization = false
            }
            val result = saveExternalFilesViewModel.applyInitialization(
                state = initialization.state,
                source = initialization.source,
                environment = initialization.environment,
                isPublicShare = navigationArgs.isPublicShare,
            )
            val selectedDrive = listOfNotNull(
                result.selectedDrive,
                selectDriveViewModel.selectedDrive.value,
                initialization.pickerDrive,
            ).firstOrNull { it.toDriveIdentity() == result.state.pickerDrive }
            isApplyingInitialization = true
            try {
                selectDriveViewModel.selectedUserId.value = result.state.pickerDrive?.userId
                selectDriveViewModel.selectedDrive.value = selectedDrive
            } finally {
                isApplyingInitialization = false
            }
            result.effects.forEach(::handleEffect)
            binding.selectDrive.isEnabled = true
        }
    }

    private fun createSaveExternalSource() = SaveExternalSource(
        userId = navigationArgs.userId,
        driveId = navigationArgs.driveId,
        folderId = navigationArgs.folderId,
        currentUserId = AccountUtils.currentUserId,
        currentDrive = AccountUtils.getCurrentDrive()?.toSaveExternalDriveInfo(),
        preference = uiSettings.readSaveExternalPref(),
    )

    private fun createSaveExternalEnvironment(): SaveExternalEnvironment {
        val connectedUserIds = AccountUtils.getAllUsersSync().mapTo(mutableSetOf()) { it.id }
        return SaveExternalEnvironment(
            isUserConnected = { userId -> userId in connectedUserIds },
            getDrive = { userId, driveId, sharedWithMe ->
                DriveInfosController.getDrive(userId, driveId, sharedWithMe)?.toSaveExternalDriveInfo()
            },
            getFirstMemberDrive = { userId ->
                DriveInfosController.getDrive(userId = userId, sharedWithMe = false)?.toSaveExternalDriveInfo()
            },
            getFolderName = { drive, folderId ->
                FileController.getFileByUid(
                    fileId = folderId,
                    userDrive = UserDrive(drive.userId, drive.driveId, drive.sharedWithMe),
                )?.name
            },
        )
    }

    private fun Drive.toDriveIdentity() = DriveIdentity(
        userId = userId,
        driveId = id,
        sharedWithMe = sharedWithMe,
    )

    private fun Drive.toSaveExternalDriveInfo() = SaveExternalDriveInfo(
        identity = toDriveIdentity(),
        name = name,
    )

    private fun UserDrive.toDriveIdentity() = DriveIdentity(
        userId = userId,
        driveId = driveId,
        sharedWithMe = sharedWithMe,
    )

    private fun fetchSelectedDrive() = with(selectDriveViewModel) {
        selectedDrive.observe(this@SaveExternalFilesActivity) { drive ->
            drive?.let(::displaySelectedDrive) ?: displayDriveSelection()
            if (drive != null && !isApplyingInitialization) {
                dispatch(SaveExternalEvent.DriveSelected(drive.toDriveIdentity()), drive)
            }
            checkEnabledSaveButton()
        }
    }

    private fun fetchDestination() {
        saveExternalFilesViewModel.state.observe(this) { state ->
            if (!saveExternalFilesViewModel.isInitialized) return@observe
            displayDestination(state)
            checkEnabledSaveButton()
        }
    }

    private fun displayDestination(state: SaveExternalState) = with(binding) {
        val pickerDrive = state.pickerDrive
        val destination = state.destination?.takeIf {
            it.isValidFor(pickerDrive, navigationArgs.isPublicShare)
        }
        selectPath.isEnabled = pickerDrive != null

        if (destination == null) {
            pathName.setText(R.string.selectFolderTitle)
        } else if (destination.drive.driveId == pickerDrive?.driveId) {
            pathName.text = destination.folderName
        } else {
            val destinationDriveName = DriveInfosController.getDrive(
                userId = destination.drive.userId,
                driveId = destination.drive.driveId,
            )?.name ?: getString(R.string.sharedWithMeTitle)
            pathName.text = getString(
                R.string.saveExternalDestinationPathTemplate,
                destinationDriveName,
                destination.folderName,
            )
        }
    }

    private fun dispatch(event: SaveExternalEvent, drive: Drive? = null) {
        handleEffect(saveExternalFilesViewModel.dispatch(event, drive))
    }

    private fun handleEffect(effect: SaveExternalEffect?) {
        when (effect) {
            SaveExternalEffect.PublicShareOtherDriveRejected -> {
                showSnackbar(R.string.errorPublicShareImportOtherDrive)
            }
            null -> Unit
        }
    }

    private fun canSaveFilesPref() = navigationArgs.userId == -1 || navigationArgs.folderId == -1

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

    private fun setupSelectPath() = with(binding) {
        pathTitle.isVisible = true
        selectPath.apply {
            isVisible = true
            setOnClickListener {
                val pickerDrive = saveExternalFilesViewModel.currentState.pickerDrive
                if (!saveExternalFilesViewModel.isInitialized || pickerDrive == null) {
                    return@setOnClickListener
                }
                Intent(this@SaveExternalFilesActivity, SelectFolderActivity::class.java).apply {
                    putExtras(
                        SelectFolderActivityArgs(
                            userId = pickerDrive.userId,
                            driveId = pickerDrive.driveId,
                            fromSaveExternal = true,
                        ).toBundle()
                    )
                    selectFolderResultLauncher.launch(this)
                }
            }
        }
    }

    private fun setupSaveButton() = with(binding) {
        saveButton.apply {
            initProgress(this@SaveExternalFilesActivity)
            setOnClickListener {
                if (!saveExternalFilesViewModel.isInitialized) return@setOnClickListener
                val state = saveExternalFilesViewModel.currentState
                val pickerDrive = state.pickerDrive ?: return@setOnClickListener
                val target = uploadTarget(state, navigationArgs.isPublicShare) ?: return@setOnClickListener

                showProgressCatching()
                lifecycleScope.launch {
                    val isUserConnected = withContext(Dispatchers.IO) {
                        AccountUtils.getAllUsersSync().any { it.id == target.userId }
                    }
                    if (!isUserConnected) {
                        hideProgressCatching(R.string.buttonSave)
                        initializeDestination(forceInit = true)
                        showSnackbar(R.string.errorSave)
                        return@launch
                    }

                    val destDrive = withContext(Dispatchers.IO) {
                        DriveInfosController.getDrive(target.userId, target.driveId)
                    }
                    when (val blocker = saveBlocker(destDrive)) {
                        is SaveBlocker.Maintenance -> {
                            showSnackbar(resources.getQuantityString(R.plurals.driveMaintenanceTitle, 1, blocker.name))
                            hideProgressCatching(R.string.buttonSave)
                            return@launch
                        }
                        SaveBlocker.QuotaExceeded -> {
                            trackMyKSuiteEvent(MatomoName.TryAddingFileWithDriveFull.value)
                            showSnackbar(R.string.errorQuotaExceeded)
                            hideProgressCatching(R.string.buttonSave)
                            return@launch
                        }
                        null -> Unit
                    }

                    if (navigationArgs.isPublicShare) {
                        Intent().apply {
                            putExtra(DESTINATION_DRIVE_ID_KEY, target.driveId)
                            putExtra(DESTINATION_FOLDER_ID_KEY, target.folderId)
                            putExtra(DESTINATION_USER_ID_KEY, target.userId)
                            setResult(RESULT_OK, this)
                        }
                        finish()
                        return@launch
                    }

                    if (backgroundUploadPermissions.hasNeededPermissions(requestIfNotGranted = true)) {
                        val isStored = withContext(Dispatchers.IO) {
                            val stored = storeFiles(target.userId, target.driveId, target.folderId)
                            if (stored && !navigationArgs.isPublicShare && canSaveFilesPref()) {
                                uiSettings.writeSaveExternalPref(
                                    SaveExternalPrefV2(
                                        userId = pickerDrive.userId,
                                        pickerDriveId = pickerDrive.driveId,
                                        destination = state.destination,
                                    )
                                )
                            }
                            stored
                        }
                        if (isStored) {
                            withContext(Dispatchers.IO) {
                                syncImmediately(isAutomaticTrigger = false)
                            }
                            finish()
                        } else {
                            hideProgressCatching(R.string.buttonSave)
                            showSnackbar(R.string.errorSave)
                        }
                    }
                }
            }
        }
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
            return name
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
        val state = saveExternalFilesViewModel.currentState
        return (isMultiple || !binding.fileNameEdit.showOrHideEmptyError() || navigationArgs.isPublicShare) &&
                saveExternalFilesViewModel.isInitialized &&
                state.destination?.isValidFor(state.pickerDrive, navigationArgs.isPublicShare) == true
    }

    private fun activeSelectDrive() = with(binding) {
        switchDrive.isVisible = true
        selectDrive.setOnClickListener {
            if (!selectDrive.isEnabled) return@setOnClickListener
            SelectDriveDialog().show(supportFragmentManager, "SyncSettingsSelectDriveDialog")
        }
    }

    private fun storeFiles(userId: Int, driveId: Int, folderId: Int): Boolean = with(binding) {
        return try {
            when {
                isMultiple -> {
                    val adapter = fileNames.adapter as SaveExternalUriAdapter
                    adapter.uris.forEach { (uri, name) ->
                        if (!store(uri, name, userId, driveId, folderId)) return false
                    }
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
            val outputFile = getOutputFile(fileName)

            if (outputFile.createNewFile()) {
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

                return true
            }
        }
        return false
    }

    private fun getOutputFile(fileName: String) = IOFile(sharedFolder, fileName).also { if (it.exists()) it.delete() }

    private fun store(uri: Uri, fileName: String?, userId: Int, driveId: Int, folderId: Int): Boolean {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val fallbackDate = getLastModifiedDateFromIntent()
                val (fileCreatedAt, fileModifiedAt) = cursor.getFileDatesWithFallback(fallbackDate)

                try {
                    if (fileName == null) return false

                    val outputFile = getOutputFile(fileName)

                    if (outputFile.createNewFile()) {
                        outputFile.setLastModified(fileModifiedAt.time)
                        contentResolver.openInputStream(uri)?.use { input ->
                            outputFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }

                        UploadFile(
                            uri = outputFile.toUri().toString(),
                            userId = userId,
                            driveId = driveId,
                            remoteFolder = folderId,
                            type = UploadFile.Type.SHARED_FILE.name,
                            fileSize = outputFile.length(),
                            fileName = fileName,
                            fileCreatedAt = fileCreatedAt,
                            fileModifiedAt = fileModifiedAt
                        ).store()
                        return true
                    }
                } catch (exception: Exception) {
                    exception.printStackTrace()
                    return false
                }
            }
        }
        return false
    }

    private fun getLastModifiedDateFromIntent(): Date? {
        return intent.getLongExtra(FileColumns.DATE_MODIFIED, -1L).takeUnless { it == -1L }?.let(::Date)
    }

    private suspend fun Uri.fileName(): String {
        return fileNameFor(uri = this) ?: toString()
    }

    private data class DestinationInitialization(
        val state: SaveExternalState,
        val source: SaveExternalSource,
        val environment: SaveExternalEnvironment,
        val pickerDrive: Drive?,
    )

    companion object {
        const val SHARED_FILE_FOLDER = "shared_files"
        const val DESTINATION_DRIVE_ID_KEY = "destination_drive_id"
        const val DESTINATION_FOLDER_ID_KEY = "destination_folder_id"
        const val DESTINATION_USER_ID_KEY = "destination_user_id"
    }
}
