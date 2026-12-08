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
package com.infomaniak.drive.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.infomaniak.core.legacy.utils.NotificationUtilsCore
import com.infomaniak.core.twofactorauth.back.notifications.TwoFactorAuthNotifications
import com.infomaniak.drive.R
import com.infomaniak.core.notifications.buildNotificationChannel as buildCoreNotificationChannel
import com.infomaniak.core.notifications.createNotificationChannels as createCoreNotificationChannels

object NotificationUtils : NotificationUtilsCore() {

    const val UPLOAD_SERVICE_ID = 1
    const val UPLOAD_STATUS_ID = 2
    const val CURRENT_UPLOAD_ID = 3
    const val SYNC_CONFIG_ID = 4
    const val BULK_DOWNLOAD_ID = 5

    const val ELAPSED_TIME = 500L

    private val DEFAULT_SMALL_ICON = R.drawable.ic_logo_notification

    fun Context.moveOperationProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.fileListMoveStartedSnackbar), R.drawable.ic_folder_select)
    }

    fun Context.copyOperationProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.fileListCopyStartedSnackbar), R.drawable.ic_copy)
    }

    fun Context.copyToDriveProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.buttonCopyToDrive), R.drawable.ic_drive)
    }

    fun Context.trashOperationProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.fileListDeletionStartedSnackbar), R.drawable.ic_bin)
    }

    fun Context.downloadProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.notificationStartDownloadTicker), android.R.drawable.stat_sys_download)
    }

    fun Context.uploadProgressNotification(): NotificationCompat.Builder {
        return progressNotification(getString(R.string.notificationStartUploadTicker), android.R.drawable.stat_sys_upload)
    }

    private fun Context.progressNotification(ticker: String, icon: Int): NotificationCompat.Builder {
        val channelId = getString(R.string.notification_channel_id_upload_download)
        return NotificationCompat.Builder(this, channelId).apply {
            setOngoing(true)
            setTicker(ticker)
            setSmallIcon(icon)
            setAutoCancel(true)
            setOnlyAlertOnce(true)
            setProgress(100, 0, true)
        }
    }

    fun Context.uploadNotification(): NotificationCompat.Builder {
        val channelId = getString(R.string.notification_channel_id_upload_download)
        return NotificationCompat.Builder(this, channelId).apply {
            setSmallIcon(DEFAULT_SMALL_ICON)
        }
    }

    fun Context.uploadServiceNotification(): NotificationCompat.Builder {
        val channelId = getString(R.string.notification_channel_id_upload_service)
        return NotificationCompat.Builder(this, channelId).apply {
            setSmallIcon(DEFAULT_SMALL_ICON)
        }
    }

    fun Context.fileObserveServiceNotification(): NotificationCompat.Builder {
        val channelId = getString(R.string.notification_channel_id_upload_service)
        return NotificationCompat.Builder(this, channelId).apply {
            setSmallIcon(DEFAULT_SMALL_ICON)
            setContentText(getString(R.string.newMediaDetected))
        }
    }

    fun Context.buildGeneralNotification(
        title: String,
        description: String? = null
    ): NotificationCompat.Builder {
        return buildNotification(
            channelId = getString(R.string.notification_channel_id_general),
            icon = DEFAULT_SMALL_ICON,
            title = title,
            description = description
        )
    }

    fun Context.initNotificationChannel() {
        val channelList = ArrayList<NotificationChannel>()

        val uploadServiceChannel = buildCoreNotificationChannel(
            getString(R.string.notification_channel_id_upload_service),
            getString(R.string.notificationUploadServiceChannelName),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setSound(null, null)
        }
        channelList.add(uploadServiceChannel)

        val uploadDownloadChannel = buildCoreNotificationChannel(
            getString(R.string.notification_channel_id_upload_download),
            getString(R.string.notificationUploadDownloadChannelName),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            setSound(null, null)
        }
        channelList.add(uploadDownloadChannel)

        val sharedWithMeChannel = buildCoreNotificationChannel(
            getString(R.string.notification_channel_id_shared),
            getString(R.string.notificationSharedWithMeChannelName),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        channelList.add(sharedWithMeChannel)

        val commentChannel = buildCoreNotificationChannel(
            getString(R.string.notification_channel_id_comment),
            getString(R.string.notificationCommentChannelName),
            NotificationManager.IMPORTANCE_HIGH
        )
        channelList.add(commentChannel)

        val generalChannel = buildCoreNotificationChannel(
            getString(R.string.notification_channel_id_general),
            getString(R.string.notificationGeneralChannelName),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        channelList.add(generalChannel)

        channelList.add(TwoFactorAuthNotifications.channel())

        createCoreNotificationChannels(channelList)
    }
}
