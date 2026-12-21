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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.fragment.DialogFragmentNavigator
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal inline fun ActivityResult.whenResultIsOk(onResult: (Intent?) -> Unit) {
    if (resultCode == Activity.RESULT_OK) onResult(data)
}

internal fun <T> Fragment.setBackNavigationResult(key: String, value: T) {
    findNavController().setBackNavigationResult(key, value)
}

internal fun <T> NavController.setBackNavigationResult(key: String, value: T) {
    previousBackStackEntry?.savedStateHandle?.set(key, value)
    popBackStack()
}

internal fun <T> Fragment.getBackNavigationResult(
    key: String,
    minActiveState: Lifecycle.State = Lifecycle.State.STARTED,
    onResult: (T) -> Unit,
) {
    val navController = findNavController()
    val viewOwner = viewLifecycleOwner
    // A restored dialog can be on top, and a pager tab can share its parent's destination.
    val receiverClasses = generateSequence(this) { it.parentFragment }.map { it.javaClass.name }.toSet()
    fun NavBackStackEntry.isReceiver(): Boolean = when (val destination = destination) {
        is FragmentNavigator.Destination -> destination.className in receiverClasses
        is DialogFragmentNavigator.Destination -> destination.className in receiverClasses
        else -> false
    }

    val receiver = navController.currentBackStackEntry?.takeIf { it.isReceiver() }
    if (receiver != null) {
        receiver.observeBackNavigationResult(viewOwner.lifecycle, key, minActiveState, onResult)
    } else {
        viewOwner.lifecycleScope.launch {
            navController.currentBackStackEntryFlow.first { it.isReceiver() }
                .observeBackNavigationResult(viewOwner.lifecycle, key, minActiveState, onResult)
        }
    }
}

internal fun <T> NavBackStackEntry.observeBackNavigationResult(
    viewLifecycle: Lifecycle,
    key: String,
    minActiveState: Lifecycle.State,
    onResult: (T) -> Unit,
) {
    val entryLifecycle = lifecycle
    val observer = LifecycleEventObserver { _, event ->
        if ((event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) &&
            viewLifecycle.currentState.isAtLeast(minActiveState) &&
            entryLifecycle.currentState.isAtLeast(minActiveState)
        ) {
            savedStateHandle.remove<T>(key)?.let(onResult)
        }
    }

    entryLifecycle.addObserver(observer)
    viewLifecycle.addObserver(observer)
    viewLifecycle.addObserver(LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) entryLifecycle.removeObserver(observer)
    })
}
