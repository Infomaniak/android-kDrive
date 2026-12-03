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
package com.infomaniak.drive

import androidx.appcompat.app.AppCompatDelegate
import com.infomaniak.drive.MatomoDrive.toMatomoName
import com.infomaniak.drive.data.models.BulkOperationType
import com.infomaniak.drive.data.models.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MatomoDriveBulkTest {

    @Test
    fun `single and multiple targets use bulkSingle and bulk prefixes`() {
        assertEquals("bulkSingleAddFavorite", MatomoDrive.bulkEventName("AddFavorite", 1))
        assertEquals("bulkAddFavorite", MatomoDrive.bulkEventName("AddFavorite", 2))
        assertEquals("bulkDownload", MatomoDrive.bulkEventName("Download", null))
    }

    @Test
    fun `shared multiword suffixes are camelCase`() = with(MatomoDrive) {
        assertEquals("AddFavorite", BulkOperationType.ADD_FAVORITES.toMatomoString())
        assertEquals("SetOffline", BulkOperationType.ADD_OFFLINE.toMatomoString())
        assertEquals("ColorFolder", BulkOperationType.COLOR_FOLDER.toMatomoString())
        assertEquals("Copy", BulkOperationType.COPY.toMatomoString())
        assertEquals("Trash", BulkOperationType.TRASH.toMatomoString())
    }

    @Test
    fun `theme events depend only on the selected night mode`() {
        assertEquals("themeSystem", MatomoDrive.themeEventName(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM))
        assertEquals("themeLight", MatomoDrive.themeEventName(AppCompatDelegate.MODE_NIGHT_NO))
        assertEquals("themeDark", MatomoDrive.themeEventName(AppCompatDelegate.MODE_NIGHT_YES))
    }

    @Test
    fun `shared sort names match iOS`() {
        assertEquals("sortNameAsc", File.SortType.NAME_AZ.toMatomoName())
        assertEquals("sortNameDesc", File.SortType.NAME_ZA.toMatomoName())
        assertEquals("sortRecent", File.SortType.RECENT.toMatomoName())
        assertEquals("sortRecent", File.SortType.RECENT_TRASHED.toMatomoName())
        assertEquals("sortOlder", File.SortType.OLDER.toMatomoName())
        assertEquals("sortOlder", File.SortType.OLDER_TRASHED.toMatomoName())
        assertEquals("sortBigger", File.SortType.BIGGER.toMatomoName())
        assertEquals("sortSmaller", File.SortType.SMALLER.toMatomoName())
        assertEquals("sortMostRelevant", File.SortType.MOST_RELEVANT.toMatomoName())
    }
}
