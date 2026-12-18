/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2025 Infomaniak Network SA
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
package com.infomaniak.drive

import com.infomaniak.core.notifications.createNotificationChannels
import com.infomaniak.core.notifications.registration.NotificationsRegistrationManager
import com.infomaniak.core.twofactorauth.back.notifications.TwoFactorAuthNotifications
import com.infomaniak.drive.fcm.RegisterUserDeviceWorker
import com.infomaniak.drive.fcm.notificationTopicsForUser
import kotlinx.coroutines.launch

class StandardMainApplication : MainApplication() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels(listOf(TwoFactorAuthNotifications.channel()))
        userDataCleanableList = userDataCleanableList + NotificationsRegistrationManager
        registerUserDeviceIfNeeded()
    }

    private fun registerUserDeviceIfNeeded() {
        applicationScope.launch {
            NotificationsRegistrationManager.scheduleWorkerOnUpdate<RegisterUserDeviceWorker>(
                latestNotificationTopics = { userId -> notificationTopicsForUser(userId) }
            )
        }
    }
}
