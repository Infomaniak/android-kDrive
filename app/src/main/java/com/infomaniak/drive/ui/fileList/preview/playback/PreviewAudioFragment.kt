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
package com.infomaniak.drive.ui.fileList.preview.playback

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.infomaniak.core.ui.view.utils.SnackbarUtils
import com.infomaniak.drive.R
import com.infomaniak.drive.databinding.FragmentPreviewAudioBinding
import com.infomaniak.drive.extensions.enableEdgeToEdge
import com.infomaniak.drive.ui.BasePreviewSliderFragment
import com.infomaniak.drive.ui.BasePreviewSliderFragment.Companion.openWithClicked
import com.infomaniak.drive.ui.BasePreviewSliderFragment.Companion.toggleFullscreen
import com.infomaniak.drive.ui.fileList.preview.PreviewFragment
import com.infomaniak.drive.ui.fileList.preview.playback.PlaybackUtils.CONTROLLER_SHOW_TIMEOUT_MS
import com.infomaniak.drive.ui.fileList.preview.playback.PlaybackUtils.getExoPlayer
import com.infomaniak.drive.ui.fileList.preview.playback.PlaybackUtils.getMediaController
import com.infomaniak.drive.ui.fileList.preview.playback.PlaybackUtils.getMediaItem
import com.infomaniak.drive.ui.fileList.preview.playback.PlaybackUtils.setMediaSession
import com.infomaniak.drive.ui.fileList.preview.playback.PlayerListener.Companion.trackMediaPlayerEvent
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.shouldExcludeFromRecents

@UnstableApi
open class PreviewAudioFragment : PreviewFragment() {

    private val isPublicShared by lazy { navigationArgs?.isPublicShared == true }

    private var _binding: FragmentPreviewAudioBinding? = null
    private val binding get() = _binding!! // This property is only valid between onCreateView and onDestroyView

    private val flagKeepScreenOn by lazy { WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON }

    private val offlineFile: IOFile? by lazy {
        if (file.isOffline) {
            file.getOfflineFile(requireContext(), pageUserDrive.userId)
        } else {
            null
        }
    }

    private val offlineIsComplete by lazy { isOfflineFileComplete(offlineFile) }

    private val playerListener = PlayerListener(
        activity,
        isPlayingChanged = ::isPlayingChanged,
        onError = ::onPlayerError,
    )

    private fun isPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            (parentFragment as? BasePreviewSliderFragment)?.let { previewParent ->
                if (previewParent.isFullscreenOverlayShown()) {
                    toggleFullscreen()
                }
            }
            activity?.window?.addFlags(flagKeepScreenOn)
        } else {
            activity?.window?.clearFlags(flagKeepScreenOn)
        }
    }

    private fun onPlayerError(playbackExceptionMessage: String?) {
        _binding?.errorLayout?.apply {
            when (playbackExceptionMessage) {
                SOURCE_ERROR -> previewDescription.setText(R.string.previewVideoSourceError)
                else -> previewDescription.setText(R.string.previewLoadError)
            }
            bigOpenWithButton.isVisible = true
            root.isVisible = true
            previewDescription.isVisible = true
        }
        _binding?.playerView?.isGone = true
    }

    private val exoPlayer: ExoPlayer by lazy { requireContext().getExoPlayer(isPublicShared) }
    private val mainExecutor by lazy { ContextCompat.getMainExecutor(requireContext()) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentPreviewAudioBinding.inflate(inflater, container, false).also { _binding = it }.root
    }

    override fun onPreviewFileReady() = with(binding) {
        if (noCurrentFile()) return

        container.layoutTransition?.setAnimateParentHierarchy(false)

        errorLayout.apply {
            bigOpenWithButton.apply {
                isGone = true
                setOnClickListener { openWithClicked() }
            }
            fileIcon.setImageResource(file.getFileType().icon)
            fileName.text = file.name
            root.setOnClickListener { toggleFullscreen() }
        }

        playerView.enableEdgeToEdge(withPadding = true, withTop = false, withLeft = false, withRight = false)

        playerView.setOnClickListener {
            if ((it as PlayerView).isControllerFullyVisible) {
                context?.trackMediaPlayerEvent("toggleFullScreen")
                playerView.enableEdgeToEdge(withPadding = true, withTop = false, withLeft = false, withRight = false)
                toggleFullscreen()
            }
        }
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) startPlayback()
    }

    override fun onResume() {
        super.onResume()
        if (!noCurrentFile()) startPlayback()
    }

    private fun startPlayback() {
        PlaybackUtils.activePlayer = exoPlayer
        requireContext().setMediaSession(isPublicShared) {
            SnackbarUtils.showSnackbar(
                view = requireView(),
                title = R.string.anErrorHasOccurred,
            )
        }
        requireActivity().shouldExcludeFromRecents(exclude = false)
        requireContext().getMediaController(mainExecutor) {
            if (exoPlayer.currentMediaItem == null) setMediaToExoPlayer()
        }
    }

    private fun setMediaToExoPlayer() {
        exoPlayer.removeListener(playerListener)
        exoPlayer.addListener(playerListener)

        exoPlayer.setMediaItem(
            getMediaItem(file, offlineFile, offlineIsComplete),
            (parentFragment as BasePreviewSliderFragment).mediaPositionsMap[file.id to file.driveId] ?: 0L,
        )
        exoPlayer.prepare()

        binding.playerView.player = exoPlayer
        binding.playerView.controllerShowTimeoutMs = CONTROLLER_SHOW_TIMEOUT_MS
        binding.playerView.controllerHideOnTouch = false
    }

    override fun onPause() {
        if (!noCurrentFile()) persistCurrentPlaybackPosition()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!hasInitializedFile()) return
        // Compute the percentage of the media the user watched before exiting
        val currentMediaPercentage = exoPlayer.currentPosition.times(100)
        val currentMediaDuration = exoPlayer.contentDuration
        requireContext().trackMediaPlayerEvent("duration", currentMediaPercentage.div(currentMediaDuration + 1).toFloat())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding.playerView.player?.release()
        _binding = null
    }

    fun onFragmentUnselected() {
        if (noCurrentFile()) return
        persistCurrentPlaybackPosition()
        if (exoPlayer.currentMediaItem?.mediaId?.toInt() == file.id) {
            exoPlayer.pause()
        }
    }

    private fun persistCurrentPlaybackPosition() {
        if (exoPlayer.currentMediaItem?.mediaId?.toInt() == file.id) {
            (parentFragment as BasePreviewSliderFragment).mediaPositionsMap[file.id to file.driveId] = exoPlayer.currentPosition
        }
    }

    private fun isOfflineFileComplete(offlineFile: IOFile?) = offlineFile?.let { file.isOfflineAndIntact(it) } ?: false

    companion object {
        private const val SOURCE_ERROR = "Source error"
    }
}
