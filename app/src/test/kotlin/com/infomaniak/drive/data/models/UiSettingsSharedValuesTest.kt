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
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.objenesis.ObjenesisStd

class UiSettingsSharedValuesTest {

    private val values = mutableMapOf<String, Any>()
    private val editor = mockk<SharedPreferences.Editor> {
        every { putInt(any(), any()) } answers { values[firstArg()] = secondArg<Int>(); this@mockk }
        every { putString(any(), any()) } answers {
            val value = secondArg<String?>()
            if (value == null) values.remove(firstArg<String>()) else values[firstArg()] = value
            this@mockk
        }
        every { remove(any()) } answers { values.remove(firstArg<String>()); this@mockk }
        every { apply() } returns Unit
    }
    private val preferences = mockk<SharedPreferences> {
        every { edit() } returns editor
        every { contains(any()) } answers { values.containsKey(firstArg<String>()) }
        every { getInt(any(), any()) } answers { values[firstArg<String>()] as Int? ?: secondArg() }
        every { getString(any(), any()) } answers { values[firstArg<String>()] as String? ?: secondArg() }
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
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

    @Test
    fun `write save external preference is atomic and removes legacy keys`() {
        values.putAll(mapOf(
            LEGACY_USER_ID_KEY to 1,
            LEGACY_DRIVE_ID_KEY to 10,
            LEGACY_FOLDER_ID_KEY to 51,
        ))
        val pref = saveExternalPref()

        uiSettings().writeSaveExternalPref(pref)

        assertEquals(setOf(UiSettings.SAVE_EXTERNAL_FILES_PREF_V2_KEY), values.keys)
        assertEquals(pref, SaveExternalPrefV2Codec.decode(values[UiSettings.SAVE_EXTERNAL_FILES_PREF_V2_KEY] as String))
        verify(exactly = 1) { preferences.edit() }
        verify(exactly = 1) { editor.putString(UiSettings.SAVE_EXTERNAL_FILES_PREF_V2_KEY, any()) }
        verify(exactly = 1) { editor.remove(LEGACY_USER_ID_KEY) }
        verify(exactly = 1) { editor.remove(LEGACY_DRIVE_ID_KEY) }
        verify(exactly = 1) { editor.remove(LEGACY_FOLDER_ID_KEY) }
        verify(exactly = 1) { editor.apply() }
    }

    @Test
    fun `valid versioned preference read ignores legacy keys and never edits`() {
        val pref = saveExternalPref()
        values[UiSettings.SAVE_EXTERNAL_FILES_PREF_V2_KEY] = SaveExternalPrefV2Codec.encode(pref)
        values[LEGACY_USER_ID_KEY] = 2
        val settings = uiSettings(legacyPref = SaveExternalPrefV2(2, 20, null))

        assertEquals(pref, settings.readSaveExternalPref())
        verify(exactly = 0) { settings.migrateLegacyPref() }
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `corrupted versioned preference read does not fall back or edit`() {
        values[UiSettings.SAVE_EXTERNAL_FILES_PREF_V2_KEY] = "not json"
        values[LEGACY_USER_ID_KEY] = 2
        val settings = uiSettings(legacyPref = SaveExternalPrefV2(2, 20, null))

        assertNull(settings.readSaveExternalPref())
        verify(exactly = 0) { settings.migrateLegacyPref() }
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `rejected legacy migration read uses real settings without editing`() {
        values.putAll(mapOf(
            LEGACY_USER_ID_KEY to 0,
            LEGACY_DRIVE_ID_KEY to 10,
            LEGACY_FOLDER_ID_KEY to 51,
        ))
        val settings = realLegacySettings()

        assertNull(settings.readSaveExternalPref())
        verify(exactly = 0) { preferences.edit() }
    }

    private fun realLegacySettings(): UiSettings {
        val settings = ObjenesisStd().newInstance(UiSettings::class.java)
        UiSettings::class.java.getDeclaredField("sharedPreferences").apply { isAccessible = true }
            .set(settings, preferences)
        val storedValues = object : SharedValues {
            override val sharedPreferences = preferences
        }
        mapOf(
            "saveExternalFilesUserId\$delegate" to LEGACY_USER_ID_KEY,
            "saveExternalFilesDriveId\$delegate" to LEGACY_DRIVE_ID_KEY,
            "saveExternalFilesFolderId\$delegate" to LEGACY_FOLDER_ID_KEY,
        ).forEach { (fieldName, key) ->
            val delegate = storedValues.sharedValue(key, -1)
            UiSettings::class.java.getDeclaredField(fieldName).apply { isAccessible = true }.set(settings, delegate)
        }
        return settings
    }

    private fun uiSettings(legacyPref: SaveExternalPrefV2? = null) = mockk<UiSettings> {
        every { sharedPreferences } returns preferences
        every { readSaveExternalPref() } answers { callOriginal() }
        every { writeSaveExternalPref(any()) } answers { callOriginal() }
        every { migrateLegacyPref() } returns legacyPref
    }

    private fun saveExternalPref() = SaveExternalPrefV2(
        userId = 1,
        pickerDriveId = 10,
        destination = SaveDestination(
            drive = DriveIdentity(1, 20, sharedWithMe = true),
            folderId = 51,
            folderName = "Reports",
        ),
    )

    companion object {
        private const val LEGACY_USER_ID_KEY = "saveExternalFilesPref_userId"
        private const val LEGACY_DRIVE_ID_KEY = "saveExternalFilesPref_driveId"
        private const val LEGACY_FOLDER_ID_KEY = "saveExternalFilesPref_folderId"
    }
}
