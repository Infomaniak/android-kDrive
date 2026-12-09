/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2025-2026 Infomaniak Network SA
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

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Rational
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.infomaniak.core.auth.networking.AuthHttpClientProvider
import com.infomaniak.core.legacy.utils.NotificationUtilsCore.Companion.PENDING_INTENT_FLAGS
import com.infomaniak.core.network.networking.DefaultHttpClientProvider
import com.infomaniak.core.network.networking.HttpUtils
import com.infomaniak.core.network.networking.ManualAuthorizationRequired
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.R
import com.infomaniak.drive.data.api.ApiRoutes
import com.infomaniak.drive.data.models.ExtensionType
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.ui.MainActivity
import com.infomaniak.drive.utils.IOFile
import java.util.concurrent.Executor

@UnstableApi
object PlaybackUtils {

    const val CONTROLLER_SHOW_TIMEOUT_MS = 4000

    private const val TAG = "PlaybackUtils"

    var activePlayer: ExoPlayer? = null
    var mediaSession: MediaSession? = null

    private var onServiceDisconnect: (() -> Unit)? = null
    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    fun setServiceOnDisconnect(onDisconnect: () -> Unit) {
        this.onServiceDisconnect = onDisconnect
    }

    fun Context.getMediaController(mainExecutor: Executor, callback: (MediaController) -> Unit) {
        mediaController?.let { callback(it) } ?: initController(callback, mainExecutor)
    }

    private fun Context.initController(
        callback: (MediaController) -> Unit,
        mainExecutor: Executor
    ) {
        val playbackSessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        mediaControllerFuture = MediaController.Builder(this, playbackSessionToken).buildAsync().apply {
            addListener(
                getRunnable(callback),
                mainExecutor,
            )
        }
    }

    fun releasePlayer() {
        activePlayer?.release()
        activePlayer = null

        mediaControllerFuture?.let { MediaController.releaseFuture(it) }
        mediaControllerFuture = null

        mediaController?.release()
        mediaController = null

        mediaSession?.release()
        mediaSession = null

        onServiceDisconnect = null
    }

    fun Context.setMediaSession(isPublicShared: Boolean = false, showError: () -> Unit) {
        val player = activePlayer ?: run {
            showError()
            return
        }

        if (mediaSession == null) {
            mediaSession = MediaSession.Builder(this, player)
                .setCallback(getMediaSessionCallback())
                .setBitmapLoader(getBitmapLoader(isPublicShared))
                .setSessionActivity(getPendingIntent())
                .build()
        } else {
            mediaSession?.player = player
        }
    }

    fun Context.getExoPlayer(isPublicShared: Boolean = false): ExoPlayer {
        return ExoPlayer.Builder(this, getRenderersFactory())
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(getDataSourceFactory(isPublicShared)))
            .setTrackSelector(getTrackSelector())
            .build()
            .apply {
                addAnalyticsListener(EventLogger())
                setAudioAttributes(AudioAttributes.DEFAULT,  /* handleAudioFocus= */true)
                playWhenReady = false
            }
    }

    fun getMediaItem(file: File, offlineFile: IOFile?, offlineIsComplete: Boolean): MediaItem {
        val uri = getUri(file, offlineFile, offlineIsComplete)
        val mediaMetadataBuilder = MediaMetadata.Builder()
            .setTitle(file.name)

        if (file.getFileType() == ExtensionType.VIDEO) {
            mediaMetadataBuilder.setArtworkUri(getThumbnailUri(file))
        }

        return MediaItem.Builder()
            .setMediaId(file.id.toString())
            .setMediaMetadata(mediaMetadataBuilder.build())
            .setUri(uri)
            .build()
    }

    fun getPictureInPictureParams(ratio: Rational): PictureInPictureParams? {
        val pipParams = PictureInPictureParams.Builder().setAspectRatio(ratio)

        if (Build.VERSION.SDK_INT >= 31) pipParams.setAutoEnterEnabled(true)

        return pipParams.build()
    }

    private fun getRunnable(callback: (MediaController) -> Unit) = Runnable {
        mediaController?.let {
            callback(it)
            return@Runnable
        }

        runCatching { mediaControllerFuture?.get()!! }
            .onSuccess { controller ->
                mediaController = controller
                callback(controller)
            }.onFailure {
                SentryLog.e(TAG, "Failed to get MediaController from PlaybackService")
            }
    }

    private fun getThumbnailUri(file: File): Uri {
        return ApiRoutes.getThumbnailUrl(file).toUri()
    }

    private fun getUri(file: File, offlineFile: IOFile?, offlineIsComplete: Boolean): Uri {
        return if (offlineFile != null && offlineIsComplete) {
            offlineFile.toUri()
        } else {
            ApiRoutes.getDownloadFileUrl(file).toUri()
        }
    }

    @OptIn(ManualAuthorizationRequired::class)
    private fun Context.getDataSourceFactory(isPublicShared: Boolean): DataSource.Factory {
        val okHttpDataSource = OkHttpDataSource.Factory(getOkHttpClient(isPublicShared)).apply {
            setUserAgent(Util.getUserAgent(this@getDataSourceFactory, getString(R.string.app_name)))
            setDefaultRequestProperties(HttpUtils.getHeaders().toMap())
        }
        return DefaultDataSource.Factory(this, okHttpDataSource)
    }

    private fun getOkHttpClient(isPublicShared: Boolean) = when {
        isPublicShared -> DefaultHttpClientProvider.okHttpClient
        else -> AuthHttpClientProvider.authOkHttpClient
    }

    private fun getMediaSessionCallback() = object : MediaSession.Callback {

        // When the user returns from the PreviewPlaybackFragment, we want to stop
        // the service because it does not make sense to have the media notification
        // when the user willingly quits the PreviewPlaybackFragment.
        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            super.onDisconnected(session, controller)
            onServiceDisconnect?.invoke()
        }
    }

    private fun Context.getRenderersFactory(): RenderersFactory {
        return DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            // Fall back to another decoder (e.g. software) when the preferred hardware one fails to initialize,
            // which happens on some devices with videos exceeding their capabilities (e.g. 1080p 240fps HEVC).
            .setEnableDecoderFallback(true)
    }

    private fun Context.getTrackSelector(): DefaultTrackSelector {
        return DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setMaxVideoSizeSd())
        }
    }

    private fun Context.getPendingIntent() = PendingIntent.getActivity(this, 0, getIntentForMedia(), PENDING_INTENT_FLAGS)

    private fun Context.getIntentForMedia(): Intent {
        return Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun Context.getBitmapLoader(isPublicShared: Boolean): DataSourceBitmapLoader {
        return DataSourceBitmapLoader.Builder(this)
            .setDataSourceFactory(getDataSourceFactory(isPublicShared))
            .build()
    }
}
