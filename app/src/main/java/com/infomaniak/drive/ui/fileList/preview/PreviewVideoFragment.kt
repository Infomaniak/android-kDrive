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
import androidx.media3.common.util.UnstableApi
import coil3.imageLoader
import com.infomaniak.core.legacy.utils.safeBinding
import com.infomaniak.drive.MainApplication
import com.infomaniak.drive.data.api.ApiRoutes
import com.infomaniak.drive.data.models.coil.ImageLoaderType
import com.infomaniak.drive.databinding.FragmentPreviewVideoBinding
import com.infomaniak.drive.ui.fileList.preview.playback.VideoActivity
import com.infomaniak.drive.ui.fileList.preview.playback.VideoActivityArgs
import com.infomaniak.drive.utils.loadAny

@UnstableApi
class PreviewVideoFragment : PreviewFragment() {

    private var binding: FragmentPreviewVideoBinding by safeBinding()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentPreviewVideoBinding.inflate(inflater, container, false).also { binding = it }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (noCurrentFile()) return

        val imageLoader = if (navigationArgs?.isPublicShared == true) {
            (requireContext().applicationContext as MainApplication).newImageLoader(ImageLoaderType.PublicShared)
        } else {
            requireContext().imageLoader
        }
        binding.thumbnail.loadAny(ApiRoutes.getThumbnailUrl(file), file.getFileType().icon, imageLoader)
        binding.thumbnail.setOnClickListener { openVideo() }
        binding.playButton.setOnClickListener { openVideo() }
    }

    private fun openVideo() {
        startActivity(Intent(requireActivity(), VideoActivity::class.java).apply {
            putExtras(
                VideoActivityArgs(
                    fileId = file.id,
                    driveId = file.driveId,
                    publicShareUuid = file.publicShareUuid.takeIf(String::isNotBlank),
                    publicShareAuthToken = file.publicShareAuthToken,
                ).toBundle()
            )
        })
    }
}
