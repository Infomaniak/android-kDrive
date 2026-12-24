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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.drive.utils

/**
 * Reduces a file name received from outside the app (display names shared through
 * ACTION_SEND intents, subject lines, user rename dialogs...) to a single safe path component:
 * only the last path segment is kept, and anything that could resolve outside the target
 * directory (empty, ".", "..") is rejected.
 *
 * Returns null when no safe name can be derived, so callers can fall back to a locally
 * generated name instead of trusting external input.
 */
fun String?.toSafeFileName(): String? {
    if (isNullOrBlank()) return null
    val fileName = trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
    return fileName.takeUnless { it.isBlank() || it == "." || it == ".." }
}
