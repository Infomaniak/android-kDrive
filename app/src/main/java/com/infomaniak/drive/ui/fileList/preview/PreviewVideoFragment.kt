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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.drive.ui.fileList.preview

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.media3.common.util.UnstableApi
import coil3.imageLoader
import coil3.load
import coil3.request.error
import coil3.request.fallback
import coil3.request.placeholder
import com.infomaniak.core.fragmentnavigation.safeBinding
import com.infomaniak.drive.MainApplication
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRoutes
import com.infomaniak.drive.data.models.coil.ImageLoaderType
import com.infomaniak.drive.databinding.FragmentPreviewVideoBinding
import com.infomaniak.drive.ui.BasePreviewSliderFragment.Companion.openWithClicked
import com.infomaniak.drive.ui.fileList.preview.playback.VideoActivity
import com.infomaniak.drive.ui.fileList.preview.playback.VideoActivityArgs

@UnstableApi
class PreviewVideoFragment : PreviewFragment() {

    private var binding: FragmentPreviewVideoBinding by safeBinding()
    private var thumbnailLoadFailed = false

    private val videoLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == VideoActivity.RESULT_OPEN_WITH) openWithClicked()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentPreviewVideoBinding.inflate(inflater, container, false).also { binding = it }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (noCurrentFile()) return

        loadThumbnail()
        binding.thumbnail.setOnClickListener { openVideo() }
        binding.playButton.setOnClickListener { openVideo() }
    }

    override fun reloadPreviewIfNeeded() {
        if (thumbnailLoadFailed) loadThumbnail()
    }

    private fun loadThumbnail() {
        thumbnailLoadFailed = false
        val imageLoader = if (navigationArgs?.isPublicShared == true) {
            (requireContext().applicationContext as MainApplication).newImageLoader(ImageLoaderType.PublicShared)
        } else {
            requireContext().imageLoader
        }
        val fileIcon = file.getFileType().icon
        binding.thumbnail.load(ApiRoutes.getThumbnailUrl(file), imageLoader) {
            error(fileIcon)
            fallback(fileIcon)
            placeholder(R.drawable.placeholder)
            listener(onError = { _, _ -> thumbnailLoadFailed = true })
        }
    }

    private fun openVideo() {
        videoLauncher.launch(Intent(requireActivity(), VideoActivity::class.java).apply {
            putExtras(
                VideoActivityArgs(
                    fileId = file.id,
                    userDrive = previewSliderViewModel.userDrive.copy(driveId = file.driveId),
                    publicShareUuid = file.publicShareUuid.takeIf(String::isNotBlank),
                    publicShareAuthToken = file.publicShareAuthToken,
                    canOpenWith = previewSliderViewModel.publicShareCanDownload,
                ).toBundle()
            )
        })
    }
}
