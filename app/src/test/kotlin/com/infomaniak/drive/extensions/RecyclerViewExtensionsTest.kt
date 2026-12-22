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
package com.infomaniak.drive.extensions

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class RecyclerViewExtensionsTest {

    @Test
    fun `pagination posts at the threshold but not before it or when scrolling up`() {
        val layout = mockk<LinearLayoutManager> {
            every { childCount } returns 5
            every { itemCount } returns 20
            every { findFirstVisibleItemPosition() } returns 11
        }
        val posted = slot<Runnable>()
        val recyclerView = mockk<RecyclerView> {
            every { layoutManager } returns layout
            justRun { addOnScrollListener(any()) }
            every { post(capture(posted)) } returns true
        }
        var loads = 0
        val listener = recyclerView.setPagination(whenLoadMoreIsPossible = { loads++ })

        listener.onScrolled(recyclerView, 0, 1)
        assertFalse(posted.isCaptured)

        every { layout.findFirstVisibleItemPosition() } returns 12
        listener.onScrolled(recyclerView, 0, -1)
        assertFalse(posted.isCaptured)

        listener.onScrolled(recyclerView, 0, 0)
        assertEquals(0, loads)
        posted.captured.run()
        assertEquals(1, loads)
    }
}
