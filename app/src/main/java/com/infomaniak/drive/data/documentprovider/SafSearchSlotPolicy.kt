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

/**
 * Pure decision policy for the SAF search slot of [CloudStorageProvider], kept free of Android
 * dependencies so it can be unit tested on the JVM.
 *
 * The provider keeps a single search slot: the live cursor of the currently running (or last
 * finished) search and the state of that search. Every search query is answered by [decide],
 * which either serves the slot again or starts a fresh search, so that:
 * - a requery of a running search is served a loading snapshot instead of an empty cursor,
 * - a requery of a finished search is served its rows again without rerunning it,
 * - a failed (or offline-fallback) search is reported as an error for a short while instead of
 *   silently restarting on every requery, which would loop forever,
 * - and a search never returns another search's rows: the key covers the queried text and the
 *   user, drive and shared-with-me scope it targets.
 */
internal object SafSearchSlotPolicy {

    /** How long a successful search is served again without rerunning it. */
    const val REUSE_WINDOW_MILLIS = 30_000L

    /** How long a failed or offline-fallback search is reported again instead of restarting it. */
    const val FAILURE_REUSE_WINDOW_MILLIS = 5_000L

    enum class SearchSlotState {
        /** The search is filling the slot's cursor. */
        Running,

        /** The search finished successfully (possibly with zero rows). */
        Succeeded,

        /** The API failed on the first page and cached rows were served instead. */
        OfflineFallback,

        /** The search failed. */
        Failed,

        /** The search was cancelled because a newer search replaced its slot. */
        Cancelled,
    }

    enum class SearchDecision {
        /** No usable slot: start a fresh search (after cancelling the one it replaces). */
        StartNew,

        /** Serve a snapshot of the running search as still loading. */
        ServeLoading,

        /** A synchronous caller must wait for the running search before being served. */
        AwaitThenServe,

        /** Serve the successful result again. */
        ServeFinal,

        /** Serve the failure (or offline fallback) again instead of silently restarting. */
        ServeError,
    }

    /**
     * Identifies a search request. The queried uri is derivable from [rootId] and [query], so
     * the key stays free of Android types: two requests are the same search only when they
     * query the same text on the same root, for the same user's drive in the same
     * shared-with-me scope. Without the drive and user, the same text searched in another
     * drive would be served the previous drive's cached rows.
     */
    data class SearchSlotKey(
        val rootId: String,
        val query: String,
        val userId: Int,
        val driveId: Int,
        val sharedWithMe: Boolean,
    )

    /** The decision-relevant part of a search slot. */
    data class SearchSlotInfo(
        val requestKey: SearchSlotKey,
        val state: SearchSlotState,
        val finishedAtMillis: Long,
    )

    fun decide(
        slot: SearchSlotInfo?,
        requestKey: SearchSlotKey,
        nowMillis: Long,
        synchronous: Boolean,
    ): SearchDecision = when {
        slot == null || slot.requestKey != requestKey -> SearchDecision.StartNew
        slot.state == SearchSlotState.Running ->
            if (synchronous) SearchDecision.AwaitThenServe else SearchDecision.ServeLoading
        slot.state == SearchSlotState.Succeeded &&
            nowMillis - slot.finishedAtMillis <= REUSE_WINDOW_MILLIS -> SearchDecision.ServeFinal
        (slot.state == SearchSlotState.Failed || slot.state == SearchSlotState.OfflineFallback) &&
            nowMillis - slot.finishedAtMillis <= FAILURE_REUSE_WINDOW_MILLIS -> SearchDecision.ServeError
        // Cancelled slots, and finished slots whose reuse window expired: rerun the search so a
        // new query never receives another search's (or a stale) result.
        else -> SearchDecision.StartNew
    }
}
