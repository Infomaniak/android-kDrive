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
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle.State
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.fragment.findNavController
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class NavigationResultsTest {

    @BeforeEach
    fun mockNavigationLookup() = mockkStatic(Fragment::findNavController)

    @AfterEach
    fun resetNavigationLookup() = unmockkStatic(Fragment::findNavController)

    @Test
    fun `only successful results with their data are delivered`() {
        val intent = mockk<Intent>()
        val input = listOf(
            ActivityResult(Activity.RESULT_CANCELED, intent),
            ActivityResult(Activity.RESULT_OK, intent),
            ActivityResult(Activity.RESULT_OK, null),
        )
        val delivered = buildList { input.forEach { it.whenResultIsOk(::add) } }
        assertEquals(listOf(intent, null), delivered)
    }

    @Test
    fun `return writes before pop and delivers once at ON_START`() {
        assertTrace("pop:true:42", "result:view:42:STARTED:false", "pending:false") {
            observe()
            returnFromChild(42)
            receiver.lifecycle.currentState = State.STARTED
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
        }
    }

    @Test
    fun `dialog result waits for receiver ON_RESUME`() {
        assertTrace("pop:true:42", "pending:true", "result:view:42:RESUMED:false", "pending:false") {
            receiver.lifecycle.currentState = State.STARTED
            observe()
            returnFromChild(42)
            recordPending()
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
        }
    }

    @Test
    fun `callback can leave a new result for the next lifecycle event`() {
        assertTrace(
            "pop:true:42",
            "result:view:42:STARTED:false",
            "pending:true",
            "result:view:7:RESUMED:false",
            "pending:false",
        ) {
            observe { value ->
                if (value == 42) receiver.state[KEY] = 7
            }
            returnFromChild(42)
            receiver.lifecycle.currentState = State.STARTED
            recordPending()
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
        }
    }

    @Test
    fun `registration on a resumed entry delivers immediately even before view starts`() {
        assertTrace("result:view:7:RESUMED:false", "pending:false") {
            receiver.lifecycle.currentState = State.RESUMED
            receiver.state[KEY] = 7
            observe()
            recordPending()
        }
    }

    @Test
    fun `view destruction removes observation and recreated view receives pending result`() {
        assertTrace("observers:0", "pending:true", "result:new:7:STARTED:false", "pending:false") {
            observe("old")
            view.lifecycle.currentState = State.DESTROYED
            trace += "observers:${receiver.lifecycle.observerCount}"
            receiver.state[KEY] = 7
            receiver.lifecycle.currentState = State.STARTED
            recordPending()
            view = TestLifecycle()
            observe("new")
            recordPending()
        }
    }

    @Test
    fun `registration under a restored dialog observes that dialog not the entry beneath it`() {
        assertTrace("observers:0:1", "pop:true:42", "pending:true") {
            receiver.lifecycle.currentState = State.STARTED
            dialog.lifecycle.currentState = State.RESUMED
            current = dialog
            observe()
            trace += "observers:${receiver.lifecycle.observerCount}:${dialog.lifecycle.observerCount}"
            returnFromChild(42)
            dialog.lifecycle.currentState = State.DESTROYED
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
        }
    }

    @Test
    fun `null result is removed without invoking callback`() {
        assertTrace("pop:true:null", "pending:false") {
            observe()
            returnFromChild(null)
            receiver.lifecycle.currentState = State.STARTED
            recordPending()
        }
    }

    @Test
    fun `pop is still requested without a previous entry`() {
        assertTrace("pop:false:null") {
            previous = null
            returnFromChild(42)
        }
    }

    @Test
    fun `one registration per view delivers the sort result exactly once`() {
        assertTrace(
            "observers:1",
            "pop:true:42",
            "result:view:42:RESUMED:false",
            "pending:false",
            "observers:1",
            "observers:0",
            "observers:1",
            "result:new:7:RESUMED:false",
            "pending:false",
        ) {
            // FileListFragment#sortFiles() registers the observer on every view creation.
            receiver.lifecycle.currentState = State.RESUMED
            observe()
            trace += "observers:${receiver.lifecycle.observerCount}"
            returnFromChild(42)
            receiver.lifecycle.currentState = State.STARTED
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
            // Resume cycles must not deliver again.
            receiver.lifecycle.currentState = State.STARTED
            receiver.lifecycle.currentState = State.RESUMED
            trace += "observers:${receiver.lifecycle.observerCount}"
            view.lifecycle.currentState = State.DESTROYED
            trace += "observers:${receiver.lifecycle.observerCount}"
            view = TestLifecycle()
            observe("new")
            trace += "observers:${receiver.lifecycle.observerCount}"
            receiver.state[KEY] = 7
            receiver.lifecycle.currentState = State.STARTED
            receiver.lifecycle.currentState = State.RESUMED
            recordPending()
        }
    }

    private fun assertTrace(vararg expected: String, scenario: Scenario.() -> Unit) {
        assertEquals(expected.toList(), Scenario().apply(scenario).trace)
    }

    private class Scenario {
        val trace = mutableListOf<String>()
        val receiver = Entry()
        val dialog = Entry()
        var view = TestLifecycle()
        var current = receiver
        var previous: Entry? = receiver
        private val fragment = mockk<Fragment>()

        init {
            val navController = mockk<NavController>()
            every { fragment.findNavController() } returns navController
            every { fragment.viewLifecycleOwner } answers { view }
            every { navController.currentBackStackEntry } answers { current.entry }
            every { navController.previousBackStackEntry } answers { previous?.entry }
            every { navController.popBackStack() } answers {
                trace += "pop:${receiver.state.contains(KEY)}:${receiver.state.get<Int>(KEY)}"
                current = receiver
                previous != null
            }
        }

        fun observe(name: String = "view", onResult: (Int) -> Unit = {}) {
            val observed = current
            fragment.getBackNavigationResult(KEY) { value: Int ->
                trace += "result:$name:$value:${observed.lifecycle.currentState}:${observed.state.contains(KEY)}"
                onResult(value)
            }
        }

        fun returnFromChild(value: Int?) {
            current = dialog
            fragment.setBackNavigationResult(KEY, value)
        }

        fun recordPending() {
            trace += "pending:${receiver.state.contains(KEY)}"
        }
    }

    private open class TestLifecycle : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = State.CREATED }
    }

    private class Entry : TestLifecycle() {
        val state = SavedStateHandle()
        val entry = mockk<NavBackStackEntry> {
            every { savedStateHandle } returns state
            every { lifecycle } returns this@Entry.lifecycle
        }
    }

    private companion object {
        const val KEY = "navigation_result"
    }
}
