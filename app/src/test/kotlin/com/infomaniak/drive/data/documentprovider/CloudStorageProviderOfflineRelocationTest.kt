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

import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.utils.IOFile
import io.realm.RealmList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Regression tests for the offline relocation rules: the on-disk rename outcome drives the
 * offline-state reconciliation, and the descendant traversal only follows rows that actually
 * own their parent link.
 */
class CloudStorageProviderOfflineRelocationTest {

    @TempDir
    lateinit var tempDir: Path

    private fun file(id: Int, name: String, driveId: Int = 1, parentId: Int = 0) = File(
        id = id,
        driveId = driveId,
        name = name,
        parentId = parentId,
    ).apply { uid = "${id}_$driveId" }

    @Test
    fun `relocation moves the stored copy and reports success`() {
        val source = IOFile(tempDir.toFile(), "old").apply { mkdirs() }
        val storedFile = IOFile(source, "doc.pdf").apply { writeText("content") }
        val destination = IOFile(tempDir.toFile(), "new").apply { mkdirs() }

        val relocated = CloudStorageProvider.relocateStoredFile(storedFile, destination, "doc.pdf")

        assertTrue(relocated)
        assertTrue(IOFile(destination, "doc.pdf").exists())
        assertFalse(storedFile.exists())
    }

    @Test
    fun `relocation without an old copy is reported as nothing to relocate`() {
        val destination = IOFile(tempDir.toFile(), "new").apply { mkdirs() }

        val relocated = CloudStorageProvider.relocateStoredFile(null, destination, "doc.pdf")

        assertTrue(relocated)
    }

    @Test
    fun `failed relocation is reported so the offline state can be reconciled`() {
        val source = IOFile(tempDir.toFile(), "old").apply { mkdirs() }
        val storedFile = IOFile(source, "doc.pdf").apply { writeText("content") }
        // The destination folder does not exist: the rename must fail instead of being
        // reported as a success that would strand the offline copy at the old path.
        val destination = IOFile(tempDir.toFile(), "missing")

        val relocated = CloudStorageProvider.relocateStoredFile(storedFile, destination, "doc.pdf")

        assertFalse(relocated)
        assertTrue(storedFile.exists())
    }

    @Test
    fun `offline descendants are visited through nested children links`() {
        val root = file(id = 1, name = "Folder").apply {
            children = RealmList(
                file(id = 2, name = "SubFolder", parentId = 1).apply {
                    children = RealmList(
                        file(id = 3, name = "a.pdf", parentId = 2).apply { isOffline = true },
                    )
                },
                file(id = 4, name = "b.pdf", parentId = 1).apply { isOffline = true },
            )
        }

        val visited = mutableListOf<String>()
        CloudStorageProvider.forEachDescendant(root) { visited.add(it.name) }

        assertEquals(listOf("SubFolder", "a.pdf", "b.pdf"), visited)
    }

    @Test
    fun `descendants from another drive are skipped with their subtree`() {
        val root = file(id = 1, name = "Folder").apply {
            children = RealmList(
                file(id = 2, name = "other-drive", driveId = 2, parentId = 1).apply {
                    children = RealmList(file(id = 3, name = "a.pdf", driveId = 2, parentId = 2))
                },
                file(id = 4, name = "b.pdf", parentId = 1).apply { isOffline = true },
            )
        }

        val visited = mutableListOf<String>()
        CloudStorageProvider.forEachDescendant(root) { visited.add(it.name) }

        assertEquals(listOf("b.pdf"), visited)
    }

    @Test
    fun `children not owned by the traversed parent are skipped with their subtree`() {
        val root = file(id = 1, name = "Folder").apply {
            children = RealmList(
                // Same drive but the row's parent link points elsewhere: a virtual collection
                // membership, not a filesystem child.
                file(id = 2, name = "not-a-child", parentId = 99).apply {
                    children = RealmList(file(id = 3, name = "a.pdf", parentId = 2))
                },
                file(id = 4, name = "b.pdf", parentId = 1).apply { isOffline = true },
            )
        }

        val visited = mutableListOf<String>()
        CloudStorageProvider.forEachDescendant(root) { visited.add(it.name) }

        assertEquals(listOf("b.pdf"), visited)
    }

    @Test
    fun `parent child cycles do not loop forever`() {
        val root = file(id = 1, name = "Folder")
        val child = file(id = 2, name = "child", parentId = 1)
        root.children = RealmList(child)
        child.children = RealmList(root)

        val visited = mutableListOf<String>()
        CloudStorageProvider.forEachDescendant(root) { visited.add(it.name) }

        assertEquals(listOf("child"), visited)
    }
}
