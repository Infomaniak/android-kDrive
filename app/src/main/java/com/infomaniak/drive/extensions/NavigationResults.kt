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
import androidx.lifecycle.Lifecycle.Event
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.fragment.findNavController

internal inline fun ActivityResult.whenResultIsOk(onResult: (Intent?) -> Unit) {
    if (resultCode == Activity.RESULT_OK) onResult(data)
}

internal fun <T> Fragment.setBackNavigationResult(key: String, value: T) {
    with(findNavController()) {
        previousBackStackEntry?.savedStateHandle?.set(key, value)
        popBackStack()
    }
}

/** Consumes the pending result before delivery so [onResult] can safely write another result for [key]. */
internal fun <T> Fragment.getBackNavigationResult(key: String, onResult: (T) -> Unit) {
    val entry = findNavController().currentBackStackEntry
    val observer = LifecycleEventObserver { _, event ->
        if (event == Event.ON_START || event == Event.ON_RESUME) {
            entry?.savedStateHandle?.takeIf { it.contains(key) }?.let { state ->
                state.remove<T>(key)?.let(onResult)
            }
        }
    }

    entry?.lifecycle?.addObserver(observer)
    viewLifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
        if (event == Event.ON_DESTROY) entry?.lifecycle?.removeObserver(observer)
    })
}
