/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.data.models

import android.content.SharedPreferences
import com.infomaniak.core.auth.AccessTokenUsageInterceptor.ApiCallRecord
import com.infomaniak.core.sharedvalues.SharedValues
import com.infomaniak.core.sharedvalues.sharedValue
import com.infomaniak.core.sharedvalues.sharedValueWithOrdinal
import com.infomaniak.drive.data.models.File.SortType
import com.infomaniak.drive.data.models.SyncSettings.SavePicturesDate
import com.infomaniak.drive.ui.home.RootFileTreeCategory
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UiSettingsSharedValuesTest {

    private val values = mutableMapOf<String, Any>()
    private val editor = mockk<SharedPreferences.Editor> {
        every { putInt(any(), any()) } answers { values[firstArg()] = secondArg<Int>(); this@mockk }
        every { putString(any(), any()) } answers {
            val value = secondArg<String?>()
            if (value == null) values.remove(firstArg<String>()) else values[firstArg()] = value
            this@mockk
        }
        every { apply() } returns Unit
    }
    private val preferences = mockk<SharedPreferences> {
        every { edit() } returns editor
        every { getInt(any(), any()) } answers { values[firstArg<String>()] as Int? ?: secondArg() }
        every { getString(any(), any()) } answers { values[firstArg<String>()] as String? ?: secondArg() }
    }

    // Exercise the migrated delegates without initializing Android UI/manufacturer state.
    private class StoredSettings(override val sharedPreferences: SharedPreferences) : SharedValues {
        var sortType by sharedValue("sortType", SortType.NAME_AZ)
        var searchSortType by sharedValue("searchSortType", SortType.RECENT)
        var syncSettingsDate by sharedValue("syncSettingsDate", SavePicturesDate.SINCE_NOW)
        var lastVisitedRootFileTreeCategory by sharedValueWithOrdinal<RootFileTreeCategory>("lastVisitedRootFileTreeCategory", null)
        var recentSearches by sharedValue("recentSearches", emptyList())
        var accessTokenApiCallRecord by sharedValue<ApiCallRecord>("accessTokenApiCallRecord", null)
    }

    @Test
    fun `reads Legacy enum names ordinals and JSON without rewriting them`() {
        values.putAll(mapOf(
            "sortType" to "RECENT",
            "syncSettingsDate" to "SINCE_DATE",
            "lastVisitedRootFileTreeCategory" to 3,
            "recentSearches" to """["photos","documents"]""",
            "accessTokenApiCallRecord" to """{"accessToken":"test-token","date":123,"responseCode":200}""",
        ))
        val snapshot = values.toMap()
        val settings = StoredSettings(preferences)

        assertEquals(SortType.RECENT, settings.sortType)
        assertEquals(SortType.RECENT, settings.searchSortType)
        assertEquals(SavePicturesDate.SINCE_DATE, settings.syncSettingsDate)
        assertEquals(RootFileTreeCategory.RecentChanges, settings.lastVisitedRootFileTreeCategory)
        assertEquals(listOf("photos", "documents"), settings.recentSearches)
        assertEquals(ApiCallRecord("test-token", 123, 200), settings.accessTokenApiCallRecord)
        assertEquals(snapshot, values)
    }

    @Test
    fun `round trips with the same keys names ordinal and JSON formats as Legacy`() {
        val settings = StoredSettings(preferences)
        settings.sortType = SortType.NAME_ZA
        settings.searchSortType = SortType.MOST_RELEVANT
        settings.syncSettingsDate = SavePicturesDate.SINCE_DATE
        settings.lastVisitedRootFileTreeCategory = RootFileTreeCategory.RecentChanges
        settings.recentSearches = listOf("photos", "documents")
        settings.accessTokenApiCallRecord = ApiCallRecord("test-token", 123, 200)

        assertEquals(mapOf(
            "sortType" to "NAME_ZA",
            "searchSortType" to "MOST_RELEVANT",
            "syncSettingsDate" to "SINCE_DATE",
            "lastVisitedRootFileTreeCategory" to 3,
            "recentSearches" to """["photos","documents"]""",
            "accessTokenApiCallRecord" to """{"accessToken":"test-token","date":123,"responseCode":200}""",
        ), values)
        val reloaded = StoredSettings(preferences)
        assertEquals(settings.sortType, reloaded.sortType)
        assertEquals(settings.searchSortType, reloaded.searchSortType)
        assertEquals(settings.syncSettingsDate, reloaded.syncSettingsDate)
        assertEquals(settings.lastVisitedRootFileTreeCategory, reloaded.lastVisitedRootFileTreeCategory)
        assertEquals(settings.recentSearches, reloaded.recentSearches)
        assertEquals(settings.accessTokenApiCallRecord, reloaded.accessTokenApiCallRecord)

        settings.lastVisitedRootFileTreeCategory = null
        settings.accessTokenApiCallRecord = null
        assertEquals(-1, values["lastVisitedRootFileTreeCategory"])
        assertEquals("null", values["accessTokenApiCallRecord"])
        assertNull(settings.lastVisitedRootFileTreeCategory)
    }

    @Test
    fun `preserves missing value defaults and unknown enum fallback`() {
        val settings = StoredSettings(preferences)
        assertEquals(SortType.NAME_AZ, settings.sortType)
        assertEquals(SortType.RECENT, settings.searchSortType)
        assertEquals(SavePicturesDate.SINCE_NOW, settings.syncSettingsDate)
        assertEquals(emptyList<String>(), settings.recentSearches)
        assertNull(settings.lastVisitedRootFileTreeCategory)
        assertNull(settings.accessTokenApiCallRecord)

        values["sortType"] = "removed-sort"
        values["syncSettingsDate"] = "removed-date"
        assertEquals(SortType.NAME_AZ, settings.sortType)
        assertEquals(SavePicturesDate.SINCE_NOW, settings.syncSettingsDate)
    }
}
