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
package com.infomaniak.drive.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.infomaniak.drive.data.models.DriveIdentity
import com.infomaniak.drive.data.models.SaveDestination
import com.infomaniak.drive.data.models.SaveExternalEffect
import com.infomaniak.drive.data.models.SaveExternalEnvironment
import com.infomaniak.drive.data.models.SaveExternalEvent
import com.infomaniak.drive.data.models.SaveExternalReducer
import com.infomaniak.drive.data.models.SaveExternalSource
import com.infomaniak.drive.data.models.SaveExternalState
import com.infomaniak.drive.data.models.drive.Drive

data class SaveExternalInitializationResult(
    val state: SaveExternalState,
    val effects: List<SaveExternalEffect>,
    val selectedDrive: Drive?,
)

class SaveExternalFilesViewModel(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val firstFocus = MutableLiveData(true)

    private var hasPersistedState = savedStateHandle.get<Boolean>(INITIALIZED_KEY) == true
    private val _state = MutableLiveData(
        if (hasPersistedState) readPersistedState() else SaveExternalState(null, null)
    )
    val state: LiveData<SaveExternalState> = _state

    var isInitialized = false
        private set

    private var reducer: SaveExternalReducer? = null
    private val pendingEvents = mutableListOf<Pair<SaveExternalEvent, Drive?>>()

    val currentState: SaveExternalState
        get() = _state.value ?: SaveExternalState(null, null)

    fun startInitialization() {
        isInitialized = false
        reducer = null
    }

    fun prepareInitialization(
        source: SaveExternalSource,
        environment: SaveExternalEnvironment,
        isPublicShare: Boolean,
        forceInit: Boolean = false,
    ): SaveExternalState {
        val event = if (!forceInit && hasPersistedState) {
            SaveExternalEvent.Restore(currentState)
        } else {
            SaveExternalEvent.Init(source)
        }
        return SaveExternalReducer(source, isPublicShare, environment).reduce(currentState, event).state
    }

    fun applyInitialization(
        state: SaveExternalState,
        source: SaveExternalSource,
        environment: SaveExternalEnvironment,
        isPublicShare: Boolean,
    ): SaveExternalInitializationResult {
        val newReducer = SaveExternalReducer(source, isPublicShare, environment)
        var newState = state
        var selectedDrive: Drive? = null
        val effects = mutableListOf<SaveExternalEffect>()
        pendingEvents.forEach { (event, drive) ->
            val reduction = newReducer.reduce(newState, event)
            newState = reduction.state
            reduction.effect?.let(effects::add)
            if (drive != null && event is SaveExternalEvent.DriveSelected && newState.pickerDrive == event.drive) {
                selectedDrive = drive
            }
        }
        pendingEvents.clear()
        reducer = newReducer
        isInitialized = true
        updateState(newState)
        return SaveExternalInitializationResult(newState, effects, selectedDrive)
    }

    fun dispatch(event: SaveExternalEvent, drive: Drive? = null): SaveExternalEffect? {
        if (!isInitialized) {
            pendingEvents.add(event to drive)
            return null
        }
        return dispatchInitialized(event)
    }

    private fun dispatchInitialized(event: SaveExternalEvent): SaveExternalEffect? {
        val reduction = reducer?.reduce(currentState, event) ?: return null
        if (reduction.state !== currentState) updateState(reduction.state)
        return reduction.effect
    }

    private fun readPersistedState() = SaveExternalState(
        pickerDrive = savedStateHandle.get<DriveIdentity>(PICKER_DRIVE_KEY),
        destination = savedStateHandle.get<SaveDestination>(DESTINATION_KEY),
    )

    private fun updateState(state: SaveExternalState) {
        savedStateHandle[INITIALIZED_KEY] = true
        savedStateHandle[PICKER_DRIVE_KEY] = state.pickerDrive
        savedStateHandle[DESTINATION_KEY] = state.destination
        hasPersistedState = true
        _state.value = state
    }

    companion object {
        private const val INITIALIZED_KEY = "saveExternalInitialized"
        private const val PICKER_DRIVE_KEY = "saveExternalPickerDrive"
        private const val DESTINATION_KEY = "saveExternalDestination"
    }
}
