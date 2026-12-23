/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.data.models

import com.infomaniak.drive.data.models.File.SortType
import com.infomaniak.drive.data.models.File.SortTypeUsage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SortTypeUsageTest {

    @Test
    fun `relevance sort is accepted only by search`() {
        assertTrue(SortTypeUsage.SEARCH.accepts(SortType.MOST_RELEVANT))
        assertTrue(SortTypeUsage.SEARCH.accepts(SortType.LEAST_RELEVANT))
        assertFalse(SortTypeUsage.FILE_LIST.accepts(SortType.MOST_RELEVANT))
        assertFalse(SortTypeUsage.FILE_LIST.accepts(SortType.LEAST_RELEVANT))
        assertFalse(SortTypeUsage.TRASH.accepts(SortType.MOST_RELEVANT))
        assertFalse(SortTypeUsage.TRASH.accepts(SortType.LEAST_RELEVANT))
    }

    @Test
    fun `search only accepts search sort types`() {
        assertTrue(SortTypeUsage.SEARCH.accepts(SortType.OLDER))
        assertTrue(SortTypeUsage.SEARCH.accepts(SortType.RECENT))
        assertFalse(SortTypeUsage.SEARCH.accepts(SortType.NAME_AZ))
        assertFalse(SortTypeUsage.SEARCH.accepts(SortType.BIGGER))
    }

    @Test
    fun `each usage has its existing default sort`() {
        assertEquals(SortType.NAME_AZ, SortTypeUsage.FILE_LIST.defaultSortType())
        assertEquals(SortType.RECENT, SortTypeUsage.SEARCH.defaultSortType())
        assertEquals(SortType.RECENT_TRASHED, SortTypeUsage.TRASH.defaultSortType())
    }
}
