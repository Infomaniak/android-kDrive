/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2024-2026 Infomaniak Network SA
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
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.res.getStringOrThrow
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.findFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.shape.CornerFamily
import com.infomaniak.core.ui.view.extension.getAttributes
import com.infomaniak.drive.R
import com.infomaniak.drive.data.models.PendingUploadCounts
import com.infomaniak.drive.data.models.UploadFile
import com.infomaniak.drive.databinding.CardviewFileListBinding
import com.infomaniak.drive.utils.Utils.OTHER_ROOT_ID
import com.infomaniak.drive.utils.navigateToUploadView
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PendingFilesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : FrameLayout(context, attrs, defStyle) {

    private val binding by lazy { CardviewFileListBinding.inflate(LayoutInflater.from(context), this, true) }

    private var folderObserverJob: Job? = null
    private var uploadTitle: CharSequence? = null
    private val _folderId = MutableStateFlow<Int?>(null)
    private val folderId: Flow<Int> = _folderId.filterNotNull()

    init {
        with(binding) {
            attrs?.getAttributes(context, R.styleable.PendingFilesView) {
                itemViewFile.fileName.text = getStringOrThrow(R.styleable.PendingFilesView_title)
            }
            uploadTitle = itemViewFile.fileName.text

            val radius = context.resources.getDimension(R.dimen.cardViewRadius)
            root.shapeAppearanceModel = root.shapeAppearanceModel.toBuilder()
                .setAllCorners(CornerFamily.ROUNDED, radius)
                .build()

            binding.itemViewFile.apply {
                filePreview.isGone = true
                filePreview.scaleType = ImageView.ScaleType.CENTER_INSIDE
                filePreview.setImageResource(R.drawable.ic_upload)
                fileProgression.isVisible = true
                progressLayout.isGone = true
                fileFavorite.isGone = true
                endIconLayout.isGone = true
            }

            setOnClickListener { findFragment<Fragment>().navigateToUploadView(OTHER_ROOT_ID) }

            if (isInEditMode) {
                itemViewFile.apply {
                    fileSize.text = context.resources.getQuantityString(R.plurals.uploadInProgressNumberFile, 5, 5)
                    fileSeparator.isGone = true
                    fileDate.text = ""
                    fileFavorite.isGone = true
                    progressLayout.isGone = true
                    endIconLayout.isGone = true
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observeFolderId()
    }

    override fun onDetachedFromWindow() {
        folderObserverJob?.cancel()
        folderObserverJob = null
        super.onDetachedFromWindow()
    }

    fun setFolderId(folderId: Int) {
        _folderId.tryEmit(folderId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeFolderId() {
        val lifecycleOwner = findViewTreeLifecycleOwner() ?: return
        folderObserverJob?.cancel()
        folderObserverJob = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                folderId.map(::transformOtherRootToNull)
                    .flatMapLatest(UploadFile::getCurrentUserPendingUploadCountsFlow)
                    .distinctUntilChanged()
                    .collect(::updateUploadFileInProgress)
            }
        }
    }

    private fun transformOtherRootToNull(folderId: Int): Int? = folderId.takeUnless { it == OTHER_ROOT_ID }

    private fun updateUploadFileInProgress(counts: PendingUploadCounts) {
        isVisible = counts.remaining > 0 || counts.failed > 0
        with(binding.itemViewFile) {
            fileName.text = if (counts.remaining == 0 && counts.failed > 0) {
                context.getString(R.string.uploadErrorTitle)
            } else {
                uploadTitle
            }
            fileProgression.isVisible = counts.remaining > 0
            filePreview.isVisible = counts.remaining == 0 && counts.failed > 0
            val remainingText = context.resources.getQuantityString(
                R.plurals.uploadInProgressNumberFile, counts.remaining, counts.remaining
            )
            val failedText = context.resources.getQuantityString(
                R.plurals.snackBarUploadError, counts.failed, counts.failed
            )
            fileSize.text = if (counts.remaining > 0) remainingText else failedText
            fileSeparator.isVisible = counts.remaining > 0 && counts.failed > 0
            fileDate.text = if (counts.remaining > 0 && counts.failed > 0) failedText else ""
        }
    }
}
