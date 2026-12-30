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
package com.infomaniak.drive.data.documentprovider

import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.REUSE_WINDOW_MILLIS
import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.FAILURE_REUSE_WINDOW_MILLIS
import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.SearchDecision
import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.SearchSlotInfo
import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.SearchSlotKey
import com.infomaniak.drive.data.documentprovider.SafSearchSlotPolicy.SearchSlotState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SafSearchSlotPolicyTest {

    private val nowMillis = 100_000L

    private val requestKey = SearchSlotKey(
        rootId = "1",
        query = "report",
        userId = 1,
        driveId = 5,
        sharedWithMe = false,
    )

    private fun decide(
        state: SearchSlotState?,
        requestKey: SearchSlotKey = this.requestKey,
        finishedAtMillis: Long = 0L,
        synchronous: Boolean = false,
    ): SearchDecision {
        val slot = state?.let { SearchSlotInfo(requestKey, it, finishedAtMillis) }
        return SafSearchSlotPolicy.decide(slot, requestKey, nowMillis, synchronous)
    }

    //region StartNew

    @Test
    fun `no slot starts a new search`() {
        assertEquals(SearchDecision.StartNew, decide(state = null))
    }

    @Test
    fun `a different text starts a new search`() {
        val otherText = requestKey.copy(query = "report2")
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Succeeded, requestKey = otherText))
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Failed, requestKey = otherText))
    }

    @Test
    fun `the same text on another drive starts a new search`() {
        val otherDrive = requestKey.copy(driveId = 9)
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Succeeded, requestKey = otherDrive))
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Failed, requestKey = otherDrive))
    }

    @Test
    fun `the same text for another user starts a new search`() {
        val otherUser = requestKey.copy(userId = 2)
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Succeeded, requestKey = otherUser))
    }

    @Test
    fun `the same text in the shared with me scope starts a new search`() {
        val sharedWithMe = requestKey.copy(sharedWithMe = true)
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Succeeded, requestKey = sharedWithMe))
    }

    @Test
    fun `a cancelled slot always starts a new search whatever its age`() {
        assertEquals(SearchDecision.StartNew, decide(state = SearchSlotState.Cancelled, finishedAtMillis = nowMillis))
        assertEquals(
            SearchDecision.StartNew,
            decide(state = SearchSlotState.Cancelled, finishedAtMillis = nowMillis - FAILURE_REUSE_WINDOW_MILLIS - 1),
        )
    }

    @Test
    fun `a success older than its reuse window starts a new search`() {
        assertEquals(
            SearchDecision.StartNew,
            decide(state = SearchSlotState.Succeeded, finishedAtMillis = nowMillis - REUSE_WINDOW_MILLIS - 1),
        )
    }

    @Test
    fun `a failure older than its reuse window starts a new search`() {
        assertEquals(
            SearchDecision.StartNew,
            decide(state = SearchSlotState.Failed, finishedAtMillis = nowMillis - FAILURE_REUSE_WINDOW_MILLIS - 1),
        )
        assertEquals(
            SearchDecision.StartNew,
            decide(
                state = SearchSlotState.OfflineFallback,
                finishedAtMillis = nowMillis - FAILURE_REUSE_WINDOW_MILLIS - 1,
            ),
        )
    }

    //endregion

    //region ServeLoading and AwaitThenServe

    @Test
    fun `a running slot is served as still loading to an asynchronous caller`() {
        assertEquals(SearchDecision.ServeLoading, decide(state = SearchSlotState.Running, synchronous = false))
    }

    @Test
    fun `a running slot makes a synchronous caller wait instead of serving a partial result`() {
        assertEquals(SearchDecision.AwaitThenServe, decide(state = SearchSlotState.Running, synchronous = true))
    }

    //endregion

    //region ServeFinal and ServeError

    @Test
    fun `a success within its reuse window is served again without rerunning the search`() {
        assertEquals(
            SearchDecision.ServeFinal,
            decide(state = SearchSlotState.Succeeded, finishedAtMillis = nowMillis - REUSE_WINDOW_MILLIS),
        )
    }

    @Test
    fun `a failure within its reuse window is served as an error instead of silently retrying`() {
        assertEquals(
            SearchDecision.ServeError,
            decide(state = SearchSlotState.Failed, finishedAtMillis = nowMillis - FAILURE_REUSE_WINDOW_MILLIS),
        )
    }

    @Test
    fun `an offline fallback within its reuse window is served as an error instead of silently retrying`() {
        assertEquals(
            SearchDecision.ServeError,
            decide(state = SearchSlotState.OfflineFallback, finishedAtMillis = nowMillis - FAILURE_REUSE_WINDOW_MILLIS),
        )
    }

    //endregion
}
