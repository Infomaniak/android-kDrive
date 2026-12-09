/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui.fileList.preview

import androidx.lifecycle.SavedStateHandle
import com.infomaniak.drive.data.models.File
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PreviewSliderViewModelTest {

    @Test
    fun `cached selection opens without resolving missing neighbors`() = runBlocking {
        val cached = File(id = 12, driveId = 2)
        val keys = listOf(12 to 1, 12 to 2, 13 to 2)
        val (files, pending) = resolveInitialPreviewFiles(keys, 12 to 2, mapOf((12 to 2) to cached)) {
            error("A cached selection must not start a remote request")
        }

        assertEquals(keys, files.map { it.id to it.driveId })
        assertEquals(setOf(12 to 1, 13 to 2), pending)
    }

    @Test
    fun `initial load requests only the selected missing file`() = runBlocking {
        val keys = listOf(12 to 1, 12 to 2, 13 to 2)
        val requested = mutableListOf<Pair<Int, Int>>()
        val (files, pending) = resolveInitialPreviewFiles(keys, 12 to 2, emptyMap()) { file ->
            requested.add(file.id to file.driveId)
            file.apply { name = "Selected" }
        }

        assertEquals(listOf(12 to 2), requested)
        assertEquals("Selected", files[1].name)
        assertEquals(setOf(12 to 1, 13 to 2), pending)
    }

    @Test
    fun `page removal selects the replacement or preserves a different selection`() {
        assertEquals(1, previewPositionAfterRemoval(1, -1, 2))
        assertEquals(1, previewPositionAfterRemoval(2, -1, 2))
        assertEquals(0, previewPositionAfterRemoval(1, 0, 2))
    }

    @Test
    fun `restores the selected page and parent folder`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "parentFolderId" to 4))
        val first = PreviewSliderViewModel(state)

        assertEquals(12, first.currentFileId)
        first.currentFileId = 15

        val restored = PreviewSliderViewModel(state.copy())
        assertEquals(15, restored.currentFileId)
        assertEquals(4, restored.parentFolderId)
    }

    @Test
    fun `restores a negative synthetic parent folder id`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "parentFolderId" to -7))

        assertEquals(-7, PreviewSliderViewModel(state).parentFolderId)
    }

    @Test
    fun `restores changed ordered file ids`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "fileIds" to intArrayOf(12, 15, 20)))
        val first = PreviewSliderViewModel(state)
        first.fileIds = first.fileIds!!.filterNot { it == 15 }.toIntArray() + 21

        val restored = PreviewSliderViewModel(state.copy())
        assertArrayEquals(intArrayOf(12, 20, 21), restored.fileIds)
    }

    @Test
    fun `restores the selected drive after swiping to a file with the same id`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "driveId" to 1))
        val first = PreviewSliderViewModel(state)

        assertEquals(1, first.currentDriveId)
        first.currentFileId = 12
        first.currentDriveId = 2

        val restored = PreviewSliderViewModel(state.copy())
        assertEquals(12, restored.currentFileId)
        assertEquals(2, restored.currentDriveId)
    }

    @Test
    fun `removing a file preserves the same id from another drive and the list order`() {
        val state = SavedStateHandle(
            mapOf("fileId" to 12, "fileIds" to intArrayOf(12, 12, 20), "fileDriveIds" to intArrayOf(1, 2, 1))
        )
        val first = PreviewSliderViewModel(state)
        first.removeFile(fileId = 12, driveId = 1)

        val restored = PreviewSliderViewModel(state.copy())
        assertArrayEquals(intArrayOf(12, 20), restored.fileIds)
        assertArrayEquals(intArrayOf(2, 1), restored.fileDriveIds)
        assertEquals(listOf(12 to 2, 20 to 1), restored.fileKeys(12, 1))
    }

    @Test
    fun `restores older file lists with the initial drive`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "fileIds" to intArrayOf(12, 20), "driveId" to 3))

        assertEquals(listOf(12 to 3, 20 to 3), PreviewSliderViewModel(state).fileKeys(12, 3))
    }

    @Test
    fun `rejects misaligned file and drive lists`() {
        val state = SavedStateHandle(mapOf("fileIds" to intArrayOf(12, 20), "fileDriveIds" to intArrayOf(1)))
        assertThrows(IllegalArgumentException::class.java) { PreviewSliderViewModel(state).fileKeys(12, 1) }
    }

    @Test
    fun `restores preview changes without conflating files from different drives`() {
        val state = SavedStateHandle(mapOf("fileId" to 12, "parentFolderId" to 4))
        val first = PreviewSliderViewModel(state)
        first.recordFileAdded(fileId = 21, driveId = 1)
        first.recordFileAdded(fileId = 21, driveId = 2)
        first.recordFileRemoved(fileId = 21, driveId = 1)

        val restored = PreviewSliderViewModel(state.copy())
        assertEquals(listOf(21 to 2), restored.addedFileKeys)
        assertEquals(setOf(21 to 1), restored.removedFileKeys)
    }

    private fun SavedStateHandle.copy() = SavedStateHandle(keys().associateWith { get<Any?>(it) })
}
