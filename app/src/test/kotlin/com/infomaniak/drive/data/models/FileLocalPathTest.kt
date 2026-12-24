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
package com.infomaniak.drive.data.models

import android.content.Context
import com.infomaniak.drive.R
import com.infomaniak.drive.utils.IOFile
import com.infomaniak.drive.utils.Utils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FileLocalPathTest {

    @TempDir
    lateinit var tempDir: IOFile

    private val userDrive = UserDrive(userId = USER_ID, driveId = DRIVE_ID)

    @Test
    fun `offline file keeps ordinary remote hierarchy`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "report.pdf",
            path = "/Documents/reports/report.pdf",
            size = 0L,
        )

        val offlineFile = file.getOfflineFile(context(storage), USER_ID)

        val expected = IOFile(storage, "$OFFLINE_DIRECTORY/$USER_ID/$DRIVE_ID/Documents/reports/report.pdf").canonicalFile
        assertEquals(expected, offlineFile)
        assertTrue(offlineFile?.parentFile?.isDirectory == true)
    }

    @Test
    fun `offline root folder keeps its existing path`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val expected = IOFile(storage, "$OFFLINE_DIRECTORY/$USER_ID/$DRIVE_ID").canonicalFile

        listOf("/", "").forEach { path ->
            val file = File(
                id = Utils.ROOT_ID,
                driveId = DRIVE_ID,
                name = "root",
                path = path,
                type = File.Type.DIRECTORY.value,
            )

            val offlineFile = file.getOfflineFile(context(storage), USER_ID)

            assertEquals(expected, offlineFile)
            assertTrue(offlineFile?.isDirectory == true)
        }
    }

    @Test
    fun `offline file rejects malicious ancestors before creating anything`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "user_database",
            path = "/Documents/../../databases/user_database",
            size = 0L,
        )

        assertNull(file.getOfflineFile(context(storage), USER_ID))
        assertTrue(storage.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `offline file rejects malicious final name before creating anything`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "../../databases/user_database",
            path = "/Documents/user_database",
            size = 0L,
        )

        assertNull(file.getOfflineFile(context(storage), USER_ID))
        assertTrue(storage.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `unsafe offline preview falls back to id based cache`() = runTest {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val cache = tempDir.resolve("cache").apply { mkdirs() }
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "user_database",
            path = "/../../databases/user_database",
            size = 0L,
            isOffline = true,
        )

        val previewFile = file.convertToIOFile(context(storage, cache), userDrive, onProgress = {})

        val expected = IOFile(cache, "${File.DOWNLOAD_CACHE_DIRECTORY}/$USER_ID/$DRIVE_ID/$FILE_ID").canonicalFile
        assertEquals(expected, previewFile.canonicalFile)
    }

    @Test
    fun `public share cache is deterministic and isolated by file id`() = runTest {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val context = context(storage)
        val first = publicFile(FILE_ID, "share-a", "report.pdf")
        val second = publicFile(FILE_ID + 1, "share-a", "report.pdf")

        val firstCache = first.convertToIOFile(context, userDrive, onProgress = {})
        val secondCache = second.convertToIOFile(context, userDrive, onProgress = {})

        assertEquals(firstCache, first.convertToIOFile(context, userDrive, onProgress = {}))
        assertNotEquals(firstCache, secondCache)
        assertEquals("report.pdf", firstCache.name)
        val publicRoot = IOFile(storage, PUBLIC_SHARE_DIRECTORY).canonicalFile.toPath()
        assertTrue(firstCache.toPath().startsWith(publicRoot))
        assertTrue(secondCache.toPath().startsWith(publicRoot))
    }

    @Test
    fun `public share cache contains a malicious display name`() = runTest {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = publicFile(FILE_ID, "share-a", "../../databases/user_database")

        val cacheFile = file.convertToIOFile(context(storage), userDrive, onProgress = {})

        assertEquals("user_database", cacheFile.name)
        assertTrue(cacheFile.toPath().startsWith(IOFile(storage, PUBLIC_SHARE_DIRECTORY).canonicalFile.toPath()))
    }

    private fun publicFile(id: Int, shareUuid: String, name: String) = File(
        id = id,
        driveId = DRIVE_ID,
        name = name,
        path = "/$name",
        size = 0L,
    ).apply { publicShareUuid = shareUuid }

    private fun context(storage: IOFile, cache: IOFile = storage): Context = mockk {
        every { externalMediaDirs } returns arrayOf(storage)
        every { filesDir } returns storage
        every { cacheDir } returns cache
        every { getString(R.string.EXPOSED_OFFLINE_DIR) } returns OFFLINE_DIRECTORY
        every { getString(R.string.EXPOSED_PUBLIC_SHARE_DIR) } returns PUBLIC_SHARE_DIRECTORY
    }

    companion object {
        private const val USER_ID = 7
        private const val DRIVE_ID = 42
        private const val FILE_ID = 100
        private const val OFFLINE_DIRECTORY = "offline_storage"
        private const val PUBLIC_SHARE_DIRECTORY = "public_share"
    }
}
