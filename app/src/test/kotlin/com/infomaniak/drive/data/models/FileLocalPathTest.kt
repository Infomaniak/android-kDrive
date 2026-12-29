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
import com.infomaniak.drive.utils.publicShareCachePath
import com.infomaniak.drive.utils.resolveContainedPath
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
    fun `offline file rejects malformed final path components`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val context = context(storage)
        val files = listOf(
            File(id = FILE_ID, driveId = DRIVE_ID, name = "report.pdf", path = "/Documents/..", size = 0L),
            File(id = FILE_ID, driveId = DRIVE_ID, name = "report.pdf", path = "/", size = 0L),
            File(id = FILE_ID, driveId = DRIVE_ID, name = "report.pdf", path = "../report.pdf", size = 0L),
        )

        files.forEach { file -> assertNull(file.getOfflineFile(context, USER_ID), file.path) }
        assertTrue(storage.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `only the root folder can resolve the drive root path`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val context = context(storage)
        val nonRootFolder = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "folder",
            path = "/",
            type = File.Type.DIRECTORY.value,
        )
        val rootFile = File(id = Utils.ROOT_ID, driveId = DRIVE_ID, name = "root", path = "/")

        assertNull(nonRootFolder.getOfflineFile(context, USER_ID))
        assertNull(rootFile.getOfflineFile(context, USER_ID))
        assertTrue(storage.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `offline folder keeps ordinary remote hierarchy`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "Documents",
            path = "/Documents",
            type = File.Type.DIRECTORY.value,
        )

        val offlineFile = file.getOfflineFile(context(storage), USER_ID)

        val expected = IOFile(storage, "$OFFLINE_DIRECTORY/$USER_ID/$DRIVE_ID/Documents").canonicalFile
        assertEquals(expected, offlineFile)
        assertTrue(offlineFile?.isDirectory == true)
    }

    @Test
    fun `missing and non regular files are never considered intact`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val context = context(storage)
        val file = File(
            id = FILE_ID,
            driveId = DRIVE_ID,
            name = "empty.txt",
            path = "/empty.txt",
            size = 0L,
            isOffline = true,
        )
        val offlineFile = file.getOfflineFile(context, USER_ID)!!

        assertTrue(file.isObsoleteOrNotIntact(offlineFile))
        assertFalse(file.isOfflineAndIntact(offlineFile))
        assertFalse(file.canUseStoredFile(context, userDrive))

        offlineFile.mkdirs()
        assertTrue(file.isObsoleteOrNotIntact(offlineFile))
        assertFalse(file.isOfflineAndIntact(offlineFile))
    }

    @Test
    fun `public share cache does not treat a missing empty file as intact`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = publicFile(FILE_ID, "share-a", "empty.txt")
        val cacheFile = IOFile(storage, PUBLIC_SHARE_DIRECTORY).resolveContainedPath(
            publicShareCachePath(file.driveId, file.publicShareUuid, file.id, file.name)
        )!!

        assertTrue(file.isObsoleteOrNotIntact(cacheFile))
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

        val expected = IOFile(cache, "${File.DOWNLOAD_CACHE_DIRECTORY}/$USER_ID/$DRIVE_ID/$FILE_ID").canonicalFile
        createEmptyCacheFile(expected, file)

        val previewFile = file.convertToIOFile(context(storage, cache), userDrive, onProgress = {})

        assertEquals(expected, previewFile.canonicalFile)
        assertEquals(expected, file.getStoredFile(context(storage, cache), userDrive)?.canonicalFile)
        file.deleteCaches(context(storage, cache), userDrive)
        assertFalse(expected.exists())
    }

    @Test
    fun `public share cache is deterministic and isolated by file id`() = runTest {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val context = context(storage)
        val first = publicFile(FILE_ID, "share-a", "report.pdf")
        val second = publicFile(FILE_ID + 1, "share-a", "report.pdf")
        val firstCache = publicCacheFile(storage, first)
        val secondCache = publicCacheFile(storage, second)

        assertEquals(firstCache, first.convertToIOFile(context, userDrive, onProgress = {}))
        assertEquals(secondCache, second.convertToIOFile(context, userDrive, onProgress = {}))
        assertNotEquals(firstCache, secondCache)
        assertTrue(firstCache.name.matches(Regex("${FILE_ID}_[0-9a-f]{64}")))
        val publicRoot = IOFile(storage, PUBLIC_SHARE_DIRECTORY).canonicalFile.toPath()
        assertTrue(firstCache.toPath().startsWith(publicRoot))
        assertTrue(secondCache.toPath().startsWith(publicRoot))
    }

    @Test
    fun `public share cache hashes a malicious display name into a contained path`() = runTest {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val file = publicFile(FILE_ID, "share-a", "../../databases/user_database")
        val expectedCache = publicCacheFile(storage, file)

        val cacheFile = file.convertToIOFile(context(storage), userDrive, onProgress = {})

        assertEquals(expectedCache, cacheFile)
        assertTrue(cacheFile.name.matches(Regex("${FILE_ID}_[0-9a-f]{64}")))
        assertTrue(cacheFile.toPath().startsWith(IOFile(storage, PUBLIC_SHARE_DIRECTORY).canonicalFile.toPath()))
    }

    private fun publicCacheFile(storage: IOFile, file: File): IOFile {
        val cacheFile = IOFile(storage, PUBLIC_SHARE_DIRECTORY).resolveContainedPath(
            publicShareCachePath(file.driveId, file.publicShareUuid, file.id, file.name)
        )!!
        return createEmptyCacheFile(cacheFile, file)
    }

    private fun createEmptyCacheFile(cacheFile: IOFile, file: File): IOFile {
        cacheFile.parentFile?.mkdirs()
        cacheFile.createNewFile()
        file.lastModifiedAt = cacheFile.lastModified() / 1000
        return cacheFile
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
