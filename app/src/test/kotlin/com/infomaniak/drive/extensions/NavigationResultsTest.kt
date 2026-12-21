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

import android.app.Activity
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.lifecycle.Lifecycle.State
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NavigationResultsTest {

    @Test
    fun `only successful activity results are delivered including null data`() {
        val intent = mockk<Intent>()
        val results = mutableListOf<Intent?>()

        ActivityResult(Activity.RESULT_CANCELED, intent).whenResultIsOk(results::add)
        ActivityResult(Activity.RESULT_OK, intent).whenResultIsOk(results::add)
        ActivityResult(Activity.RESULT_OK, null).whenResultIsOk(results::add)

        assertEquals(listOf(intent, null), results)
    }

    @Test
    fun `return writes to previous entry before popping and delivers once per trip`() {
        val receiver = Receiver()
        val view = TestLifecycle(State.STARTED)
        val results = mutableListOf<Int>()
        receiver.entry.observeBackNavigationResult<Int>(view.lifecycle, KEY, State.STARTED) {
            assertFalse(receiver.state.contains(KEY))
            results += it
        }
        val navController = mockk<NavController>()
        every { navController.previousBackStackEntry } returns receiver.entry
        every { navController.popBackStack() } answers {
            assertTrue(receiver.state.contains(KEY))
            assertEquals(42, receiver.state.get<Int>(KEY))
            receiver.lifecycle.currentState = State.RESUMED
            true
        }

        navController.setBackNavigationResult(KEY, 42)
        receiver.lifecycle.currentState = State.STARTED
        receiver.lifecycle.currentState = State.RESUMED
        assertEquals(listOf(42), results)

        receiver.lifecycle.currentState = State.STARTED
        navController.setBackNavigationResult(KEY, 42)
        assertEquals(listOf(42, 42), results)
        verify(exactly = 2) { navController.popBackStack() }
    }

    @Test
    fun `sort result waits for the recreated view and entry to be resumed`() {
        val receiver = Receiver()
        val oldView = TestLifecycle(State.RESUMED)
        val oldResults = mutableListOf<Int>()
        receiver.entry.observeBackNavigationResult(oldView.lifecycle, KEY, State.RESUMED, oldResults::add)

        oldView.lifecycle.currentState = State.DESTROYED
        receiver.state[KEY] = 7
        receiver.lifecycle.currentState = State.RESUMED
        assertEquals(emptyList<Int>(), oldResults)
        assertTrue(receiver.state.contains(KEY))
        assertEquals(0, receiver.lifecycle.observerCount)

        receiver.lifecycle.currentState = State.STARTED
        val newView = TestLifecycle(State.STARTED)
        val newResults = mutableListOf<Int>()
        receiver.entry.observeBackNavigationResult(newView.lifecycle, KEY, State.RESUMED, newResults::add)
        newView.lifecycle.currentState = State.RESUMED
        assertEquals(emptyList<Int>(), newResults)

        receiver.lifecycle.currentState = State.RESUMED
        newView.lifecycle.currentState = State.STARTED
        newView.lifecycle.currentState = State.RESUMED
        assertEquals(listOf(7), newResults)
    }

    private class Receiver : LifecycleOwner {
        val state = SavedStateHandle()
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = State.STARTED }
        val entry = mockk<NavBackStackEntry> {
            every { savedStateHandle } returns state
            every { this@mockk.lifecycle } returns this@Receiver.lifecycle
        }
    }

    private class TestLifecycle(initialState: State) : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = initialState }
    }

    private companion object {
        const val KEY = "navigation_result"
    }
}
